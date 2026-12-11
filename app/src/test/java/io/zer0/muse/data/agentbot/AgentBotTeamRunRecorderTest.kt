package io.zer0.muse.data.agentbot

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AgentBotTeamRunRecorderTest {

    private lateinit var db: MuseDb
    private lateinit var recorder: AgentBotTeamRunRecorder

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), MuseDb::class.java)
            .allowMainThreadQueries()
            .build()
        val repository = AgentBotRepository(
            taskDao = db.botTaskDao(),
            runDao = db.taskRunDao(),
            stepDao = db.taskStepDao(),
            eventDao = db.botEventDao(),
            approvalDao = db.approvalRequestDao(),
            publicationDao = db.publicationOutboxDao(),
            bindingDao = db.botBindingDao(),
            database = db,
        )
        recorder = AgentBotTeamRunRecorder(repository)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun teamRunAndStepCarryParentTaskAndChildThread() = runBlocking {
        val runId = recorder.beginWorkflow(
            parentRequestId = "delegation-team-1",
            workflowRunId = "workflow-1",
            parentTaskId = "task-1",
            parentRunId = "run-parent-1",
            taskRevision = 4,
            teamTask = "write report",
            nodeCount = 1,
        )
        assertNotNull(runId)
        val stepId = recorder.beginStep(
            workflowRunId = runId.orEmpty(),
            nodeId = "node-writer",
            nodeIndex = 0,
            assistantId = "assistant-writer",
            task = "draft",
        )
        assertNotNull(stepId)
        recorder.finishStep(
            stepId = stepId.orEmpty(),
            status = StepExecutionStatus.SUCCEEDED,
            summary = "drafted",
            childThreadId = "thread-child-1",
        )
        recorder.finishWorkflow(runId.orEmpty(), TaskRunStatus.COMPLETED, "done", "")

        val run = db.taskRunDao().getById(runId.orEmpty())
        assertNotNull(run)
        assertEquals("task-1", run?.parentTaskId)
        assertEquals("run-parent-1", run?.parentRunId)
        assertEquals("delegation-team-1", run?.delegationRequestId)
        assertEquals(TaskRunStatus.COMPLETED, run?.status)
        assertEquals(4, run?.taskRevision)

        val step = db.taskStepDao().getById(stepId.orEmpty())
        assertNotNull(step)
        assertEquals("node-writer", step?.nodeId)
        assertEquals("thread-child-1", step?.childThreadId)
        assertEquals(StepExecutionStatus.SUCCEEDED, step?.status)
        assertEquals("assistant-writer", step?.assigneeBotId)
    }
}
