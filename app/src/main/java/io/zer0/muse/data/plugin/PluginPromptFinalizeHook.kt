package io.zer0.muse.data.plugin

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.hook.PromptFinalizeEvent
import io.zer0.muse.hook.PromptFinalizeHook
import io.zer0.muse.hook.PromptFinalizeResult
import io.zer0.muse.tools.script.SkillEngineResult
import io.zer0.muse.tools.script.WebViewSkillEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * v2.x（插件 Hook 体系 MVP）：把插件的 JS 函数接入「提示词定稿」Hook 点。
 *
 * 插件侧约定（main.js）：
 * ```js
 * function onPromptFinalize(event) {
 *   // event = { preparedHistory: [ {role, content}, ... ] }
 *   // 返回 { preparedHistory: [...] }（可增删改条目）
 *   return event;
 * }
 * ```
 *
 * 设计：
 *  - 每次调用都跑一次 JS（插件函数可能是动态的）；超时沿用引擎默认（10s）。
 *  - 失败/返回不合法时**保留原历史**（fail-open），不阻断生成。
 *  - role 只接受 user/assistant/system/tool；未知 role 的条目按 assistant 处理。
 */
internal class PluginPromptFinalizeHook(
    private val context: android.content.Context,
    private val pluginId: String,
    private val manifest: PluginManifest,
    private val entryCode: String,
    private val configJson: String?,
    private val isCurrent: suspend () -> Boolean,
) : PromptFinalizeHook {

    override val id: String = "plugin:$pluginId:prompt_finalize"
    override val priority: Int = 0
    override val enabled: Boolean = true

    @Suppress("ReturnCount", "TooGenericExceptionCaught")
    override suspend fun beforeFinalizePrompt(event: PromptFinalizeEvent): PromptFinalizeResult {
        if (!isCurrent()) return fallback(event)
        if (manifest.isToolPkgHost() && ToolPkgFeatures.PROMPT !in
            PluginCapabilityLedgers.shared(context).grantedCapabilities(pluginId, manifest.capabilities)
        ) {
            return fallback(event)
        }
        val result =
            runCatching {
                if (manifest.isToolPkgHost() && event.sessionId != null) {
                    withContext(PluginSessionContext(event.sessionId, assistantId = event.assistantId)) { invokeHook(event) }
                } else {
                    invokeHook(event)
                }
            }
                .getOrElse { e ->
                    if (e is CancellationException) throw e
                    Logger.w(TAG, "插件 prompt_finalize 执行失败(保留原历史): ${e.message}")
                    return fallback(event)
                }
        if (!isCurrent()) return fallback(event)
        val raw = when (result) {
            is SkillEngineResult.Success -> result.valueJson
            is SkillEngineResult.Error -> {
                Logger.w(TAG, "插件 prompt_finalize 出错(保留原历史): ${result.message}")
                return fallback(event)
            }
        }
        val parsed = if (manifest.isToolPkgHost()) {
            runCatching { decodeToolPkgHistory(AppJson.parseToJsonElement(raw), event.preparedHistory) }.getOrNull()
        } else {
            parseHistory(raw)
        }
        val validated = parsed
            ?: run {
                Logger.d(TAG, "插件 prompt_finalize 无有效返回(保留原历史)")
                return fallback(event)
            }
        if (validated.isEmpty()) {
            Logger.w(TAG, "插件 prompt_finalize 返回空历史(保留原历史,防空上下文)")
            return fallback(event)
        }
        Logger.d(TAG, "插件 prompt_finalize 应用: ${event.preparedHistory.size} → ${validated.size} 条")
        return PromptFinalizeResult(validated)
    }

    /**
     * 按运行时调一次 Hook。
     *
     * JS 保持原有的「内联事件再调」写法：`buildCallScript` 把事件拼进脚本，
     * 不经过参数序列化，避开了早前引擎对复杂对象参数的兼容问题。
     * 子进程直接按参数数组传递事件。
     */
    private suspend fun invokeHook(event: PromptFinalizeEvent): SkillEngineResult = if (
        PluginFunctionInvoker.isPython(manifest) || PluginFunctionInvoker.isNode(manifest)
    ) {
        PluginFunctionInvoker(context).call(
            manifest = manifest,
            entryCode = entryCode,
            functionName = HOOK_FUNCTION_NAME,
            argsJson = buildHookArgs(event),
            configJson = configJson,
        )
    } else {
        WebViewSkillEngine().eval(
            buildCallScript(event),
            scopeKey = pluginId,
            pluginConfigJson = configJson,
        )
    }

    /** 子进程调用以单个事件对象作为参数。 */
    private fun buildHookArgs(event: PromptFinalizeEvent): String {
        if (manifest.isToolPkgHost()) {
            val grants = PluginCapabilityLedgers.shared(context).grantedCapabilities(pluginId, manifest.capabilities)
            val sessionId = event.sessionId.takeIf { ToolPkgFeatures.SESSION in grants }
            return JsonArray(listOf(toolPkgPromptPayload(event.preparedHistory, sessionId))).toString()
        }
        val history = buildJsonArray {
            event.preparedHistory.forEach { msg ->
                add(
                    buildJsonObject {
                        put("role", msg.role.wireName())
                        put("content", msg.content)
                    },
                )
            }
        }
        return buildJsonArray {
            add(buildJsonObject { put("preparedHistory", history) })
        }.toString()
    }

    /** 拼一次 JS 调用：加载入口代码 → 注入事件 → 调 onPromptFinalize → 序列化返回。 */
    private fun buildCallScript(event: PromptFinalizeEvent): String {
        val historyJson = event.preparedHistory.joinToString(",") { msg ->
            val contentJson = AppJson.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(msg.content))
            """{"role":"${msg.role.wireName()}","content":$contentJson}"""
        }
        return buildString {
            append(entryCode)
            append("\n;(function(){ var __ev = {preparedHistory: [")
            append(historyJson)
            append("]}; var __out;")
            append("try { __out = (typeof onPromptFinalize === 'function') ? onPromptFinalize(__ev) : null; }")
            append("catch (e) { __out = { __error: String(e && e.message || e) }; }")
            append("return JSON.stringify(__out === undefined || __out === null ? null : __out); })();")
        }
    }

    private fun parseHistory(raw: String?): List<UIMessage>? {
        val out = runCatching { AppJson.parseToJsonElement(raw ?: "null") }.getOrNull()
        val arr = (out as? JsonObject)?.get("preparedHistory") as? JsonArray
        return arr
            ?.mapNotNull { it.jsonObject.toUIMessageOrNull() }
            ?.takeIf { mapped -> mapped.isNotEmpty() }
    }

    private fun fallback(event: PromptFinalizeEvent): PromptFinalizeResult = PromptFinalizeResult(event.preparedHistory)

    private fun JsonObject.toUIMessageOrNull(): UIMessage? {
        val role = this["role"]?.jsonPrimitive?.contentOrNull?.lowercase()
        val content = this["content"]?.jsonPrimitive?.contentOrNull
        if (role == null || content == null) return null
        val messageRole = when (role) {
            "user" -> MessageRole.USER
            "system" -> MessageRole.SYSTEM
            "tool" -> MessageRole.TOOL
            else -> MessageRole.ASSISTANT
        }
        return UIMessage(role = messageRole, content = content)
    }

    private fun MessageRole.wireName(): String = when (this) {
        MessageRole.USER -> "user"
        MessageRole.ASSISTANT -> "assistant"
        MessageRole.SYSTEM -> "system"
        MessageRole.TOOL -> "tool"
    }

    private companion object {
        const val TAG = "PluginHook"

        /** 插件入口需要导出的 hook 函数名。 */
        const val HOOK_FUNCTION_NAME = "onPromptFinalize"
    }
}

