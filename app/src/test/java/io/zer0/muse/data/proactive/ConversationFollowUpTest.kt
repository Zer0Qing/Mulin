package io.zer0.muse.data.proactive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ConversationFollowUpTest {
    private val zone = ZoneId.of("Asia/Singapore")
    private val today = LocalDate.parse("2026-12-10")
    private val now = today.atTime(13, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun vagueExamDoesNotStealDateFromAnotherPlan() {
        val exam = ConversationFollowUp.derive("我最近考试，明天看电影", now, zone).single()
        assertNull(exam.eventStart)
        assertNull(exam.triggerAt)
        assertTrue(exam.expiresAt > now)
    }

    @Test
    fun examRescheduleAndCancellationAreExplicit() {
        val current = ConversationFollowUp.derive("我明天考试", now, zone).single()
        val moved = ConversationFollowUp.derive("考试改到2026-12-16", now, zone).single()
        val cancelled = ConversationFollowUp.derive("考试取消了", now, zone).first()
        assertEquals(today.plusDays(1), current.eventStart)
        assertEquals(today.plusDays(6), moved.eventStart)
        assertTrue(requireNotNull(moved.triggerAt) > requireNotNull(current.triggerAt))
        assertEquals(current.topic, cancelled.topic)
        assertEquals(ThoughtStatus.DROPPED, cancelled.status)
        assertTrue(ConversationFollowUp.derive("考试没取消", now, zone).isEmpty())
    }

    @Test
    fun wuhanPlanHasDistinctBoundedBeforeAndAfterWindows() {
        val (before, after) = ConversationFollowUp.derive("周五去武汉，周日回来", now, zone)
        assertEquals("before", before.stage)
        assertEquals("after", after.stage)
        assertEquals(today.plusDays(1), before.eventStart)
        assertEquals(today.plusDays(3), after.eventEnd)
        assertTrue(before.expiresAt < requireNotNull(after.triggerAt))
        assertTrue(after.expiresAt > requireNotNull(after.triggerAt))
        assertFalse(after.seed.contains("天气"))
        assertTrue(ConversationFollowUp.derive("武汉天气真冷", now, zone).isEmpty())
        val noReturn = ConversationFollowUp.derive("明天去武汉", now, zone)
        assertEquals(ThoughtStatus.DROPPED, noReturn.single { it.stage == "after" }.status)
    }
}
