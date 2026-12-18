package io.zer0.muse.data.schedule

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PendingMessageManagerTest {
    @get:Rule val folder = TemporaryFolder()
    private var storeJob = SupervisorJob()

    private fun openStore() = PendingMessageManager(
        PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO + storeJob)) {
            folder.root.resolve("pending_messages.preferences_pb")
        },
    )

    @After
    fun stopStore() = runBlocking { storeJob.cancelAndJoin() }

    @Test
    fun schedulesSurviveReopenAndCancellationChecksTheChat() = runBlocking {
        val due = System.currentTimeMillis() + 60_000
        val original = openStore()
        val first = original.scheduleMessage("First", "chat-a", "default", due)
        val second = original.scheduleMessage("Second", "chat-b", "default", due)
        storeJob.cancelAndJoin()
        storeJob = SupervisorJob()
        val reopened = openStore()

        assertEquals(listOf(first, second), reopened.pendingMessagesFlow.first())
        assertFalse(reopened.cancelMessage(second.sessionId, first.id) { false })
        assertTrue(reopened.cancelMessage(first.sessionId, first.id) { false })
        assertEquals(listOf(second), reopened.pendingMessagesFlow.first())
    }

    @Test
    fun permanentAndBulkDeletionCancelOnlyDependentMessagesBeforeReopen() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        val oldFts = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = true
        try {
            val manager = openStore()
            val permissions = io.zer0.muse.tools.SessionPermissionStore(context)
            permissions.setMode("b", io.zer0.muse.tools.SessionPermissionMode.STRICT)
            permissions.allowToolForSession("b", "test")
            permissions.setMode("other", io.zer0.muse.tools.SessionPermissionMode.STRICT)
            val repository = SessionRepository(
                database.sessionDao(),
                database.messageDao(),
                database,
                context,
                MessageImageStore(context.cacheDir),
                pendingMessages = manager,
                sessionPermissionStore = permissions,
            )
            val due = System.currentTimeMillis() + 60_000
            for (id in listOf("a", "b")) {
                database.sessionDao().insert(SessionEntity(id, id, 1, 1))
                manager.scheduleMessage(id, id, "default", due)
            }
            val independent = manager.scheduleMessage("keep", "other", "default", due)
            repository.deleteSession("a")
            assertEquals(listOf("b", "other"), manager.pendingMessagesFlow.first().map { it.sessionId })
            repository.hardDeleteAllSessions()
            assertEquals(io.zer0.muse.tools.SessionPermissionMode.ASK, permissions.getMode("b"))
            assertFalse(permissions.isAllowedThisSession("b", "test"))
            assertEquals(io.zer0.muse.tools.SessionPermissionMode.STRICT, permissions.getMode("other"))
            assertEquals(null, manager.scheduleIfAvailable("late", "b", "default", due) { false })
            database.sessionDao().insert(SessionEntity("b", "restored", 1, 1))
            storeJob.cancelAndJoin()
            storeJob = SupervisorJob()
            assertEquals(listOf(independent), openStore().pendingMessagesFlow.first())
        } finally {
            database.close()
            MessageFtsRuntime.useFts5 = oldFts
        }
    }

    @Test
    fun retryRetainsDueMessageAndConcurrentScansDeliverOnlyOnce() = runBlocking {
        val manager = openStore()
        val due = System.currentTimeMillis() + 60_000
        val scheduled = manager.scheduleMessage("Text", "chat-a", "default", due)
        val future = manager.scheduleMessage("Later", "chat-a", "default", due + 60_000)

        assertTrue(manager.deliverDueMessages(due) { ScheduledMessageDelivery.RETRY }.isEmpty())
        assertEquals(listOf(scheduled, future), manager.pendingMessagesFlow.first())

        val delivered = List(2) {
            async { manager.deliverDueMessages(due) { ScheduledMessageDelivery.DELIVERED } }
        }.awaitAll().flatten()

        assertEquals(listOf(scheduled), delivered)
        assertEquals(listOf(future), manager.pendingMessagesFlow.first())
    }

    @Test
    fun cancellationAfterTheChatWriteAcknowledgesTheEntryWithoutReportingItCancelled() = runBlocking {
        val manager = openStore()
        val scheduled = manager.scheduleMessage("Text", "chat-a", "default", System.currentTimeMillis() + 60_000)

        assertFalse(manager.cancelMessage(scheduled.sessionId, scheduled.id) { it.deliveredMessageId == scheduled.deliveredMessageId })
        assertTrue(manager.pendingMessagesFlow.first().isEmpty())
    }

    @Test
    fun reschedulingKeepsTheMessageAndSkipsDeliveryFromAnEarlierScan() = runBlocking {
        val manager = openStore()
        val due = System.currentTimeMillis() + 60_000
        val rescheduled = due + 120_000
        val original = manager.scheduleMessage("Keep this text.", "chat-a", "default", due)
        val editing = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val edit = async {
            manager.rescheduleMessage(original.sessionId, original.id, rescheduled) {
                editing.complete(Unit)
                release.await()
                false
            }
        }
        editing.await()
        val scan = async(start = CoroutineStart.UNDISPATCHED) {
            manager.deliverDueMessages(due) { ScheduledMessageDelivery.DELIVERED }
        }
        release.complete(Unit)

        assertTrue(edit.await())
        assertTrue(scan.await().isEmpty())
        assertEquals(listOf(original.copy(sendAtMillis = rescheduled)), manager.pendingMessagesFlow.first())
        assertFalse(manager.rescheduleMessage("chat-b", original.id, rescheduled + 1_000) { false })
        assertEquals(
            listOf(original.copy(sendAtMillis = rescheduled)),
            manager.deliverDueMessages(rescheduled) {
                ScheduledMessageDelivery.DELIVERED
            },
        )
    }

    @Test
    fun roomCommitBeforeStoreAcknowledgementCanBeRetriedWithoutAnotherRow() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val oldFts = MessageFtsRuntime.useFts5
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        MessageFtsRuntime.useFts5 = true
        try {
            val repository = SessionRepository(
                database.sessionDao(),
                database.messageDao(),
                database,
                context,
                MessageImageStore(context.cacheDir),
            )
            val manager = openStore()
            val due = System.currentTimeMillis() + 60_000
            val scheduled = manager.scheduleMessage("Text", "chat-a", "default", due)
            val generation = ProcessWriteGate.generation
            database.sessionDao().insert(SessionEntity("chat-a", "Target", 1, 1))
            database.sessionDao().insert(SessionEntity("chat-b", "Other", 1, 1))

            assertEquals(ScheduledMessageDelivery.RETRY, repository.appendScheduledMessage(scheduled, generation - 1, due))
            assertEquals(ScheduledMessageDelivery.DELIVERED, repository.appendScheduledMessage(scheduled, generation, due))
            assertEquals(listOf(scheduled), manager.pendingMessagesFlow.first())
            assertEquals(
                listOf(scheduled),
                manager.deliverDueMessages(due) {
                    repository.appendScheduledMessage(it, generation, due)
                },
            )

            assertEquals(listOf(scheduled.deliveredMessageId), repository.getRecentMessages("chat-a", 10).map { it.id })
            assertEquals(1, repository.getSessionById("chat-a")?.messageCount)
            assertTrue(repository.getRecentMessages("chat-b", 10).isEmpty())
            assertTrue(manager.pendingMessagesFlow.first().isEmpty())
        } finally {
            database.close()
            MessageFtsRuntime.useFts5 = oldFts
        }
    }
}
