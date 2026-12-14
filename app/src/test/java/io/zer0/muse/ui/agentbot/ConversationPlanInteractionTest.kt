package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.AgentPlanStep
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w360dp-h760dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ConversationPlanInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun closingAnExpandedPlanHidesItAndManualViewingDoesNotEnableTheBar() {
        val navigation = BotPlanBarNavigation()
        val plan = AgentPlan("test", "Trip", listOf(AgentPlanStep("walk", "Walk to the park")), "chat", 1L)
        var entry by mutableStateOf(BotTaskPlanUi("card", plan, open = true))
        var visible by mutableStateOf(true)
        val writes = mutableListOf<Boolean>()
        compose.setContent {
            MuseTheme {
                Ui106BotPlanHost(
                    plans = listOf(entry),
                    onChange = { item, open ->
                        navigation.changePlanVisibility(item.dockKey, open) { done ->
                            writes.add(open)
                            entry = entry.copy(open = open)
                            done(true)
                        }
                    },
                    onOpenInline = {},
                ) {
                    BotLiveConversationContent(
                        rows = emptyList(),
                        choiceIds = emptyList(),
                        selectedId = null,
                        enabled = true,
                        onChoose = {},
                        onDismissChoice = {},
                        onSelect = {},
                        onControl = { _, _ -> error("Viewing a plan must not affect execution") },
                        navigation = navigation,
                        planVisible = visible,
                    )
                }
            }
        }
        val title = compose.onNodeWithText("Trip")
        val step = compose.onNodeWithText("Walk to the park")
        val close = compose.onNodeWithTag("ui106_botplan_close")
        title.assertIsDisplayed().performTouchInput { click() }
        step.assertIsDisplayed()
        close.assertContentDescriptionEquals(compose.activity.getString(R.string.mu317_newplan_close))
            .performTouchInput { click() }
        title.assertDoesNotExist()
        step.assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.ui106_botplan_hidden)).assertIsDisplayed()
        compose.onNodeWithTag("ui106_botplan_undo")
            .assertIsDisplayed()
            .assertContentDescriptionEquals(compose.activity.getString(R.string.ui106_botplan_undo_hide_description, "Trip"))
            .performTouchInput { click() }
        title.assertIsDisplayed()
        step.assertDoesNotExist()
        close.performTouchInput { click() }
        compose.runOnIdle { visible = false }
        compose.onNodeWithTag("ui106_botplan_dock").assertDoesNotExist()
        compose.runOnIdle { navigation.openPlanList = true }
        title.assertIsDisplayed().performTouchInput { click() }
        step.assertIsDisplayed()
        focusKeyboardWindow()
        close.assertContentDescriptionEquals(compose.activity.getString(R.string.ui106_botplan_collapse_details))
            .performSemanticsAction(SemanticsActions.RequestFocus)
        close.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag("ui106_botplan_dock").assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(false, true, false), writes) }
    }

    private fun focusKeyboardWindow() {
        compose.runOnIdle {
            val controller = ReflectionHelpers.getField<ActivityController<ComponentActivity>>(
                shadowOf(compose.activity),
                "controller",
            )
            controller.windowFocusChanged(true)
            InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
            ReflectionHelpers.callInstanceMethod<Unit>(
                compose.activity.window.decorView.viewTreeObserver,
                "dispatchOnTouchModeChanged",
                ClassParameter.from(Boolean::class.java, false),
            )
        }
        compose.mainClock.advanceTimeByFrame()
    }
}
