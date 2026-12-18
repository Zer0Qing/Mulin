package io.zer0.muse.tools

import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ToolCall
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.agentbot.BotGoalRunCoordinator
import io.zer0.muse.tools.DelegationContract.TeamWorkflow
import io.zer0.muse.tools.DelegationContract.TeamWorkflowNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotGoalRunContractTest {
    private val plan = BotGoalPlan("plan", 2, "Comparison", listOf("Feature matrix", "Cost notes", "Synthesis"), "source")

    @Test
    fun `ad hoc team reserves an independent reviewer and assigns parallel steps`() {
        val team = AgentTeam(memberIds = listOf("features", "cost", "review"))
        val graph = checkNotNull(BotGoalTeamGraph.build(team, "owner", "review", plan, listOf("Show comparable results")))
        assertEquals(listOf("features", "cost", "features"), graph.nodes.map { it.assistantId })
        assertTrue(graph.nodes.all { it.mode == TeamWorkflowNode.Mode.PARALLEL })
        assertEquals(listOf("Show comparable results"), graph.criteria)
        assertNull(BotGoalTeamGraph.build(team, "owner", "external", plan, emptyList()))
    }

    @Test
    fun `workspace delivery does not replace substantive acceptance criteria`() {
        val team = AgentTeam(memberIds = listOf("features", "cost", "review"))
        val criterion = "Compare offline limitations and save the Markdown report to the workspace"
        val graph = checkNotNull(BotGoalTeamGraph.build(team, "owner", "review", plan, listOf(criterion)))
        assertEquals(listOf(criterion), graph.criteria)
    }

    @Test
    fun `rework preserves unrelated results and invalidates dependent results`() {
        val workflow = TeamWorkflow(
            nodes = listOf(
                TeamWorkflowNode("features", "features", mode = TeamWorkflowNode.Mode.PARALLEL),
                TeamWorkflowNode("cost", "cost", mode = TeamWorkflowNode.Mode.PARALLEL),
                TeamWorkflowNode("report", "features", dependsOn = listOf("features", "cost")),
            ),
        )
        val team = AgentTeam(memberIds = listOf("features", "cost", "review"), workflow = workflow)
        val graph = checkNotNull(BotGoalTeamGraph.build(team, "owner", "review", plan, emptyList()))
        assertEquals(listOf("features", "cost"), graph.nodes.single { it.id == "report" }.dependsOn)
        assertEquals(setOf("cost", "report"), graph.affectedBy(setOf("cost")))
        assertNull(BotGoalTeamGraph.build(team, "owner", "cost", plan, emptyList()))
    }

    @Test
    fun `tool calls and truncated replies cannot be review evidence`() {
        assertTrue(ChatCompletion("body", finishReason = "stop").isGoalComplete())
        assertFalse(ChatCompletion("body", finishReason = "length").isGoalComplete())
        val tool = ToolCall(id = "tool", name = "workspace_write", arguments = "{}")
        assertFalse(ChatCompletion("body", finishReason = "stop", toolCalls = listOf(tool)).isGoalComplete())
    }

    @Test
    fun `a file claim without the report body cannot reach staging`() {
        assertFalse(BotGoalRunCoordinator.hasMarkdownBody("Saved report.md"))
        assertFalse(BotGoalRunCoordinator.hasMarkdownBody("# Report\n\nSaved report.md"))
        assertTrue(BotGoalRunCoordinator.hasMarkdownBody("# Report\n\nComparative results across supported devices."))
    }
}
