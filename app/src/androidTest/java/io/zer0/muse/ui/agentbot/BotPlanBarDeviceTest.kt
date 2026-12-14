package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalControlCommand
import io.zer0.muse.data.agentbot.BotGoalControlState
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotGoalStepProgress
import io.zer0.muse.data.agentbot.BotGoalStepState
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.withAppLanguage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotPlanBarDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun currentActionOpensSameRunAndOldStopConfirmationCannotAffectNewRun() {
        var run by mutableStateOf(fixtureRun())
        val commands = mutableListOf<Pair<String?, BotGoalControlCommand>>()
        val navigation = BotPlanBarNavigation()
        compose.setContent {
            MuseTheme {
                Column {
                    navigation.action?.let { action ->
                        BotPlanBarHeaderAction(action) { navigation.request = action.target }
                    }
                    BotLiveConversationContent(
                        rows = emptyList(),
                        choiceIds = emptyList(),
                        selectedId = null,
                        enabled = true,
                        onChoose = {},
                        onDismissChoice = {},
                        onSelect = {},
                        onControl = { _, _ -> },
                        planBarTasks = listOf(BotPlanBarTask.Goal(run)),
                        navigation = navigation,
                        onGoalControl = { current, command -> commands.add(current.runId to command) },
                    )
                }
            }
        }

        compose.onNodeWithTag("bot98_planbar_current_action").performClick()
        compose.onNodeWithTag("bot98_planbar_inline").assertIsDisplayed()
        compose.onNodeWithTag("bot98_planbar_open_detail").performClick()
        compose.onNodeWithTag("bot98_planbar_detail").assertIsDisplayed()
        compose.onNodeWithTag("bot98_planbar_stop").performClick()
        compose.runOnIdle { run = run.copy(runId = "new-attempt") }
        compose.onNodeWithTag("bot98_planbar_confirm_stop").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(emptyList<Pair<String?, BotGoalControlCommand>>(), commands) }
    }

    @Test
    fun thePlanBarStopConfirmsTheDisplayedRun() {
        val run = fixtureRun()
        val commands = mutableListOf<Pair<String?, BotGoalControlCommand>>()
        compose.setContent {
            MuseTheme {
                BotLiveConversationContent(
                    rows = emptyList(),
                    choiceIds = emptyList(),
                    selectedId = null,
                    enabled = true,
                    onChoose = {},
                    onDismissChoice = {},
                    onSelect = {},
                    onControl = { _, _ -> },
                    planBarTasks = listOf(BotPlanBarTask.Goal(run)),
                    onGoalControl = { current, command -> commands.add(current.runId to command) },
                )
            }
        }

        compose.onNodeWithTag("bot_live_panel_open").performClick()
        compose.onNodeWithTag("bot98_planbar_stop").performClick()
        compose.onNodeWithTag("bot98_planbar_confirm_stop").performClick()
        compose.runOnIdle { assertEquals(listOf(run.runId to BotGoalControlCommand.STOP), commands) }
    }

    @Test
    fun inlineStepsKeepTheProductionComposerEditableAndPreviewNeedsAnExplicitTap() {
        val run = fixtureRun()
        val navigation = BotPlanBarNavigation()
        var composer by mutableStateOf(AgentBotUiState.Composer(botId = "fixture"))
        var sent = ""
        var viewed: BotGoalPlan? = null
        val english = ApplicationProvider.getApplicationContext<Context>().withAppLanguage("en")
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme {
                    AgentConversationFooterLayout(
                        modifier = Modifier,
                        suggestions = {},
                        task = {
                            BotLiveConversationContent(
                                rows = emptyList(),
                                choiceIds = emptyList(),
                                selectedId = null,
                                enabled = true,
                                onChoose = {},
                                onDismissChoice = {},
                                onSelect = {},
                                onControl = { _, _ -> },
                                planBarTasks = listOf(BotPlanBarTask.Goal(run)),
                                navigation = navigation,
                                onViewPlan = { viewed = it },
                            )
                        },
                        pendingAction = {},
                    ) {
                        AgentFloatingComposer(
                            composer = composer,
                            busy = AgentBotUiState.Busy(),
                            isStreaming = false,
                            errorText = null,
                            onTextChange = { composer = composer.copy(text = it) },
                            onSend = { sent = composer.text },
                            onPickImages = {},
                            onCapturePhoto = {},
                            onRemoveImage = {},
                            onOpenWorkbench = {},
                            onStartTeach = {},
                            onOpenModel = null,
                            onOpenProviderSettings = null,
                            onOpenRuntimeInstall = null,
                            showMic = false,
                        )
                    }
                }
            }
        }

        compose.onNodeWithTag("bot_live_panel_open").performClick()
        compose.onNodeWithTag("bot98_planbar_inline").assertIsDisplayed()
        compose.onNodeWithTag("bot98_planbar_detail").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).performTextInput("What else is relevant?")
        compose.onNodeWithContentDescription(english.getString(R.string.action_send)).performClick()
        compose.onNodeWithTag("bot98_planbar_inline").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals("What else is relevant?", sent)
            assertEquals(null, viewed)
        }
        compose.onNodeWithTag("bot98_planbar_view_plan").performClick()
        compose.runOnIdle { assertEquals(run.plan, viewed) }
    }

    private fun fixtureRun() = BotGoalPlanRun(
        plan = BotGoalPlan("plan", 1, "Verify the fixture", listOf("Check the fixture"), "draft"),
        task = BotTaskEntity(taskId = "task", status = BotTaskStatus.RUNNING),
        goalId = "goal",
        runId = "original-attempt",
        control = BotGoalControlState.RUNNING,
        steps = listOf(BotGoalStepProgress(0, "Check the fixture", BotGoalStepState.RUNNING, detail = null)),
    )
}
