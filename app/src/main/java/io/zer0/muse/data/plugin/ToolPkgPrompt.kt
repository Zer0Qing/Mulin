package io.zer0.muse.data.plugin

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal data class ToolPkgPrompt(
    val history: List<UIMessage>,
    val callableTools: List<ToolDefinition> = emptyList(),
    val describedTools: List<ToolDefinition> = callableTools,
    val toolPrompt: String? = null,
) {
    fun modelHistory(): List<UIMessage> = appendToolPkgToolPrompt(history, toolPrompt)

    fun modelTools(): List<ToolDefinition> {
        val descriptions = describedTools.associateBy(ToolDefinition::name)
        return callableTools.map { definition ->
            val description = descriptions[definition.name]?.description.orEmpty()
            if (description == definition.description) definition else definition.copy(description = description)
        }
    }

    fun apply(value: JsonObject, prompt: Boolean, system: Boolean): ToolPkgPrompt {
        if (!prompt) {
            val text = value.promptText("systemPrompt")?.takeIf { system } ?: return this
            return copy(history = history.withSystemPrompt(text))
        }
        val prepared = if ("preparedHistory" in value) {
            // Reject this result as a unit when it would lose tool-call identity or the entire context.
            val patched = decodeToolPkgHistory(value, history) ?: return this
            val sourceUser = history.lastOrNull { it.role == MessageRole.USER }
            if (sourceUser != null && patched.none { it.id == sourceUser.id }) return this
            if (!system && patched.filter { it.role == MessageRole.SYSTEM } != history.filter { it.role == MessageRole.SYSTEM }) {
                return this
            }
            patched
        } else {
            history
        }
        return copy(
            history = prepared,
            callableTools = restrictTools(callableTools, value["availableTools"] as? JsonArray),
            describedTools = restrictTools(describedTools, value["toolPromptItems"] as? JsonArray),
            toolPrompt = value.promptText("toolPrompt") ?: toolPrompt,
        )
    }

    fun payload(chatId: String?, useEnglish: Boolean, prompt: Boolean, system: Boolean): JsonObject = buildJsonObject {
        if (chatId != null) put("chatId", chatId)
        put("functionType", "CHAT")
        put("promptFunctionType", "CHAT")
        put("useEnglish", useEnglish)
        put("preparedHistory", toolPkgPromptHistory(if (prompt) history else emptyList()))
        if (system || prompt) {
            history.firstOrNull { it.role == MessageRole.SYSTEM }?.let { put("systemPrompt", it.content) }
        }
        if (prompt) {
            toolPrompt?.let { put("toolPrompt", it) }
            put("availableTools", toolItems(callableTools))
            put("toolPromptItems", toolItems(describedTools))
        }
    }

    private fun restrictTools(definitions: List<ToolDefinition>, returned: JsonArray?): List<ToolDefinition> {
        if (returned == null) return definitions
        val requests = returned.map { it as? JsonObject ?: return definitions }
        if (requests.any { it.promptText("name") == null }) return definitions
        val byName = requests.associateBy { it.string("name") }
        return definitions.mapNotNull { definition ->
            val item = byName[definition.name] ?: return@mapNotNull null
            val description = item.promptText("description")?.take(4096) ?: definition.description
            definition.copy(description = description)
        }
    }

    private fun toolItems(definitions: List<ToolDefinition>): JsonArray = JsonArray(
        definitions.map { tool ->
            buildJsonObject {
                put("categoryName", "tools")
                put("name", tool.name)
                put("description", tool.description)
            }
        },
    )
}

internal fun appendToolPkgToolPrompt(messages: List<UIMessage>, text: String?): List<UIMessage> =
    text?.takeIf { messages.isNotEmpty() }?.let { messages.withSystemPrompt(it, append = true) } ?: messages

private fun List<UIMessage>.withSystemPrompt(text: String, append: Boolean = false): List<UIMessage> {
    val index = indexOfFirst { it.role == MessageRole.SYSTEM }
    if (index < 0) return listOf(UIMessage(role = MessageRole.SYSTEM, content = text)) + this
    return mapIndexed { i, message ->
        if (i != index) return@mapIndexed message
        val content = if (append && message.content.isNotBlank()) {
            val delimited = "\n\n${message.content.trim()}\n\n"
            if ("\n\n${text.trim()}\n\n" in delimited) message.content else "${message.content}\n\n$text"
        } else {
            text
        }
        if (message.content == content) message else message.copy(content = content)
    }
}

internal fun JsonObject.promptText(key: String): String? = (get(key) as? JsonPrimitive)
    ?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 65_536 }?.content

internal fun toolPkgPromptHistory(history: List<UIMessage>) = JsonArray(
    history.mapIndexed { index, message ->
        buildJsonObject {
            put("sourceIndex", index)
            put("role", message.role.name.lowercase())
            put(
                "kind",
                when (message.role) {
                    MessageRole.SYSTEM -> "SYSTEM"
                    MessageRole.USER -> "USER"
                    MessageRole.ASSISTANT -> if (message.toolCalls.isNullOrEmpty()) "ASSISTANT" else "TOOL_CALL"
                    MessageRole.TOOL -> "TOOL_RESULT"
                },
            )
            put("content", message.content)
        }
    },
)

