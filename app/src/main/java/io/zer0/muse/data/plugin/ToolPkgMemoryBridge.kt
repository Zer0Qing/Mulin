package io.zer0.muse.data.plugin

import android.content.Context
import io.zer0.common.ProcessWriteGate
import io.zer0.memory.runtime.ConversationMemoryAuthorization
import io.zer0.memory.space.MemorySpaceRepository
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.ToolApprovalRouter
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.parseToolArguments
import io.zer0.muse.tools.toolArgsToMap
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.coroutineContext

internal class ToolPkgMemoryBridge(
    private val context: Context,
    private val manager: PluginManager,
    private val settings: SettingsRepository,
    private val sessions: SessionRepository,
    private val assistants: AssistantRepository,
    private val spaces: MemorySpaceRepository,
    private val store: ToolPkgMemoryStore,
    private val approvals: ToolApprovalRouter,
) {
    private val ledger = PluginCapabilityLedgers.shared(context)
    private val snapshots = ToolPkgMemoryLibrary.ToolPkgMemorySnapshots()

    suspend fun execute(
        plugin: PluginManager.VerifiedPlugin,
        packageId: String,
        method: ToolPkgMemoryMethod,
        params: JsonObject,
        source: PluginSessionContext?,
        permissionsAtStart: Int,
        checkActive: suspend () -> Set<String>,
    ): JsonElement {
        val origin = ToolPkgMemoryOrigin.require(source, ToolPkgMemoryArgs(params).text("callerCardId", allowBlank = true))
        val installed = requireNotNull(manager.findPlugin(plugin.id))
        val scope = ToolPkgMemoryScope(
            plugin.id,
            packageId,
            plugin.publisherKeyFingerprint.takeIf(String::isNotBlank) ?: error("Verified memory publisher required"),
            origin.assistantId,
            origin.execution.spaceId,
        )
        val capability = if (method.writes) ToolPkgMemoryPolicy.WRITE else ToolPkgMemoryPolicy.READ
        val grant = ToolPkgMemoryGrant(plugin, capability, installed, permissionsAtStart, coroutineContext[Job])
        grant.check(origin)
        val assistant = requireNotNull(assistants.getById(scope.assistantId)) { "Memory assistant unavailable" }
        val space = requireNotNull(spaces.getSpace(scope.spaceId)) { "Memory space unavailable" }
        val spaceRevision = settings.currentSpaceChangedAtFlow.first()

        suspend fun recheck() {
            checkActive()
            check(
                grant.pluginIsCurrent() && settings.memoryEnabledFlow.first() &&
                    settings.currentSpaceIdFlow.first() == scope.spaceId &&
                    settings.currentSpaceChangedAtFlow.first() == spaceRevision &&
                    spaces.getSpace(scope.spaceId) != null,
            ) { "Memory source space changed" }
            val chat = requireNotNull(sessions.getSessionById(origin.sessionId)) { "Memory source chat unavailable" }
            val currentAssistant = assistants.getById(scope.assistantId)
            check(
                !chat.archived && chat.deletedAt == null && !chat.ignoreMemory && !chat.externalA2aSession &&
                    !chat.isMiniPhone && !chat.isAgentSession && chat.assistantId == scope.assistantId &&
                    currentAssistant?.enabled == true && currentAssistant.memoryEnabled &&
                    (scope.assistantId != "default" || currentAssistant.useGlobalMemory),
            ) { "Memory source chat or assistant changed" }
            check(origin.execution.mayExecute?.invoke() != false) { "Memory source closed" }
            grant.check(origin)
        }

        recheck()
        val args = ToolPkgMemoryArgs(params)
        val version = store.read(scope)
        recheck()
        if (!method.writes) {
            val result = when (method) {
                ToolPkgMemoryMethod.GET -> ToolPkgMemoryLibrary.get(version.records, args)
                ToolPkgMemoryMethod.QUERY -> ToolPkgMemoryLibrary.query(version.records, args, ZoneId.systemDefault(), snapshots, scope)
                ToolPkgMemoryMethod.QUERY_LINKS -> ToolPkgMemoryLibrary.queryLinks(version.records, args)
                else -> error("Memory method requires write permission")
            }
            recheck()
            return result
        }

        val change = ToolPkgMemoryLibrary.change(method, version.records, args, System.currentTimeMillis())
        val preview = buildJsonObject {
            put(context.getString(R.string.toolpkg_memory_preview_plugin), installed.name)
            put(context.getString(R.string.toolpkg_memory_preview_assistant), assistant.name)
            put(context.getString(R.string.toolpkg_memory_preview_space), space.name)
            put(context.getString(R.string.toolpkg_memory_preview_action), context.getString(method.approvalLabel()))
            change.before?.let { put(context.getString(R.string.toolpkg_memory_preview_before), it) }
            change.after?.let { put(context.getString(R.string.toolpkg_memory_preview_after), it) }
        }.toString()
        recheck()
        val approval = withToolPkgMemoryApproval(::recheck) {
            approvals.request(
                ToolPkgMemoryPolicy.APPROVAL,
                UUID.randomUUID().toString(),
                preview.take(200),
                toolArgsToMap(parseToolArguments(preview)),
            )
        }
        check(approval is ToolApprovalState.Approved && approval.argOverrides.isEmpty()) { "Memory change cancelled" }

        manager.withToolPkgMemoryWrite(plugin.id) {
            recheck()
            val verified = manager.loadVerifiedPlugin(plugin.id)
            check(verified?.contentIdentity == plugin.contentIdentity && verified.publisherKeyFingerprint == scope.publisher) {
                "Memory package changed"
            }
            // Serialize the commit with revocation, source policy changes and backup restore.
            synchronized(ledger) {
                synchronized(ConversationMemoryAuthorization) {
                    synchronized(ProcessWriteGate) {
                        grant.check(origin)
                        store.commit(scope, version, change) { grant.check(origin) }
                    }
                }
            }
        }
        return change.result
    }

    private inner class ToolPkgMemoryGrant(
        val plugin: PluginManager.VerifiedPlugin,
        val capability: String,
        val installed: PluginManager.InstalledPlugin,
        val epoch: Int,
        val job: Job?,
    ) {
        fun pluginIsCurrent(): Boolean {
            val live = manager.findPlugin(plugin.id) ?: return false
            return live.enabled && live.installationConfirmed &&
                live.signatureStatus == PluginSecurityGate.SignatureStatus.VALID_TRUSTED &&
                live.contentSha256 == plugin.contentIdentity && live.installedAt == installed.installedAt &&
                live.publisherKeyFingerprint == plugin.publisherKeyFingerprint
        }

        fun check(origin: ToolPkgMemoryOrigin) {
            job?.ensureActive()
            check(
                pluginIsCurrent() && !PluginKillSwitch.isDisabled(context) && !ProcessWriteGate.restoring &&
                    capability in plugin.capabilities && ledger.permissions.value == epoch &&
                    ToolPkgMemoryPolicy.isExplicit(ledger.permissionView(plugin.id).grants[capability], plugin.contentIdentity) &&
                    settings.isMemoryEnabled() && origin.isCurrent(),
            ) { "Memory permission or source is unavailable" }
        }
    }

    private fun ToolPkgMemoryMethod.approvalLabel(): Int = when (this) {
        ToolPkgMemoryMethod.CREATE -> R.string.toolpkg_memory_create
        ToolPkgMemoryMethod.UPDATE -> R.string.toolpkg_memory_update
        ToolPkgMemoryMethod.DELETE -> R.string.toolpkg_memory_delete
        ToolPkgMemoryMethod.MOVE -> R.string.toolpkg_memory_move
        ToolPkgMemoryMethod.LINK -> R.string.toolpkg_memory_link
        ToolPkgMemoryMethod.UPDATE_LINK -> R.string.toolpkg_memory_update_link
        ToolPkgMemoryMethod.DELETE_LINK -> R.string.toolpkg_memory_delete_link
        ToolPkgMemoryMethod.GET, ToolPkgMemoryMethod.QUERY, ToolPkgMemoryMethod.QUERY_LINKS -> error("Read has no approval label")
    }
}

