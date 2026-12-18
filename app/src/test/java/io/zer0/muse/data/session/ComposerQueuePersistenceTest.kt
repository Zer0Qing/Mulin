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
import io.zer0.muse.ui.chat.SavedTextBubble
import io.zer0.muse.ui.chat.asUserBubbleParts
import io.zer0.muse.ui.chat.assembleQueuedChatTurn
import io.zer0.muse.ui.chat.outgoingBody
import io.zer0.muse.ui.chat.sentUserBubbles
import io.zer0.muse.ui.chat.toPendingComposerMessage
import io.zer0.muse.ui.chat.toStoredQueueEntry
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
import java.util.Base64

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
        database.sessionDao(),
        database.messageDao(),
        database,
        context,
        MessageImageStore(folder.root.resolve("images")),
    )

    @Test
    fun agentTextClaimAndInputEventCommitTogetherWithoutAffectingTheEditor() = runBlocking {
        val path = folder.root.resolve("agent-text.db").absolutePath
        val generation = ProcessWriteGate.generation
        val drafts = listOf(SavedTextBubble("First"), SavedTextBubble("Second"))
        val sent = UIMessage(role = MessageRole.USER, content = drafts.outgoingBody(), userBubbles = drafts.asUserBubbleParts())
        val oldFts = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        try {
            withDatabase(path) { database ->
                val sessions = repository(database)
                database.sessionDao().insert(SessionEntity("A", "Agent A", 1, 1, assistantId = "bot-a", isAgentSession = true))
                database.sessionDao().insert(SessionEntity("B", "Agent B", 1, 1, assistantId = "bot-b", isAgentSession = true))
                sessions.saveInputDraft("A", "Initial editor")
                assertFalse(sessions.saveAgentTextDrafts("A", "bot-a", generation, emptyList(), drafts, "stale editor"))
                assertTrue(sessions.saveAgentTextDrafts("A", "bot-a", generation, emptyList(), drafts, "Initial editor"))
                assertEquals("", sessions.readComposerDraft("A"))
                assertTrue(sessions.getComposerQueue("A").isEmpty())
                assertTrue(sessions.getPendingOutbox("A").isEmpty())
            }
            withDatabase(path) { database ->
                val sessions = repository(database)
                val claim = AgentTextDraftClaim("bot-a", generation, drafts)
                assertEquals(drafts, sessions.readAgentTextDrafts("A"))
                assertTrue(sessions.readAgentTextDrafts("B").isEmpty())
                sessions.saveInputDraft("A", "Separate editor")
                assertEquals(null, sessions.commitAgentInput("B", sent, null, claim) { error("Wrong session") })
                assertTrue(
                    runCatching {
                        sessions.commitAgentInput("A", sent, null, claim) { error("Event write failed") }
                    }.isFailure,
                )
                assertEquals(drafts, sessions.readAgentTextDrafts("A"))
                assertFalse(sessions.messageExists("A", sent.id.toString()))
                var accepted = 0
                assertEquals(emptySet<String>(), sessions.commitAgentInput("A", sent, null, claim) { accepted++ })
                assertEquals(null, sessions.commitAgentInput("A", sent.copy(id = kotlin.uuid.Uuid.random()), null, claim) { accepted++ })
                assertEquals(1, accepted)
                assertEquals("Separate editor", sessions.readComposerDraft("A"))
                assertEquals(drafts.map { it.text }, sessions.getRecentMessages("A", 10).single().userBubbles.map { it.content })
                assertTrue(sessions.readAgentTextDrafts("A").isEmpty())
            }
        } finally {
            MessageFtsRuntime.useFts5 = oldFts
        }
    }

    @Test
    fun outboxCopyChecksEmptyAtCommitAndPersistsWithoutSending() = runBlocking {
        val path = folder.root.resolve("outbox-copy.db").absolutePath
        val generation = ProcessWriteGate.generation
        withDatabase(path) { database ->
            val sessions = repository(database)
            database.sessionDao().insert(SessionEntity("A", "Copy", 1, 1))
            val conflict = runCatching {
                sessions.saveOutboxCopyIfEmpty("A", generation, emptyList(), { true }) {
                    runBlocking { sessions.saveInputDraft("A", "newer") }
                    "copy"
                }
            }
            assertTrue(conflict.exceptionOrNull() is IllegalStateException)
            assertEquals("newer", sessions.readComposerDraft("A"))
            sessions.saveInputDraft("A", "")
            sessions.saveOutboxCopyIfEmpty("A", generation, emptyList(), { true }) { "copy" }
        }
        withDatabase(path) { database ->
            val sessions = repository(database)
            assertEquals("copy", sessions.readComposerDraft("A"))
            assertTrue(sessions.getPendingOutbox("A").isEmpty())
            assertTrue(sessions.getRecentMessages("A", 10).isEmpty())
        }
    }

    @Test
    fun drawingConsumesOnlyTheSubmittedRevisionAndReopensWithItsReply() = runBlocking {
        val path = folder.root.resolve("drawing.db").absolutePath
        val generation = ProcessWriteGate.generation
        val user = UIMessage(role = MessageRole.USER, content = "draw")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "image", parentGroupId = user.id.toString())
        val oldFts = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        try {
            withDatabase(path) { database ->
                val repository = repository(database)
                database.sessionDao().insert(SessionEntity("A", "Drawing", 1, 1))
                database.sessionDao().insert(SessionEntity("B", "Other", 1, 1))
                assertTrue(
                    runCatching {
                        repository.saveComposerDraft("missing", listOf("copy")) { "invalid" }
                    }.isFailure,
                )
                repository.saveInputDraft("A", "submitted")
                repository.submitDrawing("A", user, "submitted", generation)
                assertEquals("", repository.readComposerDraft("A"))
                repository.saveInputDraft("B", "newer")
                repository.submitDrawing("B", UIMessage(role = MessageRole.USER, content = "old"), "older", generation)
                repository.saveDrawingReply("A", user.id.toString(), reply, generation)
                assertTrue(runCatching { repository.saveDrawingReply("B", user.id.toString(), reply, generation) }.isFailure)
            }
            withDatabase(path) { database ->
                val repository = repository(database)
                assertEquals("", repository.readComposerDraft("A"))
                assertEquals("newer", repository.readComposerDraft("B"))
                assertTrue(repository.messageExists("A", user.id.toString()))
                assertTrue(repository.messageExists("A", reply.id.toString()))
                assertFalse(repository.messageExists("B", reply.id.toString()))
            }
        } finally {
            MessageFtsRuntime.useFts5 = oldFts
        }
    }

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
                "draft-chat",
                generation,
                emptyList(),
                queued.toStoredQueueEntry(repository),
                "",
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

    @Test
    fun groupClaimRollsBackAsAUnitAndReopensWithOrderedMediaAndQuotes() = runBlocking {
        val path = folder.root.resolve("group.db").absolutePath
        val generation = ProcessWriteGate.generation
        val imageOne = Base64.getEncoder().encodeToString(ByteArray(2_500) { 1 })
        val imageTwo = Base64.getEncoder().encodeToString(ByteArray(2_500) { 2 })
        val imageThree = Base64.getEncoder().encodeToString(ByteArray(2_500) { 3 })
        val source = UIMessage(role = MessageRole.ASSISTANT, content = "Original quote")
        val document = PendingDocument("second.txt", "Second attachment", 17, persistWithDraft = true)
        val first = PendingMessage("First", listOf(imageOne, imageTwo), "chat", autoSteer = false)
        val second = PendingMessage(
            "Second",
            listOf(imageThree),
            "chat",
            source,
            "Excerpt",
            listOf(document),
            autoSteer = false,
        )
        val other = PendingMessage("Different chat", sessionId = "other", autoSteer = false)
        val turn = assembleQueuedChatTurn(listOf(first, second))
        val user = UIMessage(
            id = first.id,
            role = MessageRole.USER,
            content = turn.text,
            imageBase64List = turn.images,
            attachments = turn.attachments,
            userBubbles = turn.bubbles,
        )
        val oldFts = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        try {
            withDatabase(path) { database ->
                val repository = repository(database)
                database.sessionDao().insert(SessionEntity("chat", "Chat", 1, 1))
                database.sessionDao().insert(SessionEntity("other", "Other", 1, 1))
                val rows = listOf(first, second).map { it.toStoredQueueEntry(repository) }
                val foreign = other.toStoredQueueEntry(repository)
                repository.saveComposerQueueChange("chat", generation, emptyList(), draft = "", queued = rows)
                repository.saveComposerQueueChange("other", generation, emptyList(), foreign, "")
                repository.saveInputDraft("chat", "Unconfirmed input")
                val submitted = rows.first().copy(id = "one-submission", assistantMessageId = "reply", queueOrder = null)
                val ids = rows.map { it.id }
                assertTrue(
                    runCatching {
                        repository.acceptOutbox(submitted, generation, queuedIds = listOf(ids.first(), foreign.id))
                    }.isFailure,
                )
                assertEquals(rows, repository.getComposerQueue("chat"))
                assertTrue(repository.getPendingOutbox().isEmpty())

                repository.acceptOutbox(submitted, generation, queuedIds = ids)
                assertEquals(listOf(submitted), repository.getPendingOutbox("chat"))
                assertTrue(repository.getComposerQueue("chat").isEmpty())
                assertTrue(repository.returnOutboxToQueue(rows, submitted.id, generation))
                assertEquals(rows, repository.getComposerQueue("chat"))
                repository.acceptOutbox(submitted, generation, queuedIds = ids)
                assertTrue(
                    runCatching {
                        repository.acceptOutbox(submitted.copy(id = "duplicate"), generation, queuedIds = ids)
                    }.isFailure,
                )
                assertEquals(user, repository.applyOutboxUserMessage(submitted.id, "chat", user, generation))
                repository.settleStoppedOutbox(submitted.id, "chat", user, generation)
            }
            withDatabase(path) { database ->
                val repository = repository(database)
                assertTrue(repository.getPendingOutbox().isEmpty())
                assertTrue(repository.getComposerQueue("chat").isEmpty())
                assertEquals(listOf(other.id.toString()), repository.getComposerQueue("other").map { it.id })
                assertEquals("Unconfirmed input", repository.readComposerDraft("chat"))
                val stored = repository.getRecentMessages("chat", 10).single()
                val bubbles = stored.sentUserBubbles()
                assertEquals(first.id, stored.id)
                assertEquals("First", bubbles.first().body)
                assertEquals(listOf(imageOne, imageTwo), bubbles.first().images)
                assertTrue(bubbles.first().attachments.isEmpty())
                assertEquals(listOf(imageThree), bubbles.last().images)
                assertEquals(listOf(document.name), bubbles.last().attachments.map { it.name })
                assertEquals(source.id.toString(), bubbles.last().replyToMessageId)
                assertEquals("Excerpt", bubbles.last().quote)
            }
        } finally {
            MessageFtsRuntime.useFts5 = oldFts
        }
    }
}
