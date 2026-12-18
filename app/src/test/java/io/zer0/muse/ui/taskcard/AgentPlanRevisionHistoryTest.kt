package io.zer0.muse.ui.taskcard

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPlanRevisionHistoryTest {
    @Test
    fun ignoresFailedToolCallsAndKeepsEachCreationAnchor() {
        val older = creation(10L, "same-id", "Old")
        val rejectedCreate = creation(15L, "failed-id", "Failed", success = false)
        val applied = update(20L, "same-id", "done")
        val newer = creation(30L, "same-id", "New")
        val late = update(40L, "same-id", "done")
        val plans = restoreAgentPlansFromHistory(
            listOf(older, rejectedCreate, applied, newer, late),
            sessionId = "session",
            settleUnfinished = false,
        )

        assertEquals(2, plans.size)
        val earlierPlan = plans.values.single { it.messageId == older.id.toString() }
        assertEquals("Old", earlierPlan.title)
        assertEquals(AgentPlanStepStatus.DONE, earlierPlan.steps.single().status)
        val latest = plans.getValue("same-id")
        assertEquals(newer.id.toString(), latest.messageId)
        assertEquals("session", latest.sessionId)
        assertEquals(AgentPlanStepStatus.PENDING, latest.steps.single().status)
    }

    @Test
    fun liveUpdatesAndSettlementKeepCreationAnchorUsedByHistory() {
        val creation = creation(25L, "live-id", "Plan")
        val fresh = AgentPlan("live-id", "Plan", emptyList(), sessionId = "s", createdAt = 20L)
        val anchor = creation.id.toString()
        val displayed = fresh.withDisplayAnchor(previous = null, createdMessageId = anchor)
        val reread = restoreAgentPlansFromHistory(listOf(creation), sessionId = "s").getValue("live-id")

        assertEquals(anchor, fresh.withDisplayAnchor(previous = displayed).messageId)
        assertEquals(displayed.revision, reread.revision)
        assertEquals(null, fresh.copy(createdAt = 30L).withDisplayAnchor(previous = displayed).messageId)
    }

    @Test
    fun preservesSourceIndexAndDistinctTerminalStatesForHistoricalSteps() {
        val creation = message(
            10L,
            "task_plan",
            """{"title":"Plan","steps":[null,{"title":"Read"},{"title":"Check"},{"title":"Leave"}]}""",
            "planId: historical",
        )
        val wrongIndex = update(15L, "historical", "done")
        val timeout = update(30L, "historical", "timed_out", index = 1)
        val oldRunning = update(20L, "historical", "in_progress", index = 1)
        val rejected = update(35L, "historical", "done", index = 1, success = false)
        val cancelled = update(40L, "historical", "cancelled", index = 2)
        val plan = restoreAgentPlansFromHistory(listOf(creation, wrongIndex, timeout, oldRunning, rejected, cancelled, timeout))
            .getValue("historical")

        assertEquals(listOf("step-1", "step-2", "step-3"), plan.steps.map { it.id })
        assertEquals(
            listOf(AgentPlanStepStatus.TIMED_OUT, AgentPlanStepStatus.CANCELLED, AgentPlanStepStatus.CANCELLED),
            plan.steps.map { it.status },
        )
        assertEquals(listOf(30L, 40L, 0L), plan.steps.map { it.finishedAt })
        assertEquals(0, plan.completedSteps)
        assertTrue(plan.isAllSettled)
    }

    private fun creation(at: Long, id: String, name: String, success: Boolean = true) = message(
        at,
        "task_plan",
        """{"title":"$name","steps":[{"title":"Step"}]}""",
        "planId: $id",
        success,
    )

    private fun update(at: Long, id: String, state: String, index: Int = 0, success: Boolean = true) = message(
        at,
        "update_plan_step",
        """{"planId":"$id","stepIndex":$index,"status":"$state"}""",
        "Updated",
        success,
    )

    private fun message(at: Long, name: String, arguments: String, result: String, success: Boolean = true) = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        createdAt = at,
        toolCallInfo = ToolCallInfo(name, arguments, result, isSuccess = success),
    )
}
