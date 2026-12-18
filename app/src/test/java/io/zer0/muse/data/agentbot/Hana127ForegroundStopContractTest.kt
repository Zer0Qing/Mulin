package io.zer0.muse.data.agentbot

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

    private companion object {
        const val ASSISTANT_ID = "hana-127-assistant"
    }
}