internal class ToolPkgPromptLease(
    val id: String,
    val identity: String,
    val permissions: Set<String>,
    val generation: Int,
    val source: PluginSessionContext,
) : AbstractCoroutineContextElement(ToolPkgPromptLease) {
    companion object Key : CoroutineContext.Key<ToolPkgPromptLease>
}

internal object ToolPkgPrompts {
    private val systemGrant = PluginCapabilityGateway.HOOK_SYSTEM_PROMPT
    private val regularHooks = ToolPkgFeatures.promptHooks - setOf("PromptEstimateHistoryHook", "PromptEstimateFinalizeHook")
    private val estimateHooks = setOf("PromptEstimateHistoryHook", "PromptEstimateFinalizeHook", "ToolPromptComposeHook")

    fun hasEstimateToolHooks(): Boolean {
        val host = ToolPkgHost.current() ?: return false
        return host.manager.list().any {
            "ToolPromptComposeHook" in it.toolPkgFeatures &&
                host.permitted(it, ToolPkgFeatures.PROMPT, estimate = true)
        }
    }

    suspend fun prepare(input: ToolPkgPrompt, sessionId: String?, assistantId: String?, estimate: Boolean = false): ToolPkgPrompt {
        val host = ToolPkgHost.current() ?: return input
        if (sessionId == null || !host.enabled()) return input
        val hookNames = if (estimate) estimateHooks else regularHooks
        val candidates = host.manager.list().filter { it.toolPkgMain && it.enabled }.mapNotNull { plugin ->
            val prompt = plugin.toolPkgFeatures.any { it in hookNames } && host.permitted(plugin, ToolPkgFeatures.PROMPT, estimate)
            val system = "SystemPromptComposeHook" in plugin.toolPkgFeatures && host.permitted(plugin, systemGrant, estimate)
            if (system || prompt) Triple(plugin, prompt, system) else null
        }.sortedBy { it.first.id }.take(16)
        if (candidates.isEmpty()) return input
        val record = resultOf { host.chatViewSource(PluginSessionContext(sessionId, assistantId = assistantId)) }
            .onError { _, error -> Logger.w("ToolPkgPrompt", "Could not resolve prompt source", error) }
            .getOrNull() ?: return input
        val source = PluginSessionContext(sessionId, assistantId = record.assistantId)
        val permissionGeneration = host.ledger.permissions.value
        val packageGeneration = host.manager.revisionFlow.value
        val useEnglish = host.settings.getLanguageSync().let { language ->
            !(if (language == "system" || language.isBlank()) java.util.Locale.getDefault().language else language)
                .startsWith("zh", ignoreCase = true)
        }
        var state = input
        withTimeoutOrNull(if (estimate) 2_000L else 8_000L) {
            for ((plugin, prompt, system) in candidates) {
                val permissions = buildSet {
                    if (prompt) add(ToolPkgFeatures.PROMPT)
                    if (system) add(systemGrant)
                    if (host.permitted(plugin, ToolPkgFeatures.SESSION, estimate)) add(ToolPkgFeatures.SESSION)
                }
                val lease = ToolPkgPromptLease(plugin.id, plugin.contentSha256, permissions, permissionGeneration, source)
                val request = buildJsonObject {
                    put("op", if (estimate) "estimatePrompt" else "prompt")
                    put(
                        "stages",
                        buildJsonObject {
                            put("prompt", prompt)
                            put("system", system)
                        },
                    )
                    put("event", state.payload(sessionId.takeIf { ToolPkgFeatures.SESSION in permissions }, useEnglish, prompt, system))
                }
                try {
                    val result = withContext(source + lease) { host.dispatch(plugin.id, plugin.contentSha256, request) }
                    if (result is JsonObject && host.ledger.permissions.value == lease.generation && host.promptSourceCurrent(source)) {
                        state = state.apply(result, prompt, system)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w("ToolPkgPrompt", "Prompt hook failed for ${plugin.id}: ${error.javaClass.simpleName}")
                }
            }
        }
        if (state === input) return input
        val stillCurrent = resultOf {
            host.enabled() && host.ledger.permissions.value == permissionGeneration &&
                host.manager.revisionFlow.value == packageGeneration && host.promptSourceCurrent(source)
        }.onError { _, error -> Logger.w("ToolPkgPrompt", "Could not recheck prompt source", error) }.getOrNull() == true
        return if (stillCurrent) state else input
    }
}

internal fun filterToolPkgPromptConfig(raw: String, manifest: PluginManifest): String {
    val values = AppJson.parseToJsonElement(raw) as? JsonObject ?: return "{}"
    val secrets = manifest.contributes?.configuration.orEmpty().filter { it.secret }.map { it.key }.toSet()
    val credentialName = Regex("(?i)key|token|secret|pass(word)?|credential|cookie|auth")
    return JsonObject(
        values.filter { (name, value) -> name !in secrets && !credentialName.containsMatchIn(name) && value is JsonPrimitive },
    )
        .toString()
}
