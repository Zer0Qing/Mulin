package io.zer0.muse.data.agentbot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.ui.agentdm.resolveUserInboxSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BotCollaborationTest {
    private lateinit var graph: AgentBotFlowTestGraph
    private lateinit var repo: AgentBotRepository
    private lateinit var publication: PublicationService
    private lateinit var publisher: AgentBotResultPublisher
    private val db get() = graph.db
    private val sessions get() = graph.sessions

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        graph = AgentBotFlowTestGraph(context)
        repo = AgentBotRepository(
            db.botTaskDao(), db.taskRunDao(), db.taskStepDao(), db.botEventDao(), db.approvalRequestDao(),
            db.publicationOutboxDao(), db.botBindingDao(), database = db,
        )
        publication = PublicationService(db, repo, sessions)
        publisher = AgentBotResultPublisher(context, publication)
    }

    @After
    fun tearDown() = graph.close()

    private suspend fun dispatch(session: String): BotTaskEntity {
        val input = checkNotNull(AgentConversationFacade(repo).acceptUserInput("a", session, "question", sessions = sessions))
        repo.ensureInitialBinding("b", sessions.createAgentSession("b"))
        return checkNotNull(
            repo.createTaskForInput(
                TaskCreationInput(
                    AgentTurnIdentity("a", session, input.messageId, input.requestRevision),
                    "Review",
                    "",
                    "",
                    targetBotId = "b",
                    spaceId = "default",
                ),
            ),
        )
    }

    @Test
    fun boardJoinsOnlyTheDelegatedTaskWithItsCurrentApprovalAndOriginalUserMessage() = runTest {
        val session = sessions.createAgentSession("a")
        val task = dispatch(session)
        val unrelated = scopedTask("foreign", "b", session)
        db.botTaskDao().upsert(unrelated)
        val approval = scopedApproval("request", "b", session, task.taskId)
        db.approvalRequestDao().upsertAll(
            listOf(
                approval,
                approval.copy(approvalId = "old", taskRevision = 0),
                approval.copy(approvalId = "unrelated", taskId = unrelated.taskId),
                approval.copy(approvalId = "wrong", botId = "a"),
            ),
        )
        val scope = repo.observeScope("a", session).first()
        assertEquals(listOf(task), scope.tasks)
        assertEquals(listOf(approval), scope.pendingApprovals)
        assertFalse(repo.ownsBoardTask(task, "c", session))
        val other = checkNotNull(repo.getBinding("b")).canonicalAgentSessionId
        assertTrue(repo.observeScope("b", other).first().tasks.isEmpty())
        assertFalse(repo.ownsBoardTask(task, "a", other))
        assertTrue(repo.observeScope("c", session).first().pendingApprovals.isEmpty())
        assertNotNull(repo.restartConversationContext("a", session, ProcessWriteGate.generation))
        assertTrue(repo.ownsBoardTask(task, "a", session))
        val restarted = repo.observeScope("a", session).first()
        assertEquals(listOf(approval), restarted.pendingApprovals)
        assertTrue(task.taskId in restarted.hiddenConversationTaskIds)
    }

    @Test
    fun executorMismatchLeavesFailurePendingAndTheExecutorDeliversToTheOriginalOwnerOnce() = runTest {
        val session = sessions.createAgentSession("a")
        val task = dispatch(session)
        val run = checkNotNull(repo.openRun(task.taskId))
        checkNotNull(repo.transition(task.taskId, BotTaskStatusMachine.Event.START))
        assertTrue(
            repo.reconcileInterruptedRun(
                run,
                ProcessWriteGate.generation,
                reason = "foreground_start_failed",
                closingStatus = TaskRunStatus.FAILED,
                stoppedBeforeExecution = true,
            ),
        )
        val event = checkNotNull(db.botEventDao().latestOfKind(task.taskId, run.runId, BotEventKind.TASK_FAILED))
        val inbox = BotInboxProcessor(repo)
        inbox.runTurn("b") { it.eventId == event.eventId && publisher.publish(it, "a", session) }
        assertTrue(repo.pendingEvents("b").any { it.eventId == event.eventId })
        inbox.runTurn("b") { it.eventId == event.eventId && publisher.publish(it, "b", session) }
        assertFalse(repo.pendingEvents("b").any { it.eventId == event.eventId })
        assertTrue(publisher.publish(event, "b", session))
        val row = AgentDmRepository(db.agentMessageDao()).observeUserInbox(null, false, 5).first().messages.single()
        assertEquals("a", row.fromAgentId)
        assertEquals(session, row.originSessionId)
        assertTrue(resolveUserInboxSource(row, sessions, repo, db.scheduledTaskExecutionDao()).canOpenTask)
        assertEquals(2, sessions.getRecentMessages(session, 10).size)
    }

    @Test
    fun teammateDecisionUsesTheExecutorsReviewAndOwnerInboxWithoutDuplicatingTheReceipt() = runTest {
        val session = sessions.createAgentSession("a")
        val task = dispatch(session)
        val run = checkNotNull(repo.openRun(task.taskId))
        checkNotNull(repo.transition(task.taskId, BotTaskStatusMachine.Event.START))
        checkNotNull(repo.transition(task.taskId, BotTaskStatusMachine.Event.EXECUTE_DONE))
        checkNotNull(repo.transition(task.taskId, BotTaskStatusMachine.Event.REVIEW_NEEDS_USER))
        db.taskRunDao().upsert(run.copy(status = TaskRunStatus.COMPLETED))
        val decision = ReviewDecision(
            ReviewDisposition.NEEDS_USER,
            false,
            BotTaskStatus.NEEDS_USER,
            "Please decide",
            publicationKey = PublicationService.publicationKeyFor(task.taskId, run.runId, task.revision),
            taskRevision = task.revision,
        )
        val event = repo.appendEvent("b", session, task.taskId, run.runId, BotEventKind.REVIEW_READY, "decision", decision.encode())
        assertEquals(AgentBotResultPublisher.Outcome.RETRY, publisher.dispatch(event, "a", session))
        repeat(2) {
            assertEquals(AgentBotResultPublisher.Outcome.PUBLISHED, publisher.dispatch(event, "b", session))
        }
        val inbox = AgentDmRepository(db.agentMessageDao()).observeUserInbox(null, false, 5).first()
        assertEquals("a", inbox.messages.single().fromAgentId)
        assertEquals(task.taskId, inbox.messages.single().taskId)
        assertTrue(repo.continueWithDecision(task.taskId, session, run.runId, task.revision, "continue"))
    }

    @Test
    fun relayRequiresTheReviewedScopeAndSharesTheDurableDeliveryKeyWithReplay() = runTest {
        val session = sessions.createAgentSession("a")
        val task = dispatch(session)
        val run = checkNotNull(repo.openRun(task.taskId))
        checkNotNull(repo.transition(task.taskId, BotTaskStatusMachine.Event.START))
        checkNotNull(repo.transition(task.taskId, BotTaskStatusMachine.Event.EXECUTE_DONE))
        checkNotNull(repo.transition(task.taskId, BotTaskStatusMachine.Event.REVIEW_ACCEPT))
        val decision = ReviewDecision(
            disposition = ReviewDisposition.ACCEPT,
            publicationAllowed = true,
            finalState = BotTaskStatus.SUCCEEDED,
            userVisibleSummary = "Reviewed",
            taskRevision = task.revision,
            publicationKey = PublicationService.publicationKeyFor(task.taskId, run.runId, task.revision),
        )
        suspend fun fact(kind: String) = repo.appendEvent("b", session, task.taskId, run.runId, kind, kind, decision.encode())
        fact(BotEventKind.REVIEW_READY)
        val event = fact(BotEventKind.TASK_PUBLICATION_READY)
        assertFalse(publication.canRelay(event, "b", session))
        assertFalse(publication.canRelay(event, "a", sessions.createAgentSession("a")))
        assertTrue(publication.canRelay(event, "a", session))
        val relay = publication.publish(
            botId = "a",
            originSessionId = session,
            causeEventIds = "relay:" + event.eventId,
            requestRevision = repo.latestUserInputSequence("a", session),
            taskRevision = task.revision,
            items = listOf(PublicationService.Item(PublicationKind.TEXT, "Answer")),
            relayEvent = event,
        )
        assertEquals(1, relay.messageIds.size)
        assertFalse(publication.canRelay(event, "a", session))
        assertTrue(publisher.publish(event, "b", session))
        assertEquals(1, db.publicationOutboxDao().getAll().size)
        val inbox = AgentDmRepository(db.agentMessageDao()).observeUserInbox(null, false, 5).first()
        assertEquals(relay.messageIds.single(), inbox.messages.single().sourceMessageId)
        assertEquals("Answer", inbox.messages.single().content)
        assertEquals(task.requestMessageId, db.messageDao().getById(session, relay.messageIds.single())?.parentMessageId)
    }

    @Test
    fun choiceRollbackRetainsTheCardAndNeitherReplayNorAnotherSessionCanWrite() = runTest {
        val session = sessions.createAgentSession("a")
        val other = sessions.createAgentSession("b")
        val card = BotMessageCardEntity(cardId = "choice", botId = "a", originSessionId = session)
        db.botMessageCardDao().upsert(card)
        val choice = AgentBotRepository.CardChoice(card, "option", ProcessWriteGate.generation)
        val facade = AgentConversationFacade(repo)
        suspend fun submit(bot: String, target: String) = runCatching {
            facade.acceptUserInput(bot, target, "reply", sessions = sessions, choice = choice)
        }.getOrNull()
        assertNull(submit("b", other))
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER reject_choice BEFORE INSERT ON bot_events BEGIN SELECT RAISE(ABORT, 'test failure'); END",
        )
        assertNull(submit("a", session))
        assertEquals(card, repo.getMessageCard(card.cardId))
        db.openHelper.writableDatabase.execSQL("DROP TRIGGER reject_choice")
        assertNotNull(submit("a", session))
        assertNull(submit("a", session))
        assertTrue(sessions.getRecentMessages(other, 5).isEmpty())
        assertEquals("reply", sessions.getRecentMessages(session, 5).single().content)
        assertEquals("option", repo.getMessageCard(card.cardId)?.selectedOptionId)
        assertEquals(1, repo.pendingEvents("a").size)
    }

    @Test
    fun mentionCreatesOneIndependentBindingAndNeverEnablesADisabledOne() = runTest {
        var creates = 0
        suspend fun prepare() = repo.prepareMentionBinding("b") {
            creates++
            sessions.createAgentSession("b")
        }
        assertTrue(prepare())
        assertTrue(prepare())
        val binding = checkNotNull(repo.getBinding("b"))
        assertEquals("b", sessions.getSessionById(binding.canonicalAgentSessionId)?.assistantId)
        repo.upsertBinding(binding.copy(enabled = false))
        assertFalse(prepare())
        assertTrue("b" in repo.observeUnavailableMentionTargets().first())
        val existing = sessions.createAgentSession("c")
        sessions.appendMessage(existing, io.zer0.ai.core.UIMessage(role = io.zer0.ai.core.MessageRole.USER, content = "history"))
        assertTrue(repo.prepareMentionBinding("c") { error("Existing local conversation must be preserved") })
        assertEquals(existing, repo.getBinding("c")?.canonicalAgentSessionId)
        assertEquals(1, creates)
    }
}
