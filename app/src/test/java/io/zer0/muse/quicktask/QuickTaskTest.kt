package io.zer0.muse.quicktask

import io.zer0.muse.tools.reminder.ReminderEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

class QuickTaskTest {
    private val clock = Clock.fixed(Instant.parse("2026-12-05T03:00:00Z"), ZoneId.of("Asia/Singapore"))

    @Test
    fun reminderSeparatesSchedulingFailureFromDeliveryFailureAndRestoredState() {
        val receipt = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, "Calendar event", clock, null)
        val at = 1_000L
        val alarm = ReminderEntry("quick-task-${receipt.id}", "Event", "", at, 100L)
        val withReminder = receipt.copy(reminderAt = at)
        assertEquals(QuickTaskReminderState.Unset, receipt.reminderState(null))
        assertEquals(QuickTaskReminderState.Review, withReminder.reminderState(alarm))
        assertEquals(QuickTaskReminderState.Review, withReminder.reminderState(alarm.copy(triggerAtMillis = at + 1)))
        assertEquals(QuickTaskReminderState.ScheduleFailed, withReminder.reminderState(alarm.copy(scheduleError = "rejected")))
        val scheduled = alarm.copy(alarmScheduledAt = 120L)
        assertEquals(QuickTaskReminderState.Scheduled(scheduled), withReminder.reminderState(scheduled))
        assertEquals(QuickTaskReminderState.Review, withReminder.copy(reminderNeedsReview = true).reminderState(scheduled))
        val failed = scheduled.copy(lastTriggerAtMillis = at, deliveryFailed = true)
        assertEquals(QuickTaskReminderState.DeliveryFailed(failed), withReminder.reminderState(failed))
        val sent = failed.copy(deliveryFailed = false)
        assertEquals(QuickTaskReminderState.Delivered(sent), withReminder.reminderState(sent))
        assertEquals(QuickTaskReminderState.Cancelled, withReminder.copy(reminderCancelled = true).reminderState(sent))
    }

    @Test
    fun posterDraftUsesLocalTimeAndPreservesEndAndSource() {
        val poster = "活动名称：周末手作市集\n2026年12月6日 14:00–16:30\n地点：社区文化中心"
        val receipt = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, poster, clock, 120)

        assertEquals("周末手作市集", receipt.draft.title)
        assertEquals("社区文化中心", receipt.draft.location)
        assertEquals(Instant.parse("2026-12-06T06:00:00Z").toEpochMilli(), receipt.draft.start(clock))
        assertEquals(Instant.parse("2026-12-06T08:30:00Z").toEpochMilli(), receipt.draft.end(clock))
        assertEquals(poster, receipt.source)
        assertEquals(120, receipt.reminderMinutes)
        assertTrue(receipt.savedRuleApplied)
    }

    @Test
    fun invalidOrAmbiguousDatesAreLeftForTheUserToFill() {
        val invalid = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, "Workshop\n2026-02-30 10:00", clock, null)
        val ambiguous = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, "Workshop\n12月6日 10:00\n12月7日 14:00", clock, null)

        assertNull(invalid.draft.start(clock))
        assertNull(ambiguous.draft.start(clock))
        assertFalse(ambiguous.savedRuleApplied)
    }

    @Test
    fun asciiTimeRangeDoesNotCreateAnotherDateCandidate() {
        val result = QuickTaskDrafts.build(
            QuickTaskAction.CALENDAR,
            "Workshop\n2026-12-06 10:00-12:00\nLocation: Community hall",
            clock,
            null,
        )

        assertEquals("2026-12-06 10:00", result.draft.whenText)
        assertEquals("2026-12-06 12:00", result.draft.endText)
    }

    @Test
    fun toDosKeepActionableLinesWhileChecklistKeepsAllDistinctLines() {
        val source = "周六拉练\n集合地点：公园\n- 准备饮水\n确认参加名单\n- 准备饮水"
        val todo = QuickTaskDrafts.build(QuickTaskAction.TODO, source, clock, null)
        val checklist = QuickTaskDrafts.build(QuickTaskAction.CHECKLIST, source, clock, null)

        assertEquals(listOf("准备饮水", "确认参加名单"), todo.draft.items)
        assertEquals(listOf("周六拉练", "集合地点：公园", "准备饮水", "确认参加名单"), checklist.draft.items)
    }

    @Test
    fun editingASavedListKeepsCompletionWithUnchangedItemsWhenReordered() {
        val original = QuickTaskDrafts.build(QuickTaskAction.CHECKLIST, "Pack boots\nBring a map\nCheck weather", clock, null)
            .copy(status = QuickTaskStatus.SAVED, checkedItems = setOf(0, 2, 99), materialId = "original-material")
        val updated = original.withListItems(listOf("Bring a map", "Pack boots", "Check tomorrow’s weather"))

        assertEquals(setOf(1), updated.checkedItems)
        assertEquals(listOf("Bring a map", "Pack boots", "Check tomorrow’s weather"), updated.draft.items)
        assertEquals(original.id, updated.id)
        assertEquals(original.source, updated.source)
        assertEquals(original.materialId, updated.materialId)
        assertEquals(QuickTaskStatus.SAVED, updated.status)
    }

    @Test
    fun listReviewAndEditsRejectLossyInputAtBothLimits() {
        val receipt = QuickTaskDrafts.build(QuickTaskAction.CHECKLIST, "One", clock, null)
        val max = (1..30).map { it.toString().padStart(300, 'x') }
        assertEquals(max, receipt.withListItems(max).draft.items)
        val overflow = max + (max.first() + "tail")
        val generated = QuickTaskDrafts.build(QuickTaskAction.CHECKLIST, overflow.joinToString("\n"), clock, null)
        assertEquals(overflow, QuickTaskDrafts.editableItems(generated))
        assertEquals(listOf("edited"), QuickTaskDrafts.editableItems(generated.withListItems(listOf("edited"))))
        for (invalid in listOf(max + "31", listOf(max.first() + "y"), listOf("A", "A"))) {
            assertFalse(QuickTaskDrafts.validEditedItems(invalid))
            assertThrows(IllegalArgumentException::class.java) { receipt.withListItems(invalid) }
        }
    }

    @Test
    fun replacingAnUnreadableShareUsesOnlyTheNewFileAndItsOwnIdentity() {
        val file = QuickTaskInboxFile("a".repeat(64), "new.txt", "text/plain", 1)
        val picked = requireNotNull(
            QuickTaskInboxMaterial.capture(
                QuickTaskInput.Content("C", fromFile = true),
                123,
                files = listOf(file),
            ),
        )
        assertEquals(picked, completeMissingMaterial("", 1, null, picked))
        val combined = completeMissingMaterial("B", 2, null, picked)
        assertEquals("B\nC", combined.text)
        assertEquals(1, combined.missingFiles)
        assertTrue(combined.isValid())
    }

    @Test
    fun portableTemplateCarriesOnlyWhitelistedOptions() {
        val options = QuickTaskTemplateOptions(QuickTaskMaterial.FILE, showSource = true)
        val content = QuickTaskTemplateFile.encode(QuickTaskTemplate("local-id", "private name", QuickTaskAction.CALENDAR, options))

        assertEquals(options, QuickTaskTemplateFile.decode(content).options)
        assertFalse(content.contains("private name"))
        assertFalse(content.contains("local-id"))
        assertThrows(IllegalArgumentException::class.java) { QuickTaskTemplateFile.decode("""{"version":2,"action":"CALENDAR"}""") }
        assertThrows(IllegalArgumentException::class.java) {
            QuickTaskTemplateFile.decode("""{"version":1,"action":"CALENDAR","grant":"all"}""")
        }
    }

    @Test
    fun localReceiptRoundTripsAnUnverifiedExternalResult() {
        val receipt = QuickTaskDrafts.build(QuickTaskAction.CALENDAR, "Event\n2026-12-06 14:00", clock, null)
            .copy(status = QuickTaskStatus.NEEDS_CHECK)
        val library = QuickTaskLibrary(listOf(receipt), calendarLead = 0)

        assertEquals(library, QuickTaskLibraryCodec.decode(QuickTaskLibraryCodec.encode(library)))
    }

    @Test
    fun mergeKeepsDifferentTemplatesWithSameIdAndDoesNotDuplicateARepeatedImport() {
        val existing = QuickTaskTemplate("shared-id", "Weekend plan", QuickTaskAction.CALENDAR)
        val imported = existing.copy(action = QuickTaskAction.TODO)
        val current = QuickTaskLibrary(templates = listOf(existing), calendarLead = 15, widgetTemplateId = existing.id)
        val backup = QuickTaskLibrary(templates = listOf(imported), calendarLead = 120)

        val merged = QuickTaskStore.mergeLibraries(current, backup)
        assertEquals(listOf(QuickTaskAction.CALENDAR, QuickTaskAction.TODO), merged.templates.map { it.action })
        assertEquals(2, merged.templates.map { it.id }.distinct().size)
        assertEquals(15, merged.calendarLead)
        assertEquals(existing.id, merged.widgetTemplateId)
        assertEquals(merged, QuickTaskStore.mergeLibraries(merged, backup))
    }

    @Test
    fun localizedCalendarSampleRetainsLocation() {
        val receipt = QuickTaskDrafts.build(
            QuickTaskAction.CALENDAR,
            "Événement : Atelier\n2026-12-07 14:00\nLieu : Centre culturel",
            clock,
            null,
        )

        assertEquals("Atelier", receipt.draft.title)
        assertEquals("Centre culturel", receipt.draft.location)
    }
}
