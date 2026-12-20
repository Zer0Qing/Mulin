package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.zIndex
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.common.animation.LocalMuseSharedScope
import io.zer0.muse.ui.common.animation.MuseFluidSharedHost
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33], qualifiers = "en-w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AgentIdentityMotionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun interruptedImeKeepsTheFullHeightUntilDismissal() {
        val travel = AgentHeaderImeTravel()
        fun step(current: Int, from: Int, to: Int, expected: Float) {
            assertEquals(expected, travel.fraction(current, from, to, reducedMotion = false), 0.001f)
        }
        step(0, 0, 400, 0f)
        step(200, 0, 400, 0.5f)
        step(100, 200, 0, 0.25f)
        step(200, 100, 400, 0.5f)
        step(400, 400, 400, 1f)
        step(300, 400, 0, 0.75f)
        step(0, 400, 0, 0f)
        step(120, 0, 240, 0.5f)
        assertEquals(0f, travel.fraction(120, 240, 0, reducedMotion = true), 0f)
        assertEquals(1f, travel.fraction(120, 0, 240, reducedMotion = true), 0f)
    }

    @Test
    fun hostedHeaderKeepsOneIdentityAndFixedActionsWhileReversing() = followIme(hosted = true)

    @Test
    fun inlineHeaderKeepsOneIdentityAndFixedActionsWhileReversing() = followIme(hosted = false)

    private fun followIme(hosted: Boolean) {
        var progress by mutableFloatStateOf(1f)
        val host = if (hosted) AgentHeaderHost() else null
        val assistant = AssistantEntity("test", "Assistant with a very long display name")
        var opens = 0
        compose.setContent {
            MuseTheme(fontSizeScale = "1.6") {
                Box {
                    CompositionLocalProvider(LocalAgentHeaderProgress provides progress) {
                        AgentConversationHeader(host, false, header = { Header(assistant, null) { opens++ } }) {}
                    }
                    host?.content?.invoke()
                }
            }
        }
        val left = compose.onNodeWithContentDescription("Settings")
        val search = compose.onNodeWithContentDescription(label(R.string.home_drawer_global_search))
        val right = compose.onNodeWithContentDescription(label(R.string.action_more))
        val avatar = compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true)
        val name = compose.onNodeWithTag(AGENT_HEADER_NAME_TAG, useUnmergedTree = true)
        val start = left.fetchSemanticsNode()
        val end = right.fetchSemanticsNode()
        val leftBounds = start.boundsInRoot
        val searchBounds = search.fetchSemanticsNode().boundsInRoot
        val rightBounds = end.boundsInRoot
        val compact = avatar.fetchSemanticsNode().boundsInRoot
        val compactName = name.fetchSemanticsNode().boundsInRoot
        fun frame(fraction: Float) = run {
            compose.runOnIdle { progress = fraction }
            val a = avatar.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val n = name.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(start.id, left.fetchSemanticsNode().id)
            assertEquals(end.id, right.fetchSemanticsNode().id)
            assertEquals(leftBounds, left.fetchSemanticsNode().boundsInRoot)
            assertEquals(searchBounds, search.fetchSemanticsNode().boundsInRoot)
            assertEquals(rightBounds, right.fetchSemanticsNode().boundsInRoot)
            assertTrue(minOf(a.left, n.left) >= leftBounds.right && maxOf(a.right, n.right) <= searchBounds.left)
            a to n
        }
        val middle = frame(0.5f)
        assertTrue(middle.first.width > compact.width && middle.second.top > compactName.top)
        val expanded = frame(0f)
        assertTrue(expanded.first.width > middle.first.width && expanded.second.top > middle.second.top)
        assertEquals(middle, frame(0.5f))
        assertEquals(compact to compactName, frame(1f))
        avatar.performTouchInput { click() }
        name.performTouchInput { click() }
        compose.runOnIdle { assertEquals(2, opens) }
    }

    @Test
    fun profileSharesOnlyWithTheOpeningAssistantAndReturnsToItsHeader() = checkProfile(host = null)

    @Test
    fun profileUsesTheVisibilityScopeOfThePageForTheHostedAvatar() = checkProfile(host = AgentHeaderHost())

    private fun checkProfile(host: AgentHeaderHost?) {
        var open by mutableStateOf(false)
        var assistant by mutableStateOf(AssistantEntity("one", "Same name"))
        var openedFor by mutableStateOf<String?>(null)
        var scale by mutableFloatStateOf(1f)
        lateinit var moving: () -> Boolean
        compose.setContent {
            MuseTheme {
                MuseMotion.WithAnimatorScale(scale) {
                    MuseFluidSharedHost {
                        val shared = requireNotNull(LocalMuseSharedScope.current)
                        moving = { shared.isTransitionActive }
                        Box(Modifier.fillMaxSize()) {
                            AgentProfilePages(
                                open, assistant.id, openedFor, remember { BotPlanBarNavigation() },
                                detail = { Detail(assistant, it) { open = false } },
                            ) { motion ->
                                val header: @Composable () -> Unit = {
                                    Header(assistant, motion) {
                                        openedFor = assistant.id
                                        open = true
                                    }
                                }
                                Box(Modifier.fillMaxSize()) {
                                    AgentConversationHeader(host, false, header, open) {}
                                }
                            }
                            Box(Modifier.zIndex(if (open) -1f else 0f)) {
                                host?.content?.invoke()
                            }
                        }
                    }
                }
            }
        }
        val name = compose.onNodeWithTag(AGENT_HEADER_NAME_TAG, useUnmergedTree = true)
        val avatar = compose.onNodeWithTag(AGENT_HEADER_AVATAR_TAG, useUnmergedTree = true)
        val back = compose.onNodeWithContentDescription(label(R.string.action_back))
        val portraits = compose.onAllNodesWithContentDescription(
            compose.activity.getString(R.string.common_avatar_cd, assistant.name),
            useUnmergedTree = true,
        )
        fun transition(step: String, toProfile: Boolean, shared: Boolean, action: () -> Unit) {
            compose.mainClock.autoAdvance = false
            try {
                action()
                compose.mainClock.advanceTimeBy(64)
                compose.runOnIdle {
                    assertEquals("$step click", toProfile, open)
                    assertEquals("$step shared motion at 64 ms", shared, moving())
                }
                if (shared) portraits.assertCountEquals(2)
            } finally {
                compose.mainClock.autoAdvance = true
            }
            compose.runOnIdle { assertFalse("$step did not settle", moving()) }
            portraits.assertCountEquals(1)
            if (toProfile) {
                back.assertIsDisplayed()
                avatar.assertDoesNotExist()
            } else {
                avatar.assertIsDisplayed()
                back.assertDoesNotExist()
            }
        }
        compose.waitForIdle()
        transition("name", toProfile = true, shared = true) { name.performTouchInput { click() } }
        transition("back", toProfile = false, shared = true) { back.performClick() }
        transition("avatar", toProfile = true, shared = true) { avatar.performTouchInput { click() } }
        compose.runOnIdle { assistant = AssistantEntity("two", "Same name") }
        compose.waitForIdle()
        transition("back after switch", toProfile = false, shared = false) { back.performClick() }
        transition("new assistant", toProfile = true, shared = true) { name.performTouchInput { click() } }
        transition("new assistant back", toProfile = false, shared = true) { back.performClick() }
        compose.runOnIdle { scale = 0f }
        compose.waitForIdle()
        transition("reduced open", toProfile = true, shared = false) { avatar.performTouchInput { click() } }
        transition("reduced back", toProfile = false, shared = false) { back.performClick() }
        name.assertIsDisplayed()
    }

    @Composable
    private fun Header(assistant: AssistantEntity, motion: AgentProfileAvatarMotion?, open: () -> Unit) {
        AgentFloatingHeader(
            assistant = assistant, leadingIcon = MuseIcons.sliders, leadingLabel = "Settings",
            onLeadingClick = {}, onOpenProfile = open, onOpenSearch = {}, quickActions = emptyList(),
            sessionRows = emptyList(), toolRows = emptyList(), hasActivity = false, avatarMotion = motion,
        )
    }

    @Composable
    private fun Detail(assistant: AssistantEntity, motion: AgentProfileAvatarMotion?, back: () -> Unit) {
        val ready = AgentProfileStatus(R.string.agent_profile_local_ready, ready = true)
        AgentProfileDetailScreen(
            assistant = assistant, modelStatus = ready, environment = AgentProfileEnvironment(R.string.agent_profile_local, ready),
            channelsConfigured = false, mcpConfigured = false, onBack = back, onShare = null,
            onOpenEnvironment = {}, onOpenLive = null, onOpenRuntime = {}, onOpenWorkspace = {},
            onOpenWorkbench = {}, onSwitchAssistant = {}, onOpenPersona = {}, onOpenModelRouting = {},
            onNavigate = {}, avatarMotion = motion,
        )
    }

    private fun label(id: Int) = compose.activity.getString(id)
}
