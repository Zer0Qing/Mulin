package io.zer0.muse.data.session

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentbot.BotBindingEntity
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class AssistantHomeUnreadRepositoryTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun failedFolderAndCancelledImportLeaveNoWorkspaceSeeds() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val bindings = io.zer0.muse.workspace.WorkspaceSessionBindingStore(context)
        val before = bindings.backupSnapshot()
        val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
        try {
            val sessions = SessionRepository(
                db.sessionDao(), db.messageDao(), db, context, MessageImageStore(temporary.newFolder()),
            )
            val missing = runCatching { sessions.createSession(folderId = "missing-folder", awaitingWorkspaceFile = true) }
            assertTrue(missing.exceptionOrNull() is IllegalArgumentException)
            assertEquals(before, bindings.backupSnapshot())
            val cancelled = runCatching {
                sessions.importConversations<Unit> {
                    sessions.createSession(awaitingWorkspaceFile = true)
                    throw kotlinx.coroutines.CancellationException("cancelled import")
                }
            }
            assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
            assertEquals(before, bindings.backupSnapshot())
            assertEquals(0, db.sessionDao().count())
        } finally {
            db.close()
        }
    }

    @Test fun readAndVisibilitySurviveReopenWithoutClearingOtherAssistantOrCountingOutsideSources() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val folder = temporary.newFolder()
        fun open() = Room.databaseBuilder(context, MuseDb::class.java, File(folder, "fixture.db").absolutePath)
            .allowMainThreadQueries().build()
        fun repository(db: MuseDb) = SessionRepository(
            db.sessionDao(), db.messageDao(), db, context, MessageImageStore(folder),
        )
        val first = AssistantEntity(id = "home-a", name = "A", createdAt = 100)
        val second = AssistantEntity(id = "home-b", name = "B", createdAt = 100)
        val aId = "legacy:home-a/reply"
        val bId = UUID.randomUUID().toString()
        val generation = ProcessWriteGate.generation

        val firstDb = open()
        try {
            val sessions = repository(firstDb)
            for (assistant in listOf(first, second)) {
                firstDb.assistantDao().upsert(assistant)
                val sessionId = "${assistant.id}-chat"
                firstDb.sessionDao().insert(SessionEntity(sessionId, "fixture", 100, 100, assistantId = assistant.id, isAgentSession = true))
                firstDb.botBindingDao().upsert(BotBindingEntity(assistant.id, assistant.id, sessionId))
            }
            firstDb.messageDao().upsert(MessageEntity("history", "home-a-chat", "ASSISTANT", "old", createdAt = 100, seq = 1))
            assertEquals(emptySet<String>(), sessions.observeHomeAssistantUnread().first())
            val arrival = System.currentTimeMillis() + 1000
            firstDb.messageDao().upsert(MessageEntity(
                aId, "home-a-chat", "ASSISTANT", "", createdAt = arrival, seq = 2,
                imageBase64Json = """["file:///fixture-does-not-exist.bin"]""",
            ))
            val occupied = UUID.nameUUIDFromBytes("saved:0:$aId".encodeToByteArray()).toString()
            firstDb.messageDao().upsert(MessageEntity(occupied, "home-b-chat", "USER", "another room", createdAt = arrival, seq = 2))
            val displayA = firstDb.messageDao().projectMessageId(aId).toString()
            assertTrue(occupied != displayA)
            firstDb.messageDao().upsert(MessageEntity(bId, "home-b-chat", "ASSISTANT", "new B", createdAt = arrival, seq = 1))
            firstDb.messageDao().upsert(MessageEntity("retired", "home-a-chat", "ASSISTANT", "hidden", createdAt = arrival, seq = 3, superseded = true))
            val settings = AssistantRepository(firstDb.assistantDao(), context)
            assertTrue(settings.saveHomeVisibility(first.openingOwner, false, generation))
            assertEquals(setOf(first.id, second.id), sessions.observeHomeAssistantUnread().first())

            sessions.markHomeAssistantRead(first.id, "home-b-chat", bId, 1, 0, generation, first.createdAt) { true }
            sessions.markHomeAssistantRead(first.id, "home-a-chat", occupied, 2, 0, generation, first.createdAt) { true }
            sessions.markHomeAssistantRead(first.id, "home-a-chat", displayA, 1, 0, generation, first.createdAt) { true }
            sessions.markHomeAssistantRead(first.id, "home-a-chat", displayA, 2, 0, generation, first.createdAt + 1) { true }
            assertEquals(setOf(first.id, second.id), sessions.observeHomeAssistantUnread().first())
            var visibilityChecks = 0
            sessions.markHomeAssistantRead(first.id, "home-a-chat", displayA, 2, 0, generation, first.createdAt) {
                ++visibilityChecks < 2
            }
            assertEquals(setOf(first.id, second.id), sessions.observeHomeAssistantUnread().first())
            visibilityChecks = 0
            val interrupted = runCatching {
                sessions.markHomeAssistantRead(first.id, "home-a-chat", displayA, 2, 0, generation, first.createdAt) {
                    ++visibilityChecks < 3
                }
            }
            assertTrue(interrupted.isFailure)
            assertEquals(setOf(first.id, second.id), sessions.observeHomeAssistantUnread().first())
            sessions.markHomeAssistantRead(first.id, "home-a-chat", displayA, 2, 0, generation, first.createdAt) { true }
            assertEquals(aId, firstDb.sessionDao().getById("home-a-chat")?.lastReadMessageId)
            assertEquals(setOf(second.id), sessions.observeHomeAssistantUnread().first())
        } finally {
            firstDb.close()
        }

        val reopened = open()
        try {
            val sessions = repository(reopened)
            val settings = AssistantRepository(reopened.assistantDao(), context)
            assertEquals(mapOf(first.openingOwner to false), settings.observeHomeVisibility(listOf(first.openingOwner, second.openingOwner)).first())
            assertEquals(setOf(second.id), sessions.observeHomeAssistantUnread().first())
            assertTrue(settings.saveHomeVisibility(first.openingOwner, true, generation))
            assertEquals(setOf(second.id), sessions.observeHomeAssistantUnread().first())
            reopened.assistantDao().setEnabled(second.id, false)
            assertEquals(emptySet<String>(), sessions.observeHomeAssistantUnread().first())
            reopened.assistantDao().setEnabled(second.id, true)
            assertEquals(setOf(second.id), sessions.observeHomeAssistantUnread().first())
        } finally {
            reopened.close()
        }
    }
}
