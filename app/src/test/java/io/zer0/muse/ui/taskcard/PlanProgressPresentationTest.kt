package io.zer0.muse.ui.taskcard

import io.zer0.muse.tools.TodoTool
import io.zer0.muse.ui.chat.sessionTodoSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanProgressPresentationTest {
    @Test
    fun onlyDoneCountsAndEveryExceptionStaysDistinct() {
        val steps = AgentPlanStepStatus.entries.map { status -> AgentPlanStep(status.name, status.name, status = status) }
        val plan = AgentPlan("plan-1", "Plan", steps)
        val states = plan.displaySteps().map { it.visibleState }
        val summary = ProgressCardSummary(states, plan.isAllSettled, plan.currentStepIndex())

        assertEquals(1, summary.completed)
        assertEquals(1, summary.count(ProgressStepState.SKIPPED))
        assertEquals(1, summary.count(ProgressStepState.FAILED))
        assertEquals(1, summary.count(ProgressStepState.TIMED_OUT))
        assertEquals(1, summary.count(ProgressStepState.CANCELLED))
        assertEquals(ProgressStepState.RUNNING, summary.currentState)
        assertFalse(summary.settled)
    }

    @Test
    fun waitingAndConflictRequireTheExactSessionRevisionAndStep() {
        val plan = AgentPlan(
            "plan-1",
            "Plan",
            listOf(
                AgentPlanStep("s0", "Read", status = AgentPlanStepStatus.DONE),
                AgentPlanStep("s1", "Write", status = AgentPlanStepStatus.IN_PROGRESS),
                AgentPlanStep("s2", "Check", status = AgentPlanStepStatus.PENDING),
            ),
            sessionId = "current",
            createdAt = 200L,
            messageId = "creation",
        )
        val receipts = listOf(
            AgentPlanStepReceipt(plan.revision.copy(sessionId = "other"), "s1", AgentPlanReceiptState.WAITING),
            AgentPlanStepReceipt(plan.revision.copy(createdAt = 100L), "s1", AgentPlanReceiptState.WAITING),
            AgentPlanStepReceipt(plan.revision.copy(messageId = "another"), "s1", AgentPlanReceiptState.WAITING),
            AgentPlanStepReceipt(plan.revision, "unbound-step", AgentPlanReceiptState.WAITING),
            AgentPlanStepReceipt(plan.revision, "s2", AgentPlanReceiptState.WAITING),
        )
        val unrelated = plan.copy(stepReceipts = receipts).displaySteps()
        assertEquals(ProgressStepState.RUNNING, unrelated[1].visibleState)
        assertEquals(ProgressStepState.PENDING, unrelated[2].visibleState)

        val observed = plan.copy(
            stepReceipts = receipts + listOf(
                AgentPlanStepReceipt(plan.revision, "s0", AgentPlanReceiptState.FAILED),
                AgentPlanStepReceipt(plan.revision, "s1", AgentPlanReceiptState.WAITING),
            ),
        )
        val shown = observed.displaySteps()
        assertTrue(shown[0].needsReview)
        assertEquals(ProgressStepState.WAITING, shown[1].visibleState)
        assertEquals(1, observed.completedSteps)
        assertEquals(AgentPlanStepStatus.IN_PROGRESS, observed.steps[1].status)

        val terminalReceipt = observed.copy(
            stepReceipts = observed.stepReceipts + AgentPlanStepReceipt(plan.revision, "s1", AgentPlanReceiptState.SUCCEEDED),
        )
        assertEquals(ProgressStepState.RUNNING, terminalReceipt.displaySteps()[1].visibleState)
        assertEquals(1, terminalReceipt.completedSteps)
    }

    @Test
    fun todoUsesItsOwnCountAndDoesNotTreatUnknownStatusAsPending() {
        val todos = listOf(
            TodoTool.TodoItem("Completed", status = "completed"),
            TodoTool.TodoItem("Unknown", status = "unrecognized"),
            TodoTool.TodoItem("Next"),
            TodoTool.TodoItem("Check", activeForm = "Checking the file", status = "in_progress"),
        )
        val summary = sessionTodoSummary(todos)

        assertEquals(1, summary.completed)
        assertEquals(1, summary.count(ProgressStepState.UNKNOWN))
        assertEquals("Checking the file", summary.currentTitle)
        assertEquals("Next", sessionTodoSummary(todos.dropLast(1)).currentTitle)
        assertEquals(-1, sessionTodoSummary(listOf(todos[1])).currentIndex)
    }

    @Test
    fun actualTaskPrefersAnExecutablePendingStepAndUsesElapsedSpan() {
        val paused = TaskStep("pause", "Paused", status = TaskStepStatus.PENDING, pauseRequested = true)
        val ready = TaskStep("ready", "Ready", status = TaskStepStatus.PENDING)
        val running = TaskStep("working", "Working", status = TaskStepStatus.RUNNING)
        val card = TaskCardData("id", "Operations", listOf(paused, ready, running))
        assertEquals(2, card.currentStepIndex())
        assertEquals(1, card.copy(steps = listOf(paused, ready)).currentStepIndex())
        assertEquals(ProgressStepState.PAUSED, paused.displayState())

        val first = running.copy(status = TaskStepStatus.SUCCESS, startedAt = 100L, finishedAt = 400L)
        val second = ready.copy(status = TaskStepStatus.TIMED_OUT, startedAt = 200L, finishedAt = 500L)
        assertEquals(400L, card.copy(steps = listOf(first, second)).totalDurationMs)
        assertEquals(0L, card.copy(steps = listOf(first, second.copy(finishedAt = null))).totalDurationMs)
    }
}
