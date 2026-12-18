package io.zer0.muse.data.plugin

import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Fan out only to installations whose verified declarations and current grants match this event. */
internal object ToolPkgEvents {
    private const val TAG = "ToolPkgEvents"

    fun eligible(feature: String, grant: String): List<PluginManager.InstalledPlugin> {
        val host = ToolPkgHost.current() ?: return emptyList()
        return host.manager.list().filter {
            it.enabled && it.toolPkgMain && feature in it.toolPkgFeatures && host.permitted(it, grant)
        }.take(16)
    }

    suspend fun deliver(
        feature: String,
        grant: String,
        name: String,
        payload: JsonObject = JsonObject(emptyMap()),
        sessionId: String? = null,
        selected: List<PluginManager.InstalledPlugin> = eligible(feature, grant),
    ): List<JsonElement> {
        if (selected.isEmpty()) return emptyList()
        val host = ToolPkgHost.current() ?: return emptyList()
        if (!host.enabled()) return emptyList()
        val origin = sessionId?.let { PluginSessionContext(it) }
        val viewSource = origin?.let {
            resultOf { host.chatViewSource(it) }.onError { _, error ->
                Logger.w(TAG, "Could not resolve event source", error)
            }.getOrNull() ?: return emptyList()
        }
        val values = mutableListOf<JsonElement>()
        val ordered = withContext(Dispatchers.IO) { host.manager.toolPkgDependencyOrder(selected.distinctBy { it.id }) }
        for (p in ordered) {
            if (!host.permitted(p, grant) || feature !in p.toolPkgFeatures) continue
            val includeSession = origin != null && host.permitted(p, ToolPkgFeatures.SESSION)
            val request = buildJsonObject {
                put("op", "event")
                put("kind", feature)
                put("name", name)
                put(
                    "event",
                    buildJsonObject {
                        payload.forEach { (key, value) -> put(key, value) }
                        put("stage", name)
                        if (includeSession) put("chatId", sessionId)
                        if (viewSource != null && feature == "ChatViewHook" && includeSession && host.permitted(p, "resource.read")) {
                            put("title", viewSource.title)
                            put("workspacePath", ToolPkgChatWorkspace.path(p.id, viewSource.id))
                            put("workspaceEnv", "android")
                        }
                    },
                )
            }
            try {
                val result = if (origin != null) {
                    withContext(origin) { host.dispatch(p.id, p.contentSha256, request) }
                } else {
                    host.dispatch(p.id, p.contentSha256, request)
                }
                if (result is JsonArray) values.addAll(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(TAG, "Event failed $feature/$name ${p.id}: ${error.javaClass.simpleName}")
            }
        }
        return values
    }

    fun inputs() = eligible("ChatInputHook", ToolPkgFeatures.INPUT)

    data class Input(val text: String, val blocked: Boolean = false, val notice: String? = null)

    suspend fun prepare(text: String, session: String, plugins: List<PluginManager.InstalledPlugin>): Input {
        var result = Input(text)
        withTimeoutOrNull(8_000L) {
            for (plugin in plugins) {
                val replies = deliver(
                    "ChatInputHook",
                    ToolPkgFeatures.INPUT,
                    "submit_requested",
                    inputPayload(result.text),
                    session,
                    listOf(plugin),
                )
                for (reply in replies) {
                    result = reduce(result, reply)
                    if (result.blocked) return@withTimeoutOrNull
                }
            }
        }
        return result
    }

    internal fun reduce(current: Input, reply: JsonElement): Input {
        val data = reply as? JsonObject
        if (data?.get("matched") == JsonPrimitive(false)) return current
        val action = data?.string("action")
        if (action == "block" || action == "consume") {
            return current.copy(blocked = true, notice = data.string("message")?.take(200))
        }
        val text = when {
            reply is JsonPrimitive && reply.isString -> reply.content
            data == null || action == "allow" -> return current
            else -> data.string("text") ?: data.string("content") ?: (data["chunks"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
                ?.joinToString("\n")
        }
        if (text == null) return current
        return if (text.isBlank() || text.length > 65536) current.copy(blocked = true) else Input(text)
    }

    private fun inputPayload(text: String) = buildJsonObject {
        put("text", text)
        put("content", text)
        put("input", text)
        put("messageContent", text)
        put("executionId", java.util.UUID.randomUUID().toString())
        put("isUser", true)
    }

    suspend fun messageProcessing(
        history: List<UIMessage>,
        sessionId: String,
        assistantId: String?,
        maxTokens: Int?,
        execution: io.zer0.muse.tools.ToolExecutionContext? = null,
    ): Flow<ChatStreamEvent>? {
        val host = ToolPkgHost.current() ?: return null
        val candidates = eligible("MessageProcessingPlugin", ToolPkgFeatures.INPUT).sortedBy { it.id }
        if (candidates.isEmpty() || !host.enabled()) return null
        val text = history.lastOrNull { it.role == MessageRole.USER }?.content ?: return null
        val origin = PluginSessionContext(sessionId, execution = execution, assistantId = assistantId)
        return withTimeoutOrNull(8_000L) {
            for (plugin in candidates) {
                val lease = host.claimMessageProcessing(plugin) ?: continue
                val payload = buildJsonObject {
                    if (lease.includeSession) put("chatId", sessionId)
                    put("messageContent", text.take(65_536))
                    val source = execution?.toolPkgSourceModel
                    val contextTokens = source?.contextWindow?.takeIf { it > 0 }
                        ?: source?.id?.let(io.zer0.ai.core.ModelContextWindowRegistry::lookup)
                    put("maxTokens", contextTokens ?: maxTokens ?: ToolPkgModelSnapshot.DEFAULT_CONTEXT_TOKENS)
                    put("tokenUsageThreshold", ToolPkgModelSnapshot.SUMMARY_THRESHOLD)
                    if (lease.includeHistory) put("chatHistory", historyPayload(history))
                }
                val probe = buildJsonObject {
                    put("op", "messageProcessing")
                    put("probe", true)
                    put("event", payload)
                }
                val selected = try {
                    withContext(origin + lease) { host.dispatch(plugin.id, plugin.contentSha256, probe) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w(TAG, "Message probe failed for ${plugin.id}: ${error.javaClass.simpleName}")
                    continue
                }
                val id = (selected as? JsonObject)?.string("id") ?: continue
                return@withTimeoutOrNull processingStream(host, plugin, id, payload, origin + lease)
            }
            null
        }
    }

    private fun processingStream(
        host: ToolPkgHost,
        plugin: PluginManager.InstalledPlugin,
        id: String,
        payload: JsonObject,
        origin: kotlin.coroutines.CoroutineContext,
    ): Flow<ChatStreamEvent> {
        val started = java.util.concurrent.atomic.AtomicBoolean()
        return channelFlow {
            check(started.compareAndSet(false, true)) { "Plugin reply already started" }
            var emitted = 0
            val progress = ToolPkgStreamContext { value ->
                for (chunk in toolPkgChunks(value)) {
                    require(chunk.length <= 65_536 - emitted) { "Plugin reply too long" }
                    send(ChatStreamEvent.ContentDelta(chunk))
                    emitted += chunk.length
                }
            }
            val request = buildJsonObject {
                put("op", "messageProcessing")
                put("id", id)
                put("executionId", java.util.UUID.randomUUID().toString())
                put("event", payload)
            }
            try {
                val result = withContext(origin + progress) { host.dispatch(plugin.id, plugin.contentSha256, request) }
                if (emitted == 0) progress.emit(result)
                send(ChatStreamEvent.Done("stop"))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w(TAG, "Message processing failed for ${plugin.id}: ${error.javaClass.simpleName}")
                send(ChatStreamEvent.Error("Plugin reply failed", ToolPkgReplyFailure()))
            }
        }
    }

    private fun historyPayload(history: List<UIMessage>) = buildJsonArray {
        var budget = 32_768
        val selected = history.takeLast(100).asReversed().mapNotNull { message ->
            if (budget <= 0) return@mapNotNull null
            val content = message.content.takeLast(budget)
            budget -= content.length
            buildJsonObject {
                put("kind", if (message.role == MessageRole.TOOL) "TOOL_RESULT" else message.role.name)
                put("content", content)
            }
        }
        selected.asReversed().forEach(::add)
    }

    suspend fun submitted(text: String, sessionId: String, message: UIMessage) {
        if (eligible("ChatInputHook", ToolPkgFeatures.INPUT).isNotEmpty()) {
            deliver("ChatInputHook", ToolPkgFeatures.INPUT, "submitted", inputPayload(text), sessionId)
        }
        messagePersisted(sessionId, message, "user", text)
    }

    suspend fun messagePersisted(sessionId: String, message: UIMessage, sender: String, text: String) {
        val listeners = eligible("ChatMessageHook", PluginCapabilityGateway.EVENT_ON_MESSAGE)
        if (listeners.isEmpty()) return
        val messageId = message.id.toString()
        deliver(
            "ChatMessageHook",
            PluginCapabilityGateway.EVENT_ON_MESSAGE,
            "message_persisted",
            buildJsonObject {
                put("messageId", messageId)
                put(
                    "message",
                    buildJsonObject {
                        put("id", messageId)
                        put("sender", sender)
                        put("timestamp", message.createdAt)
                        put("content", text.take(500))
                    },
                )
            },
            sessionId,
            listeners,
        )
    }

    suspend fun summary(
        stage: String,
        history: List<UIMessage>,
        text: String?,
        session: String?,
        previousSummary: String? = null,
    ): String? {
        val hooks = eligible("SummaryGenerateHook", ToolPkgFeatures.SUMMARY)
        if (hooks.isEmpty()) return text
        val output = stage == "after_generate_summary"
        val field = if (output) "summaryResult" else "summaryPrompt"
        val turns = if (output) null else historyPayload(history)
        var current = text
        withTimeoutOrNull(8_000L) {
            for (plugin in hooks) {
                val payload = buildJsonObject {
                    put(field, current.orEmpty())
                    if (previousSummary != null) put("previousSummary", previousSummary.take(16_384))
                    if (turns != null) put("chatHistory", turns)
                }
                val replies = deliver("SummaryGenerateHook", ToolPkgFeatures.SUMMARY, stage, payload, session, listOf(plugin))
                val next = replies.mapNotNull { (it as? JsonObject)?.string(field)?.takeIf { v -> v.isNotBlank() && v.length <= 16384 } }
                    .lastOrNull()
                if (next != null) current = next
            }
        }
        return current
    }
}

internal class ToolPkgReplyFailure : Exception()
