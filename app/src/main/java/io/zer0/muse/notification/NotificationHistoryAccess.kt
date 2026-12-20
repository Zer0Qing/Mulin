package io.zer0.muse.notification

/** 由通知服务的状态锁保护。只有从已授权变为未授权时才推进历史记录的时间界限。 */
internal class NotificationHistoryAccess {
    private var granted = false
    private var revokedThrough = Long.MIN_VALUE

    fun observe(allowed: Boolean, now: Long): Boolean {
        val revoked = granted && !allowed
        if (revoked) revokedThrough = maxOf(revokedThrough, now)
        granted = allowed
        return revoked
    }

    fun mayRecord(postTime: Long): Boolean = granted && postTime > revokedThrough
}
