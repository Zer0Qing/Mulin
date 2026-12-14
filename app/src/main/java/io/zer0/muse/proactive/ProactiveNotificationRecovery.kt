package io.zer0.muse.proactive

import io.zer0.common.Logger
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import io.zer0.muse.data.milestone.CompanionshipMilestones
import io.zer0.muse.data.proactive.ProactiveOutcomeRepository
import io.zer0.muse.data.proactive.ProactiveThoughtRepository
import io.zer0.muse.data.proactive.ProactiveTimingEngine
import io.zer0.muse.notification.MuseNotificationIdPolicy
import io.zer0.muse.data.assistant.AgentDirectiveStore
import org.koin.core.context.GlobalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

class ProactiveNotificationRecovery(
    private val outcomes: ProactiveOutcomeRepository,
    private val runtime: ProactiveRuntime,
    private val thoughts: ProactiveThoughtRepository? = null,
) {
    suspend fun nextAttemptAt(): Long? {
        val due = outcomes.nextNotificationRecoveryAt() ?: return null
        val config = runtime.settings.proactiveMessageConfigFlow.first()
        if (!config.enabled) return null
        val target = maxOf(System.currentTimeMillis(), due)
        return ProactiveTimingEngine.adjustTriggerForQuietHours(
            target,
            config.allowedHourStart,
            config.allowedHourEnd,
            config.allDayAllowed,
        ).takeIf(config::permitsPublication)
    }

    internal suspend fun retireMilestoneNotifications() {
        for (outcome in outcomes.outcomeDao.getMilestoneNotifications()) {
            if (CompanionshipMilestones.isRetired(outcome) { id -> thoughts?.getById(id) }) {
                val id = outcome.notificationId.takeIf { it != 0 } ?: MuseNotificationIdPolicy.notificationIdForOutcome(outcome.id)
                runtime.notifier.cancelProactiveNotification(id)
                outcomes.outcomeDao.retireNotification(outcome.id)
            }
        }
    }

    suspend fun recover(now: Long, limit: Int = 40): Int {
        var postedCount = 0
        outcomes.notificationRecoveryBatch(now, limit).forEach { outcome ->
            if (CompanionshipMilestones.isRetired(outcome) { id -> thoughts?.getById(id) }) {
                outcomes.outcomeDao.retireNotification(outcome.id)
                return@forEach
            }
            val messageId = outcome.messageId
            if (messageId?.startsWith("proactive-inbox:") == true &&
                runtime.sessions.getProactiveInboxContent(outcome.assistantId, outcome.sessionId, messageId) == null
            ) {
                outcomes.outcomeDao.retirePendingNotification(outcome.id, outcome.sessionId)
                return@forEach
            }
            val assistantName = outcome.notificationTitle.ifBlank {
                runtime.assistants.getById(outcome.assistantId)?.name.orEmpty().ifBlank { BUILT_IN_ASSISTANT_NAME }
            }
            val notificationId = outcome.notificationId.takeIf { it != 0 }
                ?: MuseNotificationIdPolicy.notificationIdForOutcome(outcome.id)
            val blocker = try {
                runtime.notifier.proactiveNotificationBlocker()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                error.message ?: error.javaClass.simpleName
            }
            // 暂停和静默不消耗补发次数，仍由原回执负责后续投递。
            if (!runtime.canPublish(now)) return postedCount
            if (!runtime.canNotifyProactiveSession(outcomes.outcomeDao, outcome.sessionId, outcome.id, now)) return@forEach
            val preferences = GlobalContext.getOrNull()?.getOrNull<AgentDirectiveStore>()
            val delivered = try {
                suspend fun post(): Boolean {
                    if (blocker != null) return false
                    return runtime.notifier.notifyProactiveMessage(
                        assistantName = assistantName,
                        preview = outcome.notificationPreview,
                        target = proactiveDeliveryTarget(outcome.sessionId, outcome.id, outcome.messageId),
                        outcomeId = outcome.id,
                        notificationId = notificationId,
                    )
                }
                if (preferences == null) post() else preferences.withDelivery(outcome.assistantId) { defaults, _ ->
                    if (!defaults.notifications) {
                        outcomes.outcomeDao.retirePendingNotification(outcome.id, outcome.sessionId)
                        null
                    } else post()
                } ?: return@forEach
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                Logger.w(TAG, "通知补发异常: ${error.message}")
                false
            }
            if (delivered) {
                outcomes.markNotificationPosted(outcome.id)
                postedCount++
            } else {
                val error = blocker ?: "通知系统未接受通知"
                val delayMs = (NOTIFICATION_RETRY_BASE_MS * (outcome.notificationAttempts + 1L))
                    .coerceAtMost(NOTIFICATION_RETRY_MAX_MS)
                outcomes.markNotificationFailed(outcome.id, error, now + delayMs)
                Logger.w(TAG, "主动通知待补发 | outcomeId=${outcome.id} | reason=$error")
            }
        }
        return postedCount
    }

    private companion object {
        const val TAG = "ProactiveNotifRecovery"
        const val NOTIFICATION_RETRY_BASE_MS = 300_000L
        const val NOTIFICATION_RETRY_MAX_MS = 3_600_000L
    }
}
