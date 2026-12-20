package io.zer0.muse.data.agentbot

import io.zer0.muse.ui.agentbot.AgentBotViewModel
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import kotlinx.coroutines.flow.first
import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class Hana127ForegroundStopContractTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var graph: AgentBotFlowTestGraph
    private val viewModels = mutableListOf<io.zer0.muse.ui.agentbot.AgentBotViewModel>()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        graph = AgentBotFlowTestGraph(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        viewModels.forEach { it.viewModelScope.cancel() }
        graph.close()
        Dispatchers.resetMain()
    }

    @Test
    fun stoppingTheForegroundReplyLeavesTheBackgroundTaskRunning() = runTest(dispatcher) {
        val session = graph.sessions.createAgentSession(ASSISTANT_ID)
        val task = graph.repository.createTask(
            botId = ASSISTANT_ID,
            originSessionId = session,
            requestMessageId = "background-request",
            goal = "整理会议纪要",
            acceptanceCriteria = "只使用本地合成材料",
            dedupeKey = "background-task",
        )
        val (_, run) = requireNotNull(graph.repository.claimAndOpenRun(task.taskId))
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val viewModel = graph.viewModel(
            modelCaller = ForegroundCoordinator.ModelCaller {
                started.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            },
        ).also(viewModels::add)
        viewModel.bind(ASSISTANT_ID, session)
        viewModel.awaitScopeSettled()
        viewModel.onComposerTextChange("继续说明，但不要停止后台任务")
        viewModel.send()
        started.await()

        viewModel.stopReply()
        stopped.await()

        val restored = requireNotNull(graph.repository.getTask(task.taskId))
        assertEquals(BotTaskStatus.RUNNING, restored.status)
        assertEquals(run.runId, graph.repository.listRuns(task.taskId).single().runId)
        assertEquals(TaskRunStatus.RUNNING, graph.repository.listRuns(task.taskId).single().status)
        assertTrue(graph.repository.listTasks(ASSISTANT_ID).none { it.status == BotTaskStatus.CANCEL_REQUESTED })
    }

    private fun AgentBotViewModel.installSyntheticDraft(text: String): Pair<AgentBotUiState, AgentBotUiState.StreamingBubble> {
        val owner = requireNotNull(
            javaClass.getDeclaredField("foregroundOwner").apply { isAccessible = true }.get(this) as? ForegroundReplyOwner,
        )
        val state = requireNotNull(javaClass.getDeclaredField("ui").apply { isAccessible = true }.get(this) as? AgentBotUiState)
        val draft = AgentBotUiState.StreamingBubble(
            active = true,
            text = text,
            reasoning = "fixture thought",
            mood = "fixture mood",
            citationUrls = listOf("fixture citation"),
            owner = owner,
        )
        state.setStreaming(draft)
        state.setTyping(true)
        state.setForegroundMcpApproval(
            AgentBotUiState.ForegroundMcpApproval("same-id", null, "fixture", "", "{}", owner = owner),
        )
        return state to draft
    }

    @Test
    fun rebindingDiscardsDraftAndLateCallbacksBeforeRestartOrStop() = runTest(dispatcher) {
        val first = graph.sessions.createAgentSession(ASSISTANT_ID)
        val other = graph.sessions.createAgentSession("other")
        val second = graph.sessions.createAgentSession(ASSISTANT_ID)
        val entered = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val model = graph.viewModel(
            modelCaller = ForegroundCoordinator.ModelCaller {
                entered.send(Unit)
                awaitCancellation()
            },
        ).also(viewModels::add)
        for ((bot, destination) in listOf("other" to other, ASSISTANT_ID to second)) {
            model.bind(ASSISTANT_ID, first)
            model.awaitScopeSettled()
            model.onComposerTextChange("fixture question")
            model.send()
            entered.receive()
            val (state, previous) = model.installSyntheticDraft("old body")
            model.bind(bot, destination)
            assertFalse(model.busy.value.typing)
            assertFalse(model.streaming.value.active)
            assertNull(model.foregroundMcpApproval.value)
            assertTrue(model.composer.value.pendingImages.isEmpty())
            assertNull(model.composer.value.quotedMessage)
            model.awaitScopeSettled()
            model.stopReply()
            state.updateForegroundDraft(requireNotNull(previous.owner), previous)
            assertEquals(AgentBotUiState.StreamingBubble(), model.streaming.value)
            assertTrue(graph.sessions.getRecentMessages(destination, 10).isEmpty())
            model.bind(ASSISTANT_ID, first)
            model.awaitScopeSettled()
            model.onComposerTextChange("next fixture question")
            model.send()
            entered.receive()
            val (_, current) = model.installSyntheticDraft("current body")
            state.updateForegroundDraft(requireNotNull(previous.owner), previous)
            assertEquals(current, model.streaming.value)
            assertTrue(model.busy.value.typing)
            val count = graph.sessions.getRecentMessages(first, 50).count { it.content == "current body" }
            model.stopReply()
            graph.sessions.observeMessages(first).first { rows -> rows.count { it.content == "current body" } == count + 1 }
            assertTrue(graph.sessions.getRecentMessages(first, 50).none { it.content == "old body" })
            assertTrue(graph.sessions.getRecentMessages(destination, 10).isEmpty())
        }
    }

    @Test fun stopRechecksBothBlankAndPartialDraftsAgainstRoom() = runTest(dispatcher) {
        for (committed in listOf(false, true)) {
            for (body in listOf("", "partial")) {
                val session = graph.sessions.createAgentSession(ASSISTANT_ID)
                val entered = CompletableDeferred<Unit>()
                val model = graph.viewModel(modelCaller = ForegroundCoordinator.ModelCaller {
                    entered.complete(Unit)
                    awaitCancellation()
                }).also(viewModels::add)
                model.bind(ASSISTANT_ID, session)
                model.awaitScopeSettled()
                model.onComposerTextChange("question")
                model.send()
                entered.await()
                val (state, draft) = model.installSyntheticDraft(body)
                state.setStreaming(draft.copy(mood = ""))
                val owner = requireNotNull(draft.owner)
                val turn = owner.turn
                val publication = PublicationService(graph.db, graph.repository, graph.sessions)
                if (committed) {
                    val result = publication.publish(
                        botId = ASSISTANT_ID, originSessionId = session, causeEventIds = turn.requestId,
                        requestRevision = turn.requestRevision, taskRevision = 1,
                        items = listOf(PublicationService.Item(PublicationKind.TEXT, "formal")),
                        agentRestoreGeneration = owner.storage, foregroundOwner = owner,
                    )
                    assertEquals(1, result.committed)
                }
                model.stopReply()
                val finished = model.foregroundPresentation.first { map ->
                    map[turn.requestId]?.outcomeUnverified == false
                }.getValue(turn.requestId)
                assertEquals(!committed, finished.stopped)
                assertNull(finished.replyFailure)
                val rows = graph.sessions.getRecentMessages(session, 10).filter { it.parentMessageId == turn.requestId }
                val expected = when {
                    committed -> listOf("formal")
                    body.isNotBlank() -> listOf(body)
                    else -> emptyList()
                }
                assertEquals(expected, rows.map { it.content })
                model.viewModelScope.cancel()
            }
        }
    }

    @Test fun switchWhileStopIsPendingDoesNotApplyAnOldReceipt() = runTest(dispatcher) {
        val first = graph.sessions.createAgentSession(ASSISTANT_ID)
        val second = graph.sessions.createAgentSession("second")
        val entered = CompletableDeferred<Unit>()
        val model = graph.viewModel(modelCaller = ForegroundCoordinator.ModelCaller {
            entered.complete(Unit)
            awaitCancellation()
        }).also(viewModels::add)
        model.bind(ASSISTANT_ID, first)
        model.awaitScopeSettled()
        model.onComposerTextChange("question")
        model.send()
        entered.await()
        val (state, draft) = model.installSyntheticDraft("")
        state.setStreaming(draft.copy(mood = ""))
        val request = requireNotNull(draft.owner).turn.requestId
        model.stopReply()
        model.bind("second", second)
        model.awaitScopeSettled()
        assertNull(model.foregroundPresentation.value[request])
        assertTrue(graph.sessions.getRecentMessages(second, 10).isEmpty())
    }

    @Test
    fun stoppedReplyCannotCommitAcrossAContextBoundaryOrUnderADifferentAssistant() = runTest(dispatcher) {
        val db = graph.db
        val repository = AgentBotRepository(
            db.botTaskDao(), db.taskRunDao(), db.taskStepDao(), db.botEventDao(),
            db.approvalRequestDao(), db.publicationOutboxDao(), db.botBindingDao(), database = db,
        )
        val publication = PublicationService(db, repository, graph.sessions)
        val session = graph.sessions.createAgentSession(ASSISTANT_ID)
        val request = requireNotNull(
            AgentConversationFacade(repository).acceptUserInput(
                ASSISTANT_ID, session, "question", sessions = graph.sessions,
                readOnlyReply = true, recordConversationFollowUp = false,
            ),
        )
        val generation = io.zer0.common.ProcessWriteGate.generation
        val turn = AgentTurnIdentity(ASSISTANT_ID, session, request.messageId, request.requestRevision)
        val owner = ForegroundReplyOwner(turn, 1L, generation)
        val reply = io.zer0.ai.core.UIMessage(
            role = io.zer0.ai.core.MessageRole.ASSISTANT,
            content = "blocked reply",
            parentMessageId = request.messageId,
        )
        val wrong = ForegroundReplyOwner(turn.copy(assistantId = "other"), 2L, generation)
        assertFalse(publication.saveStoppedReply(wrong, reply) { true })
        assertFalse(publication.saveStoppedReply(owner, reply) { false })
        requireNotNull(repository.restartConversationContext(ASSISTANT_ID, session, generation))
        assertFalse(publication.saveStoppedReply(owner, reply) { true })
        assertTrue(graph.sessions.getRecentMessages(session, 10).none { it.content == reply.content })
    }

    private companion object {
        const val ASSISTANT_ID = "hana-127-assistant"
    }
}
