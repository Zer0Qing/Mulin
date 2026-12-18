package io.zer0.muse.ui.common

import android.app.Application
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import io.zer0.muse.R
import io.zer0.muse.ui.channel.CopyableTokenChip
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.settings.ragOverlapLimit
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.AgentPlanStep
import io.zer0.muse.ui.taskcard.AgentPlanStepStatus
import io.zer0.muse.ui.taskcard.PlanCard
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ResilienceControlsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun wizardDoesNotReportCopyWhenClipboardIsMissingOrDenied() {
        val missing = object : ContextWrapper(compose.activity) {
            override fun getSystemService(name: String): ClipboardManager? = null
        }
        val denied = object : ContextWrapper(compose.activity) {
            override fun getSystemService(name: String): ClipboardManager = throw SecurityException()
        }
        val service = mutableStateOf<Context>(missing)
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalContext provides service.value) {
                    CopyableTokenChip("event")
                }
            }
        }
        try {
            for (context in listOf(missing, denied, compose.activity)) {
                compose.runOnIdle {
                    MuseToast.clear()
                    service.value = context
                }
                compose.onNodeWithText("event").performClick()
                val expected = if (context === compose.activity) {
                    context.getString(R.string.channel_wizard_copied, "event")
                } else {
                    context.getString(R.string.chat_copy_failed)
                }
                compose.runOnIdle { assertEquals(expected, MuseToast.message.value?.text) }
            }
        } finally {
            MuseToast.clear()
        }
    }

    @Test
    fun failedWorkbenchDeleteStaysOpenUntilRetrySucceeds() {
        var attempts = 0
        val visible = mutableStateOf(true)
        compose.setContent {
            MuseTheme {
                if (visible.value) {
                    io.zer0.muse.ui.agentbot.WorkbenchDeleteDialog(
                        targetId = "candidate",
                        title = "Remove",
                        itemName = "Notes",
                        delete = { ++attempts == 2 },
                        onDismiss = { visible.value = false },
                    )
                }
            }
        }
        val confirm = compose.onNode(hasText("Remove") and hasClickAction())
        confirm.performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.resilience_delete_failed)).assertIsDisplayed()
        confirm.performClick()
        compose.runOnIdle {
            assertEquals(2, attempts)
            assertTrue(!visible.value)
        }
    }

    @Test
    fun shortMultilineStepKeepsItsPreviewAfterClosingTheResult() {
        val result = "one\ntwo\nthree\nfour"
        val step = AgentPlanStep("id", "Step", status = AgentPlanStepStatus.FAILED, result = result)
        compose.setContent { MuseTheme { PlanCard(AgentPlan("plan", "Plan", listOf(step))) } }
        compose.onNodeWithText("Plan").performClick()
        val inDialog = hasAnyAncestor(isDialog())
        val preview = compose.onNode(hasText(result) and !inDialog, useUnmergedTree = true)
        val fullResult = compose.onNode(hasText(result) and inDialog, useUnmergedTree = true)
        fun lineCount(node: androidx.compose.ui.test.SemanticsNodeInteraction): Int {
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            return layouts.single().lineCount
        }
        assertEquals(3, lineCount(preview))
        val action = compose.onNodeWithText(compose.activity.getString(R.string.ux91_planui_view_result))
        action.assertHasClickAction().performClick()
        assertEquals(4, lineCount(fullResult))
        compose.onNodeWithText(compose.activity.getString(R.string.common_close)).performClick()
        fullResult.assertDoesNotExist()
        assertEquals(3, lineCount(preview))
    }

    @Test
    fun overlapRangeAndCancelledPreviewRespectCommittedValue() {
        assertEquals(99, ragOverlapLimit(100))
        assertEquals(199, ragOverlapLimit(200))
        assertEquals(200, ragOverlapLimit(2000))
        val preview = mutableFloatStateOf(0.25f)
        var commits = 0
        var changes = 0
        compose.setContent {
            MuseTheme {
                MuseSlider(
                    value = preview.floatValue,
                    onValueChange = {
                        preview.floatValue = it
                        changes++
                    },
                    onValueChangeFinished = { commits++ },
                    accessibilityLabel = "threshold",
                )
            }
        }
        val slider = compose.onNodeWithContentDescription("threshold")
        slider.performTouchInput {
            down(Offset(width * 0.25f, centerY))
            moveTo(Offset(width * 0.75f, centerY))
            cancel()
        }
        compose.runOnIdle {
            assertTrue(changes > 0)
            assertEquals(0.25f, preview.floatValue, 0f)
            assertEquals(0, commits)
        }
        slider.performTouchInput { click(center) }
        compose.runOnIdle { assertEquals(1, commits) }
    }

    @Test
    fun dataFailureRetriesOnlyOnceAndThenAllowsManualRecovery() {
        var calls = 0
        val load = {
            calls++
            check(calls >= 3)
            "ready"
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MuseTheme {
                RegionErrorBoundary("test", autoRetryDelayMs = 100, data = load) { Text(it) }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { assertEquals(2, calls) }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.common_retry)).performClick()
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("ready").assertIsDisplayed()
        assertEquals(3, calls)
    }

    @Test
    fun removingRegionCancelsItsDelayedRetry() {
        val visible = mutableStateOf(true)
        var calls = 0
        val fail: () -> String = {
            calls++
            error("failed")
        }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MuseTheme {
                if (visible.value) RegionErrorBoundary("test", autoRetryDelayMs = 500, data = fail) { Text(it) }
            }
        }
        compose.mainClock.advanceTimeBy(50)
        compose.runOnIdle { visible.value = false }
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle { assertEquals(1, calls) }
    }
}
