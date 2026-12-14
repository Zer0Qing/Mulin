package io.zer0.muse.tools

import io.zer0.muse.data.assistant.AssistantEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantToolPolicyTest {
    @Test
    fun inheritancePreservesRejectionsAndExistingConfirmation() {
        val denied = ToolApprovalState.Denied("global policy", DenySource.POLICY)
        assertSame(denied, AssistantToolPolicy.INHERIT.applyTo(denied))
        assertSame(ToolApprovalState.Pending, AssistantToolPolicy.INHERIT.applyTo(ToolApprovalState.Pending))
        assertSame(ToolApprovalState.Auto, AssistantToolPolicy.INHERIT.applyTo(ToolApprovalState.Auto))
    }

    @Test
    fun askRequiresRealApprovalAndDenyBlocksEvenAnAutoAllowedTool() {
        assertSame(ToolApprovalState.Pending, AssistantToolPolicy.ASK.applyTo(ToolApprovalState.Auto))
        assertTrue(AssistantToolPolicy.DENY.applyTo(ToolApprovalState.Auto) is ToolApprovalState.Denied)
        assertTrue(AssistantToolPolicy.DENY.applyTo(ToolApprovalState.Approved()) is ToolApprovalState.Denied)
        assertSame(ToolApprovalState.Auto, AssistantToolPolicy.INHERIT.applyTo(ToolApprovalState.Auto))
    }

    @Test
    fun restoringInheritanceClearsOnlySelectedToolAndNewAssistantHasDifferentKey() {
        val original = AssistantEntity("assistant1", "First", createdAt = 100L)
        val first = updateToolPolicy(null, "tool1", ToolApprovalPolicy.ALWAYS_DENY)
        val both = updateToolPolicy(first, "tool2", ToolApprovalPolicy.ASK_EVERY_TIME)
        val reset = readToolPolicies(updateToolPolicy(both, "tool1", null))
        assertEquals(AssistantToolPolicy.INHERIT, assistantToolPolicyOf(reset, "tool1"))
        assertEquals(AssistantToolPolicy.ASK, assistantToolPolicyOf(reset, "tool2"))
        assertEquals(AssistantToolPolicy.DENY, assistantToolPolicyOf(readToolPolicies(first), "tool1"))
        assertNotEquals(assistantToolPolicyKey(original), assistantToolPolicyKey(original.copy(id = "assistant2")))
        assertNotEquals(assistantToolPolicyKey(original), assistantToolPolicyKey(original.copy(createdAt = 101L)))
    }

    @Test
    fun unreadableRulesFailClosed() {
        assertEquals(AssistantToolPolicy.DENY, assistantToolPolicyOf(readToolPolicies("broken"), "tool1"))
    }
}
