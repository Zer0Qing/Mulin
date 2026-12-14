package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.AgentPlanStep
import io.zer0.muse.ui.taskcard.AgentPlanStepStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class TaskPlanVisibilityStorageTest {
    @Test
    fun closingAPlanKeepsItsProgressAndRevokesOldTurnAccessAfterContextRestart() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .addCallback(object : RoomDatabase.Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                }
            })
            .build()
        try {
            val botId = "fixture-bot"
            val sessionId = "fixture-session"
            val sourceId = "fixture-request"
            database.assistantDao().upsert(AssistantEntity(botId, "Fixture"))
            database.sessionDao().insert(SessionEntity(sessionId, "Fixture", 1, 1, assistantId = botId, isAgentSession = true))
            database.messageDao().upsert(MessageEntity(sourceId, sessionId, "USER", "Draft a plan", createdAt = 1L, seq = 1))

            val generation = ProcessWriteGate.generation
            val repository = database.repository()
            val event = repository.appendEvent(botId, sessionId, "", "", BotEventKind.USER_INPUT_RECEIVED, "input:fixture")
            val identity = AgentTurnIdentity(botId, sessionId, sourceId, event.sequence)
            val access = repository.openTaskPlanAccess(identity, generation) { true }
            val original = AgentPlan(
                id = "fixture-plan",
                title = "Compare sources",
                steps = listOf(AgentPlanStep("fixture-step", "Read the fixture")),
                sessionId = sessionId,
                createdAt = 1L,
            )
            val originalCard = botTaskPlanCardId(botId, sessionId, original.id)
            assertTrue(access.save(original, null))
            assertFalse(repository.setTaskPlanOpen(botId, "other-session", originalCard, 0L, generation, open = false) { true })
            assertTrue(repository.setTaskPlanOpen(botId, sessionId, originalCard, 0L, generation, open = false) { true })

            val previous = requireNotNull(access.read(original.id))
            val advanced = previous.copy(steps = listOf(previous.steps.single().copy(status = AgentPlanStepStatus.DONE)))
            assertTrue(access.save(advanced, previous))
            val newPlan = original.copy(id = "fixture-another-plan", createdAt = 2L)
            assertTrue(access.save(newPlan, null))
            val reopened = database.repository()
            val newCard = botTaskPlanCardId(botId, sessionId, newPlan.id)
            assertEquals(BotCardStatus.RESOLVED, reopened.getMessageCard(originalCard)?.status)
            assertEquals(BotCardStatus.ACTIVE, reopened.getMessageCard(newCard)?.status)
            assertEquals(advanced, reopened.openTaskPlanAccess(identity, generation) { true }.read(original.id))

            assertTrue(reopened.setTaskPlanOpen(botId, sessionId, originalCard, 0L, generation, open = true) { true })
            assertEquals(BotCardStatus.ACTIVE, reopened.getMessageCard(originalCard)?.status)
            requireNotNull(reopened.restartConversationContext(botId, sessionId, generation))
            assertNull(access.read(original.id))
            assertFalse(access.save(advanced, advanced))
            assertFalse(reopened.setTaskPlanOpen(botId, sessionId, originalCard, 0L, generation, open = true) { true })
            val historicalCard = requireNotNull(reopened.getMessageCard(originalCard))
            assertEquals(advanced, decodeBotTaskPlan(historicalCard.payloadJson, 0L))
        } finally {
            database.close()
        }
    }

    private fun MuseDb.repository() = AgentBotRepository(
        taskDao = botTaskDao(),
        runDao = taskRunDao(),
        stepDao = taskStepDao(),
        eventDao = botEventDao(),
        approvalDao = approvalRequestDao(),
        publicationDao = publicationOutboxDao(),
        bindingDao = botBindingDao(),
        database = this,
    )
}