internal fun toolPkgPromptPayload(history: List<UIMessage>, sessionId: String?) = buildJsonObject {
    if (sessionId != null) put("chatId", sessionId)
    put(
        "preparedHistory",
        buildJsonArray {
            history.forEachIndexed { index, message ->
                add(
                    buildJsonObject {
                        put("sourceIndex", index)
                        put("role", message.role.name.lowercase())
                        put("content", message.content)
                    },
                )
            }
        },
    )
}

internal fun decodeToolPkgHistory(value: JsonElement, original: List<UIMessage>): List<UIMessage>? {
    val turns = (value as? JsonObject)?.get("preparedHistory") as? JsonArray ?: return null
    if (turns.size > original.size + 32 || turns.isEmpty() && original.isNotEmpty()) return null
    val seen = mutableSetOf<Int>()
    val decoded = turns.map { turn ->
        val data = turn as? JsonObject ?: return null
        val role = MessageRole.entries.firstOrNull { it.name.equals(data.string("role"), ignoreCase = true) } ?: return null
        val content = (data["content"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val source = if ("sourceIndex" in data) {
            val index = data.int("sourceIndex") ?: return null
            if (!seen.add(index)) return null
            original.getOrNull(index)?.takeIf { it.role == role } ?: return null
        } else {
            if (role == MessageRole.TOOL) return null
            UIMessage(role = role, content = content)
        }
        if (source.content == content) source else source.copy(content = content.takeIf { it.length <= 65_536 } ?: return null)
    }
    fun toolTranscript(messages: List<UIMessage>) = messages.filter { it.role == MessageRole.TOOL || !it.toolCalls.isNullOrEmpty() }
    return decoded.takeIf { toolTranscript(it) == toolTranscript(original) }
}
