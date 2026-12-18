package io.zer0.muse.proactive

import io.zer0.muse.data.ProactiveMessageConfig
import io.zer0.muse.data.proactive.ProactivePace
import java.time.ZoneId

internal fun ProactiveMessageConfig.greetingDelivery(
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    assistantId: String = agentId,
    assistantEnabled: Boolean = true,
    sessionMuted: Boolean = false,
    notificationsEnabled: Boolean = true,
    systemNotificationsPermitted: Boolean = true,
): ProactiveDeliveryDecision = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
    category = DeliveryMessageCategory.PROACTIVE_CHAT,
    assistantPolicy = AssistantProactivePolicy(
        assistantId = assistantId,
        proactiveChatEnabled = assistantEnabled,
        deliveryPreferences = AssistantDeliveryPreferences(
            proactiveFrequency = ProactivePace.from(intervalMinutes, sendProbability) ?: ProactivePace.STANDARD,
            sessionMuted = sessionMuted,
            proactiveSystemNotificationEnabled = notificationsEnabled,
        ),
    ),
    globalPolicy = GlobalProactivePolicy(
        proactiveChatEnabled = enabled,
        globalQuietHours = QuietHoursSpec.ofHours(allowedHourEnd, allowedHourStart, enabled = !allDayAllowed),
        systemNotificationsPermitted = systemNotificationsPermitted,
    ),
    nowEpochMs = now,
    zoneId = zone,
)

internal fun greetingWakeAt(config: ProactiveMessageConfig, target: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
    val decision = config.greetingDelivery(now = target, zone = zone)
    return if (decision.shouldDeliverInApp) target else decision.explanation.nextAllowedEpochMs
}

internal fun greetingOwnerUnchanged(configuredAtStart: String, configuredNow: String, scheduled: Boolean): Boolean =
    scheduled || configuredAtStart == configuredNow

internal fun agreedReminderDelivery(
    reminderId: String,
    scheduledAt: Long,
    now: Long,
    systemNotificationsPermitted: Boolean,
    zone: ZoneId = ZoneId.systemDefault(),
): ReminderEvaluationResult = ProactiveDeliveryPolicyEvaluator.evaluateScheduledReminder(
    request = ScheduledReminderRequest(
        reminderId = reminderId,
        assistantId = "",
        scheduledAtEpochMs = scheduledAt,
        bypassQuietHours = true,
    ),
    assistantPolicy = AssistantProactivePolicy(assistantId = ""),
    globalPolicy = GlobalProactivePolicy(systemNotificationsPermitted = systemNotificationsPermitted),
    nowEpochMs = now,
    zoneId = zone,
)

internal fun taskNoticeDelivery(
    taskNoticeEnabled: Boolean,
    systemNotificationsPermitted: Boolean,
    now: Long = System.currentTimeMillis(),
    zone: ZoneId = ZoneId.systemDefault(),
    quietHours: QuietHoursSpec? = null,
): ProactiveDeliveryDecision = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
    category = DeliveryMessageCategory.TASK_COMPLETION_NOTICE,
    assistantPolicy = AssistantProactivePolicy(assistantId = "", taskCompletionNoticeEnabled = taskNoticeEnabled),
    globalPolicy = GlobalProactivePolicy(systemNotificationsPermitted = systemNotificationsPermitted, globalQuietHours = quietHours),
    nowEpochMs = now,
    zoneId = zone,
)

/** 今晚哪些会响、哪些只进消息列表的预览项。 */
data class TonightDeliveryItem(
    val category: DeliveryMessageCategory,
    val title: String,
    val rings: Boolean,
    val reason: DeliveryReasonCode,
)

/** 设置页预览：沿用三类送达策略，不引入新规则。 */
data class TonightDeliveryPreview(
    val items: List<TonightDeliveryItem>,
) {
    val ringing: List<TonightDeliveryItem> get() = items.filter { it.rings }
    val inboxOnly: List<TonightDeliveryItem> get() = items.filterNot { it.rings }
}

/**
 * 汇总今晚的主动闲聊、明确提醒与工作回执分别会不会响。
 * 规则完全复用 [ProactiveDeliveryPolicyEvaluator]，不另写判断。
 */
internal fun tonightDeliveryPreview(
    config: ProactiveMessageConfig,
    now: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    assistantId: String = config.agentId,
    assistantEnabled: Boolean = true,
    sessionMuted: Boolean = false,
    notificationsEnabled: Boolean = true,
    systemNotificationsPermitted: Boolean = true,
    taskNoticeEnabled: Boolean = true,
    scheduledReminders: List<ScheduledReminderRequest> = emptyList(),
): TonightDeliveryPreview {
    val greeting = config.greetingDelivery(
        now = now,
        zone = zone,
        assistantId = assistantId,
        assistantEnabled = assistantEnabled,
        sessionMuted = sessionMuted,
        notificationsEnabled = notificationsEnabled,
        systemNotificationsPermitted = systemNotificationsPermitted,
    )
    val task = taskNoticeDelivery(
        taskNoticeEnabled = taskNoticeEnabled,
        systemNotificationsPermitted = systemNotificationsPermitted,
        now = now,
        zone = zone,
        quietHours = QuietHoursSpec.ofHours(config.allowedHourEnd, config.allowedHourStart, enabled = !config.allDayAllowed),
    )
    val items = buildList {
        add(
            TonightDeliveryItem(
                category = DeliveryMessageCategory.PROACTIVE_CHAT,
                title = assistantId,
                rings = greeting.shouldPostSystemNotification,
                reason = greeting.explanation.primaryReason,
            ),
        )
        for (reminder in scheduledReminders) {
            val result = ProactiveDeliveryPolicyEvaluator.evaluateScheduledReminder(
                // 用户约定提醒与 agreedReminderDelivery 一致，按急事约定穿透安静时段。
                request = reminder.copy(bypassQuietHours = true),
                assistantPolicy = AssistantProactivePolicy(assistantId = reminder.assistantId),
                globalPolicy = GlobalProactivePolicy(
                    systemNotificationsPermitted = systemNotificationsPermitted,
                    globalQuietHours = QuietHoursSpec.ofHours(
                        config.allowedHourEnd, config.allowedHourStart, enabled = !config.allDayAllowed,
                    ),
                ),
                nowEpochMs = now,
                zoneId = zone,
            )
            add(
                TonightDeliveryItem(
                    category = DeliveryMessageCategory.SCHEDULED_REMINDER,
                    title = reminder.reminderId,
                    rings = result.shouldPostSystemNotification,
                    reason = result.explanation.primaryReason,
                ),
            )
        }
        add(
            TonightDeliveryItem(
                category = DeliveryMessageCategory.TASK_COMPLETION_NOTICE,
                title = assistantId,
                rings = task.shouldPostSystemNotification,
                reason = task.explanation.primaryReason,
            ),
        )
    }
    return TonightDeliveryPreview(items)
}
