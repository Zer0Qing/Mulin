package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.tools.DelegationContract
import io.zer0.muse.ui.settings.applyCollaborationTeamEdit
import io.zer0.muse.ui.settings.hasResolvableDependencies
import io.zer0.muse.ui.settings.withoutCollaborationNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentWorkbenchSquadTest {

    @Test
    fun teamRowsExposeMemberAndWorkflowNodeCounts() {
        val team = AgentTeam(
            id = "team-1",
            name = "写作组",
            memberIds = listOf("a1", "a2"),
            workflow = DelegationContract.TeamWorkflow(
                nodes = listOf(
                    DelegationContract.TeamWorkflowNode(id = "draft", assistantId = "a1"),
                    DelegationContract.TeamWorkflowNode(id = "review", assistantId = "a2"),
                    DelegationContract.TeamWorkflowNode(id = "polish", assistantId = "a1"),
                ),
            ),
        )

        val rows = squadTeamConfigRows(listOf(team))

        assertEquals(1, rows.size)
        assertEquals("team-1", rows.single().id)
        assertEquals(2, rows.single().memberCount)
        assertEquals(3, rows.single().nodeCount)
    }

    @Test
    fun teamWithoutWorkflowUsesMemberFallbackWithZeroNodes() {
        val team = AgentTeam(id = "team-2", name = "", memberIds = listOf("a1"))

        val row = squadTeamConfigRows(listOf(team)).single()

        assertEquals(1, row.memberCount)
        assertEquals(0, row.nodeCount)
    }

    @Test
    fun editingASelectedTeamPreservesItsNamesakeAndRejectsAStaleEditor() {
        val first = AgentTeam(id = "first", name = "Same name")
        val second = AgentTeam(id = "second", name = "Same name")
        val config = MultiAgentConfig(teams = listOf(first, second), defaultTeamId = second.id)
        val edited = second.copy(name = "Selected team")
        val updated = requireNotNull(applyCollaborationTeamEdit(config, second, edited))

        assertEquals(listOf(first, edited), updated.teams)
        assertEquals(second.id, updated.defaultTeamId)
        assertNull(applyCollaborationTeamEdit(updated, second, second.copy(name = "stale edit")))
        assertNull(applyCollaborationTeamEdit(config.copy(teams = listOf(first)), second, edited))
    }

    @Test
    fun anExplicitNodeRequiresAnAssistantEvenWhenTheTeamHasMembers() {
        val team = AgentTeam(id = "team", name = "Review", memberIds = listOf("a"))
        val config = MultiAgentConfig(teams = listOf(team))
        val node = DelegationContract.TeamWorkflowNode(id = "review", assistantId = " ")
        val workflow = DelegationContract.TeamWorkflow(nodes = listOf(node))
        assertNull(applyCollaborationTeamEdit(config, team, team.copy(workflow = workflow)))
        val assigned = team.copy(workflow = workflow.copy(nodes = listOf(node.copy(assistantId = "a"))))
        assertEquals(assigned, applyCollaborationTeamEdit(config, team, assigned)?.teams?.single())
        assertEquals(team, applyCollaborationTeamEdit(config, team, team)?.teams?.single())
    }

    @Test
    fun removingANodeClearsItsDependantsAndCyclesCannotBeSaved() {
        val prepare = DelegationContract.TeamWorkflowNode(id = "prepare", assistantId = "a")
        val check = DelegationContract.TeamWorkflowNode(id = "check", assistantId = "b", dependsOn = listOf(prepare.id))
        val workflow = DelegationContract.TeamWorkflow(nodes = listOf(prepare, check))

        assertTrue(workflow.hasResolvableDependencies())
        assertEquals(listOf(check.copy(dependsOn = emptyList())), workflow.withoutCollaborationNode(prepare.id).nodes)
        assertFalse(workflow.copy(nodes = listOf(prepare.copy(dependsOn = listOf(check.id)), check)).hasResolvableDependencies())
        assertFalse(workflow.copy(nodes = listOf(check)).hasResolvableDependencies())
    }
}
