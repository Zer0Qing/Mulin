package io.zer0.ai.decorator

import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.HealthCheckResult
import io.zer0.ai.core.Model
import io.zer0.ai.core.Provider
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.dispatchChatCompletion
import io.zer0.ai.core.dispatchChatStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * P1-3: 限流装饰器。
 *
 * 在 [Provider] 外层叠加两道前置控制(请求发出前生效):
 *  1. **RPM 限流**([ProviderRateLimitGate.acquireRpm])—— 滑动窗口控制每分钟最大请求数,
 *     超限时挂起等待空位,而非直接拒绝。用户对话路径友好(多等几秒胜过报错)。
 *  2. **并发控制**([ProviderRateLimitGate.acquireConcurrency])—— 限制同时在途的请求数,
 *     防止短时间大量并发打爆上游(尤其多 Key 池场景下 KeyRoulette 只管 key 轮询不管总并发)。
 *
 * 任一参数为 0 表示不启用对应限制(跳过装饰逻辑,直接委托)。
 *
 * 与 [io.zer0.ai.util.KeyRoulette] 的协作关系:
 *  - RateLimitDecorator 是**前置**控制:请求发出前限流 + 并发闸
 *  - KeyRoulette 是**后置**控制:429 返回后切换到下一个 key 重试
 *  - 两者叠加:先过限流闸 → 选 key 发请求 → 429 时切 key 重试
 *
 * 流式语义:[streamChat] 返回的 Flow 在**收集时**(而非构造时)获取限流许可,
 * 并在整个流式收集期间持有并发许可;收集结束/取消时释放。
 * 这确保并发计数反映真实的在途流而非"已发起但未开始收集"的请求。
 *
 * 共享语义:`io.zer0.ai.ProviderRegistry` 按 provider ID 注入同一个
 * [ProviderRateLimitGate]，配置切换、凭证轮换或诊断探测产生的不同装饰器实例共用同一计数；
 * 直接构造（未注入）时使用装饰器私有的门控。
 *
 * 探针覆盖:[healthCheck] 与 [listModels] 同样经过门控，但只在装饰器层占一次名额，
 * 实际请求仍由底层 [delegate] 执行，不会再重复取名额。
 *
 * 取名额顺序:先占并发名额，再取得 RPM 名额，因此排队等待并发期间不消耗 RPM；
 * 等待 RPM、执行请求或阻塞期间被取消/失败时，已占的并发名额在 finally 中归还。
 *
 * @param delegate 被装饰的真实 Provider(OpenAI/Anthropic/Gemini)
 * @param requestLimitPerMinute 每分钟最大请求数,0 表示不限
 * @param maxConcurrentRequests 最大并发在途请求数,0 表示不限
 * @param gate 共享限流状态；null 表示本实例独享
 */
