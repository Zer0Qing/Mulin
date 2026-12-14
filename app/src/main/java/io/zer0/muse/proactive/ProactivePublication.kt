package io.zer0.muse.proactive

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.ProactiveMessageConfig
import io.zer0.muse.data.proactive.ProactiveNotificationState
import io.zer0.muse.data.proactive.ProactiveOutcomeDao
import io.zer0.muse.data.proactive.ProactiveTimingEngine
import io.zer0.muse.schedule.readScheduleWorkEnabledOrFalse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

internal fun ProactiveMessageConfig.permitsPublication(now: Long): Boolean = enabled && !ProactiveTimingEngine.isInQuietHours(
    ProactiveTimingEngine.hourOfDay(now),
    allowedHourStart,
    allowedHourEnd,
    allDayAllowed,
)

internal suspend fun ProactiveRuntime.canPublish(now: Long = System.currentTimeMillis(), force: Boolean = false): Boolean =
    !ProcessWriteGate.restoring && readScheduleWorkEnabledOrFalse {
        settings.scheduleWorkEnabledFlow.first() && (force || settings.proactiveMessageConfigFlow.first().permitsPublication(now))
    }

internal enum class ProactiveSessionAccess(val detail: String) {
    ALLOWED("会话允许主动消息"),
    MUTED("会话已关闭主动消息"),
    INACTIVE("目标会话已不可用"),
    UNAVAILABLE("暂时无法核对会话的主动消息设置"),
}

internal suspend fun ProactiveRuntime.proactiveSessionAccess(sessionId: String): ProactiveSessionAccess = try {
    when (proactiveSessionPreferences.publicationMute(sessionId)) {
        false -> ProactiveSessionAccess.ALLOWED
        true -> ProactiveSessionAccess.MUTED
        null -> ProactiveSessionAccess.INACTIVE
    }
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Logger.w("ProactivePublication", "会话设置读取失败 (${error.javaClass.simpleName})")
    ProactiveSessionAccess.UNAVAILABLE
}

internal class ProactiveSessionPublicationBlocked(val access: ProactiveSessionAccess) : RuntimeException(access.detail)

internal suspend fun ProactiveRuntime.requireProactiveSession(sessionId: String) {
    val access = proactiveSessionAccess(sessionId)
    if (access != ProactiveSessionAccess.ALLOWED) throw ProactiveSessionPublicationBlocked(access)
}

internal suspend fun ProactiveRuntime.canNotifyProactiveSession(
    outcomes: ProactiveOutcomeDao,
    sessionId: String,
    outcomeId: String,
    now: Long,
): Boolean {
    return when (proactiveSessionAccess(sessionId)) {
        ProactiveSessionAccess.ALLOWED -> {
            // 静音事务可能刚刚退休了此前领取的通知，读取最新结果账再交给系统。
            val outcome = outcomes.getById(outcomeId)
            outcome != null && outcome.sessionId == sessionId &&
                (
                    outcome.notificationState == ProactiveNotificationState.PENDING ||
                        outcome.notificationState == ProactiveNotificationState.FAILED
                    )
        }
        ProactiveSessionAccess.MUTED, ProactiveSessionAccess.INACTIVE -> {
            outcomes.retirePendingNotification(outcomeId, sessionId)
            false
        }
        ProactiveSessionAccess.UNAVAILABLE -> {
            outcomes.deferPendingNotification(outcomeId, sessionId, now + NOTIFICATION_SCOPE_RETRY_MS)
            false
        }
    }
}

private const val NOTIFICATION_SCOPE_RETRY_MS = 300_000L
