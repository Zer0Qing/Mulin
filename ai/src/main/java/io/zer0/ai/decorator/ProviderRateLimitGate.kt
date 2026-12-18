package io.zer0.ai.decorator

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import java.util.concurrent.ConcurrentHashMap

/**
 * 按供应商共享的并发与 RPM 状态。
 *
 * 同一 provider ID 下的多个 [RateLimitDecorator]（配置切换、凭证轮换、跨模型请求、诊断探测）
 * 共用同一个实例，在途请求数与每分钟请求窗口按供应商累计，而不是随 Provider 实例重建清零。
 *
 * 限额由每次调用按当前配置传入：0（或负数）表示不限，切换配置后新请求立即按新值生效；
 * 已获取名额的在途请求仍计入共享计数，在完成、失败或取消时通过 [releaseConcurrency] 归还。
 * 等待中的请求被取消时不占用名额；若取消发生在名额已发放之后，名额会转交给后续等待者。
 *
 * @param windowMs RPM 滑动窗口长度（毫秒）
 * @param clock 时钟源，可注入用于测试
 */
class ProviderRateLimitGate(
    private val windowMs: Long = 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private var active = 0
    private val waiters = ArrayDeque<Waiter>()
    private val rpmTimestamps = ArrayDeque<Long>()

    private class Waiter(val limit: Int) {
        val granted = CompletableDeferred<Unit>()
    }

    /**
     * 等待一个并发名额。[limit] <= 0 表示不限，直接返回。
     *
     * 取消语义：等待期间协程被取消时不会占用名额；若名额已经发放给本次请求但调用方已取消，
     * 名额会立即归还并继续唤醒后续等待者。
     */
    suspend fun acquireConcurrency(limit: Int) {
        if (limit <= 0) return
        val waiter = synchronized(lock) {
            if (active < limit) {
                active++
                return
            }
            Waiter(limit).also { waiters.addLast(it) }
        }
        try {
            waiter.granted.await()
        } catch (cancelled: CancellationException) {
            val granted = synchronized(lock) {
                if (waiters.remove(waiter)) {
                    // 仍排在队列中，尚未获得名额。
                    emptyList<CompletableDeferred<Unit>>()
                } else {
                    // 名额已发放但调用方已取消，归还后继续发放给后续等待者。
                    if (active > 0) active--
                    drainLocked()
                }
            }
            granted.forEach { it.complete(Unit) }
            throw cancelled
        }
    }

    /** 归还一个已获取的并发名额，并唤醒可继续的等待者。 */
    fun releaseConcurrency() {
        val granted = synchronized(lock) {
            if (active > 0) active--
            drainLocked()
        }
        granted.forEach { it.complete(Unit) }
    }

    /** 当前在途并发名额数（仅统计限额 > 0 的请求）。 */
    fun activeCount(): Int = synchronized(lock) { active }

    /**
     * 等待一个 RPM 名额。[limit] <= 0 表示不限。
     *
     * 取消语义：在 [delay] 等待期间被取消不会记录本次请求时间戳。
     */
    suspend fun acquireRpm(limit: Int) {
        if (limit <= 0) return
        while (true) {
            val waitMs = synchronized(lock) {
                val now = clock()
                val cutoff = now - windowMs
                while (rpmTimestamps.isNotEmpty() && rpmTimestamps.first() <= cutoff) {
                    rpmTimestamps.removeFirst()
                }
                if (rpmTimestamps.size < limit) {
                    rpmTimestamps.addLast(now)
                    ACQUIRED
                } else {
                    (rpmTimestamps.first() + windowMs - now).coerceAtLeast(1L)
                }
            }
            if (waitMs == ACQUIRED) return
            delay(waitMs)
        }
    }

    /** 在持有 [lock] 时调用：按各等待者自己的限额尽可能发放名额。 */
    private fun drainLocked(): List<CompletableDeferred<Unit>> {
        if (waiters.isEmpty()) return emptyList()
        val granted = ArrayList<CompletableDeferred<Unit>>()
        val iterator = waiters.iterator()
        while (iterator.hasNext()) {
            val waiter = iterator.next()
            if (active < waiter.limit) {
                iterator.remove()
                active++
                granted += waiter.granted
            }
        }
        return granted
    }

    private companion object {
        /** acquire 成功时返回的哨兵值（负数不可能作为等待时长）。 */
        const val ACQUIRED = -1L
    }
}

/** 按 provider ID 保存共享限流状态；同一 ID 跨 Provider 实例、模型与诊断探测共用。 */
internal object ProviderRateLimitGates {
    private val gates = ConcurrentHashMap<String, ProviderRateLimitGate>()

    fun forProvider(providerId: String): ProviderRateLimitGate =
        gates.computeIfAbsent(providerId) { ProviderRateLimitGate() }
}
