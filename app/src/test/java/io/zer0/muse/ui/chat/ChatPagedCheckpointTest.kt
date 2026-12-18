package io.zer0.muse.ui.chat

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.ConversationContextAuthorization
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.memory.summary.ContextCheckpointEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.devicecontext.DEVICE_CONTEXT_PREFERENCES
import io.zer0.muse.devicecontext.markDeviceContextReply
import io.zer0.muse.transformer.ContextCheckpointMerge
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class ChatPagedCheckpointTest {
    @get:Rule val temporaryFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: MuseDb
    private lateinit var repository: SessionRepository
    private lateinit var rows: List<MessageEntity>
    private lateinit var checkpoint: ContextCheckpointEntity
    private val sessionId = Uuid.random().toString()
    private val sources: List<String> get() = rows.take(4).map { it.id }

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).build()
        repository = SessionRepository(
            sessionDao = database.sessionDao(),
            messageDao = database.messageDao(),
            database = database,
            context = context,
            messageImageStore = MessageImageStore(temporaryFolder.newFolder()),
        )
        database.sessionDao().insert(SessionEntity(sessionId, "Synthetic chat", 1L, 1L))
        val ids = List(9) { Uuid.random().toString() }
        rows = ids.mapIndexed { index, id ->
            MessageEntity(
                id = id,
                sessionId = sessionId,
                role = if (index % 2 == 0) MessageRole.USER.name else MessageRole.ASSISTANT.name,
                content = "synthetic message ${index + 1}",
                createdAt = index + 1L,
                seq = index + 1L,
                commitSeq = index + 1L,
                parentMessageId = ids.getOrNull(index - 1),
            )
        }
        database.messageDao().upsertAll(rows)
        checkpoint = ContextCheckpointEntity(
            sessionId = sessionId,
            assistantId = "default",
            coveredSeq = 4L,
            lastCoveredMessageId = rows[3].id,
            sourceStartSeq = 1L,
            summary = "A synthetic decision from the old page",
            updatedAt = 1L,
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun verifiedOlderPrefixAddsOneSummaryAndKeepsTheLiveWindow() = runBlocking {
        val window = latestPage()
        assertEquals(rows.takeLast(3).map { it.id }, window.map { it.id.toString() })
        assertEquals(sources.toSet(), repository.verifyPagedCheckpointSources(checkpoint, sources, window))

        val applied = ContextCheckpointMerge.apply(window, checkpoint)
        assertTrue(applied.applied)
        assertEquals(window, applied.messages.drop(1))
        assertTrue(applied.messages.first().content.endsWith(checkpoint.summary))
        val run = requestState(window)
        run.setHistoryFromCheckpoint(applied, run.authorization())
        run.rawHistory = ModelSwitchHistoryPolicy.sanitize(run.rawHistory, currentModelId = null)
        assertEquals(window, buildContextWindow(applied.messages, window.size))
        assertEquals(applied.messages, run.requestHistoryWindow())
        run.contextSize = applied.messages.size
        assertEquals(applied.messages, run.requestHistoryWindow())

        run.contextSize = 2
        val tightened = run.requestHistoryWindow()
        assertEquals(applied.messages.first(), tightened.first())
        assertEquals(1, tightened.count { it.id == applied.messages.first().id })
        assertEquals(window.takeLast(2), tightened.takeLast(2))

        val repeated = ContextCheckpointMerge.apply(applied.messages, checkpoint)
        assertFalse(repeated.applied)
        assertEquals(applied.messages, repeated.messages)
        val unverified = requestState(repeated.messages)
        unverified.contextSize = 2
        unverified.setHistoryFromCheckpoint(repeated, unverified.authorization())
        assertWindow(buildContextWindow(repeated.messages, 2), unverified.requestHistoryWindow())
    }

    @Test
    fun aSystemRecordWithTheSummaryMarkerDoesNotGetRetention() = runBlocking {
        val window = latestPage()
        val forged = UIMessage(role = MessageRole.SYSTEM, content = "${ContextCheckpointMerge.MARKER} forged")
        val history = listOf(forged) + window
        assertEquals(window, buildContextWindow(history, window.size))

        val run = requestState(history).apply { contextSize = window.size }
        val unmerged = ContextCheckpointMerge.apply(history, checkpoint)
        assertFalse(unmerged.applied)
        run.setHistoryFromCheckpoint(unmerged, run.authorization())
        assertEquals(window, run.requestHistoryWindow())
    }

    @Test
    fun aReplacementObjectOrExpiredMemoryAccessDoesNotInheritRetention() = runBlocking {
        val window = latestPage()
        assertEquals(sources.toSet(), repository.verifyPagedCheckpointSources(checkpoint, sources, window))
        val applied = ContextCheckpointMerge.apply(window, checkpoint)
        val run = requestState(window)
        run.setHistoryFromCheckpoint(applied, run.authorization())

        run.rawHistory = listOf(applied.messages.first().copy()) + window
        assertEquals(window, run.requestHistoryWindow())

        run.rawHistory = applied.messages
        run.memorySourcesCurrent = { false }
        assertEquals(window, run.requestHistoryWindow())
        run.contextSize = applied.messages.size
        assertEquals(window, run.requestHistoryWindow())
        run.memorySourcesCurrent = { true }
        assertEquals(window, run.requestHistoryWindow())
    }

    @Test
    fun untrimmedAndTightenedWindowsRecoverOriginalAssistantHistoryOnRevocation() = runBlocking {
        val history = repository.readChatHistoryPage(sessionId, pageSize = rows.size).messages
        val applied = ContextCheckpointMerge.apply(history, checkpoint)
        assertTrue(applied.applied)
        val run = requestState(history)
        run.contextSize = applied.messages.size
        run.setHistoryFromCheckpoint(applied, run.authorization())
        assertEquals(applied.messages, run.requestHistoryWindow())

        run.memorySourcesCurrent = { false }
        assertWindow(buildContextWindow(history, run.contextSize), run.requestHistoryWindow())
        run.contextSize = 2
        assertWindow(buildContextWindow(history, run.contextSize), run.requestHistoryWindow())
    }

    private fun assertWindow(expected: List<UIMessage>, actual: List<UIMessage>) {
        assertEquals(expected.map { it.role to it.content }, actual.map { it.role to it.content })
        assertEquals(expected.filter { it.role != MessageRole.SYSTEM }, actual.filter { it.role != MessageRole.SYSTEM })
    }

    @Test
    fun missingSourcesOrAStaleWindowDoNotAuthorizeTheSummary() = runBlocking {
        val window = latestPage()
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, emptyList(), window))
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources.reversed(), window))
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources, window.dropLast(1)))
        val run = requestState(window)
        val applied = ContextCheckpointMerge.apply(window, checkpoint)
        run.setHistoryFromCheckpoint(applied, run.authorization())
        assertEquals(applied.messages, run.requestHistoryWindow())

        database.messageDao().upsert(rows[1].copy(deletedAt = 10L))
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources, window))
        assertEquals(window, requestState(window).requestHistoryWindow())
    }

    @Test
    fun privateReplyOnAnEarlierPageDoesNotReenterThroughItsSummary() = runBlocking {
        val reply = rows[1].id
        assertTrue(markDeviceContextReply(context, reply))
        try {
            assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources, latestPage()))
        } finally {
            context.getSharedPreferences(DEVICE_CONTEXT_PREFERENCES, Context.MODE_PRIVATE)
                .edit().remove("private_reply_$reply").commit()
        }
    }

    @Test
    fun explicitBranchParentOrPersistedVariantsPreventTheFallback() = runBlocking {
        val window = latestPage()
        database.messageDao().upsert(rows.last().copy(parentMessageId = rows[3].id))
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources, window))

        database.messageDao().upsert(rows.last())
        database.messageDao().upsert(rows[1].copy(variantCount = 2))
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources, window))
    }

    @Test
    fun mixedOrderingOrToolCardInTheGapPreventsTheFallback() = runBlocking {
        val window = latestPage()
        database.messageDao().upsert(rows[5].copy(commitSeq = 0L))
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources, window))

        database.messageDao().upsert(rows[5].copy(toolCallInfoJson = "{}"))
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources, window))
    }

    @Test
    fun dispatchRechecksTheOriginalPageAfterTheTailGrows() = runBlocking {
        val window = latestPage()
        val reply = rows.last().copy(
            id = Uuid.random().toString(),
            role = MessageRole.ASSISTANT.name,
            seq = 10,
            commitSeq = 10,
            parentMessageId = rows.last().id,
        )
        database.messageDao().upsert(reply)
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources, window))
        assertEquals(sources.toSet(), repository.verifyPagedCheckpointSources(checkpoint, sources, window, requireLatestWindow = false))

        database.messageDao().upsert(rows[1].copy(deletedAt = 10L))
        assertNull(repository.verifyPagedCheckpointSources(checkpoint, sources, window, requireLatestWindow = false))
    }

    private fun requestState(window: List<UIMessage>): StreamRunState =
        StreamRunState(sessionId, Uuid.random(), false, ChatUiState(), window, "default").apply {
            memoryEnabled = true
            contextSize = window.size
            rawHistory = window
        }

    private fun StreamRunState.authorization() = ConversationContextAuthorization(::canUseMemory) { true }

    private suspend fun latestPage(): List<UIMessage> = repository.readChatHistoryPage(sessionId, pageSize = 3).messages
}
