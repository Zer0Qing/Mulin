package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.data.agentbot.BotLiveBinding
import io.zer0.muse.data.agentbot.BotLiveCommand
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveCommandStatus
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.agentbot.BotTaskEntity
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Ux89TasksPanelDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun deferringKeepsTheExactChoiceAndDistinguishesIdenticalTitles() {
        val first = row("a")
        val second = row("b")
        val choices = mutableStateOf(listOf(first.task.taskId, second.task.taskId))
        val selected = mutableStateOf<String?>(null)
        val chosen = mutableListOf<String>()
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme {
                    BotLiveConversationContent(
                        rows = listOf(first, second), choiceIds = choices.value, selectedId = selected.value,
                        enabled = true, choiceSource = "change", choiceQuote = "Skip the download",
                        onChoose = {
                            chosen += it.task.taskId
                            selected.value = it.task.taskId
                            choices.value = emptyList()
                        },
                        onDismissChoice = {}, onSelect = {}, onControl = { _, _ -> },
                    )
                }
            }
        }
        compose.onNodeWithTag("bot_live_panel_open").performClick()
        compose.onNodeWithText("Your change: Skip the download").assertIsDisplayed()
        compose.onNodeWithText("Task 1").assertIsDisplayed()
        compose.onNodeWithText("Task 2").assertIsDisplayed()
        compose.onNodeWithText("Decide later").performScrollTo().performClick()
        compose.onNodeWithText("Your change is still on hold").assertIsDisplayed()
        compose.runOnIdle { assertEquals(emptyList<String>(), chosen) }
        compose.onNodeWithTag("bot_live_panel_open").performClick()
        compose.onNodeWithTag("bot_live_panel_task_b").performClick()
        compose.runOnIdle { assertEquals(listOf("b"), chosen) }
    }

    @Test
    fun aStalePendingDownloadDoesNotOpenAnotherTask() {
        val first = row("a", "Sample report A")
        val second = row("b", "Sample report B")
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme {
                    BotLiveConversationContent(
                        rows = listOf(first, second), choiceIds = emptyList(), selectedId = null,
                        enabled = true, pendingDownloads = setOf("a", "b"),
                        canOpenPending = { it.task.taskId != "b" },
                        onChoose = {}, onDismissChoice = {}, onSelect = {}, onControl = { _, _ -> },
                    )
                }
            }
        }
        compose.onNodeWithTag("bot_live_panel_open").performClick()
        compose.onNodeWithTag("bot_live_panel_task_b").performClick()
        compose.onNodeWithText("Task or confirmation is no longer available").assertIsDisplayed()
        compose.onNodeWithTag("bot_live_panel_detail").assertDoesNotExist()
    }

    @Test
    fun cancelledTaskKeepsReviewWithoutNewWorkControls() {
        val initial = row("a")
        val closed = initial.copy(
            task = initial.task.copy(status = BotTaskStatus.CANCELLED),
            state = initial.state.copy(
                phase = BotLivePhase.CANCELLED,
                unresolvedActions = 1,
                confirmedSteps = 2,
                updatedAt = 1,
            ),
        )
        val actions = mutableListOf<BotLiveCommandKind>()
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme {
                    BotLiveConversationContent(
                        rows = listOf(closed),
                        choiceIds = emptyList(),
                        selectedId = null,
                        enabled = true,
                        onChoose = {},
                        onDismissChoice = {},
                        onSelect = {},
                        onControl = { _, kind -> actions += kind },
                    )
                }
            }
        }
        compose.onNodeWithTag("bot_live_panel_open").performClick()
        compose.onNodeWithTag("bot_live_panel_review").assertIsDisplayed()
        compose.onNodeWithText("Verified steps: 2").assertDoesNotExist()
        compose.onNodeWithText("Execution history").performScrollTo().performClick()
        compose.onNodeWithText("Verified steps: 2").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("You can still view the task history.").assertDoesNotExist()
        compose.onNodeWithTag("bot_live_panel_view_plan").assertDoesNotExist()
        compose.onNodeWithTag("bot_live_panel_interject").assertDoesNotExist()
        compose.onNodeWithTag("bot_live_panel_cancel").assertDoesNotExist()
        compose.onNodeWithTag("bot_live_work_search").assertDoesNotExist()
        compose.runOnIdle { assertEquals(emptyList<BotLiveCommandKind>(), actions) }
    }

    @Test
    fun narrowKeyboardDockShowsPauseRequestAndAppliedPauseWithDistinctLabels() {
        val initial = row("a", "Collect the public sample report to compare changes over time")
        val state = mutableStateOf(initial.state)
        val commands = mutableStateOf(emptyMap<String, BotLiveCommand>())
        val requests = mutableListOf<BotLiveCommandKind>()
        val pause = BotLiveCommand(
            "a", 1, BotLiveCommandKind.PAUSE, "ui", null, null,
            BotLiveCommandStatus.CLAIMED, null, 0, null,
        )
        compose.setContent {
            RuntimeLocaleProvider("en") {
                MuseTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(
                        LocalDensity provides Density(density.density, fontScale = 1.6f),
                        LocalAgentNarrowKeyboardDock provides remember { mutableIntStateOf(0) },
                    ) {
                        Box(Modifier.width(320.dp)) {
                            BotLiveConversationContent(
                                rows = listOf(initial.copy(state = state.value)), choiceIds = emptyList(),
                                selectedId = null, enabled = true, commands = commands.value,
                                onChoose = {}, onDismissChoice = {}, onSelect = {},
                                onControl = { _, kind -> requests += kind },
                            )
                        }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Pause task").performClick()
        compose.onNodeWithText("Paused").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(listOf(BotLiveCommandKind.PAUSE), requests)
            state.value = initial.state.copy(controlSequence = 1, stateVersion = 2)
            commands.value = mapOf("a" to pause)
        }
        compose.onNodeWithText("Pausing task…").assertIsDisplayed()
        compose.onNodeWithContentDescription("Resume task").assertDoesNotExist()
        compose.runOnIdle {
            state.value = state.value.copy(phase = BotLivePhase.PAUSED, appliedSequence = 1, stateVersion = 3)
        }
        compose.onNodeWithText("Paused").assertIsDisplayed()
        compose.onNodeWithContentDescription("Resume task").assertIsDisplayed()
        compose.onNodeWithTag("bot_live_panel_open").performClick()
        compose.onNodeWithTag("bot_live_panel_detail").assertIsDisplayed()
        compose.onNode(hasText(initial.task.goal) and hasAnyAncestor(hasTestTag("bot_live_panel_detail")))
            .assertIsDisplayed()
    }

    private fun row(id: String, title: String = "Collect the sample report"): BotLiveRow {
        val binding = BotLiveBinding(id, "bot", "session", "message-$id", "", 1, "default", 1)
        return BotLiveRow(
            BotTaskEntity(taskId = id, goal = title, status = BotTaskStatus.RUNNING, nativeLive = true),
            BotLiveState(
                binding = binding, requestRevision = 1, processId = "process", phase = BotLivePhase.RUNNING,
                stateVersion = 1, controlSequence = 0, appliedSequence = 0, lastInputSequence = 0, confirmedSteps = 0,
                lastConfirmedStepId = null, unresolvedActions = 0, revoked = false, eventSequence = 0,
                lastProgressSequence = 0, reviewStateVersion = null, updatedAt = 0,
            ),
        )
    }
}
