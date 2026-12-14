package io.zer0.ai.core

import io.zer0.common.ErrorCode
import io.zer0.common.toMessage

/**
 * Provider 无关的回复停止原因判定。
 *
 * 不同 API 对“输出达到上限”的命名不同：OpenAI 常见为 `length` / `max_tokens`，
 * Anthropic 为 `max_tokens`，Gemini 为 `MAX_TOKENS`。UI 和上层编排不应各自维护字符串表。
 */
object ChatStopReason {

    private val successfulTextStops = setOf("", "stop", "end_turn", "stop_sequence", "complete", "completed", "eos", "eos_token")

    /** A normal terminal reason. Callers still check fallback, tool, privacy and cancellation state. */
    fun isNormalCompletion(reason: String?): Boolean = reason.orEmpty().trim().lowercase() in successfulTextStops

    private val safetyStops = setOf(
        "content_filter", "safety", "blocklist", "recitation", "prohibited_content", "spii",
        "refusal", "blocked", "image_safety", "image_prohibited_content", "image_recitation", "model_armor",
    )

    fun isSafetyStop(reason: String?): Boolean = reason?.trim()?.lowercase() in safetyStops

    fun isSafetyError(message: String?): Boolean = message == ErrorCode.PERMISSION_DENIED.toMessage("safety")

    private val lengthLimitedReasons = setOf(
        "length",
        "max_tokens",
        "max_output_tokens",
        "max_output_token",
        "max-tokens",
        "max-output-tokens",
        "max_tokens_exceeded",
        "token_limit",
        "token_limit_exceeded",
        "max_token_limit",
    )

    /** 判断 Provider 返回的停止原因是否表示回复因输出长度达到上限而结束。 */
    fun isLengthLimited(reason: String?): Boolean {
        val normalized = reason?.trim()?.lowercase()?.replace(' ', '_') ?: return false
        return normalized in lengthLimitedReasons
    }

    private val toolCallStopReasons = setOf(
        "tool_calls",
        "tool_call",
        "function_call",
        "function_calls",
        "tool_use",
    )

    /**
     * v2.6.1 (#5): 判断 Provider 返回的停止原因是否表示“模型停下是为了调用工具”。
     *
     * 这种情况下的输出属于工具协议而非用户可见正文：即使正文为空、工具调用又未解析出来，
     * 也不能把 reasoning 当作回复上屏（否则用户会看到思考过程/协议片段掺杂进正文）。
     */
    fun isToolCallStop(reason: String?): Boolean {
        val normalized = reason?.trim()?.lowercase()?.replace(' ', '_') ?: return false
        return normalized in toolCallStopReasons
    }
}