internal data class ToolPkgMemoryOrigin(val sessionId: String, val assistantId: String, val execution: ToolExecutionContext) {
    fun isCurrent() = execution.isToolPkgMemoryOriginCurrent?.invoke() == true && execution.mayUseMemory?.invoke() == true

    companion object {
        fun require(source: PluginSessionContext?, caller: String?): ToolPkgMemoryOrigin {
            val context = requireNotNull(source?.execution) { "Memory requires an active chat tool call" }
            val assistantId = requireNotNull(context.assistantId?.takeIf(String::isNotBlank)) { "Memory assistant unavailable" }
            val sessionId = requireNotNull(context.sessionId?.takeIf { it.isNotBlank() && it != PluginChatBridge.SESSION_PLACEHOLDER })
            val delegation = context.delegationOrigin
            check(
                source.sessionId == sessionId && source.assistantId == assistantId && !context.isSubagentContext &&
                    context.spaceId.isNotBlank() && context.scope == (if (assistantId == "default") "main" else assistantId),
            ) { "Invalid memory source" }
            check(
                delegation?.surface == DelegationOrigin.Surface.CHAT && delegation.sessionId == sessionId &&
                    delegation.assistantId == assistantId && ToolPkgMemoryPolicy.permitsCaller(caller, assistantId),
            ) { "Memory caller must be the current assistant" }
            return ToolPkgMemoryOrigin(sessionId, assistantId, context).also { check(it.isCurrent()) { "Memory source is paused" } }
        }
    }
}

internal suspend fun withToolPkgMemoryApproval(recheck: suspend () -> Unit, approve: suspend () -> ToolApprovalState): ToolApprovalState =
    kotlinx.coroutines.withContext(ToolPkgToolApproval(recheck)) {
        kotlinx.coroutines.coroutineScope {
            val watcher = launch {
                while (true) {
                    kotlinx.coroutines.delay(200)
                    recheck()
                }
            }
            try {
                approve()
            } finally {
                watcher.cancel()
            }
        }
    }
