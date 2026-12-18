package io.zer0.muse.proactive

import io.zer0.muse.data.ProactiveMessageConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class ProactiveDeliveryPoliciesTest {
    private val utc = ZoneId.of("UTC")
    private val at = Instant.parse("2026-12-15T22:00:00Z").toEpochMilli()
    private val config = ProactiveMessageConfig(enabled = true, agentId = "first", allowedHourStart = 7, allowedHourEnd = 22)

    @Test fun disabledGreetingDoesNotDisableReminderOrTaskResults() {
        assertNull(greetingWakeAt(config.copy(enabled = false), at, utc))
        assertTrue(agreedReminderDelivery("reminder", at, at, true, utc).shouldPostSystemNotification)
        assertTrue(taskNoticeDelivery(true, true).shouldPostSystemNotification)
        val disabledNotice = taskNoticeDelivery(false, true)
        assertFalse(disabledNotice.shouldPostSystemNotification)
        assertTrue(disabledNotice.shouldDeliverInApp)
    }

    @Test fun quietWindowUsesCurrentZoneAndInvalidHoursRemainSilent() {
        assertEquals(Instant.parse("2026-12-16T07:00:00Z").toEpochMilli(), greetingWakeAt(config, at, utc))
        assertEquals(Instant.parse("2026-12-15T23:00:00Z").toEpochMilli(), greetingWakeAt(config, at, ZoneId.of("Asia/Singapore")))
        val equalEndpoints = config.copy(allowedHourStart = 22)
        assertNull(greetingWakeAt(equalEndpoints, at, utc))
        assertEquals(at, greetingWakeAt(equalEndpoints.copy(allDayAllowed = true), at, utc))
    }

    @Test fun sessionMuteAndAssistantToggleAreScopedWhileOsDenialKeepsInApp() {
        val now = at - 60_000
        assertFalse(config.greetingDelivery(now, utc, assistantId = "first", sessionMuted = true).shouldDeliverInApp)
        assertFalse(config.greetingDelivery(now, utc, assistantId = "first", assistantEnabled = false).shouldDeliverInApp)
        val second = config.copy(agentId = "second").greetingDelivery(now, utc, systemNotificationsPermitted = false)
        assertEquals("second", second.assistantId)
        assertTrue(second.shouldDeliverInApp)
        assertFalse(second.shouldPostSystemNotification)
    }

    @Test fun switchingGreetingAssistantStopsOldRunButPreservesBoundAppointmentOwner() {
        assertFalse(greetingOwnerUnchanged("first", "second", scheduled = false))
        assertTrue(greetingOwnerUnchanged("first", "second", scheduled = true))
        assertTrue(greetingOwnerUnchanged("second", "second", scheduled = false))
    }

    @Test fun quietHoursTaskNoticeOnlyKeepsRecordAndTonightPreviewSeparatesChannels() {
        val night = at
        val quiet = config.copy(enabled = true, agentId = "first", allowedHourStart = 7, allowedHourEnd = 22)
        val preview = tonightDeliveryPreview(quiet, night, utc, assistantId = "first")
        assertTrue(preview.items.any { it.category == DeliveryMessageCategory.TASK_COMPLETION_NOTICE && !it.rings })
        assertTrue(preview.inboxOnly.any { it.category == DeliveryMessageCategory.TASK_COMPLETION_NOTICE })
        val daytime = Instant.parse("2026-12-15T10:00:00Z").toEpochMilli()
        val dayPreview = tonightDeliveryPreview(quiet, daytime, utc, assistantId = "first")
        assertTrue(dayPreview.ringing.any { it.category == DeliveryMessageCategory.TASK_COMPLETION_NOTICE })
        // 关闭寒暄后用户约定提醒仍在预览中并仍会响。
        val offChat = quiet.copy(enabled = false)
        val reminder = ScheduledReminderRequest("rem", "first", daytime)
        val offPreview = tonightDeliveryPreview(
            offChat, daytime, utc, assistantId = "first", scheduledReminders = listOf(reminder),
        )
        assertFalse(offPreview.ringing.any { it.category == DeliveryMessageCategory.PROACTIVE_CHAT })
        assertTrue(offPreview.ringing.any { it.category == DeliveryMessageCategory.SCHEDULED_REMINDER })
        assertTrue(offPreview.inboxOnly.any { it.category == DeliveryMessageCategory.PROACTIVE_CHAT })
        val quietTask = ProactiveDeliveryPolicyEvaluator.evaluateDelivery(
            category = DeliveryMessageCategory.TASK_COMPLETION_NOTICE,
            assistantPolicy = AssistantProactivePolicy(assistantId = "first"),
            globalPolicy = GlobalProactivePolicy(globalQuietHours = QuietHoursSpec.ofHours(22, 7)),
            nowEpochMs = night,
            zoneId = utc,
        )
        assertTrue(quietTask.shouldDeliverInApp)
        assertFalse(quietTask.shouldPostSystemNotification)
        assertEquals(DeliveryReasonCode.SUPPRESSED_QUIET_HOURS, quietTask.explanation.primaryReason)
    }

    @Test fun expiredReminderRemainsReadableAndIsNeverReportedOnTimeAfterRestart() {
        val restoredAt = at + ScheduledReminderRequest.DEFAULT_ALLOWED_LATENESS_MS + 1
        val missed = agreedReminderDelivery("reminder", at, restoredAt, true, utc)
        assertEquals(ReminderDeliveryStatus.MISSED_PAST_WINDOW, missed.status)
        assertTrue(missed.inAppFallbackReadable)
        assertFalse(missed.isOnTime)
        assertFalse(missed.shouldPostSystemNotification)
        val blocked = agreedReminderDelivery("reminder", at, at, false, utc)
        assertTrue(blocked.inAppFallbackReadable)
        assertFalse(blocked.shouldPostSystemNotification)
    }
}
