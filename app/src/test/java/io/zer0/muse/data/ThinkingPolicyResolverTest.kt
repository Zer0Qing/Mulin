package io.zer0.muse.data

import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ReasoningControl
import io.zer0.ai.core.ReasoningLevel
import io.zer0.muse.ui.chat.ChatAgentState
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.requestedReasoning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class ThinkingPolicyResolverTest {
    private val config = ProviderConfig("fixture", "Fixture")
    private val capable = Model("fixture-reasoning", "Fixture", config.id, abilities = setOf(ModelAbility.REASONING))

    @Test
    fun choosingALevelChangesObservableComposerState() {
        val before = ChatUiState()
        val after = before.copy(reasoningSelections = mapOf("session" to ReasoningLevel.LOW))
        assertNotEquals(before, after)
        assertEquals(after, after.copy())
    }

    @Test
    fun globalChoiceWinsIncludingWhenAssistantHasExplicitAuto() {
        val preferences = ChatPreferences(forceReasoning = true, forceReasoningLevel = ReasoningLevel.HIGH)
        assertEquals(
            ReasoningSelection(ReasoningLevel.HIGH, ReasoningSource.GLOBAL),
            ThinkingPolicyResolver.select(preferences, ReasoningLevel.LOW, "AUTO"),
        )
    }

    @Test
    fun conversationChoiceWinsAndMissingChoiceInheritsAssistant() {
        assertEquals(
            ReasoningSelection(ReasoningLevel.LOW, ReasoningSource.CONVERSATION),
            ThinkingPolicyResolver.select(ChatPreferences(), ReasoningLevel.LOW, "OFF"),
        )
        assertEquals(
            ReasoningSelection(ReasoningLevel.OFF, ReasoningSource.CONVERSATION),
            ThinkingPolicyResolver.select(ChatPreferences(), ReasoningLevel.OFF, "HIGH"),
        )
        assertEquals(
            ReasoningSelection(ReasoningLevel.OFF, ReasoningSource.ASSISTANT),
            ThinkingPolicyResolver.select(ChatPreferences(), null, "OFF"),
        )
        assertEquals(
            ReasoningSelection(ReasoningLevel.OFF, ReasoningSource.DEFAULT),
            ThinkingPolicyResolver.select(ChatPreferences(), null, "unknown-previous-level"),
        )
    }

    @Test
    fun agentChoiceIsIsolatedAndStillHonorsGlobalPolicy() {
        val state = ChatUiState(
            agentState = ChatAgentState(isAgentMode = true, agentSessionId = "a"),
            reasoningSelections = mapOf("agent:a" to ReasoningLevel.OFF, "a" to ReasoningLevel.HIGH),
        )
        assertEquals(ReasoningSelection(ReasoningLevel.OFF, ReasoningSource.CONVERSATION), requestedReasoning(state, null))
        val forced = ChatPreferences(forceReasoning = true, forceReasoningLevel = ReasoningLevel.LOW)
        assertEquals(ReasoningSelection(ReasoningLevel.LOW, ReasoningSource.GLOBAL),
            ThinkingPolicyResolver.selectAgent(forced, "HIGH", ReasoningLevel.OFF))
        assertEquals(ReasoningLevel.OFF, ThinkingPolicyResolver.selectAgent(ChatPreferences(), "HIGH", ReasoningLevel.OFF).requested)
    }

    @Test
    fun agentRoutingIgnoresLegacyConversationLevels() {
        val legacy = ChatUiState(
            agentState = ChatAgentState(isAgentMode = true, agentSessionId = "legacy"),
            deepThinkingEnabled = true,
            deepThinkingLevel = ReasoningLevel.LOW,
            reasoningSelections = mapOf("legacy" to ReasoningLevel.XHIGH),
        )
        assertEquals(
            ReasoningSelection(ReasoningLevel.AUTO, ReasoningSource.DEFAULT),
            requestedReasoning(legacy, null),
        )
        assertEquals(
            ReasoningSelection(ReasoningLevel.MEDIUM, ReasoningSource.ASSISTANT),
            ThinkingPolicyResolver.selectAgent(ChatPreferences(), "MEDIUM"),
        )
    }

    @Test
    fun selectedLevelCanSurviveAnUnsupportedRouteAndReturnWithTheNextModel() {
        val selection = ReasoningSelection(ReasoningLevel.XHIGH, ReasoningSource.CONVERSATION)
        val chat = ThinkingPolicyResolver.resolve(selection, capable, config)
        val plain = ThinkingPolicyResolver.resolve(selection, capable.copy(abilities = emptySet()), config)
        val budget = ThinkingPolicyResolver.resolve(selection, capable, config.copy(type = ProviderType.ANTHROPIC))
        assertEquals(ReasoningLevel.HIGH, chat.effective)
        assertEquals(ReasoningLevel.OFF, plain.effective)
        assertEquals(ReasoningControl.UNAVAILABLE, plain.control)
        assertEquals(ReasoningLevel.XHIGH, budget.effective)
        assertEquals(selection, plain.selection)
    }
}
