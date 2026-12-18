package io.zer0.muse.tools.reminder

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.quicknote.QuickNoteDao
import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.QuickNoteToolsImpl
import io.zer0.muse.ui.quicknotes.QuickNoteExportDto
import io.zer0.muse.ui.quicknotes.QuickNotesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class QuickNoteReminderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val ledger = File(context.filesDir, "reminders/reminders.json")
    private val now = System.currentTimeMillis()
    private val at = now + 600_000
    private val note = QuickNoteEntity("note", "original title", "original body", emptyList())
    private val posted = mutableListOf<Pair<String, String>>()
    private val alarms = mutableListOf<ReminderEntry>()
    private var scheduleAllowed = true
    private var notificationAllowed = true

    private fun store(dao: QuickNoteDao) = ReminderStore(
        context,
        dao,
        scheduleNote = {
            alarms.add(it)
            ReminderAlarmScheduler.ScheduleResult(scheduleAllowed, exact = false, needsExactPermission = true)
        },
        notifyNote = { title, entry ->
            posted.add(title to entry.message)
            notificationAllowed
        },
    )

    private fun withNote(test: suspend (QuickNoteDao, ReminderStore) -> Unit) = runBlocking(Dispatchers.IO) {
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        try {
            val dao = db.quickNoteDao()
            dao.upsert(note)
            test(dao, store(dao))
        } finally {
            ledger.delete()
            db.close()
        }
    }

    @Test
    fun deliveryUsesLatestContentAndOldCallbacksCannotClearReplacements() = withNote { dao, store ->
        assertTrue(store.armNote(note.id, at).scheduled)
        assertEquals("", alarms.single().message)
        assertFalse(ledger.readText().contains("original"))
        assertTrue(dao.editIfUnchanged(note, "edited", "current", emptyList(), "plain"))
        val next = at + 60_000
        assertTrue(store.armNote(note.id, next).scheduled)
        assertFalse(store.cancelNote(note.id, at))
        assertFalse(store.deliverScheduled(note.id, at, now = next))
        assertFalse(store.deliverScheduled(note.id, next, now = next - 1))
        assertTrue(posted.isEmpty())
        assertEquals(next, dao.getById(note.id)?.reminderAt)
        assertTrue(store.deliverScheduled(note.id, next, now = next))
        assertEquals(listOf("edited" to "current"), posted)
        assertEquals(0L, dao.getById(note.id)?.reminderAt)
        assertNull(store.get(note.id))
        assertFalse(store.deliverScheduled(note.id, next, now = next))
    }

    @Test
    fun failedDeliveryThenEncryptionRedactsLegacyDataAndRetry() = withNote { dao, reminders ->
        reminders.armNote(note.id, at)
        val stale = checkNotNull(reminders.get(note.id)).copy(title = note.title, message = note.content)
        ledger.writeText(AppJson.encodeToString(listOf(stale)))
        notificationAllowed = false
        assertFalse(reminders.deliverScheduled(note.id, at, now = at))
        assertTrue(reminders.get(note.id)?.deliveryFailed == true)
        assertEquals(at, reminders.failedNoteReminders().first()[note.id])
        assertFalse(ledger.readText().contains("original"))
        reminders.commitEncryption(note, true, "sealed")
        notificationAllowed = true
        val restarted = store(dao)
        assertEquals(1, restarted.rescheduleAll(at + 1).delivered)
        assertEquals("", posted.last().second)
        assertFalse(posted.last().first.contains(note.title))
        assertTrue(alarms.all { it.message.isEmpty() && it.title == context.getString(R.string.quick_notes_title) })
        assertEquals(0L, dao.getById(note.id)?.reminderAt)
        assertNull(restarted.get(note.id))
    }

    @Test
    fun removedAndTrashedTargetsAreCheckedBeforeBroadcastAndCatchUp() = withNote { dao, reminders ->
        reminders.armNote(note.id, at)
        dao.moveToTrash(note.id, 1)
        assertFalse(reminders.deliverScheduled(note.id, at, now = at))
        assertNull(reminders.get(note.id))
        dao.restore(note.id)
        reminders.armNote(note.id, at)
        dao.moveToTrash(note.id, 2)
        dao.deleteConfirmedTrash(listOf(checkNotNull(dao.getById(note.id))))
        assertEquals(0, store(dao).rescheduleAll(at + 1).delivered)
        assertNull(reminders.get(note.id))
        assertTrue(posted.isEmpty())
    }

    @Test
    fun cancellationAndToolTrashClearBothStores() = withNote { dao, store ->
        store.armNote(note.id, at)
        assertTrue(store.cancelNote(note.id, at))
        assertEquals(0L, dao.getById(note.id)?.reminderAt)
        assertNull(store.get(note.id))
        store.armNote(note.id, at)
        QuickNoteToolsImpl(context, dao).delete(mapOf("id" to note.id))
        assertEquals(0L, dao.getById(note.id)?.reminderAt)
        assertNull(store.get(note.id))
        assertFalse(store.deliverScheduled(note.id, at, now = at))
    }

    @Test
    fun pastAndFailedAlarmsNeverMarkNotesScheduled() = withNote { dao, reminders ->
        assertTrue(runCatching { reminders.armNote(note.id, now - 1) }.isFailure)
        assertTrue(alarms.isEmpty())
        scheduleAllowed = false
        assertFalse(reminders.armNote(note.id, at).scheduled)
        assertEquals(0L, dao.getById(note.id)?.reminderAt)
        assertNull(reminders.get(note.id))
        scheduleAllowed = true
        reminders.armNote(note.id, at)
        scheduleAllowed = false
        assertEquals(1, store(dao).rescheduleAll(now).failed)
        assertEquals(0L, dao.getById(note.id)?.reminderAt)
        assertNull(reminders.get(note.id))
    }

    @Test
    fun importSchedulesOnlyAddedFutureNotesAndReportsFailures() = withNote { dao, reminders ->
        val model = QuickNotesViewModel(dao, context, reminders)
        fun dto(id: String, time: Long) = QuickNoteExportDto(
            id,
            id,
            "text",
            emptyList(),
            false,
            reminderAt = time,
            createdAt = 1,
            updatedAt = 1,
        )
        val input = listOf(dto(note.id, at), dto("future", at), dto("future", at + 1), dto("past", now - 1))
        assertEquals(QuickNotesViewModel.ImportSummary(2, 2), model.importFromJson(AppJson.encodeToString(input)))
        assertEquals("future", alarms.single().id)
        assertEquals(at, dao.getById("future")?.reminderAt)
        assertEquals(0L, dao.getById("past")?.reminderAt)
        assertEquals(0L, dao.getById(note.id)?.reminderAt)
        scheduleAllowed = false
        val failure = model.importFromJson(AppJson.encodeToString(listOf(dto("failed", at))))
        assertEquals(1, failure.failedReminders)
        assertEquals(0L, dao.getById("failed")?.reminderAt)
    }

    @Test
    fun restartRepairsFutureRoomOnlyRemindersAndClearsOldDeliveredTimes() = withNote { dao, reminders ->
        dao.replaceReminder(note.id, 0, at)
        assertEquals(1, reminders.rescheduleAll(now).rescheduled)
        assertEquals(at, reminders.get(note.id)?.triggerAtMillis)
        ledger.delete()
        assertEquals(0, store(dao).rescheduleAll(at + 1).delivered)
        assertEquals(0L, dao.getById(note.id)?.reminderAt)
        assertTrue(posted.isEmpty())
    }

    @Test
    fun corruptLedgerIsNeverOverwrittenByAConcurrentWriter() = withNote { dao, reminders ->
        ledger.parentFile?.mkdirs()
        ledger.writeText("{damaged")
        assertTrue(reminders.list().isEmpty())
        assertTrue(runCatching { store(dao).armNote(note.id, at) }.isFailure)
        assertTrue(runCatching { store(dao).add("other", "body", at) }.isFailure)
        assertEquals("{damaged", ledger.readText())
        assertEquals(0L, dao.getById(note.id)?.reminderAt)
    }
}
