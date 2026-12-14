package io.zer0.muse.ui.agentbot

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.ui.taskcard.ProgressStepState
import io.zer0.muse.ui.theme.MuseIconSizes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Ui106BotPlanDockDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun largeTextKeepsCloseSeparateFromExpansionAndShowsUndo() {
        val open = mutableStateOf(true)
        val navigation = BotPlanBarNavigation()
        var closes = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f)) {
                    val plan = remember(open.value) { fixturePlan(open = open.value) }
                    Box(Modifier.height(MuseIconSizes.touchTarget * 5)) {
                        Ui106BotPlanDock(
                            navigation = navigation,
                            current = plan.takeIf { it.isOpen },
                            plans = listOf(plan),
                            undo = plan.takeUnless { it.isOpen },
                            visible = true,
                            onToggle = {
                                navigation.expandedInlineKey = plan.key.takeUnless { it == navigation.expandedInlineKey }
                            },
                            onClose = {
                                closes++
                                open.value = false
                                navigation.closeInlinePlan()
                            },
                            onPick = { error("No picker action expected") },
                            onUndo = { open.value = true },
                            onOpenList = { navigation.pickingInlinePlan = true },
                            onOpenManagement = null,
                            useLegacyToggleTag = false,
                        )
                    }
                }
            }
        }

        val summary = compose.onNodeWithTag("ui106_botplan_toggle")
        val close = compose.onNodeWithTag("ui106_botplan_close")
        val steps = compose.onNodeWithTag("bot98_planbar_inline")
        summary.performTouchInput { click() }
        steps.assertIsDisplayed().performScrollToIndex(11)
        compose.onNodeWithText("Step 12").assertIsDisplayed()
        summary.performTouchInput { click() }
        steps.assertDoesNotExist()

        val closeBounds = close.fetchSemanticsNode().boundsInRoot
        val summaryBounds = summary.fetchSemanticsNode().boundsInRoot
        val touchSize = with(compose.density) { MuseIconSizes.touchTarget.roundToPx() }
        assertTrue(closeBounds.width >= touchSize && closeBounds.height >= touchSize)
        assertTrue(closeBounds.left >= summaryBounds.right)
        close.performTouchInput { click() }
        compose.runOnIdle { assertEquals(1, closes) }
        summary.assertDoesNotExist()
        compose.onNodeWithTag("ui106_botplan_undo").assertIsDisplayed().performTouchInput { click() }
        summary.assertIsDisplayed()
    }

    @Test
    fun pickerStillOpensWhenPlanBarIsHiddenAndHasNoCurrentPlan() {
        val navigation = BotPlanBarNavigation().apply { pickingInlinePlan = true }
        val plan = fixturePlan(open = false, canRestore = false)
        compose.setContent {
            MaterialTheme {
                Ui106BotPlanDock(
                    navigation = navigation,
                    current = plan.takeIf { navigation.expandedInlineKey == it.key },
                    plans = listOf(plan),
                    undo = null,
                    visible = false,
                    onToggle = navigation::closeInlinePlan,
                    onClose = { error("A historical plan is read-only") },
                    onPick = {
                        navigation.pickingInlinePlan = false
                        navigation.expandedInlineKey = it.key
                    },
                    onUndo = { error("No undo action expected") },
                    onOpenList = { navigation.pickingInlinePlan = true },
                    onOpenManagement = null,
                    useLegacyToggleTag = false,
                )
            }
        }

        compose.onNodeWithText(plan.title).assertIsDisplayed().performTouchInput { click() }
        compose.onNodeWithText("Step 1").assertIsDisplayed()
        compose.onNodeWithTag("ui106_botplan_close").performTouchInput { click() }
        compose.onNodeWithTag("ui106_botplan_dock").assertDoesNotExist()
    }

    private fun fixturePlan(open: Boolean, canRestore: Boolean = true) = Ui106BotPlanItem(
        key = "card:test",
        createdAt = 1L,
        title = "Review the existing plan and collect the results",
        steps = List(12) { ProgressStepState.PENDING },
        isOpen = open,
        onSetOpen = { error("The fixture handles visibility through the dock callbacks") },
        stepRows = { items(12) { index -> Text("Step ${index + 1}") } },
        canRestore = canRestore,
    )
}
