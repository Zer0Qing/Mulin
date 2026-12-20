package io.zer0.muse.data.session

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.ui.chat.ChatInputDraft
import io.zer0.muse.ui.chat.ChatEndRequest
import io.zer0.muse.ui.chat.ChatLiveReply
import io.zer0.muse.ui.chat.ChatOutboxPayload
import io.zer0.muse.ui.chat.ChatStreamState
import io.zer0.muse.ui.chat.PendingDocument
import io.zer0.muse.ui.chat.RestartRecoveryDecision
import io.zer0.muse.ui.chat.latestActionableAssistantReply
import io.zer0.muse.ui.chat.recoveryDecision
import io.zer0.muse.ui.chat.restartRecoveryTarget
import io.zer0.muse.ui.common.chat.ConversationProgress
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encodeToString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64
import java.util.UUID
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SessionRepositoryImageCleanupTest {
    private lateinit var context: Context
    private lateinit var database: MuseDb
    private lateinit var imageStore: MessageImageStore
    private lateinit var imageDirectory: File
    private lateinit var repository: SessionRepository
    private var previousFtsMode: Boolean = false

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        previousFtsMode = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        database = openDatabase()
        imageDirectory = File(context.cacheDir, "session-repository-images-${UUID.randomUUID()}")
        imageStore = MessageImageStore(imageDirectory)
        repository = makeRepository(database)
    }

    private fun openDatabase(name: String? = null): MuseDb =
        (if (name == null) Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
        else Room.databaseBuilder(context, MuseDb::class.java, name))
            .addCallback(
                object : RoomDatabase.Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                    }

                    override fun onOpen(db: SupportSQLiteDatabase) {
                        db.setForeignKeyConstraintsEnabled(true)
                    }
                },
            )
            .build()

    private fun shortDatabaseFile(label: String): File {
        val directory = File("build/tmp/chat152").apply {
            check(isDirectory || mkdirs()) { "Cannot create short Room test directory" }
        }
        return File(directory, "$label-${UUID.randomUUID().toString().take(8)}.db")
    }

    private suspend fun withDatabase(name: String, block: suspend (MuseDb) -> Unit) {
        val db = openDatabase(name)
        try {
            block(db)
        } finally {
            db.close()
        }
    }

    private fun makeRepository(database: MuseDb) =
        SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = imageStore,
        )

    @After
    fun tearDown() {
        database.close()
        imageDirectory.deleteRecursively()
        MessageFtsRuntime.useFts5 = previousFtsMode
    }

    @Test
    fun detectsCheckpointForOutboxUserMessageToPreventDuplicateRecovery() = runTest {
        val now = System.currentTimeMillis()
        val userMessageId = UUID.randomUUID().toString()
        database.sessionDao().insert(SessionEntity(id = sessionId, title = "checkpoint lookup", createdAt = now, updatedAt = now))
        database.generationCheckpointDao().upsert(
            GenerationCheckpointEntity(
                assistantMessageId = UUID.randomUUID().toString(),
                sessionId = sessionId,
                userMessageId = userMessageId,
                content = "partial",
                createdAt = now,
                updatedAt = now,
            ),
        )

        assertTrue(repository.hasGenerationCheckpointForUserMessage(userMessageId))
        assertFalse(repository.hasGenerationCheckpointForUserMessage(UUID.randomUUID().toString()))
    }

    @Test
    fun coldStartUsesOnlyAnOwnedUnfinishedReplyAndNeverCreatesAnotherOutbox() = runTest {
        database.sessionDao().insert(SessionEntity(sessionId, "Restore", 1, 1))
        val question = UIMessage(role = MessageRole.USER, content = "Q", createdAt = 2)
        repository.appendMessage(sessionId, question)
        val reply = UIMessage(
            role = MessageRole.ASSISTANT, content = "body", reasoning = "process", favorite = true,
            createdAt = 3, parentGroupId = question.id.toString(),
        )
        repository.upsertMessage(sessionId, reply, skipFts = true)
        val id = reply.id.toString()
        repository.upsertGenerationCheckpoint(
            sessionId, question.id.toString(), id, ChatCheckpointBody("default", "space", reply.content, "run").encode(sessionId, question.id.toString(), id, 3), 3,
            pendingToolCallId = "pending",
        )
        repository.recoverInterruptedGenerations { it == sessionId }
        assertEquals(reply.content, repository.getMessageById(id)?.content)
        repeat(2) { repository.recoverInterruptedGenerations() }
        val saved = requireNotNull(repository.getMessageById(id))
        val interruption = requireNotNull(MessageMarkers.restartInterruption(saved.reasoningReceiptJson))
        assertTrue(interruption.uncertainTool)
        assertEquals("pending", interruption.pendingCallId)
        assertEquals("space", interruption.spaceId)
        assertEquals("default", interruption.assistantId)
        assertEquals(question.id.toString(), interruption.questionId)
        assertEquals("run", interruption.generationId)
        assertEquals(reply.content, saved.content)
        assertEquals("process", saved.reasoning)
        assertTrue(saved.favorite)
        assertTrue(repository.getPendingOutbox(sessionId).isEmpty())
        assertTrue(database.generationCheckpointDao().getBySession(sessionId).isEmpty())
    }

    @Test
    fun coldStartPreservesTheOwningGenerationAcrossDiskReopen() = runTest {
        val file = shortDatabaseFile("restart")
        val name = file.absolutePath
        val question = UIMessage(role = MessageRole.USER, content = "Q", createdAt = 2)
        val questionId = question.id.toString()
        val replyId = Uuid.random().toString()
        val body = ChatCheckpointBody("default", "space", "Saved body", "original")
        val citation = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            citationUrls = listOf("https://example.invalid/source"),
            favorite = true,
            parentGroupId = questionId,
        )
        try {
            withDatabase(name) { db ->
                db.sessionDao().insert(SessionEntity(sessionId, "Restore", 1, 1))
                val writer = makeRepository(db)
                writer.appendMessage(sessionId, question)
                writer.upsertGenerationCheckpoint(sessionId, questionId, replyId, body.encode(sessionId, questionId, replyId, 3), 3)
            }
            withDatabase(name) { db ->
                val restored = makeRepository(db)
                restored.recoverInterruptedGenerations()
                assertTrue(db.generationCheckpointDao().getBySession(sessionId).isEmpty())
                restored.appendMessage(sessionId, citation)
            }
            withDatabase(name) { db ->
                val reader = makeRepository(db)
                val saved = requireNotNull(reader.getMessageAsUiMessage(sessionId, replyId))
                val reference = requireNotNull(reader.getMessageAsUiMessage(sessionId, citation.id.toString()))
                assertEquals(citation.citationUrls, reference.citationUrls)
                assertTrue(reference.favorite)
                val target = requireNotNull(restartRecoveryTarget(listOf(question, saved, reference)))
                assertEquals(saved.id, target.reply.id)
                assertEquals(body.body, saved.content)
                assertEquals(body.generationId, target.interruption.generationId)
                assertEquals(RestartRecoveryDecision.Continue(null), target.recoveryDecision(emptyList()))
            }
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test
    fun reopenedOrdinaryReplyRetainsItsContinuationBehindACitation() = runTest {
        val file = shortDatabaseFile("continue")
        val question = UIMessage(role = MessageRole.USER, content = "Question", createdAt = 2)
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "Partial" + MessageMarkers.truncatedSuffix,
            createdAt = 3,
            parentGroupId = question.id.toString(),
        )
        val reference = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            citationUrls = listOf("https://example.invalid/source"),
            createdAt = 4,
            parentGroupId = question.id.toString(),
        )
        try {
            withDatabase(file.absolutePath) { db ->
                db.sessionDao().insert(SessionEntity(sessionId, "Continue", 1, 1))
                val writer = makeRepository(db)
                listOf(question, reply, reference).forEach { writer.appendMessage(sessionId, it) }
            }
            withDatabase(file.absolutePath) { db ->
                val reader = makeRepository(db)
                reader.recoverInterruptedGenerations()
                val messages = listOf(question, reply, reference).map {
                    requireNotNull(reader.getMessageAsUiMessage(sessionId, it.id.toString()))
                }
                val target = latestActionableAssistantReply(messages, io.zer0.muse.data.ChatPreferences())
                assertEquals(reply.id, target?.id)
                assertEquals("Partial", target?.content?.let(MessageMarkers::continuationPrefix))
                assertNull(restartRecoveryTarget(messages))
            }
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test
    fun interjectionReopensWithPreviousProgressFlushedTextAndPendingTailOnceEach() = runTest {
        val file = shortDatabaseFile("interject")
        val name = file.absolutePath
        val question = UIMessage(role = MessageRole.USER, content = "Help me compare two files")
        val questionId = question.id.toString()
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "", parentGroupId = questionId)
        val replyId = reply.id.toString()
        val receipt = MessageMarkers.markRestartInterrupted(null, true, "old-call")
        val progress = ConversationProgress(true, question.content)
        val previous = "First verified finding."
        val flushed = "Second result"
        val tail = " received."
        progress.rememberToolBody(previous)
        val live = ChatLiveReply("current", 0, question.id, reply, ChatStreamState(isStreaming = true))
        live.publish(reply.id, progress.present(flushed, streaming = true))
        assertTrue(live.requestEnd("current", ChatEndRequest.INTERJECT))
        val snapshot = progress.snapshotForPersistence(flushed + tail + MessageMarkers.interruptedSuffix)
        val saved = live.settledPartial(reply.copy(content = snapshot, reasoningReceiptJson = receipt))
        val waitingId = Uuid.random()
        val waitingOnly = live.settledPartial(
            reply.copy(id = waitingId, content = MessageMarkers.INTERRUPTED, reasoningReceiptJson = receipt),
        )
        assertNull(waitingOnly)
        val failedTool = UIMessage(
            role = MessageRole.ASSISTANT,
            content = "",
            parentGroupId = questionId,
            parentMessageId = replyId,
            toolCallInfo = ToolCallInfo("fixture_tool", "{}", "Failed fixture result", false),
        )
        try {
            withDatabase(name) { db ->
                db.sessionDao().insert(SessionEntity(sessionId, "Interject", 1, 1))
                val writer = makeRepository(db)
                writer.appendMessage(sessionId, question)
                writer.appendMessage(sessionId, failedTool)
                for ((id, partial) in listOf(reply.id to saved, waitingId to waitingOnly)) {
                    val checkpoint = ChatCheckpointBody("default", "space", "", "current")
                    writer.upsertGenerationCheckpoint(sessionId, questionId, id.toString(), checkpoint.encode(sessionId, questionId, id.toString(), 3), 3)
                    writer.finishChatStream(sessionId, partial, id.toString(), 3, ProcessWriteGate.generation, "current", endRequested = true)
                }
            }
            withDatabase(name) { db ->
                val reader = makeRepository(db)
                reader.recoverInterruptedGenerations()
                val reopened = requireNotNull(reader.getMessageAsUiMessage(sessionId, replyId))
                assertEquals("$previous\n\n$flushed$tail", reopened.content)
                assertNull(MessageMarkers.restartInterruption(reopened.reasoningReceiptJson))
                assertNull(reader.getMessageAsUiMessage(sessionId, waitingId.toString()))
                val receiptAfterReopen = reader.getMessageAsUiMessage(sessionId, failedTool.id.toString())
                assertEquals(failedTool.toolCallInfo, receiptAfterReopen?.toolCallInfo)
                assertEquals(replyId, receiptAfterReopen?.parentMessageId)
            }
        } finally {
            SQLiteDatabase.deleteDatabase(file)
        }
    }

    @Test
    fun coldStartDistinguishesOwnedEmptyReplyFromLegacyUnansweredQuestion() = runTest {
        database.sessionDao().insert(SessionEntity(sessionId, "Restore", 1, 1))
        val question = UIMessage(role = MessageRole.USER, content = "Q", createdAt = 2)
        repository.appendMessage(sessionId, question)
        val id = Uuid.random().toString()
        repository.upsertGenerationCheckpoint(sessionId, question.id.toString(), id, ChatCheckpointBody("default", "space", "", "run").encode(sessionId, question.id.toString(), id, 3), 3)
        repeat(2) { repository.recoverInterruptedGenerations() }
        val saved = requireNotNull(repository.getMessageById(id))
        assertEquals("", saved.content)
        assertEquals("space", MessageMarkers.restartInterruption(saved.reasoningReceiptJson)?.spaceId)
        assertEquals(question.id.toString(), saved.parentGroupId)
        assertTrue(repository.getPendingOutbox(sessionId).isEmpty())
    }

    @Test
    fun onlyChatViewModelOwnedAssistantCheckpointsGetRestartMetadata() = runTest {
        for (owner in listOf("chat", "bot", "external", "mismatch")) {
            val room = SessionEntity(owner, owner, 1, 1, isAgentSession = true, externalA2aSession = owner == "external")
            database.sessionDao().insert(room)
            val question = UIMessage(role = MessageRole.USER, content = "Q", createdAt = 2)
            repository.appendMessage(owner, question)
            val id = Uuid.random().toString()
            val questionId = question.id.toString()
            val checkpoint = if (owner == "bot") "bot fragment" else {
                ChatCheckpointBody(
                    if (owner == "mismatch") "other" else room.assistantId, "original", "fragment", "run", agentSession = true,
                ).encode(owner, questionId, id, 3)
            }
            repository.upsertGenerationCheckpoint(owner, questionId, id, checkpoint, 3)
            repository.recoverInterruptedGenerations()
            val saved = repository.getMessageById(id)
            assertEquals(owner == "chat", MessageMarkers.restartInterruption(saved?.reasoningReceiptJson) != null)
            if (owner == "bot") assertTrue(MessageMarkers.isInterrupted(requireNotNull(saved).content))
            if (owner == "external" || owner == "mismatch") assertNull(saved)
        }
    }

    @Test
    fun rebindAndOldAttemptCannotClaimTheCurrentBranch() = runTest {
        database.sessionDao().insert(SessionEntity(sessionId, "Restore", 1, 1))
        val question = UIMessage(role = MessageRole.USER, content = "version", createdAt = 2, variantGroupId = Uuid.random().toString())
        val questionId = question.id.toString()
        repository.appendMessage(sessionId, question)
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "confirmed", createdAt = 3, parentGroupId = question.variantGroupId)
        val replyId = reply.id.toString()
        repository.upsertMessage(sessionId, reply, skipFts = true)
        val origin = ChatCheckpointBody("default", "space", reply.content, "current")
        repository.upsertGenerationCheckpoint(sessionId, questionId, replyId, origin.encode(sessionId, questionId, replyId, 3), 3)
        val late = runCatching {
            repository.finishChatStream(
                sessionId, reply.copy(content = "stale"), replyId, 3, ProcessWriteGate.generation, "earlier", endRequested = true,
            )
        }
        assertTrue(late.isFailure)
        repository.recoverInterruptedGenerations()
        val row = requireNotNull(repository.getMessageById(replyId))
        assertEquals(question.variantGroupId, row.parentGroupId)
        assertEquals(reply.content, row.content)
        assertEquals(questionId, MessageMarkers.restartInterruption(row.reasoningReceiptJson)?.questionId)
    }

    @Test
    fun interjectionClosesOnlyItsOwnCheckpointAndRetainsProcessWithoutAnInterruption() = runTest {
        database.sessionDao().insert(SessionEntity(sessionId, "Interject", 1, 1))
        for ((index, body) in listOf("body", "", null).withIndex()) {
            val question = UIMessage(role = MessageRole.USER, content = "turn $index")
            repository.appendMessage(sessionId, question)
            val id = Uuid.random()
            val reply = body?.let {
                UIMessage(id = id, role = MessageRole.ASSISTANT, content = it, reasoning = "process", parentGroupId = question.id.toString())
            }
            val startedAt = 10L + index
            repository.upsertGenerationCheckpoint(sessionId, question.id.toString(), id.toString(), "", startedAt)
            repository.finishChatStream(sessionId, reply, id.toString(), startedAt, ProcessWriteGate.generation, "run", endRequested = true)
            repository.finishChatStream(
                sessionId, reply?.copy(content = "late"), id.toString(), startedAt, ProcessWriteGate.generation, "run", endRequested = true,
            )
            repository.recoverInterruptedGenerations()
            val saved = repository.getMessageById(id.toString())
            assertEquals(body, saved?.content)
            assertEquals(reply?.reasoning, saved?.reasoning)
            assertNull(MessageMarkers.continuationPrefix(saved?.content.orEmpty()))
            assertTrue(database.generationCheckpointDao().getBySession(sessionId).isEmpty())
        }
    }

    @Test
    fun checkpointAndOutboxConsumptionCommitAtomically() = runTest {
        val now = System.currentTimeMillis()
        val assistantMessageId = UUID.randomUUID().toString()
        val userMessageId = UUID.randomUUID().toString()
        val outboxId = UUID.randomUUID().toString()
        database.sessionDao().insert(SessionEntity(id = sessionId, title = "checkpoint", createdAt = now, updatedAt = now))
        repository.insertOutbox(
            MessageOutboxEntity(
                id = outboxId,
                sessionId = sessionId,
                text = "hello",
                userMessageId = userMessageId,
                assistantMessageId = assistantMessageId,
                createdAt = now,
            ),
        )

        repository.upsertGenerationCheckpointAndDeleteOutbox(
            sessionId = sessionId,
            userMessageId = userMessageId,
            assistantMessageId = assistantMessageId,
            content = "partial",
            createdAt = now,
            outboxId = outboxId,
        )

        assertTrue(repository.getPendingOutbox(sessionId).isEmpty())
        val checkpoint = database.generationCheckpointDao().getAllPending().single()
        assertEquals(assistantMessageId, checkpoint.assistantMessageId)
        assertEquals("partial", checkpoint.content)
    }

    @Test
    fun checkpointFailureRollsBackOutboxDeletion() = runTest {
        val now = System.currentTimeMillis()
        val outboxId = UUID.randomUUID().toString()
        val userMessageId = UUID.randomUUID().toString()
        val assistantMessageId = UUID.randomUUID().toString()
        database.sessionDao().insert(SessionEntity(id = sessionId, title = "checkpoint rollback", createdAt = now, updatedAt = now))
        repository.insertOutbox(
            MessageOutboxEntity(
                id = outboxId,
                sessionId = sessionId,
                text = "hello",
                userMessageId = userMessageId,
                assistantMessageId = assistantMessageId,
                createdAt = now,
            ),
        )

        val result = runCatching {
            repository.upsertGenerationCheckpointAndDeleteOutbox(
                sessionId = "missing-session",
                userMessageId = userMessageId,
                assistantMessageId = assistantMessageId,
                content = "partial",
                createdAt = now,
                outboxId = outboxId,
            )
        }

        assertTrue(result.isFailure)
        assertEquals(1, repository.getPendingOutbox(sessionId).size)
        assertTrue(database.generationCheckpointDao().getAllPending().isEmpty())
    }

    @Test
    fun outboxAcceptanceClearsOnlyTheSubmittedDraft() = runTest {
        val now = System.currentTimeMillis()
        database.sessionDao().insert(SessionEntity(id = sessionId, title = "draft", createdAt = now, updatedAt = now))
        val submitted = ChatInputDraft("same text").withRevision().encode()
        val next = ChatInputDraft("same text").withRevision().encode()
        val row = MessageOutboxEntity(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            text = "same text",
            userMessageId = UUID.randomUUID().toString(),
            assistantMessageId = UUID.randomUUID().toString(),
            createdAt = now,
        )
        repository.saveInputDraft(sessionId, next)
        repository.acceptOutbox(row, ProcessWriteGate.generation, submitted)
        assertEquals(next, repository.readComposerDraft(sessionId))
        assertEquals(row, repository.getPendingOutbox(sessionId).single())

        val nextRow = row.copy(id = UUID.randomUUID().toString(), userMessageId = UUID.randomUUID().toString())
        repository.acceptOutbox(nextRow, ProcessWriteGate.generation, next)
        assertEquals("", repository.readComposerDraft(sessionId))
        assertEquals(2, repository.getPendingOutbox(sessionId).size)
    }

    @Test
    fun replayReusesTheCommittedUserMessageAndRetainsItsAttachmentsAndQuote() = runTest {
        val now = System.currentTimeMillis()
        database.sessionDao().insert(SessionEntity(id = sessionId, title = "recovery", createdAt = now, updatedAt = now))
        val document = PendingDocument("notes.txt", "File contents", 13, workspacePath = "attachments/notes.txt")
        val attachment = AttachmentRef(name = document.name, workspacePath = document.workspacePath)
        val quote = UUID.randomUUID().toString()
        val message = UIMessage(
            role = MessageRole.USER,
            content = "Read these notes",
            createdAt = now,
            attachments = listOf(attachment),
            replyToMessageId = quote,
        )
        val payload = ChatOutboxPayload(message.attachments, ChatInputDraft("Read these notes", listOf(document)).withRevision())
        val row = MessageOutboxEntity(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            text = message.content,
            userMessageId = message.id.toString(),
            assistantMessageId = UUID.randomUUID().toString(),
            createdAt = now,
            replyToMessageId = quote,
            payloadJson = AppJson.encodeToString(payload),
        )
        val generation = ProcessWriteGate.generation
        repository.acceptOutbox(row, generation)
        val stored = repository.getPendingOutbox(sessionId).single()
        assertEquals(payload, AppJson.decodeFromString<ChatOutboxPayload>(requireNotNull(stored.payloadJson)))
        assertEquals(message, repository.applyOutboxUserMessage(row.id, sessionId, message, generation))

        val incompleteReplay = message.copy(attachments = emptyList(), replyToMessageId = null)
        val replayed = requireNotNull(repository.applyOutboxUserMessage(row.id, sessionId, incompleteReplay, generation))
        assertEquals(listOf(attachment), replayed.attachments)
        assertEquals(quote, replayed.replyToMessageId)
        assertEquals(1, database.messageDao().countBySession(sessionId))

        repository.upsertGenerationCheckpoint(sessionId, row.userMessageId, row.assistantMessageId, "", now)
        assertNull(repository.applyOutboxUserMessage(row.id, sessionId, incompleteReplay, generation))
        assertNull(repository.applyOutboxUserMessage(row.id, sessionId, incompleteReplay, generation))
        assertTrue(repository.getPendingOutbox(sessionId).isEmpty())
        assertEquals(1, database.messageDao().countBySession(sessionId))
    }

    @Test
    fun stoppingAnAcceptedOutboxKeepsTheUserTurnAndClosesItsRecoveryWindow() = runTest {
        val now = System.currentTimeMillis()
        database.sessionDao().insert(SessionEntity(id = sessionId, title = "stop", createdAt = now, updatedAt = now))
        val message = UIMessage(
            role = MessageRole.USER,
            content = "Keep the accepted message",
            attachments = listOf(AttachmentRef(name = "note.txt", workspacePath = "attachments/note.txt")),
            createdAt = now,
        )
        val row = MessageOutboxEntity(
            id = UUID.randomUUID().toString(),
            sessionId = sessionId,
            text = message.content,
            userMessageId = message.id.toString(),
            assistantMessageId = UUID.randomUUID().toString(),
            createdAt = now,
        )
        val generation = ProcessWriteGate.generation
        repository.acceptOutbox(row, generation)
        repository.settleStoppedOutbox(row.id, sessionId, message, generation)
        repository.settleStoppedOutbox(row.id, sessionId, message, generation)

        assertTrue(repository.getPendingOutbox(sessionId).isEmpty())
        assertEquals(1, database.messageDao().countBySession(sessionId))
        assertEquals(message.attachments, repository.getMessageAsUiMessage(row.userMessageId)?.attachments)
        assertNull(repository.getMessageById(row.assistantMessageId))
        assertNull(repository.applyOutboxUserMessage(row.id, sessionId, message, generation))
    }

    @Test
    fun deletingPendingReplyPersistsAcceptedQuestionAndPreventsReplay() = runTest {
        database.sessionDao().insert(SessionEntity(sessionId, "Delete pending reply", 1, 1))
        val attachment = AttachmentRef(name = "note.txt", workspacePath = "attachments/note.txt")
        val user = UIMessage(role = MessageRole.USER, content = "Read the note", attachments = listOf(attachment), createdAt = 5)
        val reply = Uuid.random()
        val quote = Uuid.random().toString()
        val row = MessageOutboxEntity(
            id = Uuid.random().toString(),
            sessionId = sessionId,
            text = user.content,
            userMessageId = user.id.toString(),
            assistantMessageId = reply.toString(),
            createdAt = user.createdAt,
            replyToMessageId = quote,
            payloadJson = AppJson.encodeToString(ChatOutboxPayload(user.attachments)),
        )
        val generation = ProcessWriteGate.generation
        repository.acceptOutbox(row, generation)

        val removed = repository.deleteChatMessages(sessionId, setOf(reply.toString()), false, ConversationTree(), generation)

        assertEquals(setOf(reply), removed)
        val stored = requireNotNull(repository.getMessageAsUiMessage(row.userMessageId))
        assertEquals(user.id, stored.id)
        assertEquals(user.attachments, stored.attachments)
        assertEquals(quote, stored.replyToMessageId)
        assertEquals(user.content, database.sessionDao().getById(sessionId)?.lastMessagePreview)
        assertEquals(1, database.sessionDao().getById(sessionId)?.messageCount)
        assertTrue(repository.getPendingOutbox(sessionId).isEmpty())
        assertNull(repository.applyOutboxUserMessage(row.id, sessionId, user, generation))
    }

    @Test
    fun deletingFromAnEarlierTurnClosesLaterOutboxAndCheckpointButKeepsDraft() = runTest {
        database.sessionDao().insert(SessionEntity(sessionId, "Delete through the queue", 1, 1))
        val user = UIMessage(role = MessageRole.USER, content = "Keep this question", createdAt = 10)
        val target =
            UIMessage(role = MessageRole.ASSISTANT, content = "Delete this reply", createdAt = 11, parentGroupId = user.id.toString())
        repository.appendMessage(sessionId, user)
        repository.appendMessage(sessionId, target)
        val row = MessageOutboxEntity(
            id = Uuid.random().toString(),
            sessionId = sessionId,
            text = "Queued turn",
            userMessageId = Uuid.random().toString(),
            assistantMessageId = Uuid.random().toString(),
            createdAt = 5,
        )
        val checkpointId = Uuid.random()
        val generation = ProcessWriteGate.generation
        repository.acceptOutbox(row, generation)
        database.generationCheckpointDao().upsert(
            GenerationCheckpointEntity(checkpointId.toString(), sessionId, row.userMessageId, "Partial reply", 6, 6),
        )
        val draft = ChatInputDraft("Keep this draft").withRevision().encode()
        repository.saveInputDraft(sessionId, draft)

        val removed = repository.deleteChatMessages(sessionId, setOf(target.id.toString()), true, ConversationTree(), generation)
        repository.recoverInterruptedGenerations()

        assertEquals(setOf(target.id, Uuid.parse(row.userMessageId), Uuid.parse(row.assistantMessageId), checkpointId), removed)
        assertEquals(listOf(user.id.toString()), database.messageDao().getChatMessageAddresses(sessionId).map { it.id })
        assertTrue(repository.getPendingOutbox(sessionId).isEmpty())
        assertTrue(database.generationCheckpointDao().getBySession(sessionId).isEmpty())
        assertEquals(draft, repository.readComposerDraft(sessionId))
        assertEquals(user.content, database.sessionDao().getById(sessionId)?.lastMessagePreview)
    }

    @Test
    fun deletingAQuotedSourceAlsoStripsTheDurableQueueReferenceWithoutDiscardingItsDraft() = runTest {
        database.sessionDao().insert(SessionEntity(sessionId, "Queued quote", 1, 1))
        val source = UIMessage(role = MessageRole.USER, content = "remove me")
        repository.appendMessage(sessionId, source)
        val draft = ChatInputDraft.capture("keep me", emptyList(), source, "quote")
        val id = Uuid.random().toString()
        val entry = MessageOutboxEntity(
            id = id, sessionId = sessionId, text = draft.text, userMessageId = id, assistantMessageId = "",
            createdAt = 1, queueOrder = 1, replyToMessageId = source.id.toString(),
            payloadJson = AppJson.encodeToString(ChatOutboxPayload(composer = draft)),
        )
        val generation = ProcessWriteGate.generation
        repository.saveComposerQueueChange(sessionId, generation, emptyList(), entry, null)
        repository.deleteChatMessages(sessionId, setOf(source.id.toString()), false, ConversationTree(), generation)
        val restored = repository.getComposerQueue(sessionId).single()
        assertNull(restored.replyToMessageId)
        val payload = AppJson.decodeFromString<ChatOutboxPayload>(requireNotNull(restored.payloadJson))
        assertEquals(draft.copy(reply = null), payload.composer)
        assertEquals(entry.queueOrder, restored.queueOrder)
    }

    @Test
    fun clearingHistoryClosesAcceptedSendsButKeepsTheDraftAndUnsentQueue() = runTest {
        database.sessionDao().insert(SessionEntity(sessionId, "Clear history", 1, 1))
        val older = UIMessage(role = MessageRole.USER, content = "Older message", createdAt = 1)
        repository.appendMessage(sessionId, older)
        val id = Uuid.random().toString()
        val accepted = MessageOutboxEntity(
            id = id,
            sessionId = sessionId,
            text = "Accepted",
            userMessageId = Uuid.random().toString(),
            assistantMessageId = Uuid.random().toString(),
            createdAt = 2,
        )
        val queuedId = Uuid.random().toString()
        val queued = accepted.copy(
            id = queuedId,
            text = "Waiting for the user",
            userMessageId = queuedId,
            assistantMessageId = "",
            queueOrder = 1,
        )
        val generation = ProcessWriteGate.generation
        repository.acceptOutbox(accepted, generation)
        repository.saveComposerQueueChange(sessionId, generation, emptyList(), queued, "Unsent draft")

        val removed = repository.deleteChatMessages(
            sessionId,
            emptySet(),
            false,
            ConversationTree(),
            generation,
            allHistory = true,
        )

        assertTrue(older.id in requireNotNull(removed))
        assertEquals(0, database.messageDao().countBySession(sessionId))
        assertTrue(repository.getPendingOutbox(sessionId).isEmpty())
        assertEquals(listOf(queued), repository.getComposerQueue(sessionId))
        assertEquals("Unsent draft", repository.readComposerDraft(sessionId))
    }

    @Test
    fun retryingAppendWithSameMessageIdDoesNotInflateSessionMessageCount() = runTest {
        val now = System.currentTimeMillis()
        database.sessionDao().insert(SessionEntity(id = sessionId, title = "idempotent append", createdAt = now, updatedAt = now))
        val message = io.zer0.ai.core.UIMessage(
            role = io.zer0.ai.core.MessageRole.USER,
            content = "retry me",
            createdAt = now,
        )

        repository.appendMessage(sessionId, message)
        val afterFirst = database.sessionDao().getById(sessionId)!!
        repository.appendMessage(sessionId, message)
        val afterRetry = database.sessionDao().getById(sessionId)!!

        assertEquals(1, afterRetry.messageCount)
        assertEquals(afterFirst.lastMessagePreview, afterRetry.lastMessagePreview)
        assertEquals(afterFirst.updatedAt, afterRetry.updatedAt)
        assertEquals(1, database.messageDao().countBySession(sessionId))
    }

    @Test
    fun hardDeletingSessionRemovesItsMessageImages() = runTest {
        val image = createImageBackedMessage()

        repository.deleteSession(sessionId)

        assertFalse(image.exists())
    }

    @Test
    fun softDeletingSessionRetainsImagesForRestore() = runTest {
        val image = createImageBackedMessage()

        repository.softDeleteSession(sessionId)

        assertTrue(image.exists())
    }

    @Test
    fun purgingExpiredSessionsRemovesTheirMessageImages() = runTest {
        val image = createImageBackedMessage()
        database.sessionDao().softDelete(sessionId, System.currentTimeMillis() - EXPIRED_AGE_MS)

        repository.purgeOldDeletedSessions()

        assertFalse(image.exists())
    }

    @Test
    fun hardDeletingAllSessionsRemovesAllMessageImages() = runTest {
        val first = createImageBackedMessage()
        val second = createImageBackedMessage(newSession = true)

        repository.hardDeleteAllSessions()

        assertFalse(first.exists())
        assertFalse(second.exists())
    }

    private suspend fun createImageBackedMessage(newSession: Boolean = false): File {
        val now = System.currentTimeMillis()
        val currentSessionId = if (newSession) UUID.randomUUID().toString() else sessionId
        database.sessionDao().insert(
            SessionEntity(
                id = currentSessionId,
                title = "image cleanup",
                createdAt = now,
                updatedAt = now,
            ),
        )
        val messageId = UUID.randomUUID().toString()
        val base64 = Base64.getEncoder().encodeToString(ByteArray(2048) { (it % 255).toByte() })
        val imageReference = imageStore.toPersistable(messageId, listOf(base64)).single()
        val image = File(imageReference.removePrefix("file://"))
        database.messageDao().upsert(
            MessageEntity(
                id = messageId,
                sessionId = currentSessionId,
                role = "USER",
                content = "image",
                createdAt = now,
                imageBase64Json = AppJson.encodeToString(
                    ListSerializer(String.serializer()),
                    listOf(imageReference),
                ),
            ),
        )
        assertTrue(image.exists())
        return image
    }

    private val sessionId = UUID.randomUUID().toString()

    private companion object {
        const val EXPIRED_AGE_MS = 8L * 24 * 60 * 60 * 1000
    }
}
