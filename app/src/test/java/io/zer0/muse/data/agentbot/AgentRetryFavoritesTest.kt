package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.session.MessageFavoriteChange
import io.zer0.muse.data.session.MessageFtsRuntime
import io.zer0.muse.data.session.RetainedFavorite
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import kotlin.uuid.Uuid

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AgentRetryFavoritesTest {
    private lateinit var graph: AgentBotFlowTestGraph
    private lateinit var publication: PublicationService
    private lateinit var session: String
    private val bot = "retry-bot"
    private val question = UIMessage(role = MessageRole.USER, content = "Question")
    private val parent = question.id.toString()
    private val previous = Uuid.random().toString()
    private var revision = 0L
    private val generation = ProcessWriteGate.generation
    private val priorFts = MessageFtsRuntime.useFts5
    private val dao get() = graph.db.messageDao()

    @Before
    fun prepare() = runBlocking {
        MessageFtsRuntime.useFts5 = false
        graph = AgentBotFlowTestGraph(ApplicationProvider.getApplicationContext<Context>())
        publication = PublicationService(graph.db, graph.repository, graph.sessions)
        session = graph.sessions.createAgentSession(bot)
        checkNotNull(graph.repository.commitUserInput(graph.sessions, bot, session, question, null, question.content))
        revision = graph.repository.latestUserInputSequence(bot, session)
        val urls = graph.sessions.toPersistableImageUrls(previous, listOf("AAAA".repeat(512)))
        graph.sessions.appendMessage(
            session,
            UIMessage(
                id = Uuid.parse(previous),
                role = MessageRole.ASSISTANT,
                parentMessageId = parent,
                content = "Saved original",
                imageUrls = urls,
                imageBase64List = listOf("BBBB".repeat(512)),
                favorite = true,
                favoriteTag = "Group A",
            ),
        )
        Unit
    }

    @After
    fun close() {
        graph.close()
        MessageFtsRuntime.useFts5 = priorFts
    }

    private suspend fun retry(id: String, text: String, anchor: String = parent, restore: Long = generation) =
        publication.publish(
            botId = bot,
            originSessionId = session,
            causeEventIds = anchor,
            requestRevision = revision,
            taskRevision = 1,
            items = listOf(PublicationService.Item(PublicationKind.TEXT, text)),
            agentRestoreGeneration = restore,
            retry = AgentReplyRetry(id, restore),
        )

    @Test
    fun twoSavedVersionsKeepTheExactSourceAndOnlyTheLastAnswerIsLive() = runBlocking {
        val a = checkNotNull(dao.getById(session, previous))
        val originalPhotos = checkNotNull(graph.sessions.getMessageAsUiMessage(previous))
        val file = File(originalPhotos.imageUrls.single().removePrefix("file://"))
        assertTrue(file.isFile)
        val b = retry(previous, "Second").messageIds.single()
        assertFalse(checkNotNull(dao.getById(session, b)).favorite)
        dao.setFavorite(b, true)
        dao.setMessageFavoriteTag(b, "Group B")
        val c = retry(b, "Third").messageIds.single()
        assertEquals(a.copy(superseded = true), dao.getById(session, previous))
        assertTrue(file.isFile)
        val saved = graph.sessions.observeAllFavorites().first()
        assertEquals(setOf(previous, b), saved.olderVersionIds.map { it.toString() }.toSet())
        assertEquals(setOf("Group A", "Group B"), saved.messages.map { it.favoriteTag }.toSet())
        val source = checkNotNull(graph.sessions.resolveFavoriteMessageSource(previous))
        assertEquals(session, source.sessionId)
        assertTrue(source.superseded)
        val context = checkNotNull(graph.sessions.readChatMessageContext(session, previous))
        assertEquals(listOf(parent, previous), context.messages.map { it.id.toString() })
        assertEquals(originalPhotos.imageBase64List, context.messages.last().imageBase64List)
        assertEquals(originalPhotos.imageUrls, context.messages.last().imageUrls)
        assertEquals(listOf(parent, c), graph.sessions.getRecentMessages(session, 2).map { it.id.toString() })
        assertEquals(listOf(parent, c), graph.sessions.getRecentAgentContextMessages(session, 0L, 2).map { it.id.toString() })
        assertEquals(listOf(parent, c), graph.sessions.getAllMessagesForWarmup(session).map { it.id.toString() })
        assertEquals(2, graph.sessions.getMessageCount(session))
        val first = TranscriptRestorer(graph.sessions).read(session, 1).messages.single()
        assertEquals(c, first.messageId)
        assertEquals(parent, TranscriptRestorer(graph.sessions).readOlder(session, first.seq, 1).messages.single().messageId)
        assertTrue(dao.searchMessageContentLike("%Saved original%").isEmpty())
        graph.sessions.upsertMessage(session, originalPhotos.copy(content = "Late write"))
        graph.sessions.attachMediaToMessage(session, originalPhotos.id, "Late attachment")
        assertEquals(a.copy(superseded = true), dao.getById(session, previous))
        graph.sessions.changeMessageFavorites(setOf(previous), MessageFavoriteChange.SetFavorite(false), generation)
        val retained = graph.sessions.observeRetainedFavorites().first().single()
        assertEquals(previous, retained.id)
        assertEquals("Group A", dao.getById(session, previous)?.favoriteTag)
        graph.sessions.changeMessageFavorites(setOf(previous), MessageFavoriteChange.SetFavorite(true), generation)
        assertFalse(graph.sessions.deleteRetainedFavorite(retained, generation))
        graph.sessions.deleteMessageFromSession(c, session, generation)
        assertEquals(listOf(parent), dao.getRecentBySession(session, 5).map { it.id })
        assertTrue(file.isFile)
        graph.sessions.deleteMessageFromSession(parent, session, generation)
        assertNull(dao.getById(session, previous))
        assertFalse(file.exists())
    }

    @Test
    fun unstarringWhileTheRequestIsRunningOnlyRemovesTheStar() = runBlocking {
        val original = checkNotNull(graph.sessions.agentRetryQuestion(session, previous))
        graph.sessions.changeMessageFavorites(setOf(previous), MessageFavoriteChange.SetFavorite(false), generation)
        val attempt = AgentReplyRetry(previous, generation, original.saved, original.sequence)
        val result = publication.publish(
            botId = bot,
            originSessionId = session,
            causeEventIds = parent,
            requestRevision = revision,
            taskRevision = 0,
            items = listOf(PublicationService.Item(PublicationKind.TEXT, "Replacement")),
            agentRestoreGeneration = generation,
            retry = attempt,
        )
        assertEquals(1, result.committed)
        val retained = graph.sessions.observeRetainedFavorites().first().single()
        assertEquals(previous, retained.id)
        assertEquals("Group A", dao.getById(session, previous)?.favoriteTag)
        assertTrue(graph.sessions.observeAllFavorites().first().messages.isEmpty())
    }

    @Test
    fun anAbortedInsertRollsBackTheArchiveAndPublication() = runBlocking {
        val a = dao.getById(session, previous)
        graph.db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_insert BEFORE INSERT ON messages WHEN NEW.content = 'abort' " +
                "BEGIN SELECT RAISE(ABORT, 'fixture'); END",
        )
        val attempt = runCatching { retry(previous, "abort") }
        assertTrue(attempt.isFailure)
        assertEquals(a, dao.getById(session, previous))
        assertTrue(publication.pendingItems().isEmpty())
        assertEquals(2, dao.getMessageIdsBySessionId(session).size)
        assertEquals(1, retry(previous, "Good").committed)
    }

    @Test
    fun onlyOneRetryCanReplaceTheSameVersionAndClearIncludesSavedRows() = runBlocking {
        assertEquals(0, retry(previous, "Wrong", Uuid.random().toString()).committed)
        assertEquals(0, retry(previous, "Stale", restore = generation + 1).committed)
        val attempts = listOf("B", "C").map { text -> async { retry(previous, text) } }.awaitAll()
        assertEquals(1, attempts.sumOf { it.committed })
        assertEquals(1, attempts.sumOf { it.superseded })
        assertEquals(2, dao.getRecentBySession(session, 10).size)
        graph.sessions.deleteChatMessages(session, emptySet(), false, ConversationTree(), generation, allHistory = true)
        assertTrue(dao.getMessageIdsBySessionId(session).isEmpty())
        assertEquals(0, retry(previous, "Resurrect").committed)
    }

    private suspend fun editQuestion() {
        val edited = question.copy(id = Uuid.random(), content = "Edited")
        checkNotNull(graph.repository.commitUserInput(graph.sessions, bot, session, edited, parent, edited.content))
    }

    private suspend fun unstar(id: String): RetainedFavorite {
        graph.sessions.changeMessageFavorites(setOf(id), MessageFavoriteChange.SetFavorite(false), generation)
        return graph.sessions.observeRetainedFavorites().first().single { it.id == id }
    }

    @Test
    fun imageOnlyQuestionIsNeverOfferedAsAnUnstarredOriginal() = runBlocking {
        val owner = checkNotNull(dao.getById(session, parent))
        val saved = checkNotNull(dao.getById(session, previous))
        val picture = File(checkNotNull(graph.sessions.getMessageAsUiMessage(previous)).imageUrls.single().removePrefix("file://"))
        dao.upsert(owner.copy(content = "", imageBase64Json = saved.imageUrlsJson, imageUrlsJson = saved.imageBase64Json))
        val second = retry(previous, "Second").messageIds.single()
        dao.setFavorite(second, true)
        editQuestion()
        val hidden = checkNotNull(dao.getById(session, parent))
        assertTrue(hidden.superseded && hidden.contextOnly && !hidden.favorite)
        assertTrue(graph.sessions.observeRetainedFavorites().first().isEmpty())
        assertTrue(dao.getFavoriteMessageStates(listOf(parent)).isEmpty())
        val forged = RetainedFavorite(parent, session, owner.createdAt, "")
        assertFalse(graph.sessions.restoreRetainedFavorite(forged, generation))
        assertFalse(graph.sessions.deleteRetainedFavorite(forged, generation))
        dao.setFavorite(parent, true)
        assertFalse(checkNotNull(dao.getById(session, parent)).favorite)
        val first = unstar(previous)
        val later = unstar(second)
        assertEquals(setOf(previous, second), graph.sessions.observeRetainedFavorites().first().map { it.id }.toSet())
        assertTrue(graph.sessions.deleteRetainedFavorite(first, generation))
        assertTrue(picture.isFile)
        assertTrue(graph.sessions.restoreRetainedFavorite(later, generation))
        assertFalse(graph.sessions.deleteRetainedFavorite(later, generation))
        val context = checkNotNull(graph.sessions.readChatMessageContext(session, second))
        assertEquals(parent, context.messages.first().id.toString())
        assertTrue(context.messages.first().imageBase64List.single().isNotBlank())
        assertTrue(graph.sessions.deleteRetainedFavorite(unstar(second), generation))
        assertNull(dao.getById(session, parent))
        assertFalse(picture.exists())
    }

    @Test
    fun previouslySavedParentCanBeRestoredButCannotBeDeletedUntilItsLastChildIsGone() = runBlocking {
        dao.setFavorite(parent, true)
        dao.setMessageFavoriteTag(parent, "Question group")
        retry(previous, "New")
        editQuestion()
        val item = unstar(parent)
        assertTrue(item.hasDependents)
        assertFalse(checkNotNull(dao.getById(session, parent)).contextOnly)
        assertFalse(graph.sessions.deleteRetainedFavorite(item.copy(hasDependents = false), generation))
        assertTrue(graph.sessions.restoreRetainedFavorite(item, generation))
        assertEquals("Question group", dao.getById(session, parent)?.favoriteTag)
        assertFalse(graph.sessions.deleteRetainedFavorite(item, generation))
        val retained = unstar(previous)
        val questionItem = unstar(parent)
        assertFalse(graph.sessions.deleteRetainedFavorite(questionItem, generation))
        assertTrue(graph.sessions.deleteRetainedFavorite(retained, generation))
        val available = graph.sessions.observeRetainedFavorites().first().single()
        assertEquals(parent, available.id)
        assertFalse(available.hasDependents)
        assertTrue(graph.sessions.restoreRetainedFavorite(available, generation))
        assertFalse(graph.sessions.deleteRetainedFavorite(available, generation))
        assertTrue(graph.sessions.deleteRetainedFavorite(unstar(parent), generation))
        assertNull(dao.getById(session, parent))
    }

    @Test
    fun failureToReleaseContextRollsBackTheLastAnswerAndItsImage() = runBlocking {
        val photo = File(checkNotNull(graph.sessions.getMessageAsUiMessage(previous)).imageUrls.single().removePrefix("file://"))
        editQuestion()
        val item = unstar(previous)
        graph.db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER block_context BEFORE DELETE ON messages WHEN OLD.contextOnly = 1 " +
                "BEGIN SELECT RAISE(ABORT, 'fixture'); END",
        )
        assertTrue(runCatching { graph.sessions.deleteRetainedFavorite(item, generation) }.isFailure)
        assertTrue(photo.isFile)
        assertTrue(checkNotNull(dao.getById(session, parent)).contextOnly)
        assertEquals(item, graph.sessions.observeRetainedFavorites().first().single())
        graph.db.openHelper.writableDatabase.execSQL("DROP TRIGGER block_context")
        assertTrue(graph.sessions.deleteRetainedFavorite(item, generation))
        assertFalse(photo.exists())
    }

    @Test
    fun racingRestoreAndPermanentRemovalCannotBothSucceedOrOrphanAnAnswer() = runBlocking {
        dao.setFavorite(parent, true)
        editQuestion()
        val item = unstar(parent)
        val result = listOf(
            async { graph.sessions.deleteRetainedFavorite(item, generation) },
            async { graph.sessions.restoreRetainedFavorite(item, generation) },
        ).awaitAll()
        assertEquals(listOf(false, true), result)
        assertTrue(checkNotNull(dao.getById(session, parent)).favorite)
        assertEquals(parent, graph.sessions.readChatMessageContext(session, previous)?.messages?.first()?.id.toString())
        val answer = unstar(previous)
        val race = listOf(
            async { graph.sessions.deleteRetainedFavorite(answer, generation) },
            async { graph.sessions.restoreRetainedFavorite(answer, generation) },
        ).awaitAll()
        assertEquals(1, race.count { it })
        assertEquals(race.last(), dao.getById(session, previous)?.favorite == true)
        assertTrue(checkNotNull(dao.getById(session, parent)).favorite)
    }

    @Test
    fun editedQuestionDoesNotPurgeItsSavedRepliesOrLeakIntoContext() = runBlocking {
        retry(previous, "Second")
        val edited = question.copy(id = Uuid.random(), content = "Edited")
        checkNotNull(graph.repository.commitUserInput(graph.sessions, bot, session, edited, parent, edited.content))
        assertEquals(listOf("Edited"), graph.sessions.getRecentMessages(session, 10).map { it.content })
        assertEquals("Saved original", graph.sessions.observeAllFavorites().first().messages.single().content)
        assertEquals(parent, graph.sessions.readChatMessageContext(session, previous)?.messages?.first()?.id.toString())
    }

    @Test
    fun removingTheLastStarDoesNotDeleteTheOriginalOrItsSharedImage() = runBlocking {
        val a = checkNotNull(graph.sessions.getMessageAsUiMessage(previous))
        val file = File(a.imageUrls.single().removePrefix("file://"))
        val next = retry(previous, "Second").messageIds.single()
        val current = checkNotNull(dao.getById(session, next))
        dao.upsert(current.copy(imageBase64Json = checkNotNull(dao.getById(session, previous)).imageUrlsJson))
        graph.sessions.changeMessageFavorites(setOf(previous), MessageFavoriteChange.SetFavorite(false), generation)
        val retained = graph.sessions.observeRetainedFavorites().first().single()
        assertTrue(file.exists())
        assertTrue(graph.sessions.deleteRetainedFavorite(retained, generation))
        assertTrue(file.exists())
        assertNull(dao.getById(session, previous))
        assertEquals(next, dao.getRecentBySession(session, 1).single().id)
        graph.sessions.deleteMessageFromSession(next, session, generation)
        assertFalse(file.exists())
    }
}