class RateLimitDecorator(
    private val delegate: Provider,
    requestLimitPerMinute: Int,
    maxConcurrentRequests: Int,
    gate: ProviderRateLimitGate? = null,
) : Provider by delegate {

    private val rpmLimit: Int = requestLimitPerMinute.coerceAtLeast(0)
    private val concurrencyLimit: Int = maxConcurrentRequests.coerceAtLeast(0)

    internal val gate: ProviderRateLimitGate = gate ?: ProviderRateLimitGate()

    override fun streamChat(request: ChatRequest): Flow<ChatStreamEvent> = streamChat(request, beforeDispatch = null)

    internal fun streamChat(
        request: ChatRequest,
        beforeDispatch: (suspend () -> Unit)?,
        wrap: (Flow<ChatStreamEvent>) -> Flow<ChatStreamEvent> = { it },
    ): Flow<ChatStreamEvent> = flow {
        withLimitSlot {
            beforeDispatch?.invoke()
            wrap(delegate.dispatchChatStream(request)).collect { emit(it) }
        }
    }

    override suspend fun completeText(request: ChatRequest): ChatCompletion = completeText(request, beforeDispatch = null)

    /** 探针健康检查与模型列表同样受供应商级限流约束；底层执行不会重复获取名额。 */
    override suspend fun healthCheck(model: Model): HealthCheckResult = withLimitSlot {
        delegate.healthCheck(model)
    }

    override suspend fun listModels(config: ProviderConfig): List<Model> = withLimitSlot {
        delegate.listModels(config)
    }

    internal suspend fun completeText(request: ChatRequest, beforeDispatch: (suspend () -> Unit)?): ChatCompletion {
        suspend fun queued(): ChatCompletion = withLimitSlot {
            delegate.dispatchCheckedCompletion(request, beforeDispatch)
        }
        if (beforeDispatch !is CheckedDispatch) return queued()
        return coroutineScope {
            // 中止只结束本次等待，不能取消调用方的其他请求。
            val waiting = coroutineContext.job
            val registration = request.abortSignal.addAbortListener { waiting.cancel() }
            try {
                waiting.ensureActive()
                queued()
            } finally {
                registration.close()
            }
        }
    }

    /**
     * 在流开始收集/请求派发时先占并发名额，再取 RPM 名额；
     * 排队等并发时被取消不会消耗 RPM，拿到并发后在等 RPM 或执行请求期间被取消/失败，
     * 都会在 finally 中归还并发名额。限额为 0 的维度直接跳过。
     * RPM 时间戳记录在真正派发前，积压请求释放后按 RPM 节奏派发，不会突发。
     */
    private suspend fun <T> withLimitSlot(block: suspend () -> T): T {
        if (concurrencyLimit <= 0) {
            gate.acquireRpm(rpmLimit)
            return block()
        }
        gate.acquireConcurrency(concurrencyLimit)
        try {
            gate.acquireRpm(rpmLimit)
            return block()
        } finally {
            gate.releaseConcurrency()
        }
    }
}

/** 只有可重复验证的请求才在连接等待和提供方内部重试之后再次检查。 */
class CheckedDispatch(
    private val admit: suspend () -> Unit = {},
    private val beforeWrite: suspend () -> Unit = {},
    private val verify: suspend () -> Unit,
) : suspend () -> Unit {
    private val admission = Mutex()
    private var admitted = false
    @Volatile private var rejected = false

    override suspend fun invoke() {
        admission.withLock {
            check(!rejected)
            verify()
            if (!admitted) {
                admit()
                admitted = true
            }
        }
    }

    internal suspend fun protect(request: ChatRequest): ChatRequest {
        val owner = currentCoroutineContext().job
        val signal = request.abortSignal
        return request.copy(authorizeBodyWrite = {
            owner.ensureActive()
            if (signal.aborted) throw CancellationException("Request aborted")
            check(!rejected)
            request.authorizeBodyWrite?.invoke()
            // 写体线程只继承父任务的取消关系，不能把检查调回正在等待的线程池。
            val denied = runBlocking(owner) {
                val waiter = coroutineContext.job
                val registration = signal.addAbortListener { waiter.cancel() }
                try {
                    waiter.ensureActive()
                    val allowed = withTimeoutOrNull(15_000L) {
                        verify()
                        beforeWrite()
                        true
                    }
                    check(allowed == true) { "Dispatch validation timed out" }
                    null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    // 在子任务外报告拒绝，避免取消父任务或被当作传输错误重试。
                    rejected = true
                    failure
                } finally {
                    registration.close()
                }
            }
            owner.ensureActive()
            if (signal.aborted) throw CancellationException("Request aborted")
            if (denied != null || rejected) throw IllegalStateException("Dispatch no longer authorized", denied)
        })
    }
}

/** 无法拦截最终写入的传输必须在交出内容前拒绝此请求。 */
val ChatRequest.requiresWriteAuthorization: Boolean
    get() = authorizeBodyWrite != null || conversationContextAuthorization != null

internal suspend fun Provider.dispatchCheckedCompletion(
    request: ChatRequest,
    beforeDispatch: (suspend () -> Unit)?,
): ChatCompletion {
    if (this is RateLimitDecorator) return completeText(request, beforeDispatch)
    if (beforeDispatch !is CheckedDispatch) {
        beforeDispatch?.invoke()
        return dispatchChatCompletion(request)
    }
    currentCoroutineContext().ensureActive()
    if (request.abortSignal.aborted) throw CancellationException("Request aborted")
    beforeDispatch()
    currentCoroutineContext().ensureActive()
    if (request.abortSignal.aborted) throw CancellationException("Request aborted")
    return dispatchChatCompletion(beforeDispatch.protect(request))
}
