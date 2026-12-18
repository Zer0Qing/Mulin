package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.data.agentbot.storedTaskSpace
import io.zer0.muse.ui.chat.ComposerWidth
import io.zer0.muse.ui.chat.LocalComposerWidthObserver
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.withAppLanguage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotLiveConversationPanelDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val chinese = context.withAppLanguage("zh")
    private val english = context.withAppLanguage("en")
    private val narrowWidth = 320.dp

    @Test
    fun nativeBotMenuPersistsSeparateOptionsAndDoesNotAddAnIdleTaskStrip() {
        val botId = BotUserActionDeviceFixture.BOT_ID
        val otherBotId = "live-panel-other-fixture"
        BotLiveFeatures.initialize(context)
        val initial = BotLiveFeatures.observe(botId).value
        val other = BotLiveFeatures.observe(otherBotId).value
        BotLiveFeatures.setEnabled(botId, false)
        BotLiveFeatures.setProgress(botId, true)
        BotLiveFeatures.setWeb(botId, false)
        val disabled = BotLiveFeatures.observe(botId).value
        try {
            BotUserActionDeviceFixture(context, arguments = "{}").use { fixture ->
                compose.setContent { fixture.Screen() }
                compose.onNodeWithTag("bot_live_panel_open").assertDoesNotExist()
                compose.onNodeWithContentDescription(chinese.getString(R.string.action_more)).performClick()
                val master = compose.onNodeWithContentDescription(chinese.getString(R.string.bot_live_panel_enabled))
                val progress = compose.onNodeWithContentDescription(chinese.getString(R.string.bot_live_panel_progress))
                val web = compose.onNodeWithContentDescription(chinese.getString(R.string.bot_live_panel_web))
                master.performScrollTo().assertIsOff().performClick()
                progress.performScrollTo().assertIsOn().performClick()
                web.performScrollTo().assertIsOff().performClick()
                val enabled = disabled.copy(enabled = true, progress = false, web = true, enabledEpoch = disabled.enabledEpoch + 1)
                assertEquals(enabled, BotLiveFeatures.observe(botId).value)
                compose.waitForIdle()
                captureBotLiveEvidence(context, "settings")
                master.performScrollTo().assertIsOn().performClick()
                web.performScrollTo().assertIsNotEnabled()
                val disabledAgain = enabled.copy(enabled = false, enabledEpoch = enabled.enabledEpoch + 1)
                assertEquals(disabledAgain, BotLiveFeatures.observe(botId).value)
                assertEquals(other, BotLiveFeatures.observe(otherBotId).value)
            }
        } finally {
            BotLiveFeatures.setEnabled(botId, initial.enabled)
            BotLiveFeatures.setProgress(botId, initial.progress)
            BotLiveFeatures.setWeb(botId, initial.web)
        }
    }

    @Test
    fun pauseAndResumeWaitForLedgerStateAtLargeFontInANarrowPanel() {
        var row by mutableStateOf(task("first", "Find sample records for the research summary"))
        val commands = mutableListOf<BotLiveCommandKind>()
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.6f)) {
                        Box(Modifier.width(narrowWidth)) {
                            BotLiveConversationContent(
                                rows = listOf(row),
                                choiceIds = emptyList(),
                                selectedId = null,
                                enabled = true,
                                onChoose = {},
                                onDismissChoice = {},
                                onSelect = {},
                                onControl = { _, kind -> commands.add(kind) },
                            )
                        }
                    }
                }
            }
        }

        compose.onNodeWithContentDescription(english.getString(R.string.bot_live_panel_pause)).assertIsDisplayed().performClick()
        compose.onNodeWithText(english.getString(R.string.bot_live_panel_paused)).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(BotLiveCommandKind.PAUSE), commands)
            row = row.copy(state = row.state.copy(controlSequence = 1))
        }
        compose.onNodeWithText(english.getString(R.string.bot_live_panel_pending)).assertIsDisplayed()
        compose.waitForIdle()
        captureBotLiveEvidence(context, "pause-pending-narrow")
        compose.onNodeWithContentDescription(english.getString(R.string.bot_live_panel_resume)).assertDoesNotExist()
        compose.runOnIdle {
            row = row.copy(state = row.state.copy(phase = BotLivePhase.PAUSED, stateVersion = 2, appliedSequence = 1))
        }
        compose.onNodeWithContentDescription(english.getString(R.string.bot_live_panel_resume)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(BotLiveCommandKind.PAUSE, BotLiveCommandKind.RESUME), commands) }
    }

    @Test
    fun clarificationOnlySelectsTheTaskTheUserChooses() {
        val rows = listOf(task("first", "查找公开资料"), task("second", "整理示例文件"))
        var choices by mutableStateOf(rows.map { it.task.taskId })
        var activeSelection by mutableStateOf<String?>(null)
        val commands = mutableListOf<BotLiveCommandKind>()
        compose.setContent {
            RuntimeLocaleProvider("zh") {
                MuseTheme {
                    BotLiveConversationContent(
                        rows = rows,
                        choiceIds = choices,
                        selectedId = activeSelection,
                        enabled = true,
                        onChoose = { selected ->
                            activeSelection = selected.task.taskId
                            choices = emptyList()
                        },
                        onDismissChoice = { choices = emptyList() },
                        onSelect = { activeSelection = it?.task?.taskId },
                        onControl = { _, kind -> commands.add(kind) },
                    )
                }
            }
        }

        compose.onNodeWithText(chinese.getString(R.string.bot_live_panel_choose)).assertIsDisplayed()
        compose.onNodeWithTag("bot_live_panel_open").performClick()
        compose.onNodeWithTag("bot_live_panel_task_second").performClick()
        compose.onNodeWithText(
            chinese.getString(R.string.bot_live_panel_addressed_to, chinese.getString(R.string.bot_live_panel_tasks)),
        ).assertIsDisplayed()
        compose.waitForIdle()
        captureBotLiveEvidence(context, "task-selected")
        compose.onNodeWithContentDescription(chinese.getString(R.string.bot_live_panel_clear_selection)).performClick()
        compose.runOnIdle {
            assertEquals(null, activeSelection)
            assertEquals(emptyList<BotLiveCommandKind>(), commands)
        }
    }

    @Test
    fun closingFeatureKeepsReviewAndCancelAndAnOldConfirmationCannotSend() {
        var row by mutableStateOf(
            task("first", "Collect synthetic report").let {
                it.copy(state = it.state.copy(unresolvedActions = 1))
            },
        )
        val commands = mutableListOf<BotLiveCommandKind>()
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme {
                    BotLiveConversationContent(
                        rows = listOf(row),
                        choiceIds = emptyList(),
                        selectedId = null,
                        enabled = false,
                        onChoose = {},
                        onDismissChoice = {},
                        onSelect = {},
                        onControl = { _, kind -> commands.add(kind) },
                    )
                }
            }
        }

        compose.onNodeWithContentDescription(english.getString(R.string.bot_live_panel_resume)).assertDoesNotExist()
        compose.onNodeWithTag("bot_live_panel_open").performClick()
        compose.onNodeWithTag("bot_live_panel_detail").assertExists()
        compose.onNodeWithTag("bot_live_panel_interject").assertDoesNotExist()
        compose.onNodeWithTag("bot_live_panel_review").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("bot_live_panel_cancel").performScrollTo().performClick()
        compose.runOnIdle { row = row.copy(state = row.state.copy(stateVersion = row.state.stateVersion + 1)) }
        compose.onNodeWithTag("bot_live_panel_confirm_cancel").assertIsNotEnabled()
        compose.onNodeWithText(english.getString(R.string.bot_live_panel_changed)).assertIsDisplayed()
        compose.onNodeWithText(english.getString(R.string.common_cancel)).performClick()
        compose.onNodeWithTag("bot_live_panel_cancel").performScrollTo().performClick()
        compose.onNodeWithTag("bot_live_panel_confirm_cancel").performClick()
        compose.onNodeWithText(english.getString(R.string.bot_live_panel_cancelled)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(BotLiveCommandKind.CANCEL), commands) }
    }

    @Test
    fun nativeRunUsesConfirmedActionWithoutEchoAndTracksMeasuredComposerWidth() {
        val request = "Find public reports and save a Markdown comparison in the workspace"
        var live by mutableStateOf(task("width-fixture", request))
        val step = AgentBotUiState.TaskStepUi(
            stepId = "persisted-step", stepIndex = 0, toolName = "web", displayLabel = "web",
            status = StepExecutionStatus.SUCCEEDED,
        )
        val row = AgentBotUiState.TaskRow(live.task.taskId, request, live.task.status, revision = 1, steps = listOf(step))
        val nativeStatus = mutableStateOf(mapOf(row.taskId to BotCasualLiveStatus(1, R.string.bot_live_panel_running)))
        val navigation = BotPlanBarNavigation()
        var expanded by mutableStateOf(false)
        var historyOpens = 0
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme {
                    CompositionLocalProvider(LocalComposerWidthObserver provides navigation::observeComposerWidth) {
                        Column(Modifier.width(narrowWidth)) {
                            BotCasualTaskStatus(row, true, nativeStatus, {}, anchoredToSource = true)
                            BotLiveConversationContent(
                                rows = listOf(live), choiceIds = emptyList(), selectedId = null, enabled = true,
                                onChoose = {}, onDismissChoice = {}, onSelect = {}, onControl = { _, _ -> },
                                recordedTasks = mapOf(row.taskId to row), navigation = navigation,
                            )
                            ComposerWidth(expanded) { modifier ->
                                Box(modifier.height(48.dp).testTag("fixture_composer_island"))
                            }
                            navigation.action?.let { BotPlanBarHeaderAction(it, onOpen = {}) }
                            BotCasualTaskStatus(row, true, nativeStatus, { historyOpens++ })
                        }
                    }
                }
            }
        }
        val strip = compose.onNodeWithTag("bot98_planbar_strip", useUnmergedTree = true)
        val island = compose.onNodeWithTag("fixture_composer_island", useUnmergedTree = true)
        val header = compose.onNodeWithTag("bot98_planbar_current_action")
        val historyLabel = english.getString(
            R.string.ux91_casual_task_status, english.getString(R.string.bot_live_panel_running), request,
        )
        compose.onNodeWithText(request).assertDoesNotExist()
        header.assertDoesNotExist()
        assertEquals(island.fetchSemanticsNode().boundsInRoot.width, strip.fetchSemanticsNode().boundsInRoot.width, 1f)
        compose.onNodeWithText(historyLabel).performClick()
        compose.runOnIdle {
            assertEquals(1, historyOpens)
            live = live.copy(state = live.state.copy(confirmedSteps = 1, lastConfirmedStepId = step.stepId))
            expanded = true
        }
        header.assertIsDisplayed()
        compose.onNodeWithText(english.getString(R.string.ux91_botfront_web)).assertIsDisplayed()
        compose.onNodeWithText(
            english.getString(
                R.string.bot98_planbar_status_count,
                english.getString(R.string.bot_live_panel_running),
                english.getString(R.string.bot_live_panel_confirmed_steps, 1),
            ),
        ).assertIsDisplayed()
        assertEquals(island.fetchSemanticsNode().boundsInRoot.width, strip.fetchSemanticsNode().boundsInRoot.width, 1f)
    }

    private fun task(id: String, title: String): BotLiveRow {
        val binding =
            BotLiveBinding(id, "fixture-bot", "fixture-session", "message-$id", "run-$id", 1, "default", ProcessWriteGate.generation)
        val task = BotTaskEntity(
            taskId = id,
            botId = binding.botId,
            originSessionId = binding.originSessionId,
            requestMessageId = binding.requestMessageId,
            goal = title,
            status = BotTaskStatus.RUNNING,
            scopedSkillSpaceId = storedTaskSpace(binding.spaceId),
            nativeLive = true,
        )
        return BotLiveRow(
            task,
            BotLiveState(
                binding = binding, requestRevision = 1, processId = "fixture-process", phase = BotLivePhase.RUNNING,
                stateVersion = 1, controlSequence = 0, appliedSequence = 0, lastInputSequence = 0, confirmedSteps = 0,
                lastConfirmedStepId = null, unresolvedActions = 0, revoked = false, eventSequence = 0,
                lastProgressSequence = 0, reviewStateVersion = null, updatedAt = 0,
            ),
        )
    }
}

internal fun captureBotLiveEvidence(context: Context, name: String) {
    if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("botLiveEvidence") != "yes") return
    val automation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation
    val screenshot = checkNotNull(automation.takeScreenshot())
    try {
        context.cacheDir.resolve("bot-live-evidence-$name.png").outputStream().use {
            check(screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally {
        screenshot.recycle()
    }
}
