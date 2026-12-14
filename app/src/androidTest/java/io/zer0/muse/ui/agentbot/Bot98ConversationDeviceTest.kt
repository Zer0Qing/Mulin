package io.zer0.muse.ui.agentbot

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotLiveProgressKind
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Bot98ConversationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val botUi = Bot98ConversationHarness(compose)

    @Test
    fun researchAcknowledgementSurvivesImmediateInterjection() = botUi.withBot(live = true) { bot ->
        val acknowledgement = botUi.label(R.string.bot98_ack_research)
        val chinese = InstrumentationRegistry.getInstrumentation().targetContext.withAppLanguage("zh")
        val expectedReplies = linkedSetOf<String>()

        fun rememberCurrentStatus() {
            val row = bot.viewModel.liveConversation.tasks.value.singleOrNull() ?: return
            val confirmedAt = runBlocking { bot.viewModel.liveConversation.latestConfirmedAt(row) }
                ?: row.state.updatedAt.takeUnless { row.state.hasPendingControl }
            expectedReplies += formatBotLiveStatus(
                chinese,
                listOf(BotLiveStatusItem(row.task.goal, row.confirmedStatusLabel(), confirmedAt)),
            )
        }

        botUi.send(RESEARCH)
        botUi.waitFor(userBubble(RESEARCH))
        rememberCurrentStatus()
        botUi.send(INTERJECTION)
        botUi.waitFor(userBubble(INTERJECTION))
        botUi.waitFor(transcriptText(acknowledgement))
        val questionId = bot.messages().single { it.role == MessageRole.USER && it.content == INTERJECTION }.id.toString()
        botUi.waitUntil {
            rememberCurrentStatus()
            bot.messages().any { it.role == MessageRole.ASSISTANT && it.parentMessageId == questionId }
        }
        val task = bot.states().single()
        val reply = bot.messages().single { it.role == MessageRole.ASSISTANT && it.parentMessageId == questionId }
        assertTrue("Progress reply did not reflect the observed task status: ${reply.content}", reply.content in expectedReplies)
        botUi.waitFor(transcriptText(reply.content))
        botUi.waitFor(
            compose.onNode(
                hasContentDescription(botUi.label(R.string.bot98_ack_reaction_description)),
                useUnmergedTree = true,
            ),
        )
        val messages = bot.messages()
        val userMessages = messages.filter { it.role == MessageRole.USER }
        assertEquals(listOf(RESEARCH, INTERJECTION), userMessages.map { it.content })
        val ackIndex = messages.indexOfFirst { it.role == MessageRole.ASSISTANT && it.content == acknowledgement }
        assertTrue(ackIndex > messages.indexOf(userMessages.first()))
        assertTrue(ackIndex < messages.indexOf(userMessages.last()))
        assertEquals(1, messages.count { it.role == MessageRole.ASSISTANT && it.content == acknowledgement })

        assertTrue(messages.indexOf(reply) > messages.indexOf(userMessages.last()))
        assertFalse(RESEARCH in reply.content)
        val taskId = task.binding.taskId
        val sourceId = userMessages.first().id.toString()
        assertEquals(sourceId, task.binding.requestMessageId)
        assertEquals("👌", bot.reactions(sourceId).single().assetRef)
        assertTrue(bot.reactions(userMessages.last().id.toString()).isEmpty())
        assertTrue(bot.foregroundInputs.isEmpty())
        bot.scheduler.start(intervalMs = 100)
        botUi.waitUntil { BotLiveConversationDeviceFixture.FIRST_EXPRESSION in bot.toolStarts }
        assertEquals(listOf(taskId), bot.states().map { it.binding.taskId })
        assertEquals(1, bot.runs(taskId).size)
        assertEquals(1, bot.backgroundRequests.size)
        assertEquals(listOf(BotLiveConversationDeviceFixture.FIRST_EXPRESSION), bot.toolStarts.toList())
        assertTrue(bot.toolStops.isEmpty())
        botUi.hideIme()
        botUi.screenshot("ack-and-interjection")
    }

    @Test
    fun jumpRemainsAboveGrowingDockAndRevealsUnreadAtNarrowLargeText() {
        val history = (1..36).map { "离线资料记录第 $it 条" }
        botUi.withBot(live = true, narrowLarge = true, history = history, holdNewRuns = true) { bot ->
            botUi.send(RESEARCH)
            val acknowledgement = transcriptText(botUi.label(R.string.bot98_ack_research))
            botUi.waitFor(acknowledgement)
            botUi.hideIme()
            val binding = bot.states().single().binding
            val transcript = botUi.tag("bot_conversation_transcript")
            val footer = botUi.tag("bot_conversation_footer")
            val jump = botUi.tag("bot_casual_transcript_jump")
            val bottom = compose.onNode(
                hasTestTag("bot_casual_transcript_jump") and
                    hasContentDescription(botUi.label(R.string.agent_hub_scroll_bottom_cd)),
                useUnmergedTree = true,
            )
            val historicalText = history[history.size / 2]
            val historicalId = bot.messages().single { it.content == historicalText }.id.toString()
            val historicalRow = transcriptText(historicalText)
            botUi.waitFor(botUi.tag("bot_live_panel_open"))
            transcript.performTouchInput { swipeDown() }
            botUi.waitFor(bottom)
            assertAboveDock(jump, footer)
            bottom.performTouchInput { click() }
            botUi.waitFor(acknowledgement)
            botUi.waitUntil { !jump.isDisplayed() }

            transcript.performTouchInput { swipeDown() }
            botUi.waitFor(bottom)
            val previousFooter = footer.bounds()
            val draft = "也查离线模式。\n再核对安卓版。\n附上证据日期。"
            botUi.editor.performTouchInput { click() }
            botUi.waitUntil { botUi.imeVisible() }
            val singleLineFooter = footer.bounds()
            botUi.editor.performTextReplacement(draft)
            botUi.waitUntil { footer.bounds().height > singleLineFooter.height }
            assertTrue(footer.bounds().top < previousFooter.top)
            transcript.performScrollToKey(historicalId)
            botUi.waitFor(historicalRow)
            assertFalse(acknowledgement.isDisplayed())
            botUi.waitFor(bottom)

            val liveBinding = bot.states().single().binding
            assertEquals(binding, liveBinding)
            assertTrue(bot.runs(binding.taskId).isEmpty())
            bot.deliverFixtureProgress(liveBinding.taskId, "bot98-verified-progress")
            val progress = checkNotNull(runBlocking { bot.ledger.latestProgress(liveBinding) })
            assertEquals(liveBinding.taskId, progress.taskId)
            assertEquals(liveBinding.generation, progress.generation)
            assertEquals(liveBinding.runId, progress.runId)
            assertEquals(BotLiveProgressKind.NEEDS_USER, progress.kind)
            assertNotNull(progress.deliveredAt)
            val published = bot.messages().single { it.id.toString() == progress.messageId }
            assertEquals(MessageRole.ASSISTANT, published.role)
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            assertEquals(context.getString(R.string.bot_live_progress_needs_user), published.content)
            val unread = transcriptText(published.content)
            val unreadLabel = botUi.label(R.string.bot98_island_jump_to_unread)
            val jumpToUnread = compose.onNode(
                hasTestTag("bot_casual_transcript_jump") and SemanticsMatcher("first unread action") {
                    val action = it.config.getOrNull(SemanticsActions.OnClick)
                    action != null && action.label == unreadLabel && action.action != null
                },
                useUnmergedTree = true,
            )
            runCatching { botUi.waitFor(jumpToUnread) }
                .onFailure { botUi.screenshot("narrow-large-ime-unread-failure") }
                .getOrThrow()
            historicalRow.assertIsDisplayed()
            assertFalse(unread.isDisplayed())
            assertAboveDock(jump, footer)
            botUi.sendButton.assertIsDisplayed().assertIsEnabled()
            assertEquals(draft, bot.viewModel.composer.value.text)
            botUi.screenshot("narrow-large-ime-unread")

            jumpToUnread.performTouchInput { click() }
            botUi.waitFor(unread)
            assertAboveDock(unread, footer)
            assertEquals(draft, bot.viewModel.composer.value.text)
            assertFalse(bot.messages().any { it.content == draft })
            botUi.screenshot("narrow-large-jumped")
        }
    }

    @Test
    fun disablingThinkingHidesLiveSummaryAndKeepsForegroundStopAvailable() =
        botUi.withBot(
            showThinking = true,
            foregroundResponse = { input ->
                if (input == THINKING_REQUEST) {
                    flow {
                        emit(ChatStreamEvent.ReasoningDelta(delta = SUMMARY, isPublicSummary = true))
                        awaitCancellation()
                    }
                } else {
                    null
                }
            },
        ) { bot ->
            botUi.send(THINKING_REQUEST)
            botUi.waitUntil { bot.viewModel.streaming.value.active && SUMMARY in bot.viewModel.streaming.value.reasoning }
            val thinking = botUi.uiLabel(R.string.chat_thinking_active) or botUi.uiLabel(R.string.ux91_traceui_thinking)
            botUi.waitUntil { compose.onAllNodes(thinking, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            val capsule = hasTestTag(AGENT_STATUS_CURRENT_TAG)
            botUi.waitFor(compose.onNode(capsule and botUi.uiLabel(R.string.chat_status_thinking)))
                .assertIsDisplayed()

            bot.setAgentThinkingVisible(false)
            val hidden = thinking or hasText(SUMMARY, substring = true) or botUi.uiLabel(R.string.reply_waiting_response) or
                botUi.uiLabel(R.string.chat_status_thinking)
            botUi.waitUntil { compose.onAllNodes(hidden, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
            botUi.waitFor(compose.onNode(capsule and botUi.uiLabel(R.string.agent_status_replying)))
                .assertIsDisplayed()
            assertTrue(bot.viewModel.streaming.value.active)
            botUi.sendButton.assertIsNotEnabled()
            botUi.hideIme()
            botUi.screenshot("thinking-off")

            botUi.waitFor(botUi.action(R.string.action_more)).performClick()
            val stopReply = botUi.waitFor(botUi.action(R.string.bot98_think_stop_reply))
            botUi.screenshot("foreground-stop-entry")
            stopReply.performClick()
            botUi.waitUntil { !bot.viewModel.streaming.value.active }
            assertEquals(listOf(THINKING_REQUEST), bot.foregroundInputs.toList())
            assertTrue(bot.states().isEmpty())
        }

    @Test
    fun predictionIsEditableAndOnlyExplicitSendSubmitsIt() {
        botUi.prepareWindow()
        val sent = mutableListOf<String>()
        var draft by mutableStateOf("")
        var prediction by mutableStateOf<String?>(PREDICTION)
        var acceptCount = 0
        compose.setContent {
            RuntimeLocaleProvider("zh") {
                MuseTheme(darkTheme = false) {
                    Box(
                        Modifier.fillMaxSize().navigationBarsPadding().imePadding(),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        AgentFloatingComposer(
                            composer = AgentBotUiState.Composer(text = draft),
                            busy = AgentBotUiState.Busy(),
                            isStreaming = false,
                            errorText = null,
                            onTextChange = { draft = it },
                            onSend = { sent += draft },
                            onPickImages = {},
                            onCapturePhoto = {},
                            onRemoveImage = {},
                            onOpenWorkbench = {},
                            onStartTeach = {},
                            onOpenModel = null,
                            onOpenProviderSettings = null,
                            onOpenRuntimeInstall = null,
                            prediction = prediction,
                            onAcceptPrediction = {
                                draft = checkNotNull(prediction)
                                prediction = null
                                acceptCount++
                                true
                            },
                        )
                    }
                }
            }
        }
        botUi.waitFor(text(PREDICTION))
        val collapsedWidth = botUi.editor.bounds().width
        assertEquals("", editableText())
        botUi.sendButton.assertIsNotEnabled()
        botUi.screenshot("prediction-preview")

        botUi.editor.performTouchInput { click() }
        val accept = botUi.waitFor(botUi.action(R.string.bot98_composebox_accept))
        botUi.waitUntil { botUi.imeVisible() && botUi.editor.bounds().width > collapsedWidth }
        assertEquals("", editableText())
        accept.performTouchInput { click() }
        assertEquals(PREDICTION, editableText())
        compose.runOnIdle {
            assertEquals(1, acceptCount)
            assertTrue(sent.isEmpty())
        }
        botUi.sendButton.assertIsEnabled()
        botUi.editor.assertIsFocused()
        assertTrue(botUi.imeVisible())
        assertTrue(botUi.editor.bounds().width > collapsedWidth)
        assertPredictionFitsVisibleEditor()
        botUi.screenshot("prediction-adopted")

        val edited = "也请比较一下离线能力和下载大小。"
        botUi.editor.performTextReplacement(edited)
        assertEquals(edited, editableText())
        botUi.sendButton.performTouchInput { click() }
        compose.runOnIdle { assertEquals(listOf(edited), sent) }
    }

    private fun assertPredictionFitsVisibleEditor() {
        val layouts = mutableListOf<TextLayoutResult>()
        botUi.editor.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { readLayout ->
            assertTrue(readLayout(layouts))
        }
        val layout = layouts.single { it.layoutInput.text.text == PREDICTION }
        val bounds = botUi.editor.bounds()
        assertFalse(layout.hasVisualOverflow)
        assertTrue(layout.getBoundingBox(0).left >= 0f)
        assertTrue((0 until layout.lineCount).all { layout.getLineRight(it) <= bounds.width })
        assertTrue(layout.getBoundingBox(PREDICTION.lastIndex).bottom <= bounds.height)
    }

    private fun assertAboveDock(node: SemanticsNodeInteraction, footer: SemanticsNodeInteraction) {
        val dockBounds = footer.bounds()
        val nodeBounds = node.bounds()
        assertTrue(
            "Expected a complete node above dock: node=$nodeBounds dock=$dockBounds",
            nodeBounds.bottom <= dockBounds.top + 1f,
        )
    }

    private fun SemanticsNodeInteraction.bounds(): Rect = fetchSemanticsNode().boundsInWindow

    private fun userBubble(value: String): SemanticsNodeInteraction {
        val row = SemanticsMatcher("BOT user row") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("bot_input_row:") == true
        }
        return compose.onNode(hasAnyAncestor(row) and hasText(value), useUnmergedTree = true)
    }

    private fun transcriptText(value: String) = compose.onNode(
        hasAnyAncestor(hasTestTag("bot_conversation_transcript")) and hasText(value),
        useUnmergedTree = true,
    )

    private fun text(value: String) = compose.onNodeWithText(value, useUnmergedTree = true)

    private fun editableText(): String =
        botUi.editor.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    private companion object {
        const val RESEARCH = "帮我研究一下目前主流 Android AI 客户端的特点，整理成一份详细的 Markdown 报告，保存到工作区。"
        const val INTERJECTION = "进度怎么样？"
        const val THINKING_REQUEST = "比较两种离线词典的查找方式。"
        const val SUMMARY = "先按是否支持本地查询归纳。"
        const val PREDICTION = "也比较一下离线能力。"
    }
}
