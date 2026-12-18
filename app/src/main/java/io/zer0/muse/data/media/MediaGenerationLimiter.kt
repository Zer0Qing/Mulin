package io.zer0.muse.data.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 付费生成提交的并发闸门：全局与单服务商都有上限，排队等待可取消。
 *
 * 只有真正向服务商发起计费生成调用时才占用许可；查询远端任务、下载或重新下载结果不占许可。
 * 排队中被取消的等待者不会获得许可，也不会执行提交代码块。
 */
internal class MediaGenerationLimiter(
    private val maxActive: Int = DEFAULT_MAX_ACTIVE,
    private val maxPerProvider: Int = DEFAULT_MAX_PER_PROVIDER,
) {
    private class Waiter(val providerId: String) {
        val signal = CompletableDeferred<Unit>()
        var granted = false
    }

    private val lock = Any()
    private val waiters = ArrayDeque<Waiter>()
    private var active = 0
    private val activeByProvider = HashMap<String, Int>()

    init {
        require(maxActive > 0 && maxPerProvider > 0) { "Media generation limits must be positive" }
    }

    suspend fun <T> withPermit(providerId: String, block: suspend () -> T): T {
        acquire(providerId)
        try {
            // 授予许可与取消可能同时发生，进入提交前再确认一次。
            currentCoroutineContext().ensureActive()
            return block()
        } finally {
            release(providerId)
        }
    }

    private suspend fun acquire(providerId: String) {
        val waiter = Waiter(providerId)
        val immediate = synchronized(lock) {
            if (canStartLocked(providerId)) {
                occupyLocked(providerId)
                true
            } else {
                waiters.addLast(waiter)
                false
            }
        }
        if (immediate) return
        try {
            waiter.signal.await()
        } catch (cancelled: CancellationException) {
            val releaseGranted = synchronized(lock) {
                if (waiter.granted) {
                    // drainLocked 已为它占用名额：取消后归还，不能泄漏许可。
                    true
                } else {
                    waiters.remove(waiter)
                    false
                }
            }
            if (releaseGranted) release(providerId)
            throw cancelled
        }
    }

    private fun release(providerId: String) {
        val granted = synchronized(lock) {
            check(active > 0) { "Media generation permit released more than acquired" }
            active -= 1
            val remaining = (activeByProvider[providerId] ?: 0) - 1
            if (remaining > 0) activeByProvider[providerId] = remaining else activeByProvider.remove(providerId)
            drainLocked()
        }
        granted.forEach { it.signal.complete(Unit) }
    }

    private fun canStartLocked(providerId: String): Boolean =
        active < maxActive && (activeByProvider[providerId] ?: 0) < maxPerProvider

    private fun occupyLocked(providerId: String) {
        active += 1
        activeByProvider[providerId] = (activeByProvider[providerId] ?: 0) + 1
    }

    /** 按排队顺序挑选服务商仍有空位的等待者，避免某个满载服务商挡住其他服务商。 */
    private fun drainLocked(): List<Waiter> {
        val granted = mutableListOf<Waiter>()
        val iterator = waiters.iterator()
        while (iterator.hasNext()) {
            val waiter = iterator.next()
            if (!canStartLocked(waiter.providerId)) continue
            iterator.remove()
            occupyLocked(waiter.providerId)
            waiter.granted = true
            granted += waiter
        }
        return granted
    }

    companion object {
        const val DEFAULT_MAX_ACTIVE = 4
        const val DEFAULT_MAX_PER_PROVIDER = 2
    }
}
