package io.zer0.muse.data

import io.zer0.common.AppJson
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotReasoningSummary
import io.zer0.muse.ui.agentbot.hasVisibleAgentContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Bot98ThinkingVisibilityTest {
    @Test
    fun legacyDefaultAndMissingPreferencesHideBotSummary() {
        assertFalse(decodeChatDisplayPreferences(null, legacy = false).agentShowThinking)
        assertFalse(decodeChatDisplayPreferences("""{"agentShowThinking":true}""", legacy = true).agentShowThinking)

        val disabled = decodeChatDisplayPreferences("""{"agentShowThinking":false,"showReasoning":true}""", legacy = true)
        assertFalse(disabled.agentShowThinking)
        assertTrue(disabled.showReasoning)
        assertTrue(disabled.agentShowMood)
    }

    @Test
    fun explicitChoiceSurvivesSerializationAndUnrelatedWrites() {
        for (visible in listOf(false, true)) {
            val chosen = ChatPreferences().withAgentThinkingVisibility(visible).copy(agentShowMood = false)
            val stored = AppJson.encodeToString(ChatPreferences.serializer(), chosen)
            val restored = decodeChatDisplayPreferences(stored, legacy = true)
            assertEquals(visible, restored.agentShowThinking)
            assertTrue(restored.agentThinkingVisibilityChosen)
            assertFalse(restored.agentShowMood)
        }
    }

    @Test
    fun emptyAndHiddenStreamsHaveNoVisibleRowButBodyAndMoodStillDo() {
        val defaults = ChatPreferences()
        val optedIn = defaults.withAgentThinkingVisibility(true)
        val pending = AgentBotUiState.StreamingBubble(active = true)
        assertFalse(pending.hasVisibleAgentContent(optedIn))
        assertFalse(pending.copy(reasoning = "公开摘要").hasVisibleAgentContent(defaults))
        assertTrue(pending.copy(reasoning = "公开摘要").hasVisibleAgentContent(optedIn))
        assertFalse(pending.copy(reasoning = "<analysis>内部块</analysis>").hasVisibleAgentContent(optedIn))
        assertTrue(pending.copy(text = "正文").hasVisibleAgentContent(defaults))
        assertTrue(pending.copy(mood = "心情").hasVisibleAgentContent(defaults))
    }

    @Test
    fun restoredSummaryRequiresStoredProvenance() {
        assertEquals("", BotReasoningSummary.read(null))
        assertEquals("", BotReasoningSummary.read("""{"reasoning":"legacy private content"}"""))
        val marked = BotReasoningSummary.encode(null, "公开摘要")
        assertEquals("公开摘要", BotReasoningSummary.read(marked))
    }
}
