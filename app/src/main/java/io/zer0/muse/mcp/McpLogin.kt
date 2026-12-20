package io.zer0.muse.mcp

import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.ToolExecutionContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A pending browser return is scoped to a live coroutine. No stored task or model can supply its identity. */
internal class McpLogin(
    private val registry: McpRegistry,
    private val settings: SettingsRepository,
    private val assistants: AssistantRepository?,
    private val clientFor: (String) -> McpClient?,
) {
    private data class Turn(val session: String, val assistant: String, val space: String, val id: String)

    // Reserve before any suspending discovery. Calls from the same turn cannot race a denial,
    // even if the model supplies a different call id. Settings is a separate explicit action.
    private val requested = object : LinkedHashMap<Turn, MutableSet<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Turn, MutableSet<String>>?): Boolean = size > 128
    }

    private fun McpLoginOwner.key() = Turn(session, assistant, space, turn)

    private fun reserve(owner: McpLoginOwner, id: String): Boolean = synchronized(requested) {
        requested.getOrPut(owner.key()) { mutableSetOf() }.add(id)
    }

    private fun attempted(owner: McpLoginOwner, id: String): Boolean = synchronized(requested) {
        requested[owner.key()]?.contains(id) == true
    }

    private class Offer(
        val client: McpClient,
        val url: String,
        val scopes: String,
        val epoch: Long = client.authEpoch,
        val result: CompletableDeferred<Boolean> = client.loginResult,
    )

    private suspend fun owner(
        session: String,
        assistant: String,
        turn: String,
        space: String,
        current: suspend () -> Boolean,
    ): McpLoginOwner? {
        if (session.isBlank() || assistant.isBlank() || turn.isBlank() || space.isBlank()) return null
        val identity = registry.assistantGeneration(assistant) ?: return null
        val job = currentCoroutineContext().job
        val generation = ProcessWriteGate.generation
        return McpLoginOwner(session, assistant, turn, space) {
            job.isActive && ProcessWriteGate.generation == generation && registry.assistantGeneration(assistant) == identity &&
                settings.currentSpaceIdFlow.first().ifBlank { "default" } == space && current()
        }
    }

    private suspend fun owner(context: ToolExecutionContext?): McpLoginOwner? {
        if (context == null || context.isSubagentContext) return null
        val origin = context.delegationOrigin
        if (origin != null && (origin.sessionId != context.sessionId || origin.assistantId != context.assistantId ||
                origin.surface == io.zer0.muse.tools.DelegationOrigin.Surface.GROUP)
        ) return null
        val assistant = context.assistantId ?: return null
        if (context.scope != assistant && !(assistant == "default" && context.scope == "main")) return null
        val turn = origin?.turnId ?: context.requestUserMessageId ?: context.messageId ?: context.taskId ?: return null
        val call = context.toolCallId ?: return null
        if (call.isBlank()) return null
        return owner(context.sessionId.orEmpty(), assistant, turn, context.spaceId) {
            context.mayExecute?.invoke() != false
        }
    }

    private suspend fun bound(owner: McpLoginOwner, id: String): Boolean {
        if (!owner.current() || !McpLoginSurface.visible(owner)) return false
        val repo = assistants ?: return false
        val assistant = repo.getById(owner.assistant) ?: return false
        return id in repo.parseMcpServerIds(assistant) && registry.permitsMcp(owner.assistant, id, null)
    }

    private fun configured(id: String) = registry.servers.value.singleOrNull { it.id == id && it.isConnectable() }

    private suspend fun current(config: McpServerConfig, client: McpClient): Boolean =
        clientFor(config.id) === client &&
            settings.mcpServerSnapshot.first()?.singleOrNull { it.id == config.id }
                ?.copy(lastConnectedAt = config.lastConnectedAt) == config

    private suspend fun prepare(
        server: McpServerConfig,
        original: McpClient,
        confirm: suspend (String, String) -> Boolean,
        check: suspend () -> Boolean,
    ): Offer? = withContext(Dispatchers.IO) {
        val id = server.id
        val old = server.oauthConfig
        val epoch = original.authEpoch
        if (old.redirectUri != McpLoginPolicy.REDIRECT ||
            McpLoginPolicy.classify(server, 401, null) != McpAccess.LOGIN ||
            original.access in setOf(McpAccess.REFUSED, McpAccess.MANUAL) || !check() || !current(server, original)
        ) return@withContext null
        if (!settings.canProtectMcpToken()) return@withContext null
        val scope = original.authorizationScopeHint ?: old.scopes
        val hint = original.protectedResourceMetadataUrl
        val authorization = if (old.enabled) {
            val meta = McpDynamicRegistration.discoverMetadata(server.url, hint) ?: return@withContext null
            val resource = McpLoginPolicy.resource(server.url) ?: return@withContext null
            if (old.clientId.isBlank() || old.authorizationEndpoint != meta.authorizationEndpoint ||
                old.tokenEndpoint != meta.tokenEndpoint || old.issuer.isNotEmpty() && old.issuer != meta.issuer ||
                old.resource.isNotEmpty() && resource != old.resource
            ) return@withContext null
            old.copy(
                issuer = meta.issuer,
                requireIssuer = old.requireIssuer || meta.requireIssuer,
                resource = resource,
                scopes = McpLoginPolicy.scopes(scope) ?: return@withContext null,
            )
        } else {
            McpDynamicRegistration.discoverAndRegister(server.url, old.redirectUri, scope, hint) { meta, requested ->
                confirm(meta.authorizationEndpoint, requested) && original.authEpoch == epoch && check() && current(server, original)
            } ?: return@withContext null
        }
        if (!check() || !current(server, original) || original.authEpoch != epoch) return@withContext null
        val next = if (old.enabled) server else server.copy(oauthConfig = authorization)
        if (!old.enabled && !registry.updateServer(next, server)) return@withContext null
        val client = clientFor(id) ?: return@withContext null
        if (old.enabled && original !== client || !current(next, client) || !check()) return@withContext null
        val url = client.startOAuthFlow(authorization) { current(next, client) && check() } ?: return@withContext null
        Offer(client, url, authorization.scopes)
    }

    suspend fun settingsUrl(id: String, confirm: suspend (String, String) -> Boolean): String? {
        val server = configured(id) ?: return null
        val client = clientFor(id) ?: return null
        if (server.oauthConfig.enabled && !confirm(
                server.oauthConfig.authorizationEndpoint,
                client.authorizationScopeHint ?: server.oauthConfig.scopes,
            )
        ) return null
        return prepare(server, client, confirm) { true }?.url
    }

    suspend fun beforeTurn(
        ids: Set<String>,
        session: String,
        assistant: String,
        turn: String,
        space: String?,
        current: suspend () -> Boolean,
    ): List<McpServerConfig> {
        if (ids.isEmpty()) return emptyList()
        val owner = owner(session, assistant, turn, space.orEmpty(), current) ?: return emptyList()
        val eligible = ids.filterTo(linkedSetOf()) { !attempted(owner, it) && bound(owner, it) && reserve(owner, it) }
        if (eligible.isEmpty()) return emptyList()
        val pending = eligible.toMutableSet()
        try {
            if (!owner.current()) return emptyList()
            return registry.unavailableForTurn(eligible).filterNot { server ->
                val client = clientFor(server.id) ?: return@filterNot false
                pending.remove(server.id)
                request(owner, server, client).also { if (it) pending.add(server.id) }
            }
        } finally {
            // A ready service has not asked the user anything. It may need consent later.
            synchronized(requested) { requested[owner.key()]?.removeAll(pending) }
        }
    }

    suspend fun guide(args: JsonObject, execution: ToolExecutionContext?): String {
        val denied = "Error: No eligible bound MCP connection. Never request credentials in chat."
        if (!McpLoginPolicy.validLoginArguments(args)) return denied
        val id = (args["server_id"] as? JsonPrimitive)?.content
        val owner = owner(execution) ?: return denied
        val server = registry.servers.value.singleOrNull {
            it.isConnectable() && (id == null || it.id == id) &&
                !attempted(owner, it.id) &&
                registry.serversState.value[it.id] in setOf(McpConnectionState.NEEDS_AUTH, McpConnectionState.FAILED) &&
                bound(owner, it.id)
        } ?: return denied
        val client = clientFor(server.id) ?: return denied
        if (!reserve(owner, server.id)) return denied
        return if (request(owner, server, client)) {
            synchronized(requested) { requested[owner.key()]?.remove(server.id) }
            "MCP connection verified. Use the current tool catalog and obtain required approval."
        } else {
            "Error: MCP login not verified. Do not retry or ask for credentials."
        }
    }

    suspend fun settingsRequest(id: String, surface: String): Boolean {
        val job = currentCoroutineContext().job
        val generation = ProcessWriteGate.generation
        val owner = McpLoginOwner(surface, surface, surface, surface) {
            job.isActive && generation == ProcessWriteGate.generation
        }
        val server = configured(id) ?: return false
        val client = clientFor(id) ?: return false
        return request(owner, server, client, fromSettings = true)
    }

    private suspend fun request(
        owner: McpLoginOwner,
        server: McpServerConfig,
        client: McpClient,
        fromSettings: Boolean = false,
    ): Boolean = io.zer0.common.VerificationPrivacy.enter().use {
        val id = server.id
        suspend fun active() = if (fromSettings) owner.current() && McpLoginSurface.visible(owner) else bound(owner, id)
        if (!active() || !current(server, client)) return false
        val access = client.access ?: when {
            fromSettings || client.state.value == McpConnectionState.NEEDS_AUTH -> McpLoginPolicy.classify(server, 401, null)
            server.transportType == McpTransportType.STDIO -> McpAccess.LOCAL
            server.feishuAuth.enabled -> McpAccess.MANUAL
            else -> return false
        }
        val originalEpoch = client.authEpoch
        val valid = suspend { active() && current(server, client) && client.authEpoch == originalEpoch }
        if (access != McpAccess.LOGIN && access != McpAccess.STEP_UP) {
            McpLoginPrompt(owner, server, access, valid = valid).await()
            return false
        }
        if (!fromSettings && !McpLoginPrompt(owner, server, McpAccess.LOGIN, valid = valid).await()) return false
        var declined = false
        val offer = resultOf {
            prepare(server, client, confirm = { endpoint, scope ->
                val confirmed = McpLoginPrompt(owner, server, McpAccess.REGISTER, endpoint, scope, valid).await()
                declined = !confirmed
                confirmed
            }) { active() }
        }.getOrNull()
        if (declined) return false
        if (offer == null) {
            McpLoginPrompt(owner, server, McpAccess.MANUAL, valid = valid).await()
            return false
        }
        try {
            val open = McpLoginPrompt(owner, server, access, offer.url, offer.scopes) {
                active() && clientFor(id) === offer.client && offer.client.authEpoch == offer.epoch
            }
            if (!open.await()) return false
            val waiting = McpLoginPrompt(owner, server, McpAccess.UNKNOWN)
            if (!waiting.await(offer.result) || !active()) return false
            val resumed = clientFor(id) ?: return false
            if (resumed.connectionId != offer.client.resumeConnectionId) return false
            val ready = withTimeoutOrNull(30_000L) {
                registry.serverStatuses.first { statuses ->
                    val status = statuses[id]
                    clientFor(id) !== resumed || status?.tools != null || status?.issue != null ||
                        status?.connection == McpConnectionState.NEEDS_AUTH
                }[id]
            }
            val saved = configured(id) ?: return false
            return ready?.connection == McpConnectionState.CONNECTED && !ready.tools.isNullOrEmpty() &&
                current(saved, resumed) && resumed.authEpoch == 0L && active()
        } finally {
            offer.client.cancelAttempt(offer.epoch)
        }
    }

    suspend fun call(
        serverId: String,
        client: McpClient,
        tool: McpTool,
        args: JsonObject,
        execution: ToolExecutionContext?,
        timeoutMs: Long,
        revision: Long? = registry.serverStatuses.value[serverId]?.catalogRevision,
    ): McpToolCallResult? {
        val denied = McpToolCallResult(
            isError = true,
            content = listOf(JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to JsonPrimitive("MCP permission changed. Request not sent.")))),
        )
        if (execution?.mayExecute == null) return denied
        val epoch = client.authEpoch
        val transport = client.transportEpoch
        val grant = client.grantEpoch
        val owner = owner(execution) ?: return denied
        if (attempted(owner, serverId)) return denied
        val server = configured(serverId) ?: return denied
        val asking = java.util.concurrent.atomic.AtomicBoolean()
        suspend fun allowed(): Boolean {
            if (!asking.get() && attempted(owner, serverId)) return false
            if (!owner.current() || !registry.permitsMcp(owner.assistant, serverId, tool.name)) return false
            val repo = assistants ?: return false
            val assistant = repo.getById(owner.assistant) ?: return false
            if (serverId !in repo.parseMcpServerIds(assistant) || !current(server, client)) return false
            val status = registry.serverStatuses.value[serverId]
            return owner.current() && clientFor(serverId) === client && client.authEpoch == epoch &&
                client.grantEpoch == grant && client.transportEpoch == transport &&
                client.state.value == McpConnectionState.CONNECTED && status?.connection == McpConnectionState.CONNECTED &&
                status.catalogRevision == revision && status.tools?.singleOrNull { it.name == tool.name } == tool
        }
        if (!allowed()) return denied
        if (McpLoginPolicy.sensitiveResult(args.toString())) {
            return McpToolCallResult(
                isError = true,
                content = listOf(JsonObject(mapOf("type" to JsonPrimitive("text"), "text" to JsonPrimitive("Enter credentials only in settings.")))),
            )
        }
        val result = withTimeoutOrNull(timeoutMs + McpLoginPolicy.WAIT_MS) {
            client.callInteractive(tool.name, args, maySend = ::allowed) { page, signal ->
                if (!allowed() || !asking.get() && !reserve(owner, serverId)) return@callInteractive false
                asking.set(true)
                val launch = McpLoginPrompt(owner, server, McpAccess.EXTERNAL, page.url, valid = ::allowed)
                if (!launch.await()) return@callInteractive false
                signal == null || McpLoginPrompt(owner, server, McpAccess.RECHECK, valid = ::allowed).await(signal)
            }
        }
        // A new grant can mean another account. Never dispatch the old arguments under that grant.
        if (result?.isError == true && client.access != null && epoch == client.authEpoch &&
            owner.current() && clientFor(serverId) === client && reserve(owner, serverId)
        ) {
            request(owner, server, client)
        }
        return result
    }
}
