package io.zer0.muse.proactive

import io.zer0.muse.data.proactive.ProactivePace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ProactiveDeliveryDecisionTest {

    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")
    private val utc: ZoneId = ZoneId.of("UTC")
    private val losAngeles: ZoneId = ZoneId.of("America/Los_Angeles")

    private fun epochMs(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zone: ZoneId = shanghai,
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone).toInstant().toEpochMilli()

    @Test
    fun `chat entry visibility separates explicit override default primary rule and disabled state without affecting history or tasks`() {
        val primaryDefault = AssistantProactivePolicy(assistantId = "main", isPrimaryAssistant = true)
        val secondaryDefault = AssistantProactivePolicy(assistantId = "sub", isPrimaryAssistant = false)
        val primaryHidden = primaryDefault.copy(chatEntryVisibleOverride = false)
        val secondaryShown = secondaryDefault.copy(chatEntryVisibleOverride = true)
        val disabledAssistant = primaryDefault.copy(isAssistantDisabled = true, chatEntryVisibleOverride = true)

        val dPrimary = ProactiveDeliveryPolicyEvaluator.evaluateChatEntryVisibility(primaryDefault)
        assertTrue(dPrimary.chatEntryVisible)
        assertEquals(ChatEntryVisibilitySource.DEFAULT_PRIMARY_RULE, dPrimary.source)

        val dSecondary = ProactiveDeliveryPolicyEvaluator.evaluateChatEntryVisibility(secondaryDefault)
        assertFalse(dSecondary.chatEntryVisible)
        assertEquals(ChatEntryVisibilitySource.DEFAULT_PRIMARY_RULE, dSecondary.source)

        val dPrimaryHidden = ProactiveDeliveryPolicyEvaluator.evaluateChatEntryVisibility(primaryHidden)
        assertFalse(dPrimaryHidden.chatEntryVisible)
        assertEquals(ChatEntryVisibilitySource.EXPLICIT_ASSISTANT_OVERRIDE, dPrimaryHidden.source)
        assertTrue(dPrimaryHidden.preservesHistory)
        assertFalse(dPrimaryHidden.cancelsRunningTasks)

        val dSecondaryShown = ProactiveDeliveryPolicyEvaluator.evaluateChatEntryVisibility(secondaryShown)
        assertTrue(dSecondaryShown.chatEntryVisible)
        assertEquals(ChatEntryVisibilitySource.EXPLICIT_ASSISTANT_OVERRIDE, dSecondaryShown.source)

        val dDisabled = ProactiveDeliveryPolicyEvaluator.evaluateChatEntryVisibility(disabledAssistant)
        assertFalse(dDisabled.chatEntryVisible)
        assertEquals(ChatEntryVisibilitySource.ASSISTANT_DISABLED, dDisabled.source)
        assertTrue(dDisabled.preservesHistory)
        assertFalse(dDisabled.cancelsRunningTasks)

        // 隐藏聊天入口不阻断约定提醒与任务完成通知
        val daytime = epochMs(2026, 12, 14, 14, 0)
        val global = GlobalProactivePolicy()
        val taskNotice = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.TASK_COMPLETION_NOTICE,
            assistantPolicy = primaryHidden,
            globalPolicy = global,
            nowEpochMs = daytime,
            zoneId = shanghai,
        )
        assertTrue(taskNotice.shouldDeliverInApp)
        assertTrue(taskNotice.shouldPostSystemNotification)
        assertFalse(taskNotice.chatEntryVisibility.chatEntryVisible)
    }

    @Test
    fun `disabling proactive chat keeps normal replies scheduled reminders and task completion notices working`() {
        val now = epochMs(2026, 12, 14, 10, 30)
        val assistant = AssistantProactivePolicy(
            assistantId = "helper-1",
            isPrimaryAssistant = true,
            proactiveChatEnabled = false,
            scheduledReminderEnabled = true,
            taskCompletionNoticeEnabled = true,
            deliveryPreferences = AssistantDeliveryPreferences(proactiveFrequency = ProactivePace.HEAVY),
        )
        val global = GlobalProactivePolicy(proactiveChatEnabled = true, systemNotificationsPermitted = true)

        val proactive = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.PROACTIVE_CHAT,
            assistantPolicy = assistant,
            globalPolicy = global,
            nowEpochMs = now,
            zoneId = shanghai,
        )
        assertFalse(proactive.shouldDeliverInApp)
        assertFalse(proactive.shouldPostSystemNotification)
        assertEquals(DeliveryReasonCode.SUPPRESSED_ASSISTANT_PROACTIVE_OFF, proactive.explanation.primaryReason)

        val normalReply = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.NORMAL_REPLY,
            assistantPolicy = assistant,
            globalPolicy = global,
            nowEpochMs = now,
            zoneId = shanghai,
        )
        assertTrue(normalReply.shouldDeliverInApp)
        assertEquals(DeliveryReasonCode.ALLOWED_NORMAL_REPLY, normalReply.explanation.primaryReason)

        val reminder = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.SCHEDULED_REMINDER,
            assistantPolicy = assistant,
            globalPolicy = global,
            nowEpochMs = now,
            zoneId = shanghai,
        )
        assertTrue(reminder.shouldDeliverInApp)
        assertTrue(reminder.shouldPostSystemNotification)
        assertEquals(DeliveryReasonCode.ALLOWED_SCHEDULED_REMINDER, reminder.explanation.primaryReason)

        val taskNotice = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.TASK_COMPLETION_NOTICE,
            assistantPolicy = assistant,
            globalPolicy = global,
            nowEpochMs = now,
            zoneId = shanghai,
        )
        assertTrue(taskNotice.shouldDeliverInApp)
        assertTrue(taskNotice.shouldPostSystemNotification)
        assertEquals(DeliveryReasonCode.ALLOWED_TASK_COMPLETION_NOTICE, taskNotice.explanation.primaryReason)
    }

    @Test
    fun `global off and session mute produce distinct suppression factors while per-assistant notification off keeps in-app readable`() {
        val now = epochMs(2026, 12, 14, 15, 0)
        val mutedAssistant = AssistantProactivePolicy(
            assistantId = "a1",
            proactiveChatEnabled = true,
            deliveryPreferences = AssistantDeliveryPreferences(sessionMuted = true),
        )
        val globalOffDecision = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.PROACTIVE_CHAT,
            assistantPolicy = mutedAssistant,
            globalPolicy = GlobalProactivePolicy(proactiveChatEnabled = false),
            nowEpochMs = now,
            zoneId = shanghai,
        )
        assertFalse(globalOffDecision.shouldDeliverInApp)
        assertEquals(DeliveryReasonCode.SUPPRESSED_GLOBAL_PROACTIVE_OFF, globalOffDecision.explanation.primaryReason)
        assertTrue(globalOffDecision.explanation.factors.any { it.scope == PolicyScope.GLOBAL })
        assertTrue(globalOffDecision.explanation.factors.any { it.scope == PolicyScope.CONVERSATION })

        // 仅关闭助手 A 的系统通知，应用内依然可读，且助手 B 不受影响
        val silentNotifyA = AssistantProactivePolicy(
            assistantId = "a1",
            proactiveChatEnabled = true,
            deliveryPreferences = AssistantDeliveryPreferences(proactiveSystemNotificationEnabled = false),
        )
        val fullNotifyB = AssistantProactivePolicy(
            assistantId = "b2",
            proactiveChatEnabled = true,
            deliveryPreferences = AssistantDeliveryPreferences(proactiveSystemNotificationEnabled = true),
        )
        val globalOn = GlobalProactivePolicy(proactiveChatEnabled = true, systemNotificationsPermitted = true)

        val decisionA = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.PROACTIVE_CHAT,
            assistantPolicy = silentNotifyA,
            globalPolicy = globalOn,
            nowEpochMs = now,
            zoneId = shanghai,
        )
        assertTrue(decisionA.shouldDeliverInApp)
        assertTrue(decisionA.inAppFallbackReadable)
        assertFalse(decisionA.shouldPostSystemNotification)
        assertEquals(DeliveryReasonCode.SUPPRESSED_ASSISTANT_NOTIFICATION_OFF, decisionA.explanation.primaryReason)
        assertFalse(decisionA.explanation.openSystemSettingsRecommended)

        val decisionB = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.PROACTIVE_CHAT,
            assistantPolicy = fullNotifyB,
            globalPolicy = globalOn,
            nowEpochMs = now,
            zoneId = shanghai,
        )
        assertTrue(decisionB.shouldDeliverInApp)
        assertTrue(decisionB.shouldPostSystemNotification)
        assertEquals(DeliveryReasonCode.ALLOWED_PROACTIVE_CHAT, decisionB.explanation.primaryReason)
    }

    @Test
    fun `task completion notice toggle is independent of proactive chat and keeps task result readable in-app`() {
        val now = epochMs(2026, 12, 14, 11, 0)
        val assistant = AssistantProactivePolicy(
            assistantId = "worker",
            proactiveChatEnabled = true,
            taskCompletionNoticeEnabled = false,
        )
        val global = GlobalProactivePolicy()

        val taskDecision = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.TASK_COMPLETION_NOTICE,
            assistantPolicy = assistant,
            globalPolicy = global,
            nowEpochMs = now,
            zoneId = shanghai,
        )
        assertTrue(taskDecision.shouldDeliverInApp)
        assertFalse(taskDecision.shouldPostSystemNotification)
        assertEquals(DeliveryReasonCode.SUPPRESSED_TASK_COMPLETION_NOTICE_OFF, taskDecision.explanation.primaryReason)

        val proactiveDecision = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.PROACTIVE_CHAT,
            assistantPolicy = assistant,
            globalPolicy = global,
            nowEpochMs = now,
            zoneId = shanghai,
        )
        assertTrue(proactiveDecision.shouldDeliverInApp)
        assertTrue(proactiveDecision.shouldPostSystemNotification)
    }

    @Test
    fun `quiet hours handles cross-midnight boundaries equal-bounds rejection timezone changes and global fallback`() {
        val quietSpec = QuietHoursSpec.ofHours(startHour = 22, endHour = 7)
        assertTrue(QuietHoursEvaluator.validate(quietSpec) is QuietHoursValidation.Valid)

        // 起止等值必须拒绝
        val equalBounds = QuietHoursSpec.ofHours(startHour = 22, endHour = 22)
        assertTrue(QuietHoursEvaluator.validate(equalBounds) is QuietHoursValidation.EqualStartAndEndRejected)
        val equalMidnight = QuietHoursSpec.ofHours(startHour = 0, endHour = 0)
        assertTrue(QuietHoursEvaluator.validate(equalMidnight) is QuietHoursValidation.EqualStartAndEndRejected)
        assertTrue(
            QuietHoursEvaluator.validate(QuietHoursSpec(-1, 60)) is QuietHoursValidation.OutOfRangeBounds,
        )

        // 21:59 允许
        val beforeStart = epochMs(2026, 12, 14, 21, 59)
        val evalBefore = QuietHoursEvaluator.evaluate(beforeStart, shanghai, null, quietSpec)
        assertFalse(evalBefore.inQuietHours)
        assertEquals(beforeStart, evalBefore.nextAllowedEpochMs)

        // 22:00 整点落入跨午夜安静时段 -> 次日 07:00
        val atStart = epochMs(2026, 12, 14, 22, 0)
        val expectedMorning = epochMs(2026, 12, 15, 7, 0)
        val evalAtStart = QuietHoursEvaluator.evaluate(atStart, shanghai, null, quietSpec)
        assertTrue(evalAtStart.inQuietHours)
        assertEquals(QuietHoursSource.GLOBAL_FALLBACK, evalAtStart.source)
        assertEquals(expectedMorning, evalAtStart.nextAllowedEpochMs)

        // 凌晨 06:59 仍在安静时段 -> 当日 07:00
        val beforeEnd = epochMs(2026, 12, 15, 6, 59)
        val evalBeforeEnd = QuietHoursEvaluator.evaluate(beforeEnd, shanghai, null, quietSpec)
        assertTrue(evalBeforeEnd.inQuietHours)
        assertEquals(expectedMorning, evalBeforeEnd.nextAllowedEpochMs)

        // 07:00 整点离开安静时段（左闭右开）
        val evalAtEnd = QuietHoursEvaluator.evaluate(expectedMorning, shanghai, null, quietSpec)
        assertFalse(evalAtEnd.inQuietHours)
        assertEquals(expectedMorning, evalAtEnd.nextAllowedEpochMs)

        // 同一 UTC 时刻切换时区：2026-12-14T15:00Z = 上海 23:00（安静），UTC 15:00（允许），洛杉矶 07:00（允许）
        val sharedInstant = epochMs(2026, 12, 14, 15, 0, utc)
        assertTrue(QuietHoursEvaluator.evaluate(sharedInstant, shanghai, null, quietSpec).inQuietHours)
        assertFalse(QuietHoursEvaluator.evaluate(sharedInstant, utc, null, quietSpec).inQuietHours)
        assertFalse(QuietHoursEvaluator.evaluate(sharedInstant, losAngeles, null, quietSpec).inQuietHours)

        // 单助手覆盖优先于全局，一键沿用全局后回退
        val assistantOverride = QuietHoursSpec.ofTime(13, 30, 15, 15)
        val afternoon = epochMs(2026, 12, 14, 14, 0)
        val evalOverride = QuietHoursEvaluator.evaluate(afternoon, shanghai, assistantOverride, quietSpec)
        assertTrue(evalOverride.inQuietHours)
        assertEquals(QuietHoursSource.ASSISTANT_OVERRIDE, evalOverride.source)
        assertEquals(epochMs(2026, 12, 14, 15, 15), evalOverride.nextAllowedEpochMs)

        val store = AssistantPolicyIsolationStore(
            listOf(
                AssistantProactivePolicy(
                    assistantId = "a1",
                    deliveryPreferences = AssistantDeliveryPreferences(quietHoursOverride = assistantOverride),
                ),
            ),
        )
        val reverted = store.followGlobalQuietHours("a1")
        assertNotNull(reverted)
        assertNull(reverted?.quietHoursOverride)
        val evalFallback = QuietHoursEvaluator.evaluate(afternoon, shanghai, reverted?.quietHoursOverride, quietSpec)
        assertFalse(evalFallback.inQuietHours)
        assertEquals(QuietHoursSource.GLOBAL_FALLBACK, evalFallback.source)
    }

    @Test
    fun `missed reminder evaluator distinguishes ON_TIME MISSED_PAST_WINDOW DEFERRED_QUIET_HOURS and SUPPRESSED_SYSTEM_PERMISSION`() {
        val quietSpec = QuietHoursSpec.ofHours(22, 7)
        val assistant = AssistantProactivePolicy(
            assistantId = "planner",
            proactiveChatEnabled = false,
            scheduledReminderEnabled = true,
        )
        val globalPermitted = GlobalProactivePolicy(
            proactiveChatEnabled = false,
            globalQuietHours = quietSpec,
            systemNotificationsPermitted = true,
        )

        // 1. ON_TIME（即便主动聊天已关闭，约定提醒仍准时送达）
        val dueAt = epochMs(2026, 12, 14, 10, 0)
        val onTime = ProactiveDeliveryPolicyEvaluator.evaluateScheduledReminder(
            request = ScheduledReminderRequest(
                reminderId = "rem-1",
                assistantId = "planner",
                scheduledAtEpochMs = dueAt,
                allowedLatenessMs = 15L * 60_000L,
            ),
            assistantPolicy = assistant,
            globalPolicy = globalPermitted,
            nowEpochMs = epochMs(2026, 12, 14, 10, 5),
            zoneId = shanghai,
        )
        assertEquals(ReminderDeliveryStatus.ON_TIME, onTime.status)
        assertTrue(onTime.isOnTime)
        assertTrue(onTime.inAppFallbackReadable)
        assertTrue(onTime.shouldPostSystemNotification)

        // 2. MISSED_PAST_WINDOW（关机超时恢复后绝不能标成准时）
        val missed = ProactiveDeliveryPolicyEvaluator.evaluateScheduledReminder(
            request = ScheduledReminderRequest(
                reminderId = "rem-2",
                assistantId = "planner",
                scheduledAtEpochMs = dueAt,
                allowedLatenessMs = 15L * 60_000L,
                missedCauseHint = "设备关机超过允许补发窗口",
            ),
            assistantPolicy = assistant,
            globalPolicy = globalPermitted,
            nowEpochMs = epochMs(2026, 12, 14, 11, 30),
            zoneId = shanghai,
        )
        assertEquals(ReminderDeliveryStatus.MISSED_PAST_WINDOW, missed.status)
        assertFalse(missed.isOnTime)
        assertTrue(missed.inAppFallbackReadable)
        assertFalse(missed.shouldPostSystemNotification)
        assertEquals(90L * 60_000L, missed.delayMs)
        assertEquals(DeliveryReasonCode.MISSED_PAST_ALLOWED_WINDOW, missed.explanation.primaryReason)

        // 3. DEFERRED_QUIET_HOURS（落入安静时段延后到 07:00）
        val nightDue = epochMs(2026, 12, 14, 23, 0)
        val deferred = ProactiveDeliveryPolicyEvaluator.evaluateScheduledReminder(
            request = ScheduledReminderRequest(
                reminderId = "rem-3",
                assistantId = "planner",
                scheduledAtEpochMs = nightDue,
            ),
            assistantPolicy = assistant,
            globalPolicy = globalPermitted,
            nowEpochMs = nightDue,
            zoneId = shanghai,
        )
        assertEquals(ReminderDeliveryStatus.DEFERRED_QUIET_HOURS, deferred.status)
        assertFalse(deferred.isOnTime)
        assertEquals(epochMs(2026, 12, 15, 7, 0), deferred.nextAllowedEpochMs)

        // 急事提醒允许穿透安静时段
        val urgentNight = ProactiveDeliveryPolicyEvaluator.evaluateScheduledReminder(
            request = ScheduledReminderRequest(
                reminderId = "rem-3-urgent",
                assistantId = "planner",
                scheduledAtEpochMs = nightDue,
                bypassQuietHours = true,
            ),
            assistantPolicy = assistant,
            globalPolicy = globalPermitted,
            nowEpochMs = nightDue,
            zoneId = shanghai,
        )
        assertEquals(ReminderDeliveryStatus.ON_TIME, urgentNight.status)
        assertEquals(DeliveryReasonCode.ALLOWED_QUIET_HOURS_URGENT_BYPASS, urgentNight.explanation.primaryReason)

        // 4. SUPPRESSED_SYSTEM_PERMISSION（系统通知权限关闭时，应用内始终可读）
        val suppressedOs = ProactiveDeliveryPolicyEvaluator.evaluateScheduledReminder(
            request = ScheduledReminderRequest(
                reminderId = "rem-4",
                assistantId = "planner",
                scheduledAtEpochMs = dueAt,
            ),
            assistantPolicy = assistant,
            globalPolicy = globalPermitted.copy(systemNotificationsPermitted = false),
            nowEpochMs = dueAt,
            zoneId = shanghai,
        )
        assertEquals(ReminderDeliveryStatus.SUPPRESSED_SYSTEM_PERMISSION, suppressedOs.status)
        assertTrue(suppressedOs.inAppFallbackReadable)
        assertFalse(suppressedOs.shouldPostSystemNotification)
        assertTrue(suppressedOs.explanation.openSystemSettingsRecommended)
    }

    @Test
    fun `assistant policy isolation store rejects stale async writes without polluting other assistants`() {
        val store = AssistantPolicyIsolationStore(
            listOf(
                AssistantProactivePolicy(assistantId = "a", proactiveChatEnabled = true),
                AssistantProactivePolicy(assistantId = "b", proactiveChatEnabled = true),
            ),
        )
        val initialEpochA = store.currentEpoch("a")

        // 新一次保存成功推进版本
        assertTrue(store.save(AssistantProactivePolicy(assistantId = "a", proactiveChatEnabled = false), initialEpochA))
        // 旧请求带着过期 epoch 返回时被拒绝，不能把新设置覆盖回去
        assertFalse(store.save(AssistantProactivePolicy(assistantId = "a", proactiveChatEnabled = true), initialEpochA))
        assertEquals(false, store.get("a")?.proactiveChatEnabled)
        // 助手 B 始终保持独立
        assertEquals(true, store.get("b")?.proactiveChatEnabled)
    }

    @Test
    fun `unread counter store isolates assistants sessions deduplicates ids and survives snapshot restore`() {
        val store = AssistantUnreadCounterStore()

        assertTrue(store.recordUnread("assistant-a", "sess-a1", "msg-1", DeliveryMessageCategory.PROACTIVE_CHAT))
        // 重复到达同一事件不重复累加
        assertFalse(store.recordUnread("assistant-a", "sess-a1", "msg-1", DeliveryMessageCategory.PROACTIVE_CHAT))
        assertTrue(store.recordUnread("assistant-a", "sess-a2", "msg-2", DeliveryMessageCategory.TASK_COMPLETION_NOTICE))
        assertTrue(store.recordUnread("assistant-b", "sess-b1", "msg-3", DeliveryMessageCategory.SCHEDULED_REMINDER))
        assertTrue(store.recordUnread("assistant-b", "sess-b1", "msg-4", DeliveryMessageCategory.PROACTIVE_CHAT))

        assertEquals(2, store.unreadCount("assistant-a"))
        assertEquals(2, store.unreadCount("assistant-b"))
        assertEquals(4, store.totalUnreadCount())

        // 只将助手 A 的 sess-a1 标为已读：sess-a2 和助手 B 均不受影响
        assertEquals(1, store.markSessionRead("assistant-a", "sess-a1"))
        assertEquals(0, store.unreadCountForSession("assistant-a", "sess-a1"))
        assertEquals(1, store.unreadCount("assistant-a"))
        assertEquals(2, store.unreadCount("assistant-b"))

        // 将助手 A 全部标为已读：绝不清空助手 B
        assertEquals(1, store.markAssistantRead("assistant-a"))
        assertEquals(0, store.unreadCount("assistant-a"))
        assertEquals(2, store.unreadCount("assistant-b"))

        // 模拟进程重启恢复快照
        val snapshot = store.exportSnapshot()
        val restored = AssistantUnreadCounterStore()
        restored.restoreSnapshot(snapshot)
        assertEquals(0, restored.unreadCount("assistant-a"))
        assertEquals(2, restored.unreadCount("assistant-b"))
        assertEquals(2, restored.totalUnreadCount())
    }
}
