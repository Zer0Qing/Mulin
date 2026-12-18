package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import io.zer0.muse.data.agentbot.AgentDreamNextDaySignal
import io.zer0.muse.data.agentbot.AgentDreamReport
import io.zer0.muse.data.agentbot.AgentDreamSignalKind
import io.zer0.muse.data.agentbot.AgentSuggestion
import io.zer0.muse.data.agentbot.AgentSuggestionEngine
import io.zer0.muse.data.agentbot.AgentSuggestionInput
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w360dp-h760dp")
class AgentPersonalEvolutionTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun deriveAgentPresenceStatePrioritizesAttentionThenWorkingThenIdle() {
        assertEquals(
            AgentPresenceState.NEEDS_ATTENTION,
            deriveAgentPresenceState(pendingApprovalCount = 1, isStreaming = true, activeTaskCount = 2),
        )
        assertEquals(
            AgentPresenceState.WORKING,
            deriveAgentPresenceState(pendingApprovalCount = 0, isStreaming = true, activeTaskCount = 0),
        )
        assertEquals(
            AgentPresenceState.WORKING,
            deriveAgentPresenceState(pendingApprovalCount = 0, isStreaming = false, activeTaskCount = 1),
        )
        assertEquals(
            AgentPresenceState.IDLE,
            deriveAgentPresenceState(pendingApprovalCount = 0, isStreaming = false, activeTaskCount = 0),
        )
    }

    @Test
    fun welcomeCanvasDisplaysDreamAndEngineSuggestionsWithTapAndDismiss() {
        val dreamReport = AgentDreamReport(
            generatedAt = 1_700_000_000_000L,
            nextDaySignals = listOf(
                AgentDreamNextDaySignal(
                    kind = AgentDreamSignalKind.CALENDAR,
                    itemCount = 2,
                    priority = 95,
                ),
            ),
        )
        val suggestions = AgentSuggestionEngine.generate(
            input = AgentSuggestionInput(hourOfDay = 9, enabledRoutineCount = 1),
            report = dreamReport,
        )
        var selected: Pair<AgentSuggestion, String>? = null
        val dismissed = mutableListOf<String>()

        compose.setContent {
            MuseTheme {
                AgentWelcomeCanvas(
                    assistantName = "Mulin",
                    suggestions = suggestions,
                    onSelectSuggestion = { suggestion, prompt -> selected = suggestion to prompt },
                    onDismissSuggestion = { dismissed += it },
                )
            }
        }

        compose.onNodeWithTag(AGENT_WELCOME_SUGGESTIONS_TAG).assertIsDisplayed()
        compose.onNodeWithTag("agent-suggestion-dream_calendar").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals("dream_calendar", selected?.first?.id)
            assertEquals(true, selected?.second?.isNotBlank())
        }

        compose.onNodeWithTag("agent-suggestion-dismiss-dream_calendar").performClick()
        compose.runOnIdle {
            assertEquals(listOf("dream_calendar"), dismissed)
        }
    }

    @Test
    fun floatingHeaderShowsPresenceDotOnlyWhenActiveOrNeedsAttention() {
        val assistant = AssistantEntity(id = "bot-1", name = "Mulin")
        compose.setContent {
            MuseTheme {
                AgentFloatingHeader(
                    assistant = assistant,
                    leadingIcon = MuseIcons.menu,
                    leadingLabel = "Menu",
                    onLeadingClick = {},
                    onOpenProfile = {},
                    onOpenSearch = {},
                    quickActions = emptyList(),
                    sessionRows = emptyList(),
                    toolRows = emptyList(),
                    hasActivity = false,
                    presenceState = AgentPresenceState.IDLE,
                )
            }
        }
        compose.onNodeWithTag(AGENT_HEADER_PRESENCE_DOT_TAG, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun floatingHeaderRendersPresenceDotWhenWorking() {
        val assistant = AssistantEntity(id = "bot-1", name = "Mulin")
        compose.setContent {
            MuseTheme {
                AgentFloatingHeader(
                    assistant = assistant,
                    leadingIcon = MuseIcons.menu,
                    leadingLabel = "Menu",
                    onLeadingClick = {},
                    onOpenProfile = {},
                    onOpenSearch = {},
                    quickActions = emptyList(),
                    sessionRows = emptyList(),
                    toolRows = emptyList(),
                    hasActivity = true,
                    presenceState = AgentPresenceState.WORKING,
                )
            }
        }
        compose.onNodeWithTag(AGENT_HEADER_PRESENCE_DOT_TAG, useUnmergedTree = true).assertIsDisplayed()
    }
}
