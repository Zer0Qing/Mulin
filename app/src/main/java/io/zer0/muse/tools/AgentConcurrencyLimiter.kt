package io.zer0.muse.tools

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 异步编排本身不占槽，子任务执行时遵守后台预留。 */
internal object BackgroundDelegation : CoroutineContext.Element, CoroutineContext.Key<BackgroundDelegation> {
    override val key: CoroutineContext.Key<BackgroundDelegation> get() = this
}

/**
 * v1.0.53: 子 agent 全局并发限流器。
 *
 * - 信号量语义:maxConcurrent 同时执行,超出排队(轮询等待)
 * - 请求级预算:同一 root 请求内派发次数上限 [DEFAULT_MAX_TOTAL],token 消耗由 [accountTokens] 记账;
 *   不同 root 请求各自独立计数,因此不受进程级累计总额影响
 * - 显式传入非默认 [maxTotal] 时保留旧版进程级累计派发兜底(兼容已有调用方与测试)
 * - backstop:无上下文的生产调用使用临时预算,不会并入或消耗进程级总额
 * - 全局单例(经 Koin 注入),所有委派入口共享同一并发配额与预算存储
 *   - TeamWorkflowExecutor.executeParallel(团队并行节点)
 *   - SkillExecutor.delegateAgent nonBlocking 路径(子助手异步委派)
 *   - SubagentRunner.run(被动子 agent 阻塞多轮工具循环)
 *   - ToolPkgHost.startSubtask(插件子任务)
 *
 * 实现说明:
 *  - 用 Mutex 保护 active / totalSpawned 计数,避免 lost update
 *  - 等待采用轮询(100ms),手机端足够;若需更低延迟可改 Channel<Unit> 槽位广播
 *  - release() 必须加锁递减 — 并发 release 时裸递减会丢失更新,导致 active 计数错误
 *  - 槽位释放一律在 NonCancellable 中执行,异常与取消都不能泄漏槽位
 *  - 排队等待期间被取消不占用派发预算(计数在拿到槽位之后才提交)
 */
