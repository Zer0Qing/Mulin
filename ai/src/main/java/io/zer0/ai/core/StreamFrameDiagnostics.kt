package io.zer0.ai.core

import java.io.EOFException

internal fun missingStreamTerminal(): ChatStreamEvent.StreamInterrupted =
    ChatStreamEvent.StreamInterrupted("回复在完成前中断", EOFException("Missing stream terminal event"))

internal fun invalidToolCompletion(): ChatStreamEvent.Error = ChatStreamEvent.Error("工具调用信息不完整，请重试")

/**
 * Builds a safe terminal event for a malformed SSE frame.
 *
 * The frame body may contain user prompts, tool arguments, or provider data, so
 * diagnostics expose its length and the exception class.
 */
internal fun malformedStreamFrameError(provider: String, data: String, throwable: Throwable?): ChatStreamEvent.Error =
    ChatStreamEvent.Error(
        message = "$provider 流式响应格式异常（frameLength=${data.length}），本轮请求已终止，请重试。",
        throwable = throwable?.let { IllegalArgumentException("Invalid stream frame (${it.javaClass.simpleName})") },
    )
