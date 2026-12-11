package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.ui.chat.PendingDocument
import io.zer0.muse.ui.chat.PendingMessage
import io.zer0.muse.ui.chat.toPendingComposerMessage
import io.zer0.muse.ui.chat.toStoredQueueEntry
import java.util.Base64
import kotlinx.coroutines.runBlocking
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
class ComposerQueuePersistenceTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private suspend fun withDatabase(databasePath: String, check: suspend (MuseDb) -> Unit) {
        val database = Room.databaseBuilder(context, MuseDb::class.java, databasePath)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        try {
            check(database)
        } finally {
            database.close()
        }
    }

    private fun repository(database: MuseDb) = SessionRepository(
        database.sessionDao(), database.messageDao(), database, context, MessageImageStore(folder.root.resolve("images")),
    )

    @Test
    fun queuedAttachmentsAndReplySurviveReopeningWithoutSending() = runBlocking {
        val path = folder.root.resolve("reopen.db").absolutePath
        val generation = ProcessWriteGate.generation
        val image = Base64.getEncoder().encodeToString(ByteArray(2_500) { it.toByte() })
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Source")
        val document = PendingDocument("notes.txt", "Notes", 5, workspacePath = "attachments/notes.txt", persistWithDraft = true)
        val queued = PendingMessage("Follow up", listOf(image), "draft-chat", reply, "Quote", listOf(document))
        withDatabase(path) { database ->
            database.sessionDao().insert(SessionEntity("draft-chat", "Draft chat", 1, 1))
            database.sessionDao().insert(SessionEntity("other-chat", "Other chat", 1, 1))
            val repository = repository(database)
            repository.saveInputDraft("draft-chat", "Original draft")
            repository.saveComposerQueueChange(
                "draft-chat", generation, emptyList(), queued.toStoredQueueEntry(repository), "",
            )
            repository.saveInputDraft("draft-chat", "New draft")
        }
        withDatabase(path) { database ->
            val repository = repository(database)
            assertTrue(repository.getPendingOutbox().isEmpty())
            assertTrue(repository.getComposerQueue("other-chat").isEmpty())
            assertEquals("New draft", repository.readComposerDraft("draft-chat"))
            val row = repository.getComposerQueue("draft-chat").single()
            val restored = row.toPendingComposerMessage(repository, generation)
            assertEquals(queued.id, restored.id)
            assertEquals(listOf(image), restored.images)
            assertEquals(listOf(document), restored.documents)
            assertEquals(reply.id, restored.replySource?.id)
            assertEquals("Quote", restored.replyOverride)
            assertFalse(restored.autoSteer)
        }
    }

    @Test
    fun onlyOnePathCanClaimAQueuedMessageAndFailureCanReturnIt() = runBlocking {
        val oldFts = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        try {
            withDatabase(folder.root.resolve("handoff.db").absolutePath) { database ->
                database.sessionDao().insert(SessionEntity("chat", "Chat", 1, 1))
                val repository = repository(database)
                val generation = ProcessWriteGate.generation
                val queued = PendingMessage("Follow up", sessionId = "chat")
                val row = queued.toStoredQueueEntry(repository)
                repository.saveComposerQueueChange("chat", generation, emptyList(), row, "")
                repository.saveInputDraft("chat", "Keep editing")
                val accepted = row.copy(id = "submitted", queueOrder = null, assistantMessageId = "reply", payloadJson = null)

                repository.acceptOutbox(accepted, generation, fromQueue = true)
                assertTrue(repository.getComposerQueue("chat").isEmpty())
                assertTrue(runCatching { repository.acceptOutbox(accepted.copy(id = "duplicate"), generation, fromQueue = true) }.isFailure)
                assertEquals(listOf(accepted), repository.getPendingOutbox("chat"))
                assertTrue(repository.returnOutboxToQueue(row, accepted.id, generation))
                assertTrue(repository.getPendingOutbox("chat").isEmpty())
                assertEquals(listOf(row), repository.getComposerQueue("chat"))

                val message = UIMessage(id = queued.id, role = MessageRole.USER, content = queued.text)
                assertEquals(listOf(message), repository.appendQueuedMessages("chat", listOf(message), generation))
                assertTrue(repository.appendQueuedMessages("chat", listOf(message), generation).isEmpty())
                assertEquals(listOf(queued.id), repository.getRecentMessages("chat", 10).map { it.id })
                assertEquals("Keep editing", repository.readComposerDraft("chat"))
            }
        } finally {
            MessageFtsRuntime.useFts5 = oldFts
        }
    }
}
