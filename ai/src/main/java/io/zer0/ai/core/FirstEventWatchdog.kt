package io.zer0.ai.core

import io.zer0.common.ErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 首事件超时的**唯一真源**。
 *
 * 原先这个数散在三处：`firstEventTimeoutMs` 的默认参数、`withFirstEventWatchdog` 的默认参数
 * （**还停在 15s**）、以及 app 侧 `AiModule` 里又抄的一份 `45_000L`。
 * 15s 正是下面注释里写明"过短、害用户等双倍时间"的那个旧值 —— 它留在默认参数上，
 * 等于给任何一个省略参数的新调用方发一张**已知有坑的**默认档。
 */
const val DEFAULT_FIRST_EVENT_TIMEOUT_MS: Long = 45_000L

/** 深度推理 / 超长上下文模型的放宽档：首 token 天然慢，按普通档会误判死流。 */
const val RELAXED_FIRST_EVENT_TIMEOUT_MS: Long = 90_000L

/** 超过这个上下文规模就按放宽档算（大窗口首包通常明显更慢）。 */
const val LARGE_CONTEXT_WINDOW: Int = 200_000

/**
 * R-AI-04: 深度推理/超长上下文模型放宽首事件超时,普通模型保持默认。
 *
 * v2.x: 默认 15s→45s、推理/超长上下文档 60s→90s。15s 对慢队列/冷启动模型过短 —
 * 首 token 稍慢就被误判为死流、取消流式并重发非流式请求:用户被迫等待双倍时间,
 * 且回复以“整段一次性弹出”的方式出现(用户反馈)。
 */
internal fun Model.firstEventTimeoutMs(defaultMs: Long = DEFAULT_FIRST_EVENT_TIMEOUT_MS): Long =
    if (supportsReasoning() || (contextWindow ?: 0) > LARGE_CONTEXT_WINDOW) {
        RELAXED_FIRST_EVENT_TIMEOUT_MS
    } else {
        defaultMs
    }

/**
 * B3-01: 首事件看门狗。
 *
 * SSE 连接建立后若 [timeoutMs] 内没有收到任何有效事件,自动取消上游流,
 * 改用非流式 [fallback] 重试一次,并向 UI 发出 [ChatStreamEvent.FallbackNotice]。
 *
 * 审查修复 (2.0 B-25): callbackFlow → channelFlow — callbackFlow 内部 channel 容量
 * 固定 64,快速生产/慢消费(如 UI 节流 50ms 自适应切片)时 trySend 返回 false 静默丢片,
 * 且下游 `.buffer(UNLIMITED)` 无法改变其内部容量;channelFlow 内部 channel 恒为
 * UNLIMITED,与 OpenAIProvider 的 C-35 修复同一方案。
 */
fun Flow<ChatStreamEvent>.withFirstEventWatchdog(
    timeoutMs: Long = DEFAULT_FIRST_EVENT_TIMEOUT_MS,
    fallback: (suspend () -> ChatCompletion)?,
    // 审计修复 (7.8): 可选取消检查 — 调用方传入"用户是否已停止"的判断,
    // fallback 触发前检查,避免用户停止后仍发一次计费请求。
    abortCheck: () -> Boolean = { false },
): Flow<ChatStreamEvent> = channelFlow {
    val finished = AtomicBoolean(false)
    val meaningfulEventReceived = AtomicBoolean(false)
    lateinit var upstreamJob: Job

    suspend fun finishWithoutTerminal(notice: String, cancelUpstream: Boolean) {
        if (!finished.compareAndSet(false, true)) return
        if (abortCheck()) {
            close(CancellationException("Chat stream cancelled"))
            return
        }
        if (cancelUpstream) upstreamJob.cancelAndJoin()
        if (meaningfulEventReceived.get()) {
            send(missingStreamTerminal())
            close()
            return
        }
        if (fallback == null) {
            val failure = ErrorCode.INVALID_RESPONSE.toProviderException("empty_stream")
            send(ChatStreamEvent.Error(failure.providerError.displayMessage, failure))
            close()
            return
        }
        send(ChatStreamEvent.FallbackNotice(notice))
        try {
            if (abortCheck()) throw CancellationException("Chat stream cancelled")
            fallback().toEventSequence().forEach { send(it) }
        } catch (cancelled: CancellationException) {
            close(cancelled)
            throw cancelled
        } catch (error: Exception) {
            send(ChatStreamEvent.Error(error.message ?: "非流式回退失败", error))
        } finally {
            close()
        }
    }

    upstreamJob = launch {
        try {
            collect { event ->
                if (finished.get()) return@collect
                if (abortCheck()) {
                    if (finished.compareAndSet(false, true)) close(CancellationException("Chat stream cancelled"))
                    return@collect
                }
                val meaningful = when (event) {
                    is ChatStreamEvent.ContentDelta -> event.delta.isNotEmpty()
                    is ChatStreamEvent.ReasoningDelta -> event.delta.isNotEmpty() ||
                        event.signature != null || event.encryptedContent != null
                    is ChatStreamEvent.ImageDelta,
                    is ChatStreamEvent.ToolCallDelta,
                    is ChatStreamEvent.CitationDelta,
                    // The provider has already changed request paths. The idle watchdog still bounds the new stream.
                    is ChatStreamEvent.FallbackNotice,
                    -> true
                    is ChatStreamEvent.Done,
                    is ChatStreamEvent.Error,
                    is ChatStreamEvent.StreamInterrupted,
                    is ChatStreamEvent.UsageDelta,
                    -> false
                }
                if (meaningful) meaningfulEventReceived.set(true)
                val terminal = event is ChatStreamEvent.Done || event is ChatStreamEvent.Error ||
                    event is ChatStreamEvent.StreamInterrupted
                if (terminal) {
                    if (finished.compareAndSet(false, true)) {
                        send(event)
                        close()
                    }
                } else if (!finished.get()) {
                    send(event)
                }
            }
            finishWithoutTerminal("连接提前关闭，正在切换请求方式", cancelUpstream = false)
        } catch (cancelled: CancellationException) {
            if (finished.compareAndSet(false, true)) close(cancelled)
            throw cancelled
        } catch (error: Exception) {
            if (finished.compareAndSet(false, true)) {
                val message = error.message ?: "流式请求失败"
                val terminal = if (meaningfulEventReceived.get()) {
                    ChatStreamEvent.StreamInterrupted(message, error)
                } else {
                    ChatStreamEvent.Error(message, error)
                }
                send(terminal)
                close()
            }
        }
    }

    val watchdogJob = launch {
        delay(timeoutMs)
        if (!meaningfulEventReceived.get() && !finished.get()) {
            finishWithoutTerminal("网络较慢，已切换请求方式", cancelUpstream = true)
        }
    }

    awaitClose {
        upstreamJob.cancel()
        watchdogJob.cancel()
    }
}.buffer(Channel.UNLIMITED)
