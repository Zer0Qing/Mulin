package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w320dp-h520dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentProfileActionsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun profileRowsRemainReachableAndMoreOnlyOffersSwitching() {
        val assistant = AssistantEntity("profile-fixture", "Assistant with a longer name")
        val calls = mutableListOf<String>()
        val destinations = mutableListOf<AgentProfileDestination>()
        compose.setContent {
            MuseTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.6f)) {
                    AgentProfileDetailScreen(
                        assistant = assistant,
                        modelStatus = AgentProfileStatus(R.string.agent_profile_model_ready, ready = true),
                        environment = AgentProfileEnvironment(
                            R.string.agent_profile_local,
                            AgentProfileStatus(R.string.agent_profile_local_ready, ready = true),
                        ),
                        channelsConfigured = false,
                        mcpConfigured = false,
                        onBack = {},
                        onShare = { calls.add("share") },
                        onOpenEnvironment = {},
                        onOpenLive = null,
                        onOpenRuntime = {},
                        onOpenWorkspace = {},
                        onOpenWorkbench = { calls.add("workbench") },
                        onSwitchAssistant = { calls.add("switch") },
                        onOpenPersona = {},
                        onOpenModelRouting = {},
                        onNavigate = { destinations.add(it) },
                    )
                }
            }
        }

        compose.onNodeWithText(assistant.name).assertIsDisplayed()
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val workbench = hasText(label(R.string.agent_hub_open_workbench)) and button
        val settings = hasText(label(R.string.agent_profile_settings)) and button
        val popup = hasAnyAncestor(isPopup())

        compose.onNodeWithContentDescription(label(R.string.common_share)).performClick()
        compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
        compose.onAllNodes(workbench).assertCountEquals(1)
        compose.onAllNodes(settings).assertCountEquals(1)
        compose.onNode(workbench and popup).assertDoesNotExist()
        compose.onNode(settings and popup).assertDoesNotExist()
        compose.onNode(hasText(label(R.string.agent_hub_switch_bot)) and button and popup)
            .assertIsDisplayed().performClick()

        compose.onNode(workbench).performScrollTo().assertIsDisplayed().performClick()
        compose.onNode(settings).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf("share", "switch", "workbench"), calls)
            assertEquals(listOf(AgentProfileDestination.ASSISTANT_SETTINGS), destinations)
        }
    }

    private fun label(id: Int) = compose.activity.getString(id)
}
