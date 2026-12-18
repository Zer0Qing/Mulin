package io.zer0.muse.ui.agentbot

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.TaskRunStatus
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Bot98PlanDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val botUi = Bot98ConversationHarness(compose)
    private val insidePreview = hasAnyAncestor(hasTestTag("bot98_planview_fullscreen"))

    @Test
    fun previewReadsPublishedPlanWithoutStartingWork() =
        botUi.withBot(loopbackResponse = planResponse(REPORT_PATH)) { bot ->
            requestPlan()
            val preview = botUi.waitFor(botUi.action(R.string.bot98_planview_open))
            val original = bot.messages()
            assertEquals(listOf(PLAN_REQUEST), original.filter { it.role == MessageRole.USER }.map { it.content })
            val publishedPlan = original.single { it.role == MessageRole.ASSISTANT }
            assertTrue(PLAN_TITLE in publishedPlan.content)
            assertTrue(REPORT_PATH in publishedPlan.content)
            assertTrue(bot.states().isEmpty())

            preview.performClick()
            botUi.waitFor(botUi.tag("bot98_planview_fullscreen"))
            botUi.waitFor(previewText(OBJECTIVE))
            val reportPath = previewText(REPORT_PATH)
            if (!reportPath.isDisplayed()) reportPath.performScrollTo()
            reportPath.assertIsDisplayed()
            compose.onNode(insidePreview and botUi.uiLabel(R.string.bot98_planview_favorite)).assertHasClickAction()
            compose.onNode(insidePreview and botUi.uiLabel(R.string.bot98_planview_execute)).assertHasClickAction()
            awaitStableCapture()
            botUi.screenshot("plan-preview")

            assertEquals(original.map { it.id }, bot.messages().map { it.id })
            assertTrue(bot.states().isEmpty())
            assertTrue(bot.backgroundRequests.single().contains(PLAN_REQUEST))
            assertTrue(bot.foregroundInputs.isEmpty())
        }

    @Test
    fun planExecutionCanBeStoppedFromItsRunDetails() =
        botUi.withBot(loopbackResponse = planResponse(null)) { bot ->
            requestPlan()
            val source = bot.messages().single { it.role == MessageRole.ASSISTANT }
            botUi.waitFor(botUi.action(R.string.bot98_planview_open)).performClick()
            val execute = insidePreview and botUi.uiLabel(R.string.bot98_planview_execute) and hasClickAction()
            botUi.waitFor(compose.onNode(execute and isEnabled())).performClick()
            val plans = bot.viewModel.observeGoalPlans()
            val accepted = awaitPlan(plans)
            assertEquals(source.id.toString(), accepted.plan.sourceMessageId)
            assertEquals(2, bot.messages().count { it.role == MessageRole.USER })
            assertEquals(PLAN_TITLE, accepted.plan.title)

            bot.scheduler.start(intervalMs = 100)
            val heldTool = BotLiveConversationDeviceFixture.FIRST_EXPRESSION
            botUi.waitUntil { heldTool in bot.toolStarts }
            val active = awaitPlan(plans) { it.task.status == BotTaskStatus.RUNNING && it.runId != null }
            assertEquals(BotTaskStatus.RUNNING, active.task.status)
            val runId = checkNotNull(active.runId)

            val mayExecute = bot.goalPermitCheck(active)
            openGoalControls(active.task.taskId)
            val confirm = cancelThenReopenStop(
                "bot98_planbar_detail", "bot98_planbar_stop", "bot98_planbar_confirm_stop", "goal",
            ) {
                val current = awaitPlan(plans)
                assertEquals(active.task.taskId, current.task.taskId)
                assertEquals(runId, current.runId)
                assertEquals(active.control, current.control)
                assertEquals(BotTaskStatus.RUNNING, current.task.status)
                assertTrue(mayExecute())
                assertTrue(bot.toolStops.isEmpty())
            }
            assertEquals(BotTaskStatus.RUNNING, awaitPlan(plans).task.status)
            assertTrue(mayExecute())
            assertTrue(bot.toolStops.isEmpty())
            botUi.screenshot("goal-stop-confirmation")

            tap(confirm)
            val stopped = awaitPlan(plans) { it.task.status == BotTaskStatus.CANCELLED }
            assertEquals(active.task.taskId, stopped.task.taskId)
            botUi.waitUntil { heldTool in bot.toolStops }
            assertFalse(mayExecute())
            assertEquals(listOf(heldTool), bot.toolStops.toList())
            assertEquals(TaskRunStatus.CANCELLED, bot.runs(active.task.taskId).single().status)
            assertEquals(listOf(runId), bot.runs(active.task.taskId).map { it.runId })
            botUi.screenshot("goal-stopped")
            verifyNoReplay(bot, active.task.taskId, runId, heldTool)
            assertFalse(mayExecute())
            assertEquals(listOf(heldTool), bot.toolStarts.toList())
            assertEquals(2, bot.messages().count { it.role == MessageRole.USER })
        }

    @Test
    fun runningTaskStopRequiresConfirmationAndRevokesItsPermit() = botUi.withBot(live = true) { bot ->
        botUi.send(DIRECT_REQUEST)
        botUi.waitUntil { bot.states().size == 1 }
        botUi.hideIme()
        val taskId = bot.states().single().binding.taskId
        bot.scheduler.start(intervalMs = 100)
        val heldTool = BotLiveConversationDeviceFixture.FIRST_EXPRESSION
        botUi.waitUntil { heldTool in bot.toolStarts }
        val permit = bot.currentPermit(taskId)

        // A single live task opens its controls directly from the conversation status strip.
        val strip = hasAnyAncestor(hasTestTag("bot98_planbar_strip"))
        tap(compose.onNode(hasTestTag("bot_live_panel_open") and strip, useUnmergedTree = true))
        val confirm = cancelThenReopenStop(
            "bot_live_panel_detail", "bot_live_panel_cancel", "bot_live_panel_confirm_cancel", "task",
        ) {
            val state = bot.states().single()
            assertEquals(permit.binding, state.binding)
            assertEquals(permit.controlSequence, state.controlSequence)
            assertEquals(BotLivePhase.RUNNING, state.phase)
            assertEquals(BotTaskStatus.RUNNING, bot.taskStatus(taskId))
            assertTrue(runBlocking { bot.ledger.canExecute(permit) })
            assertTrue(bot.toolStops.isEmpty())
        }
        assertEquals(BotLivePhase.RUNNING, bot.states().single().phase)
        assertTrue(runBlocking { bot.ledger.canExecute(permit) })
        assertTrue(bot.toolStops.isEmpty())
        botUi.screenshot("task-stop-confirmation")

        tap(confirm)
        botUi.waitUntil {
            bot.states().single().phase == BotLivePhase.CANCELLED && bot.toolStops.toList() == listOf(heldTool)
        }
        assertFalse(runBlocking { bot.ledger.canExecute(permit) })
        assertEquals(BotTaskStatus.CANCELLED, bot.taskStatus(taskId))
        val run = bot.runs(taskId).single()
        assertEquals(permit.binding.runId, run.runId)
        assertTrue(TaskRunStatus.isTerminal(run.status))
        assertEquals(listOf(taskId), bot.states().map { it.binding.taskId })
        assertEquals(1, bot.runs(taskId).size)
        assertEquals(listOf(heldTool), bot.toolStarts.toList())
        botUi.screenshot("task-stopped")
        verifyNoReplay(bot, taskId, permit.binding.runId, heldTool)
        assertFalse(runBlocking { bot.ledger.canExecute(permit) })
    }

    private fun previewText(value: String) = compose.onNode(insidePreview and hasText(value), useUnmergedTree = true)

    // Compose idleness does not cover the separate dialog window's entrance animation.
    private fun awaitStableCapture() {
        if (InstrumentationRegistry.getArguments().getString("qa91Screenshots") != "yes") return
        compose.waitForIdle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        var previous: Bitmap? = null
        var sampledAt = 0L
        var matches = 0
        try {
            botUi.waitUntil {
                val now = SystemClock.uptimeMillis()
                if (now - sampledAt < 100L) return@waitUntil false
                sampledAt = now
                val frame = checkNotNull(automation.takeScreenshot())
                val old = previous
                previous = frame
                try {
                    matches = if (old?.sameAs(frame) == true) matches + 1 else 0
                } finally {
                    old?.recycle()
                }
                matches >= 3
            }
        } finally {
            previous?.recycle()
        }
    }

    private fun tap(node: SemanticsNodeInteraction) {
        botUi.waitFor(node)
        compose.waitForIdle()
        node.assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
    }

    private fun openGoalControls(taskId: String) {
        botUi.hideIme()
        val inDock = hasAnyAncestor(hasTestTag("ui106_botplan_dock"))
        val inline = botUi.tag("bot98_planbar_inline")
        if (!inline.isDisplayed()) {
            tap(compose.onNode(hasTestTag("bot_live_panel_open") and inDock, useUnmergedTree = true))
        }
        botUi.waitFor(inline)
        compose.waitForIdle()
        // The record link leaves the dock. Management opens the list that owns the stop controls.
        val tasks = botUi.uiLabel(R.string.bot_live_panel_tasks) and hasClickAction()
        val manage = compose.onNode(tasks and inDock)
        if (!manage.isDisplayed()) inline.performScrollToNode(tasks)
        botUi.waitFor(manage)
        botUi.screenshot("goal-dock")
        tap(manage)
        val row = botUi.waitFor(botUi.tag("bot_live_panel_task_$taskId"))
        botUi.screenshot("goal-task-list")
        tap(row)
    }

    private fun cancelThenReopenStop(
        detailTag: String,
        stopTag: String,
        confirmTag: String,
        stage: String,
        assertRunning: () -> Unit,
    ): SemanticsNodeInteraction {
        val detail = botUi.waitFor(botUi.tag(detailTag))
        val stop = botUi.tag(stopTag)
        val confirm = botUi.tag(confirmTag)
        botUi.waitUntil {
            compose.onAllNodes(hasTestTag(stopTag), useUnmergedTree = true).fetchSemanticsNodes().size == 1
        }
        stop.performScrollTo().assertIsDisplayed()
        botUi.screenshot("$stage-stop-controls")
        tap(stop)
        botUi.waitFor(confirm).assertIsEnabled()
        assertRunning()
        val cancel = botUi.uiLabel(R.string.common_cancel) and hasAnyAncestor(isDialog()) and hasClickAction()
        tap(compose.onNode(cancel))
        botUi.waitUntil { !confirm.isDisplayed() && detail.isDisplayed() }
        assertRunning()
        botUi.screenshot("$stage-stop-dismissed")
        tap(stop.performScrollTo())
        return botUi.waitFor(confirm).assertIsEnabled()
    }

    private fun verifyNoReplay(bot: BotLiveConversationDeviceFixture, taskId: String, runId: String, tool: String) {
        // Keep observing the running scheduler across several 100 ms polls before fixture teardown.
        val since = SystemClock.uptimeMillis()
        botUi.waitUntil {
            assertEquals(BotTaskStatus.CANCELLED, bot.taskStatus(taskId))
            assertEquals(setOf(taskId), bot.taskIds())
            val run = bot.runs(taskId).single()
            assertEquals(runId, run.runId)
            assertTrue(TaskRunStatus.isTerminal(run.status))
            assertEquals(listOf(tool), bot.toolStarts.toList())
            assertEquals(listOf(tool), bot.toolStops.toList())
            SystemClock.uptimeMillis() - since >= 300L
        }
    }

    private fun awaitPlan(
        plans: Flow<List<BotGoalPlanRun>>,
        matches: (BotGoalPlanRun) -> Boolean = { true },
    ): BotGoalPlanRun = runBlocking {
        withTimeout(20_000L) { plans.first { entries -> entries.any(matches) }.single() }
    }

    private fun requestPlan() {
        botUi.send(PLAN_REQUEST)
        botUi.hideIme()
        botUi.waitFor(botUi.tag("bot98_planview_card"))
    }

    private fun planResponse(workspacePath: String?) = { request: String ->
        if (request.contains(PLAN_REQUEST)) {
            val content = JsonPrimitive(planReply(workspacePath))
            """{"choices":[{"index":0,"message":{"role":"assistant","content":$content},"finish_reason":"stop"}]}"""
        } else {
            null
        }
    }

    private companion object {
        const val PLAN_REQUEST = "先给我一份计划，比较两种离线词典。"
        const val DIRECT_REQUEST = "帮我整理风筝样稿"
        const val PLAN_TITLE = "离线词典比较"
        const val OBJECTIVE = "确认两种词典断网时能查哪些内容。"
        const val REPORT_PATH = "research/offline-dictionaries.md"
        fun planReply(workspacePath: String?): String {
            val pathField = workspacePath?.let { ", \"workspaceMarkdownPath\": \"$it\"" }.orEmpty()
            return """
                ```bot-goal-plan
                {
                  "schema": 1,
                  "title": "$PLAN_TITLE",
                  "objective": "$OBJECTIVE",
                  "scope": "只查看随测试提供的样本。",
                  "steps": ["列出两种词典的查询方式", "比较断网时的查询结果"],
                  "deliverable": "一份 Markdown 对照表。",
                  "acceptance": ["注明每条结论对应的样本"]$pathField
                }
                ```
            """.trimIndent()
        }
    }
}
