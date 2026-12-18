package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.computenode.MuseNodeError
import io.zer0.muse.computenode.MuseNodeException
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AgentReconnectServiceTest {
    private lateinit var db: MuseDb
    private lateinit var repository: AgentBotRepository
    private val generation get() = ProcessWriteGate.generation

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java).allowMainThreadQueries().build()
        repository = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
            cardDao = db.botMessageCardDao(),
            database = db,
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `a task connection error dispatches the task once and never checks a node`() = runTest {
        val card = failedTaskNotice()
        val service = AgentReconnectService(repository) { error("A task ID must never be passed to the node client") }
        val outcomes = awaitAll(
            async { service.recover(card, generation) { true } },
            async { service.recover(card, generation) { true } },
        )

        val queued = outcomes.filterIsInstance<AgentReconnectService.Outcome.TaskQueued>().single()
        assertEquals(BotCardStatus.RESOLVED, repository.getMessageCard(card.cardId)?.status)
        assertEquals(queued.taskId, repository.getMessageCard(card.cardId)?.selectedOptionId)
        assertEquals(BotTaskStatus.QUEUED, repository.getTask(queued.taskId)?.status)
        assertEquals(BotTaskStatus.FAILED, repository.getTask(card.taskId)?.status)
    }

    @Test
    fun `a failed notice write rolls back the newly queued task and allows retry`() = runTest {
        val card = failedTaskNotice()
        val service = AgentReconnectService(repository) { error("Unexpected node check") }
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_reconnect BEFORE UPDATE ON bot_message_cards BEGIN SELECT RAISE(ABORT, 'write failed'); END",
        )

        assertTrue(runCatching { service.recover(card, generation) { true } }.isFailure)
        assertEquals(listOf(card.taskId), db.botTaskDao().getAll().map { it.taskId })
        assertEquals(BotCardStatus.ACTIVE, repository.getMessageCard(card.cardId)?.status)
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_reconnect")
        assertTrue(service.recover(card, generation) { true } is AgentReconnectService.Outcome.TaskQueued)
        assertEquals(2, db.botTaskDao().getAll().size)
    }

    @Test
    fun `an offline computer keeps its notice until a later check confirms it is online`() = runTest {
        val card = nodeNotice()
        var status = ComputeNodeStatus.OFFLINE
        val service = AgentReconnectService(repository) { id ->
            assertEquals(card.taskId, id)
            status
        }

        assertEquals(AgentReconnectService.Outcome.NodeOffline, service.recover(card, generation) { true })
        assertEquals(card, repository.getMessageCard(card.cardId))
        status = ComputeNodeStatus.ONLINE
        assertEquals(AgentReconnectService.Outcome.NodeOnline, service.recover(card, generation) { true })
        assertEquals(BotCardStatus.RESOLVED, repository.getMessageCard(card.cardId)?.status)
    }

    @Test
    fun `a removed computer is reported without discarding its notice`() = runTest {
        val card = nodeNotice()
        val service = AgentReconnectService(repository) {
            throw MuseNodeException(MuseNodeError.NODE_NOT_CONFIGURED, message = "node removed")
        }

        assertEquals(AgentReconnectService.Outcome.NodeUnavailable, service.recover(card, generation) { true })
        assertEquals(card, repository.getMessageCard(card.cardId))
    }

    @Test
    fun `closing an old notice cannot close the same computer notice in a new session`() = runTest {
        val old = nodeNotice()
        val replacement = old.copy(originSessionId = "new-session")
        db.botMessageCardDao().upsert(replacement)
        val service = AgentReconnectService(repository) { error("Unexpected node check") }

        assertEquals(AgentReconnectService.Outcome.Changed, service.dismiss(old, generation))
        assertEquals(replacement, repository.getMessageCard(old.cardId))
        assertEquals(AgentReconnectService.Outcome.Dismissed, service.dismiss(replacement, generation))
        assertEquals(BotCardStatus.DISMISSED, repository.getMessageCard(old.cardId)?.status)
    }

    @Test
    fun `an online response received after switching sessions cannot settle the old notice`() = runTest {
        val card = nodeNotice()
        var current = true
        val service = AgentReconnectService(repository) {
            current = false
            ComputeNodeStatus.ONLINE
        }

        assertEquals(AgentReconnectService.Outcome.Changed, service.recover(card, generation) { current })
        assertEquals(card, repository.getMessageCard(card.cardId))
    }

    private suspend fun failedTaskNotice(): BotMessageCardEntity {
        val task = repository.createTask("bot", "session", "message", "Run the task", "")
        db.botTaskDao().upsert(task.copy(status = BotTaskStatus.FAILED))
        return notice("reconnect:${task.taskId}:error-event", task.taskId)
    }

    private suspend fun nodeNotice() = notice(ComputeNodeEventBridge.reconnectCardId("bot", "node"), "node")

    private suspend fun notice(id: String, taskId: String) = BotMessageCardEntity(
        cardId = id,
        botId = "bot",
        originSessionId = "session",
        taskId = taskId,
        cardKind = BotCardKind.RECONNECT,
        title = "Connection failed",
        payloadJson = """{"action":"COMPUTE_NODE","taskId":"$taskId","reason":"connection failed"}""",
        createdAt = 1,
        updatedAt = 1,
    ).also { db.botMessageCardDao().upsert(it) }
}
