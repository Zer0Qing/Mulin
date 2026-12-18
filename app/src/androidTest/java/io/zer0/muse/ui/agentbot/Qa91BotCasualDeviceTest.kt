package io.zer0.muse.ui.agentbot

import android.content.Context
import android.content.res.Configuration
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.qa91.captureQa91
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class Qa91BotCasualDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun casualMessageGetsOneReplyInTheOriginalThreadWhileWorkWaits() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val chinese = context.createConfigurationContext(
            Configuration(context.resources.configuration).apply {
                setLocale(Locale.forLanguageTag("zh"))
            },
        )
        BotLiveConversationDeviceFixture(context).use { bot ->
            BotLiveFeatures.setEnabled(bot.botId, true)
            val history = (1..18).map { "合成闲聊记录第 $it 条" }
            bot.seedOlderTranscript(history)
            val mounted = mutableStateOf(true)
            try {
                compose.activityRule.scenario.onActivity { activity ->
                    activity.enableEdgeToEdge()
                    @Suppress("DEPRECATION")
                    activity.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                }
                compose.setContent { if (mounted.value) bot.Screen(language = "zh") }
                compose.waitUntil(TIMEOUT) { bot.viewModel.boundSessionId.value == bot.sessionId }
                send(chinese, PRIOR_CHAT)
                compose.waitUntil(TIMEOUT) {
                    bot.messages().any {
                        it.role == MessageRole.ASSISTANT && it.content == BotLiveConversationDeviceFixture.ORDINARY_REPLY
                    } && !bot.viewModel.busy.value.sending
                }
                send(chinese, TASK)
                compose.waitUntil(TIMEOUT) { bot.states().size == 1 }
                val task = bot.states().single().binding.taskId
                bot.scheduler.start(intervalMs = 100)
                val heldTool = BotLiveConversationDeviceFixture.FIRST_EXPRESSION
                compose.waitUntil(TIMEOUT) { heldTool in bot.toolStarts }
                val originalRuns = bot.runs(task).map { it.runId }
                val backgroundRequests = bot.backgroundRequests.size

                send(chinese, SMALL_TALK)
                compose.waitUntil(TIMEOUT) {
                    bot.messages().any { it.role == MessageRole.ASSISTANT && it.content == REPLY } &&
                        compose.onNodeWithText(REPLY, substring = true, useUnmergedTree = true).isDisplayed()
                }
                val rows = bot.messages()
                assertEquals(
                    history + listOf(PRIOR_CHAT, TASK, SMALL_TALK),
                    rows.filter { it.role == MessageRole.USER }.map { it.content },
                )
                assertEquals(1, rows.count { it.role == MessageRole.ASSISTANT && it.content == REPLY })
                assertEquals(listOf(task), bot.states().map { it.binding.taskId })
                assertEquals(originalRuns, bot.runs(task).map { it.runId })
                val replyRequest = bot.backgroundRequests.drop(backgroundRequests).single()
                assertTrue(replyRequest.contains(SMALL_TALK))
                assertFalse(replyRequest.contains(history.last()))
                assertFalse(replyRequest.contains(heldTool))
                assertTrue(Json.parseToJsonElement(replyRequest).jsonObject["tools"]?.jsonArray.orEmpty().isEmpty())
                assertEquals(listOf(PRIOR_CHAT), bot.foregroundInputs.toList())
                assertEquals(listOf(heldTool), bot.toolStarts.toList())
                assertTrue(bot.toolStops.isEmpty())
                assertTranscriptBelowStatusBar()
                captureQa91("bot-casual-during-work")

                val transcript = compose.onNodeWithTag("bot_conversation_transcript", useUnmergedTree = true)
                transcript.performTouchInput { swipeDown() }
                compose.waitUntil(TIMEOUT) { history.dropLast(4).any { compose.onNodeWithText(it).isDisplayed() } }
                val anchor = history.dropLast(4).first { compose.onNodeWithText(it).isDisplayed() }
                bot.deliverFixtureProgress(task, "fixture-progress")
                val progress = chinese.getString(R.string.bot_live_progress_needs_user)
                val update = compose.onNodeWithText(progress, useUnmergedTree = true)
                val unread = chinese.resources.getQuantityString(R.plurals.ux91_casual_unread, 1, 1)
                val jump = compose.onNode(hasClickAction() and (hasText(unread) or hasContentDescription(unread)))
                compose.waitUntil(TIMEOUT) { jump.isDisplayed() }
                compose.onNodeWithText(anchor).assertIsDisplayed()
                assertFalse(update.isDisplayed())
                captureQa91("bot-history-unread")
                jump.performClick()
                compose.waitUntil(TIMEOUT) { update.isDisplayed() }
                assertTranscriptBelowStatusBar()
                captureQa91("bot-jump-to-progress")
            } finally {
                compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
            }
        }
    }

    private fun assertTranscriptBelowStatusBar() {
        val statusBar = compose.runOnIdle {
            val decor = compose.activity.window.decorView
            requireNotNull(ViewCompat.getRootWindowInsets(decor))
                .getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()).top
        }
        val bounds = compose.onNodeWithTag("bot_conversation_transcript", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInWindow
        assertTrue("Expected a visible status bar", statusBar > 0)
        assertTrue("Transcript overlaps the status bar: ${bounds.top} < $statusBar", bounds.top >= statusBar)
    }

    private fun send(context: Context, text: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(text)
        compose.onNodeWithContentDescription(context.getString(R.string.action_send)).performClick()
    }

    private companion object {
        const val TIMEOUT = 20_000L
        const val PRIOR_CHAT = "今天适合在窗边读书。"
        const val TASK = "帮我整理风筝样稿"
        const val SMALL_TALK = "窗外的云像一只纸鸢。"
        const val REPLY = "已核对合成资料。"
    }
}
