package io.zer0.muse.data.assistant

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferenceReminderConfirmationTest {
    @Test
    fun `unclear time from Friday morning call me creates no alarm`() {
        val draft = PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "pref-friday-morning",
            assistantId = "asst-1",
            preferenceText = "周五早点叫我",
            zoneId = "Asia/Shanghai",
        ) ?: error("expected a reviewable draft")
        assertTrue(draft.needsTimeConfirmation)

        val store = InMemoryReminderPromotionStore(initialActivePreferenceIds = setOf("pref-friday-morning"))
        val result = PreferenceReminderPromotion.commitDraft(
            draft = draft,
            userApproved = true,
            postAction = SourcePreferencePostAction.ARCHIVE_PREFERENCE,
            store = store,
        )
        assertTrue(result is PromotionCommitResult.Failed)
        assertTrue(store.listCommittedReminders().isEmpty())
        assertTrue(store.isPreferenceActive("pref-friday-morning"))
    }

    @Test
    fun `confirmed time commits once even when clicked repeatedly`() {
        val ambiguous = PreferenceReminderPromotion.createDraftFromPreference(
            sourcePreferenceId = "pref-friday",
            assistantId = "asst-1",
            preferenceText = "每周五提醒我写周报",
            zoneId = "Asia/Shanghai",
        ) ?: error("expected draft")
        val confirmed = PreferenceReminderPromotion.updateDraftSchedule(
            draft = ambiguous,
            triggerTime = LocalTime.of(8, 30),
        )
        assertFalse(confirmed.needsTimeConfirmation)
        assertNotEquals(ambiguous.dedupeKey, confirmed.dedupeKey)

        val store = InMemoryReminderPromotionStore(initialActivePreferenceIds = setOf("pref-friday"))
        val first = PreferenceReminderPromotion.commitDraft(confirmed, true, store = store)
        val second = PreferenceReminderPromotion.commitDraft(confirmed, true, store = store)
        assertTrue(first is PromotionCommitResult.Created)
        assertTrue(second is PromotionCommitResult.AlreadyCommitted)
        assertEquals(1, store.listCommittedReminders().size)
    }

    @Test
    fun `next occurrence is recomputed in the current display zone`() {
        val draft = PreferenceReminderDraft(
            draftId = "draft",
            sourcePreferenceId = "pref",
            assistantId = "asst-1",
            preferenceText = "每周五 08:30 提醒我写周报",
            reminderAction = "每周五 08:30 提醒我写周报",
            recurrence = ReminderRecurrence.WEEKLY,
            dayOfWeek = DayOfWeek.FRIDAY,
            triggerTime = LocalTime.of(8, 30),
            zoneId = "Asia/Shanghai",
            dedupeKey = "key",
            needsTimeConfirmation = false,
        )
        val after = Instant.parse("2026-12-17T20:00:00Z").toEpochMilli()
        val shanghai = requireNotNull(PreferenceReminderPromotion.nextOccurrenceMillis(draft, after, "Asia/Shanghai"))
        val losAngeles = requireNotNull(PreferenceReminderPromotion.nextOccurrenceMillis(draft, after, "America/Los_Angeles"))
        assertEquals(Instant.parse("2026-12-18T00:30:00Z").toEpochMilli(), shanghai)
        assertEquals(Instant.parse("2026-12-18T16:30:00Z").toEpochMilli(), losAngeles)
        assertNotEquals(shanghai, losAngeles)
        val shanghaiLocal = Instant.ofEpochMilli(shanghai).atZone(ZoneId.of("Asia/Shanghai"))
        val laLocal = Instant.ofEpochMilli(losAngeles).atZone(ZoneId.of("America/Los_Angeles"))
        assertEquals(DayOfWeek.FRIDAY, shanghaiLocal.dayOfWeek)
        assertEquals(LocalTime.of(8, 30), shanghaiLocal.toLocalTime())
        assertEquals(DayOfWeek.FRIDAY, laLocal.dayOfWeek)
        assertEquals(LocalTime.of(8, 30), laLocal.toLocalTime())
    }
}
