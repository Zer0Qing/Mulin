package io.zer0.muse.data.session

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.CallOutput
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.CallReceiptStatus
import io.zer0.ai.core.CallSpeaker
import io.zer0.ai.core.CallTranscriptTurn
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class LiveCallReceiptPersistenceTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var database: MuseDb
    private lateinit var repository: SessionRepository
    private var previousFtsMode = false

    @Before
    fun open() = runBlocking {
        previousFtsMode = MessageFtsRuntime.useFts5
        MessageFtsRuntime.useFts5 = false
        reopen()
        database.sessionDao().insert(SessionEntity("chat", "Chat", 1, 1, assistantId = "owner"))
        database.sessionDao().insert(SessionEntity("other", "Other", 1, 1, assistantId = "owner"))
    }

    @After
    fun close() {
        database.close()
        MessageFtsRuntime.useFts5 = previousFtsMode
    }

    @Test
    fun oneCallSurvivesDuplicateFinishReopenAndBackupRoundTrip() = runBlocking {
        val turn = UIMessage(role = MessageRole.USER, content = "Earlier text", createdAt = 1)
        repository.appendMessage("chat", turn)
        val receipt = sample()
        val generation = ProcessWriteGate.generation
        val initial = async { repository.appendLiveCallReceipt("chat", "owner", receipt, generation) }
        val retry = async { repository.appendLiveCallReceipt("chat", "owner", receipt, generation) }
        assertEquals(receipt, initial.await()?.callReceipt)
        assertEquals(receipt, retry.await()?.callReceipt)
        assertNull(repository.appendLiveCallReceipt("other", "owner", receipt, generation))

        val row = requireNotNull(repository.getMessageById(receipt.callId.toString()))
        val encoded = AppJson.encodeToString(MessageEntity.serializer(), row)
        assertEquals(row, AppJson.decodeFromString(MessageEntity.serializer(), encoded))
        database.close()
        reopen()

        val messages = repository.readMessagesForExport("chat")
        assertEquals(listOf(turn.id, receipt.callId), messages.map { it.id })
        assertNull(messages.first().callReceipt)
        assertEquals(receipt, messages.last().callReceipt)
        assertTrue(messages.last().content.contains("You: Make a checklist"))
        assertTrue(messages.last().content.contains("Assistant: What should go on it?"))
        assertTrue(repository.getRecentMessages("other", 10).isEmpty())
    }

    @Test
    fun transcriptRemovalRequiresTheSameReceiptAndSurvivesReopen() = runBlocking {
        val generation = ProcessWriteGate.generation
        val receipt = sample().copy(outputs = emptyList(), summary = null)
        val source = requireNotNull(repository.appendLiveCallReceipt("chat", "owner", receipt, generation))
        assertEquals(false, repository.removeCallTranscript("chat", "owner", source.copy(content = "changed"), generation))
        assertEquals(false, repository.removeCallTranscript("other", "owner", source, generation))
        assertTrue(repository.removeCallTranscript("chat", "owner", source, generation))
        assertEquals(false, repository.removeCallTranscript("chat", "owner", source, generation))
        database.close()
        reopen()
        val stored = repository.readMessagesForExport("chat").single()
        assertEquals(receipt.withoutTranscript(), stored.callReceipt)
        assertTrue(stored.content.isEmpty())
        assertTrue(repository.findChatMessageIds("chat", "checklist").isEmpty())
    }

    @Test
    fun rejectsUnconnectedArchivedDeletedWrongAssistantAndPreRestoreCalls() = runBlocking {
        val receipt = sample()
        val generation = ProcessWriteGate.generation
        assertNull(repository.appendLiveCallReceipt("chat", "other-assistant", receipt, generation))
        assertNull(repository.appendLiveCallReceipt("chat", "owner", receipt.copy(startedAt = 0), generation))
        database.sessionDao().insert(SessionEntity("archived", "Archived", 1, 1, assistantId = "owner", archived = true))
        database.sessionDao().insert(SessionEntity("deleted", "Deleted", 1, 1, assistantId = "owner", deletedAt = 9))
        assertNull(repository.appendLiveCallReceipt("archived", "owner", receipt, generation))
        assertNull(repository.appendLiveCallReceipt("deleted", "owner", receipt, generation))

        assertTrue(ProcessWriteGate.begin())
        try {
            assertNull(repository.appendLiveCallReceipt("chat", "owner", receipt, generation))
        } finally {
            ProcessWriteGate.end()
        }
        assertNull(repository.appendLiveCallReceipt("chat", "owner", receipt, generation))
        assertTrue(repository.readMessagesForExport("chat").isEmpty())
    }

    @Test
    fun deletionIsSessionScopedAndRemovesReceiptFromExports() = runBlocking {
        val generation = ProcessWriteGate.generation
        val receipt = sample()
        val id = receipt.callId.toString()
        requireNotNull(repository.appendLiveCallReceipt("chat", "owner", receipt, generation))
        assertNull(repository.deleteMessageFromSession(id, "other", generation))
        assertEquals(listOf(receipt), repository.readMessagesForExport("chat").mapNotNull { it.callReceipt })
        assertEquals(setOf(id), repository.deleteMessageFromSession(id, "chat", generation))
        assertTrue(repository.readMessagesForExport("chat").isEmpty())
    }

    @Test
    fun malformedReceiptFallsBackToStoredText() = runBlocking {
        val receipt = sample()
        val id = receipt.callId.toString()
        requireNotNull(repository.appendLiveCallReceipt("chat", "owner", receipt, ProcessWriteGate.generation))
        val row = requireNotNull(repository.getMessageById(id))
        val malformed = requireNotNull(row.callReceiptJson).replace(id, "invalid-call-id")
        database.messageDao().upsert(row.copy(callReceiptJson = malformed))

        val message = repository.readMessagesForExport("chat").single()
        assertNull(message.callReceipt)
        assertEquals(row.content, message.content)
    }

    private fun reopen() {
        database = Room.databaseBuilder(context, MuseDb::class.java, folder.root.resolve("calls.db").absolutePath)
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        repository = SessionRepository(
            database.sessionDao(), database.messageDao(), database, context, MessageImageStore(folder.root.resolve("images")),
        )
    }

    private fun sample() = CallReceipt(
        callId = Uuid.random(),
        startedAt = 2_000,
        endedAt = 67_000,
        status = CallReceiptStatus.COMPLETED,
        turns = listOf(
            CallTranscriptTurn(CallSpeaker.USER, "Make a checklist"),
            CallTranscriptTurn(CallSpeaker.ASSISTANT, "What should go on it?"),
        ),
        outputs = listOf(CallOutput("saved", "Packing", listOf("Passport"))),
    )
}
