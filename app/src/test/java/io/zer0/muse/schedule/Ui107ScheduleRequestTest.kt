package io.zer0.muse.schedule

import io.zer0.muse.data.schedule.AutomationConfig
import io.zer0.muse.data.schedule.ScheduleRunSource
import io.zer0.muse.data.schedule.ScheduleRunStage
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.schedule.completionNoticeEnabled
import io.zer0.muse.data.schedule.scheduleErrorDetail
import io.zer0.muse.data.schedule.scheduleStage
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Ui107ScheduleRequestTest {
    private val now = Instant.parse("2026-12-14T01:30:00Z")
    private val zone = ZoneId.of("Asia/Singapore")

    @Test
    fun reminderRequestCreatesNotifyActionWithoutModelWhileExecutionKeepsAiPrompt() {
        val reminder = checkNotNull(parse("每天晚上 8 点提醒我吃药"))
        assertEquals("0 20 * * *", reminder.expression)
        assertEquals("吃药", reminder.prompt)
        assertEquals(AutomationConfig.Action.NOTIFY, reminder.actionType)
        assertFalse(reminder.notify)

        val englishReminder = checkNotNull(parse("Every day at 20:00 remind me to take medicine"))
        assertEquals("take medicine", englishReminder.prompt)
        assertEquals(AutomationConfig.Action.NOTIFY, englishReminder.actionType)
        assertEquals(englishReminder, parse("Remind me to take medicine at 20:00 every day"))
        assertNull(parse("Remind me to take medicine at 29:00 every day"))

        val execution = checkNotNull(parse("每天晚上 8 点替我执行整理笔记"))
        assertEquals("0 20 * * *", execution.expression)
        assertTrue(execution.prompt.contains("整理笔记"))
        assertEquals(AutomationConfig.Action.AI_PROMPT, execution.actionType)
    }

    @Test
    fun weekdayRequestBuildsWallClockRuleAndKeepsTaskContent() {
        val draft = checkNotNull(parse("每个工作日中午 12:30，请小聆整理实验笔记，完成后通知我。"))
        assertEquals("cron", draft.interval)
        assertEquals("30 12 * * 1-5", draft.expression)
        assertEquals("整理实验笔记", draft.prompt)
        assertTrue(draft.notify)
    }

    @Test
    fun chineseTimeMayBeFollowedDirectlyByTaskContent() {
        val draft = checkNotNull(parse("每天晚上 8 点整理实验笔记"))
        assertEquals("0 20 * * *", draft.expression)
        assertEquals("整理实验笔记", draft.prompt)
    }

    @Test
    fun translatedWeeklyExamplesRetainFridayAndDoNotAddNoticePermission() {
        for (request in listOf(
            "每周五下午 5 点，整理研究进度。",
            "Every Friday at 17:00, summarize my research progress.",
            "Cada viernes a las 17:00, resume el estado de mi investigación.",
            "毎週金曜 17:00、研究の進捗をまとめて。",
            "매주 금요일 17:00, 연구 진행 상황을 정리해 줘.",
            "Toda sexta às 17:00, resuma o progresso da minha pesquisa.",
            "Каждую пятницу в 17:00, подведи итоги исследования.",
        )) {
            val draft = checkNotNull(parse(request))
            assertEquals("weekly", draft.interval)
            assertEquals("0 17 * * 5", draft.expression)
            assertFalse(draft.notify)
        }
    }

    @Test
    fun oneTimeRuleResolvesAgainstDeviceDayAndRejectsPastDatesAndDstGaps() {
        assertEquals(
            Instant.parse("2026-12-15T00:30:00Z").toEpochMilli(),
            parse("明天 08:30，整理笔记")?.onceAt,
        )
        assertNull(parse("今天 08:30，整理笔记"))
        assertNull(parse("2027-02-30 at 08:30, organize my notes"))
        assertNull(
            Ui107ScheduleRequest.parse(
                "2027-03-14 at 02:30, organize my notes",
                now,
                ZoneId.of("America/New_York"),
            ),
        )
    }

    @Test
    fun missingOrUnsupportedScheduleNeverBecomesAnExecutableDraft() {
        for (request in listOf(
            "下次有空时整理笔记",
            "整理笔记，时间待定",
            "每天 24:30，整理笔记",
            "每天 08:65，整理笔记",
            "不必每天早上 8 点，整理笔记",
            "每天 08:30，",
        )) assertNull(parse(request))
    }

    @Test
    fun retryReceiptIdentityIsStableAndIsolatedByTaskAndFailure() {
        val id = ScheduleRunSource.retryId("task-a", "error-1")
        assertEquals(id, ScheduleRunSource.retryId("task-a", "error-1"))
        assertNotEquals(id, ScheduleRunSource.retryId("task-b", "error-1"))
        assertNotEquals(id, ScheduleRunSource.retryId("task-a", "error-2"))
        assertEquals(ScheduleRunSource.RETRY, ScheduleRunSource.fromExecutionId(id))
        assertNull(ScheduleRunSource.fromExecutionId("exec-legacy"))
        val receipt = ScheduledTaskExecutionEntity(id, "task-a", errorMessage = ScheduleRunStage.MODEL.encode("timeout"))
        assertEquals(ScheduleRunStage.MODEL, receipt.scheduleStage)
        assertEquals("timeout", receipt.scheduleErrorDetail)
        assertNull(receipt.copy(errorMessage = "legacy").scheduleStage)
    }

    @Test
    fun explicitNotificationSettingDoesNotChangeTheLegacyDefault() {
        val task = ScheduledTaskEntity("task-a", "Review notes")
        assertTrue(task.completionNoticeEnabled())
        assertFalse(task.copy(actionConfigJson = """{"type":"ai_prompt","config":{"ui107CompletionNotice":false}}""").completionNoticeEnabled())
    }

    private fun parse(request: String) = Ui107ScheduleRequest.parse(request, now, zone)
}
