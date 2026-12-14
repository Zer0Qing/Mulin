package io.zer0.muse.proactive

import io.zer0.muse.data.assistant.AgentDirective
import io.zer0.muse.data.assistant.DirectivePolarity
import io.zer0.muse.data.assistant.ProactiveDeliveryChannel
import io.zer0.muse.data.assistant.ProactiveDeliverySettings
import io.zer0.muse.data.proactive.PendingThoughtEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveDeliveryPlanTest {
    private val legacy = ProactiveDeliverySettings()
    private val rule = AgentDirective(
        agentId = "assistant",
        polarity = DirectivePolarity.SHOULD,
        text = "Summarize the confirmed sample",
        deliveryCondition = "sampling confirmed",
        deliveryChannel = ProactiveDeliveryChannel.INBOX,
    )

    @Test
    fun legacyAndUnmatchedRulesLeaveTheExistingDeliveryUntouched() {
        val otherAssistant = PendingThoughtEntity(id = "other", assistantId = "other", seed = "Sampling confirmed")
        val unrelated = PendingThoughtEntity(id = "mine", assistantId = "assistant", seed = "Draft sample")
        val plan = ProactiveDeliveryPlan.resolve(legacy, listOf(rule), listOf(otherAssistant, unrelated))

        assertNull(plan.rule)
        assertEquals(ProactiveDeliveryChannel.BOTH, plan.channel)
        assertTrue(plan.accepts(null))
    }

    @Test
    fun matchedRuleRequiresTheAuthorizedThoughtAndPausingRevokesTheOverride() {
        val thought = PendingThoughtEntity(id = "matched", assistantId = "assistant", seed = "Sampling confirmed")
        val plan = ProactiveDeliveryPlan.resolve(legacy, listOf(rule), listOf(thought))

        assertEquals(ProactiveDeliveryChannel.INBOX, plan.channel)
        assertTrue(plan.accepts(thought.id))
        assertFalse(plan.accepts("another"))
        assertFalse(plan.accepts(null))
        assertEquals(ProactiveDeliveryChannel.BOTH, ProactiveDeliveryPlan.resolve(
            legacy, listOf(rule.copy(enabled = false)), listOf(thought),
        ).channel)
    }
}
