package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.R
import io.zer0.muse.ui.taskcard.ProgressStepState
import io.zer0.muse.ui.theme.MuseMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w360dp-h760dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BotTaskMotionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun planReversesInFlightAboveAnAnchoredComposer() {
        val navigation = BotPlanBarNavigation()
        compose.setContent { MaterialTheme { PlanAtComposer(navigation) } }
        val summary = compose.onNodeWithTag("ui106_botplan_toggle")
        val composer = compose.onNodeWithTag("test_composer")
        val steps = compose.onNodeWithTag("bot98_planbar_inline")
        val dock = compose.onNodeWithTag("ui106_botplan_dock")
        composer.performClick().assertIsFocused()
        val collapsed = dock.fetchSemanticsNode().boundsInRoot.height
        val summaryBottom = summary.fetchSemanticsNode().boundsInRoot.bottom
        val composerBounds = composer.fetchSemanticsNode().boundsInRoot

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { navigation.expandedInlineKey = "card:one" }
        var partial = collapsed
        repeat(6) {
            compose.mainClock.advanceTimeByFrame()
            partial = dock.fetchSemanticsNode().boundsInRoot.height
        }
        compose.runOnIdle { navigation.closeInlinePlan() }
        compose.mainClock.advanceTimeByFrame()
        compose.waitForIdle()
        summary.performClick()
        compose.mainClock.autoAdvance = true

        val full = dock.fetchSemanticsNode().boundsInRoot.height
        assertTrue("Expected partial reveal, got $collapsed → $partial → $full", partial > collapsed && partial < full)
        assertTrue(steps.fetchSemanticsNode().boundsInRoot.bottom <= summary.fetchSemanticsNode().boundsInRoot.top)
        assertEquals(summaryBottom, summary.fetchSemanticsNode().boundsInRoot.bottom, 1f)
        assertEquals(composerBounds, composer.assertIsFocused().fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun reducedMotionOpensPlanAndLogsOnTheFirstLayout() {
        val navigation = BotPlanBarNavigation()
        compose.setContent {
            MaterialTheme {
                MuseMotion.WithAnimatorScale(0f) {
                    Box(Modifier.fillMaxSize()) {
                        Ui106BotDeskDisclosure("Execution history", animateExpansion = true) {
                            Text("Recorded log")
                        }
                        PlanAtComposer(navigation)
                    }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Execution history").performClick()
        compose.runOnIdle { navigation.expandedInlineKey = "card:one" }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()

        compose.onNodeWithText("Recorded log").assertIsDisplayed()
        compose.onNodeWithText("Read the task").assertIsDisplayed()
        compose.onNodeWithText("Check the result").assertIsDisplayed()

        compose.onNodeWithText("Execution history").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithText("Recorded log").assertDoesNotExist()
    }

    @Test
    fun approvalEmphasisPlaysForNewReceiptAndDoesNotReplayOnReturn() {
        val first = AgentApprovalFeedback.Receipt("original", "read_file", AgentApprovalFeedback.Decision.ALLOWED)
        val second = first.copy(approvalId = "new", decision = AgentApprovalFeedback.Decision.DENIED)
        val receipt = mutableStateOf<AgentApprovalFeedback.Receipt?>(first)
        val displayed = mutableStateOf(true)
        lateinit var observed: State<Float>
        compose.setContent {
            MaterialTheme {
                val emphasis = rememberApprovalReceiptEmphasis(receipt.value)
                SideEffect { observed = emphasis }
                if (displayed.value) {
                    receipt.value?.let { AgentApprovalReceipt(it, emphasis) { receipt.value = null } }
                }
            }
        }
        compose.runOnIdle { assertEquals(0f, observed.value, 0f) }

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { receipt.value = second }
        var peak = 0f
        repeat(4) {
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { peak = maxOf(peak, observed.value) }
        }
        assertTrue(peak > 0f)
        val denied = compose.onNodeWithText(compose.activity.getString(R.string.agent_history_denied))
        denied.assertIsDisplayed()

        compose.mainClock.autoAdvance = true
        compose.runOnIdle { displayed.value = false }
        denied.assertDoesNotExist()
        compose.runOnIdle { displayed.value = true }
        denied.assertIsDisplayed()
        compose.runOnIdle { assertEquals(0f, observed.value, 0f) }
    }

    @Composable
    private fun PlanAtComposer(navigation: BotPlanBarNavigation) {
        val plan = remember {
            Ui106BotPlanItem(
                key = "card:one",
                createdAt = 1L,
                title = "Test plan",
                steps = listOf(ProgressStepState.RUNNING, ProgressStepState.PENDING),
                isOpen = true,
                onSetOpen = {},
                stepRows = {
                    item { Text("Read the task") }
                    item { Text("Check the result") }
                },
            )
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Column {
                Ui106BotPlanDock(
                    navigation = navigation,
                    current = plan,
                    plans = listOf(plan),
                    undo = null,
                    visible = true,
                    onToggle = {
                        navigation.expandedInlineKey = plan.key.takeUnless { it == navigation.expandedInlineKey }
                    },
                    onClose = {},
                    onPick = {},
                    onUndo = {},
                    onOpenList = {},
                    onOpenManagement = null,
                    useLegacyToggleTag = false,
                )
                BasicTextField(
                    value = "Draft",
                    onValueChange = {},
                    modifier = Modifier.align(Alignment.CenterHorizontally).testTag("test_composer"),
                    singleLine = true,
                )
            }
        }
    }
}
