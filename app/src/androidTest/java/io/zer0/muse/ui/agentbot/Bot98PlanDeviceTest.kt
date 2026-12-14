package io.zer0.muse.ui.agentbot

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotTaskStatus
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

            openPhoneTaskDetails()
            botUi.waitFor(botUi.tag("bot98_planbar_detail"))
            botUi.waitFor(botUi.tag("bot98_planbar_stop")).performClick()
            val confirm = botUi.waitFor(botUi.tag("bot98_planbar_confirm_stop"))
            assertEquals(BotTaskStatus.RUNNING, awaitPlan(plans).task.status)
            botUi.screenshot("goal-stop-confirmation")

            confirm.performClick()
            val stopped = awaitPlan(plans) { it.task.status == BotTaskStatus.CANCELLED }
            assertEquals(active.task.taskId, stopped.task.taskId)
            botUi.waitUntil { heldTool in bot.toolStops }
            assertEquals(listOf(runId), bot.runs(active.task.taskId).map { it.runId })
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

        openPhoneTaskDetails()
        botUi.waitFor(botUi.tag("bot_live_panel_detail"))
        botUi.tag("bot_live_panel_cancel").performScrollTo().assertIsDisplayed().performClick()
        val confirm = botUi.waitFor(botUi.tag("bot_live_panel_confirm_cancel"))
        assertEquals(BotLivePhase.RUNNING, bot.states().single().phase)
        assertTrue(runBlocking { bot.ledger.canExecute(permit) })
        botUi.screenshot("task-stop-confirmation")

        confirm.performClick()
        botUi.waitUntil {
            bot.states().single().phase == BotLivePhase.CANCELLED && bot.toolStops.toList() == listOf(heldTool)
        }
        assertFalse(runBlocking { bot.ledger.canExecute(permit) })
        assertEquals(listOf(taskId), bot.states().map { it.binding.taskId })
        assertEquals(1, bot.runs(taskId).size)
        assertEquals(listOf(heldTool), bot.toolStarts.toList())
        botUi.screenshot("task-stopped")
    }

    private fun previewText(value: String) = compose.onNode(insidePreview and hasText(value), useUnmergedTree = true)

    private fun openPhoneTaskDetails() {
        botUi.waitFor(botUi.tag("bot_live_panel_open")).performClick()
        botUi.waitFor(botUi.tag("bot98_planbar_open_detail")).performClick()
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