class AgentConcurrencyLimiter(
    private val maxConcurrent: Int = DEFAULT_MAX_CONCURRENT,
    private val maxTotal: Int = DEFAULT_MAX_TOTAL,
    /** 请求级预算的本地计数存储；默认仅驻留内存，由 Koin 注入文件存储用于运行恢复。 */
    private val requestBudget: AgentRequestBudget = AgentRequestBudget(),
) {
    companion object {
        /** 上限 256;手机端保守取 8(本地模型并发能力有限)。 */
        const val DEFAULT_MAX_CONCURRENT = 8

        /** 同一请求累计派发上限(防失控 backstop)；显式传入非默认 maxTotal 时也作为进程级兜底。 */
        const val DEFAULT_MAX_TOTAL = 200

        /** 等待槽位时的轮询间隔。 */
        private const val POLL_INTERVAL_MS = 100L

        /** 内存中根预算状态的过期回收阈值,避免长期运行无限增长。 */
        private const val STATE_RETENTION_MS = 24L * 60 * 60 * 1000
        private const val STATE_PRUNE_THRESHOLD = 256

        /** 以应用 filesDir 下的 `request_budget` 目录作为预算本地计数存储。 */
        internal fun forFilesDir(filesDir: java.io.File): AgentConcurrencyLimiter =
            AgentConcurrencyLimiter(requestBudget = AgentRequestBudget(java.io.File(filesDir, "request_budget")))
    }

    private val mutex = Mutex()
    private val active = java.util.concurrent.atomic.AtomicInteger(0)
    private var totalSpawned = 0

    /**
     * 显式配置的进程级累计派发兜底。
     *
     * 默认构造(DEFAULT_MAX_TOTAL)不再使用进程总额:派发限制按请求 root 分别计算,
     * 这样 300 个独立请求能各自完成,同一 root 仍限 200。显式传入其它 maxTotal 时
     * 仍按旧版进程级兜底执行,保持已有单测与调用方的契约。
     */
    private val processTotalCap: Int? = maxTotal.takeIf { it != DEFAULT_MAX_TOTAL }

    /** 当前活跃数(原子读,诊断用)。 */
    val activeCount: Int get() = active.get()

    /**
     * 后台任务正在占用的槽位数。
     *
     * V20 要求"前台优先，后台排队"。用**预留槽位**实现，而不是改排队顺序：
     * 排队顺序对用户是不可见的，而槽位预留是硬保证 —— 无论后台排队多久，
     * 前台永远至少有一个槽可用。
     */
    private val backgroundActive = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * 给前台预留的槽位数。
     *
     * 取 1：手机端并发上限 8，留 1 个给前台就足以让"用户发一句话"不必等
     * 后台任务跑完。留多了会让后台几乎排不上队。
     */
    private val reservedForForeground: Int = 1

    /** rootId → 请求级预算状态。 */
    private val requestStates = ConcurrentHashMap<String, RootBudgetState>()
    private val requestStatesMutex = Mutex()
    private val stateNow: () -> Long = System::currentTimeMillis

    /**
     * 以"后台"身份执行：只能占用非预留槽位。
     *
     * 中枢的后台任务走这里。前台（用户正在等的回复）走 [run]，
     * 因此前台永远有槽可用 —— 这正是"用户发 B 时 B 不被 A 挡住"的落点。
     */
    suspend fun <T> runAsBackground(block: suspend () -> T): T {
        val root = currentCoroutineContext()[RequestBudgetRoot]
        val state = stateForRoot(root)
        return runAdmitted(background = true, persist = root != null, state = state, block = block)
    }

    /**
     * 后台获取槽位：可用数必须严格小于 (上限 - 预留)。
     *
     * 前台活跃时不阻塞后台（那是前台自己的额度），但后台自己最多占到
     * 上限减去预留位，剩下的永远留给前台。
     */
    private suspend fun acquireBackground() {
        val backgroundCap = (maxConcurrent - reservedForForeground).coerceAtLeast(1)
        mutex.withLock {
            if (backgroundActive.get() < backgroundCap && active.get() < maxConcurrent) {
                backgroundActive.incrementAndGet()
                active.incrementAndGet()
                return
            }
        }
        while (true) {
            delay(POLL_INTERVAL_MS)
            mutex.withLock {
                if (backgroundActive.get() < backgroundCap && active.get() < maxConcurrent) {
                    backgroundActive.incrementAndGet()
                    active.incrementAndGet()
                    return
                }
            }
        }
    }

    /**
     * 执行 [block],若并发已满则挂起等待。
     *
     * 在请求上下文内按 root 预算计数,无上下文时使用临时预算,不沿用进程总额。
     *
     * @throws IllegalStateException 超出请求级派发上限或显式进程级 maxTotal backstop 时
     */
    suspend fun <T> run(block: suspend () -> T): T {
        val root = currentCoroutineContext()[RequestBudgetRoot]
        val state = stateForRoot(root)
        return runAdmitted(background = false, persist = root != null, state = state, block = block)
    }

    /**
     * 只持有前台槽位、不消耗派发预算。
     *
     * 供并发编排外层包裹“一个成员”使用：后续成员调用经 [runMember] 复用该槽位并只计一次预算。
     */
    internal suspend fun <T> withMemberSlot(block: suspend () -> T): T {
        val context = currentCoroutineContext()
        val inherited = context[SlotLease]?.takeIf { it.owner === this }
        if (inherited != null) return inherited.gate.withLock { withContext(SlotLease(this)) { block() } }
        val background = context[BackgroundDelegation] != null
        acquireSlot(background)
        try {
            return withContext(SlotLease(this)) { block() }
        } finally {
            withContext(NonCancellable) {
                if (background) backgroundActive.decrementAndGet()
                release()
            }
        }
    }

    /**
     * 成员调用入口。
     *
     * 外层已经持有本 limiter 的 run / 后台 run / Goal / withMemberSlot 槽位时不再重复占槽:
     * 同一 lease 的并行成员按 lease 互斥串行（串行嵌套因每层换新 lease 而不死锁），
     * 仍计入当前请求预算；否则按前台路径获取槽位再执行。
     */
    internal suspend fun <T> runMember(block: suspend () -> T): T {
        val root = currentCoroutineContext()[RequestBudgetRoot]
        val state = stateForRoot(root)
        val persist = root != null
        val lease = currentCoroutineContext()[SlotLease]?.takeIf { it.owner === this }
        if (lease != null) {
            lease.gate.withLock {
                return runNestedMember(state, persist) {
                    // 新 lease 标记本层成员:后代直接嵌套或并行子协程不得再锁上层 lease。
                    withContext(SlotLease(this)) { block() }
                }
            }
        }
        return runAdmitted(
            background = currentCoroutineContext()[BackgroundDelegation] != null,
            persist = persist,
            state = state,
            block = block,
        )
    }

    /**
     * 在请求预算内执行 [block]。
     *
     * - 同一 root 的预算状态由协程上下文共享；嵌套 [withRequest] 保留外层预算,不新建 root；
     * - 派发计数在拿到槽位后才提交,排队期间取消不计入预算；
     * - 槽位与计数在取消或异常时按需回滚/释放,不会泄漏。
     */
    internal suspend fun <T> withRequest(
        rootId: String,
        tokenLimit: Int? = null,
        block: suspend () -> T,
    ): T {
        require(rootId.isNotBlank()) { "请求预算 rootId 不能为空" }
        if (currentCoroutineContext()[RequestBudgetRoot] != null) return block()
        val normalizedLimit = tokenLimit?.takeIf { it > 0 }
        val state = stateFor(rootId, normalizedLimit)
        return try {
            withContext(RequestBudgetRoot(rootId, normalizedLimit)) { block() }
        } finally {
            val dirty = synchronized(state.lock) { state.dirty }
            if (dirty) persistState(state)
        }
    }

    /**
     * 记录当前请求实际消耗的 token。
     *
     * 无请求上下文时不记账(不并入任何进程级总额)。消耗超过 tokenLimit 时先落盘再抛出
     * [RequestBudgetExceededException]; 达到上限后后续派发准入也会拒绝。
     */
    internal suspend fun accountTokens(tokens: Int) {
        if (tokens <= 0) return
        val root = currentCoroutineContext()[RequestBudgetRoot] ?: return
        val state = stateFor(root.rootId, root.tokenLimit)
        val snapshot = synchronized(state.lock) {
            val next = state.tokensSpent.toLong() + tokens
            state.tokensSpent = if (next > Int.MAX_VALUE) Int.MAX_VALUE else next.toInt()
            state.touchedAt = stateNow()
            state.dirty = true
            state.dispatches to state.tokensSpent
        }
        persistState(state)
        val limit = synchronized(state.lock) { state.tokenLimit }
        if (limit != null && snapshot.second > limit) {
            throw RequestBudgetExceededException(root.rootId, limit, snapshot.second)
        }
    }

    /** 当前已记录的 root 派发次数(诊断与测试)。 */
    internal fun requestDispatchCount(rootId: String): Int =
        requestStates[rootId]?.let { state -> synchronized(state.lock) { state.dispatches } } ?: 0

    /** 当前已记录的 root token 消耗(诊断与测试)。 */
    internal fun requestTokensSpent(rootId: String): Int =
        requestStates[rootId]?.let { state -> synchronized(state.lock) { state.tokensSpent } } ?: 0

    internal suspend fun <T : Any> runWithGoalAdmission(admit: suspend () -> Boolean, block: suspend () -> T): T? {
        val root = currentCoroutineContext()[RequestBudgetRoot]
        val state = stateForRoot(root)
        val persist = root != null
        acquireSlot(background = false)
        var processReserved = false
        var rootReserved = false
        var kept = false
        try {
            reserveProcessAttempt()
            processReserved = true
            reserveAttempt(state, persist)
            rootReserved = true
            if (!admit()) return null
            return withContext(SlotLease(this)) {
                currentCoroutineContext().ensureActive()
                kept = true
                block()
            }
        } finally {
            withContext(NonCancellable) {
                if (!kept) {
                    if (rootReserved) refundAttempt(state, persist)
                    if (processReserved) refundProcessAttempt()
                }
                release()
            }
        }
    }

    private suspend fun <T> runAdmitted(
        background: Boolean,
        persist: Boolean,
        state: RootBudgetState,
        block: suspend () -> T,
    ): T {
        acquireSlot(background)
        var processReserved = false
        var rootReserved = false
        var entered = false
        try {
            reserveProcessAttempt()
            processReserved = true
            reserveAttempt(state, persist)
            rootReserved = true
            return withContext(SlotLease(this)) {
                entered = true
                block()
            }
        } finally {
            withContext(NonCancellable) {
                if (!entered) {
                    if (rootReserved) refundAttempt(state, persist)
                    if (processReserved) refundProcessAttempt()
                }
                if (background) {
                    backgroundActive.decrementAndGet()
                }
                release()
            }
        }
    }

    private suspend fun <T> runNestedMember(
        state: RootBudgetState,
        persist: Boolean,
        block: suspend () -> T,
    ): T {
        var processReserved = false
        var rootReserved = false
        var entered = false
        try {
            reserveProcessAttempt()
            processReserved = true
            reserveAttempt(state, persist)
            rootReserved = true
            currentCoroutineContext().ensureActive()
            entered = true
            return block()
        } finally {
            if (!entered) {
                withContext(NonCancellable) {
                    if (rootReserved) refundAttempt(state, persist)
                    if (processReserved) refundProcessAttempt()
                }
            }
        }
    }

    private suspend fun acquireSlot(background: Boolean) {
        if (background) acquireBackground() else acquire()
    }

    private suspend fun reserveProcessAttempt() {
        val cap = processTotalCap ?: return
        mutex.withLock {
            if (totalSpawned >= cap) {
                throw IllegalStateException(
                    "子 agent 累计派发超过上限 $cap(防失控 backstop)",
                )
            }
            totalSpawned++
        }
    }

    private suspend fun refundProcessAttempt() {
        if (processTotalCap == null) return
        mutex.withLock { if (totalSpawned > 0) totalSpawned-- }
    }

    /** 根预算准入:检查 token 余额与派发上限,提交一次派发计数。 */
    private suspend fun reserveAttempt(state: RootBudgetState, persist: Boolean) {
        synchronized(state.lock) {
            val limit = state.tokenLimit
            if (limit != null && state.tokensSpent >= limit) {
                throw RequestBudgetExceededException(state.rootId, limit, state.tokensSpent)
            }
            if (state.dispatches >= DEFAULT_MAX_TOTAL) {
                throw IllegalStateException("同一请求累计派发超过上限 $DEFAULT_MAX_TOTAL(防失控 backstop)")
            }
            state.dispatches++
            state.touchedAt = stateNow()
            state.dirty = true
        }
        if (persist) persistState(state)
    }

    private suspend fun refundAttempt(state: RootBudgetState, persist: Boolean) {
        synchronized(state.lock) {
            if (state.dispatches > 0) {
                state.dispatches--
                state.dirty = true
            }
            state.touchedAt = stateNow()
        }
        if (persist) persistState(state)
    }

    /**
     * 持久化当前 root 状态。
     *
     * 必须先取得状态的保存锁再读取内存快照,保证并发保存不会用旧计数覆盖新计数;
     * 整个写入在 NonCancellable 中完成,取消退款/退出写入不会被中断。
     */
    private suspend fun persistState(state: RootBudgetState) {
        withContext(NonCancellable) {
            state.persistMutex.withLock {
                val snapshot = synchronized(state.lock) {
                    state.dirty = false
                    state.dispatches to state.tokensSpent
                }
                requestBudget.save(state.rootId, snapshot.first, snapshot.second)
            }
        }
    }

    private suspend fun stateForRoot(root: RequestBudgetRoot?): RootBudgetState {
        if (root == null) return RootBudgetState("ephemeral:${UUID.randomUUID()}", null)
        return stateFor(root.rootId, root.tokenLimit)
    }

    private suspend fun stateFor(rootId: String, tokenLimit: Int?): RootBudgetState {
        requestStates[rootId]?.let { state ->
            state.adoptTokenLimit(tokenLimit)
            return state
        }
        val restored = requestBudget.load(rootId)
        return requestStatesMutex.withLock {
            val existing = requestStates[rootId]
            if (existing != null) {
                existing.adoptTokenLimit(tokenLimit)
                existing
            } else {
                val state = RootBudgetState(rootId, tokenLimit)
                if (restored != null) {
                    synchronized(state.lock) {
                        state.dispatches = restored.dispatches
                        state.tokensSpent = restored.tokensSpent
                    }
                }
                state.touchedAt = stateNow()
                requestStates[rootId] = state
                pruneStaleStates()
                state
            }
        }
    }

    private fun pruneStaleStates() {
        if (requestStates.size <= STATE_PRUNE_THRESHOLD) return
        val cutoff = stateNow() - STATE_RETENTION_MS
        val iterator = requestStates.entries.iterator()
        while (iterator.hasNext()) {
            val state = iterator.next().value
            val stale = synchronized(state.lock) { state.touchedAt < cutoff }
            if (stale) iterator.remove()
        }
    }

    private suspend fun acquire() {
        // 快速路径:首次即有空槽
        mutex.withLock {
            if (active.get() < maxConcurrent) {
                active.incrementAndGet()
                return
            }
        }
        // 慢速路径:轮询等待
        while (true) {
            delay(POLL_INTERVAL_MS)
            mutex.withLock {
                if (active.get() < maxConcurrent) {
                    active.incrementAndGet()
                    return
                }
            }
        }
    }

    /**
     * 必须加锁递减。
     *
     * 并发 release 时裸递减(active--)会丢失更新,导致 active 计数错误
     * (可能变为负数或永远卡在 maxConcurrent,使信号量失效)。
     * 复合操作(检查+增减)用 Mutex 互斥,读取用 AtomicInteger 保证可见性。
     */
    private suspend fun release() {
        mutex.withLock {
            if (active.get() > 0) active.decrementAndGet()
        }
    }

    /** 当前协程是否由本 limiter 持有一个槽位(用于成员调用去重)。 */
    private class SlotLease(val owner: AgentConcurrencyLimiter) : AbstractCoroutineContextElement(Key) {
        val gate = Mutex()

        companion object Key : CoroutineContext.Key<SlotLease>
    }

    private class RootBudgetState(
        val rootId: String,
        tokenLimit: Int?,
    ) {
        val lock = Any()
        val persistMutex = Mutex()
        var tokenLimit: Int? = tokenLimit
        var dispatches = 0
        var tokensSpent = 0
        var touchedAt = 0L
        var dirty = false

        fun adoptTokenLimit(limit: Int?) {
            if (limit == null) return
            synchronized(lock) {
                val current = tokenLimit
                if (current == null || limit < current) tokenLimit = limit
            }
        }
    }
}
