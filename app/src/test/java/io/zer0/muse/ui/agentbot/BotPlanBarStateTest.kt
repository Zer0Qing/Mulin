package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalControlCommand
import io.zer0.muse.data.agentbot.BotGoalControlState
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotGoalStepProgress
import io.zer0.muse.data.agentbot.BotGoalStepState
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.ui.taskcard.ProgressStepState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BotPlanBarStateTest {
    @Test
    fun onlyVerifiedStepsCountEvenAfterTheRootTaskSucceeds() {
        val run = run(BotTaskStatus.SUCCEEDED)
        val summary = run.progressSummary()

        assertEquals(BotGoalStepState.entries.size, summary.states.size)
        assertEquals(1, summary.completed)
        assertEquals(1, summary.count(ProgressStepState.SKIPPED))
        assertEquals(1, summary.count(ProgressStepState.FAILED))
        assertEquals(1, summary.count(ProgressStepState.CANCELLED))
        assertEquals(1, summary.count(ProgressStepState.WAITING))
        assertEquals(2, summary.count(ProgressStepState.NEEDS_REVIEW))
    }

    @Test
    fun returnedOperationsHaveTheirOwnOutcome() {
        assertEquals(
            ProgressStepState.DONE,
            recordedPlanBarStepState(StepExecutionStatus.SUCCEEDED, running = false),
        )
        assertEquals(
            ProgressStepState.FAILED,
            recordedPlanBarStepState(StepExecutionStatus.FAILED, running = false),
        )
    }

    @Test
    fun onlyAdjacentMatchingSettledOperationsCollapse() {
        val first = recordedStep(0)
        val repeated = recordedStep(1)
        val failed = recordedStep(2, status = StepExecutionStatus.FAILED)
        val otherAssistant = recordedStep(3).copy(assigneeBotId = "other")
        val remaining = recordedStep(4, status = StepExecutionStatus.RUNNING)
        val unfinished = recordedStep(5, status = StepExecutionStatus.RUNNING)
        val steps = listOf(remaining, first, failed, repeated, otherAssistant, unfinished)

        assertEquals(
            listOf(listOf(first, repeated), listOf(failed), listOf(otherAssistant), listOf(remaining), listOf(unfinished)),
            groupedBotRecordedSteps(steps),
        )
    }

    private fun recordedStep(index: Int, status: String = StepExecutionStatus.SUCCEEDED) =
        AgentBotUiState.TaskStepUi("step-$index", index, "web_search", "Search the web", status)

    @Test
    fun canonicalProjectionDeduplicatesGoalAndNativeTasksByIdentity() {
        val goal = run()
        val projected = listOf(
            row(goal.task.taskId),
            row("native"),
            row("team"),
            row("single"),
            row("single"),
        )

        val tasks = botPlanBarTasks(listOf(goal, goal), projected, setOf("native"))

        assertEquals(
            listOf(BotPlanBarTask.Goal(goal), BotPlanBarTask.Recorded(row("team")), BotPlanBarTask.Recorded(row("single"))),
            tasks,
        )
    }

    @Test
    fun pendingControlDoesNotExposeResumeOrClaimActiveExecution() {
        val running = run()
        val requested = running.copy(control = BotGoalControlState.PAUSE_REQUESTED)
        val paused = running.copy(control = BotGoalControlState.PAUSED)

        assertEquals(setOf(BotGoalControlCommand.STOP, BotGoalControlCommand.PAUSE), running.availablePlanBarControls())
        assertEquals(setOf(BotGoalControlCommand.STOP), requested.availablePlanBarControls())
        assertEquals(setOf(BotGoalControlCommand.STOP, BotGoalControlCommand.RESUME), paused.availablePlanBarControls())
        assertNull(BotPlanBarTask.Goal(requested).planBarAction())
        assertNull(BotPlanBarTask.Goal(paused).planBarAction())
        assertEquals(
            BotPlanBarTarget(running.task.taskId, running.task.revision, running.runId),
            BotPlanBarTask.Goal(running).planBarAction()?.target,
        )
        for (status in BotTaskStatus.TERMINAL + BotTaskStatus.CANCEL_REQUESTED) {
            assertEquals(emptySet<BotGoalControlCommand>(), run(status).availablePlanBarControls())
        }
    }

    @Test
    fun queuedPlanAndInactiveOperationDoNotClaimCurrentActivity() {
        assertNull(BotPlanBarTask.Goal(run(BotTaskStatus.QUEUED).copy(runId = null)).planBarAction())
        assertNull(BotPlanBarTask.Goal(run().copy(runId = null)).planBarAction())
        val unstarted = run().let { activeRun ->
            activeRun.copy(steps = activeRun.steps.map { it.copy(state = BotGoalStepState.PENDING) })
        }
        assertNull(BotPlanBarTask.Goal(unstarted).planBarAction())
        assertNull(BotPlanBarTask.Recorded(row("running-without-proof")).planBarAction())
        assertEquals(
            ProgressStepState.UNKNOWN,
            recordedPlanBarStepState(StepExecutionStatus.RUNNING, running = false),
        )
    }

    private fun row(taskId: String) = AgentBotUiState.TaskRow(taskId, "Fixture", BotTaskStatus.RUNNING)

    private fun run(status: String = BotTaskStatus.RUNNING): BotGoalPlanRun {
        val steps = BotGoalStepState.entries.mapIndexed { index, state ->
            BotGoalStepProgress(index, state.name, state, detail = null)
        }
        return BotGoalPlanRun(
            plan = BotGoalPlan("plan", 2, "Fixture plan", steps.map { it.title }, "draft"),
            task = BotTaskEntity(taskId = "task", revision = 2, status = status),
            goalId = "goal",
            runId = "run",
            control = BotGoalControlState.RUNNING,
            steps = steps,
        )
    }
}
