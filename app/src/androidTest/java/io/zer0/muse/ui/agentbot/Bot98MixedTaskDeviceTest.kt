package io.zer0.muse.ui.agentbot

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentStreamCoordinator
import io.zer0.muse.data.agentbot.BotGoalControlState
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotTaskStatus
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Bot98MixedTaskDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val ui = Bot98ConversationHarness(compose)

    @Test
    fun twoActualTasksRequireASelectionAndExplicitReferenceOverridesIt() =
        ui.withBot(live = true, loopbackResponse = ::planResponse, holdNewRuns = true) { bot ->
            val goalId = createGoal(bot)
            val nativeId = createNativeResearch(bot)
            assertTrue(bot.runs(goalId).isEmpty())
            assertTrue(bot.runs(nativeId).isEmpty())

            ui.send("先停一下")
            waitForStage(bot, "ambiguous-pause-reply") { latestReply(bot) == ui.label(R.string.bot_live_panel_choose) }
            assertEquals(BotGoalControlState.RUNNING, goal(bot).control)
            assertEquals(0L, bot.states().single().controlSequence)

            selectGoalFromPanel(bot, goalId)
            ui.send("进展如何")
            waitForStage(bot, "selected-goal-status") { latestReply(bot).contains(PLAN_TITLE) }
            assertFalse(latestReply(bot).contains(RESEARCH_TOPIC))

            ui.send("先停一下")
            waitForStage(bot, "selected-goal-paused") { goal(bot).control == BotGoalControlState.PAUSED }
            assertEquals(0L, bot.states().single().controlSequence)

            ui.send("继续任务")
            waitForStage(bot, "selected-goal-resumed") { goal(bot).control == BotGoalControlState.RUNNING }
            assertEquals(0L, bot.states().single().controlSequence)

            val namedPause = "暂停任务 #$nativeId"
            ui.send(namedPause)
            waitForStage(bot, "explicit-native-pause") { commandFor(bot, nativeId, namedPause) == BotLiveCommandKind.PAUSE }
            assertEquals(BotGoalControlState.RUNNING, goal(bot).control)
            assertEquals(goalId, bot.viewModel.liveConversation.selected.value)

            ui.send("取消任务")
            waitForStage(bot, "selected-goal-cancelled") { goal(bot).task.status == BotTaskStatus.CANCELLED }
            assertEquals(1L, bot.states().single().controlSequence)
            assertEquals(setOf(goalId, nativeId), bot.taskIds())
        }

    @Test
    fun sentAdoptedSuggestionSupplementsTheSelectedRunningGoal() {
        ui.prepareWindow()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        BotLiveConversationDeviceFixture(context, loopbackResponse = ::planResponse).use { bot ->
            BotLiveFeatures.setEnabled(bot.botId, true)
            val mounted = mutableStateOf(true)
            compose.setContent { if (mounted.value) bot.Screen() }
            try {
                waitForSession(bot)
                val goalId = createGoal(bot)
                // Wait for the screen's scheduler to claim this run and reach the held tool.
                waitForStage(bot, "goal-run-at-held-tool") {
                    bot.goalRuns().any { it.task.taskId == goalId && it.task.status == BotTaskStatus.RUNNING && it.runId != null } &&
                        BotLiveConversationDeviceFixture.FIRST_EXPRESSION in bot.toolStarts
                }
                val runId = checkNotNull(goal(bot).runId)
                val nativeId = createNativeResearch(bot)
                compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
                bot.reopen()
                bot.seedComposerDraft(SUPPLEMENT, fromPrediction = true)
                compose.runOnIdle { mounted.value = true }
                waitForSession(bot)
                waitForStage(bot, "adopted-draft-restored") {
                    bot.viewModel.composer.value.fromPrediction && goal(bot).runId == runId
                }
                selectGoalFromPanel(bot, goalId)

                assertTrue(bot.queuedInstructions(goalId).isEmpty())
                assertEquals(0L, bot.states().single().controlSequence)
                ui.sendButton.performClick()
                waitForStage(bot, "supplement-queued-on-goal") { bot.queuedInstructions(goalId).singleOrNull()?.text == SUPPLEMENT }
                assertEquals(runId, bot.queuedInstructions(goalId).single().runId)
                assertEquals(listOf(runId), bot.runs(goalId).map { it.runId })
                assertEquals(0L, bot.states().single().controlSequence)
                assertEquals(setOf(goalId, nativeId), bot.taskIds())
                assertEquals(1, bot.messages().count { it.role == MessageRole.USER && it.content == SUPPLEMENT })
            } finally {
                compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
            }
        }
    }

    @Test
    fun unsolicitedModelDispatchFromGreetingDoesNotCreateATask() =
        ui.withBot(live = true, foregroundResponse = { input ->
            if (input != GREETING) null else flowOf(
                ChatStreamEvent.ContentDelta("你好，今天想聊什么？"),
                ChatStreamEvent.ToolCallDelta(
                    0, "unexpected-mission", AgentStreamCoordinator.TOOL_LAUNCH_MISSION,
                    """{"goal":"合成派工","acceptance":"不应建立任务"}""",
                ),
                ChatStreamEvent.Done("stop"),
            )
        }) { bot ->
            ui.send(GREETING)
            ui.waitUntil { latestReply(bot) == "你好，今天想聊什么？" && !bot.viewModel.streaming.value.active }
            assertEquals(listOf(GREETING), bot.foregroundInputs.toList())
            assertTrue(bot.taskIds().isEmpty())
            assertTrue(bot.backgroundRequests.isEmpty())
        }

    private fun waitForSession(bot: BotLiveConversationDeviceFixture) =
        waitForStage(bot, "conversation-bound") { bot.viewModel.boundSessionId.value == bot.sessionId && ui.editor.isDisplayed() }

    private fun selectGoalFromPanel(bot: BotLiveConversationDeviceFixture, goalId: String) {
        ui.hideIme()
        ui.waitFor(ui.tag("bot_live_panel_open")).performClick()
        val row = ui.tag("bot_live_panel_task_$goalId")
        val inline = compose.onNode(hasTestTag("bot98_planbar_inline"))
        waitForStage(bot, "goal-picker-open") {
            bot.viewModel.liveConversation.selected.value == goalId || row.isDisplayed() || inline.isDisplayed()
        }
        if (bot.viewModel.liveConversation.selected.value != goalId) {
            if (!row.isDisplayed() && inline.isDisplayed()) {
                val switchTask = ui.uiLabel(R.string.bot_live_panel_tasks) and hasClickAction()
                inline.performScrollToNode(switchTask)
                ui.waitFor(
                    compose.onNode(switchTask and hasAnyAncestor(hasTestTag("bot98_planbar_inline"))),
                ).performClick()
            }
            ui.waitFor(row).performClick()
            val detail = ui.waitFor(ui.tag("bot98_planbar_detail"))
            compose.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            ui.waitUntil { !detail.isDisplayed() }
        }
        waitForStage(bot, "goal-selected") { bot.viewModel.liveConversation.selected.value == goalId }
    }

    private fun createGoal(bot: BotLiveConversationDeviceFixture): String {
        ui.send(PLAN_REQUEST)
        ui.hideIme()
        val open = ui.action(R.string.bot98_planview_open)
        waitForStage(bot, "plan-card-open") { open.isDisplayed() }
        open.performClick()
        val ready = hasAnyAncestor(hasTestTag("bot98_planview_fullscreen")) and
            ui.uiLabel(R.string.bot98_planview_execute) and hasClickAction() and isEnabled()
        val execute = compose.onNode(ready)
        waitForStage(bot, "plan-execute-button", ready) { execute.isDisplayed() }
        execute.performClick()
        waitForStage(bot, "goal-accepted") { bot.goalRuns().size == 1 }
        return goal(bot).task.taskId
    }

    private fun createNativeResearch(bot: BotLiveConversationDeviceFixture): String {
        ui.send(RESEARCH)
        waitForStage(bot, "native-research-accepted") { bot.states().size == 1 }
        return bot.states().single().binding.taskId
    }

    private fun commandFor(bot: BotLiveConversationDeviceFixture, taskId: String, text: String): BotLiveCommandKind? =
        bot.messages().lastOrNull { it.role == MessageRole.USER && it.content == text }
            ?.let { bot.command(taskId, it.id.toString())?.kind }

    private fun goal(bot: BotLiveConversationDeviceFixture): BotGoalPlanRun = bot.goalRuns().single()

    private fun latestReply(bot: BotLiveConversationDeviceFixture): String =
        bot.messages().lastOrNull { it.role == MessageRole.ASSISTANT }?.content.orEmpty()

    private fun waitForStage(
        bot: BotLiveConversationDeviceFixture,
        stage: String,
        matcher: SemanticsMatcher? = null,
        condition: () -> Boolean,
    ) {
        try {
            ui.waitUntil(condition)
        } catch (timeout: ComposeTimeoutException) {
            val matches = matcher?.let {
                runCatching {
                    val merged = compose.onAllNodes(it).fetchSemanticsNodes().size
                    val unmerged = compose.onAllNodes(it, useUnmergedTree = true).fetchSemanticsNodes().size
                    "mergedMatches=$merged; unmergedMatches=$unmerged"
                }.getOrElse { error -> "matcher diagnostic failed: ${error.javaClass.simpleName}" }
            }.orEmpty()
            val state = runCatching {
                val goals = bot.goalRuns().map { "${it.task.status}/${it.control}/${it.runId != null}" }
                val native = bot.states().map { "${it.phase}/${it.controlSequence}" }
                "sessionBound=${bot.viewModel.boundSessionId.value == bot.sessionId}; " +
                    "selected=${bot.viewModel.liveConversation.selected.value}; goals=$goals; native=$native; " +
                    "lastRole=${bot.messages().lastOrNull()?.role}; " +
                    "modelRequests=${bot.backgroundRequests.size}; heldToolStarted=${BotLiveConversationDeviceFixture.FIRST_EXPRESSION in bot.toolStarts}"
            }.getOrElse { error -> "state diagnostic failed: ${error.javaClass.simpleName}" }
            val screenshot = runCatching { ui.screenshot("mixed-$stage-failure") }
                .exceptionOrNull()?.let { "screenshot failed: ${it.javaClass.simpleName}" }.orEmpty()
            throw AssertionError("Mixed task stage $stage timed out. $matches. $state. $screenshot", timeout)
        }
    }

    private fun planResponse(request: String): String? {
        if (!request.contains(PLAN_REQUEST)) return null
        val content = JsonPrimitive(
            """
            ```bot-goal-plan
            {"schema":1,"title":"$PLAN_TITLE","objective":"了解两个词典的基本特点。","scope":"只看测试样本。",
             "steps":["列出样本","汇总差异"],"deliverable":"比较记录","acceptance":["列明样本"]}
            ```
            """.trimIndent(),
        )
        return """{"choices":[{"index":0,"message":{"role":"assistant","content":$content},"finish_reason":"stop"}]}"""
    }

    private companion object {
        const val PLAN_TITLE = "词典样本比较"
        const val PLAN_REQUEST = "先给我一份计划，比较词典样本。"
        const val RESEARCH_TOPIC = "风筝绘图工具"
        const val RESEARCH = "帮我研究一下风筝绘图工具，整理成一份 Markdown 报告，保存到工作区。"
        const val SUPPLEMENT = "也比较一下离线能力"
        const val GREETING = "你好"
    }
}
