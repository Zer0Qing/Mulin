package io.zer0.muse.ui.agentbot

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotLiveFeatures
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class Bot98AuditChatDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val ui = Bot98ConversationHarness(compose)

    @Test
    fun researchDictationWithBackgroundOffUsesTheSameGuardAsTyping() = withBot { bot ->
        compose.runOnIdle {
            assertTrue(bot.viewModel.sendComposerSpeech(bot.viewModel.composerRecipient(), RESEARCH))
        }
        ui.waitUntil { bot.messages().any { it.role == MessageRole.ASSISTANT } }
        val messages = bot.messages()
        assertEquals(listOf(RESEARCH), messages.filter { it.role == MessageRole.USER }.map { it.content })
        assertEquals(ui.label(R.string.bot98_ack_disabled), messages.single { it.role == MessageRole.ASSISTANT }.content)
        assertTrue(bot.foregroundInputs.isEmpty())
        assertTrue(bot.backgroundRequests.isEmpty())
        assertTrue(bot.states().isEmpty())
        assertFalse(BotLiveFeatures.enabled(bot.botId))
    }

    @Test
    fun predictionDraftSubmitsWithoutToolsAndRetryPreservesItsRoute() =
        withBot(live = true, seed = { it.seedComposerDraft(PREDICTION, fromPrediction = true) }) { bot ->
            ui.waitUntil { bot.viewModel.composer.value.fromPrediction }
            ui.sendButton.performClick()
            ui.waitUntil { bot.messages().any { it.role == MessageRole.ASSISTANT } && !bot.viewModel.streaming.value.active }
            val firstReply = bot.messages().single { it.role == MessageRole.ASSISTANT }

            compose.runOnIdle { bot.viewModel.retryMessage(firstReply.id.toString()) }
            ui.waitUntil {
                bot.backgroundRequests.size == 2 && bot.messages().any {
                    it.role == MessageRole.ASSISTANT && it.id != firstReply.id
                } && bot.messages().none { it.id == firstReply.id }
            }
            assertEquals(listOf(PREDICTION), bot.messages().filter { it.role == MessageRole.USER }.map { it.content })
            assertEquals(1, bot.messages().count { it.role == MessageRole.ASSISTANT })
            assertTrue(bot.foregroundInputs.isEmpty())
            assertTrue(bot.states().isEmpty())
            bot.backgroundRequests.forEach { request ->
                assertTrue(request.contains(PREDICTION))
                assertNoTools(request)
            }
        }

    @Test
    fun clearingAdoptedDraftThenSendingCannotSendTheOldPrediction() =
        withBot(live = true, seed = { it.seedComposerDraft(PREDICTION, fromPrediction = true) }) { bot ->
            ui.waitUntil { bot.viewModel.composer.value.fromPrediction }
            ui.editor.performTextClearance()
            compose.runOnIdle { bot.viewModel.send() }
            compose.runOnIdle {
                assertEquals("", bot.viewModel.composer.value.text)
                assertFalse(bot.viewModel.composer.value.fromPrediction)
            }
            assertTrue(bot.messages().isEmpty())
            assertTrue(bot.foregroundInputs.isEmpty())
            assertTrue(bot.backgroundRequests.isEmpty())
        }

    @Test
    fun analysisWithAnImageReachesTheModelWithTheImageAndDoesNotStartTextOnlyWork() =
        withBot(live = true, seed = { it.seedComposerDraft(IMAGE_REQUEST, listOf(PIXEL)) }) { bot ->
            ui.waitUntil { bot.viewModel.composer.value.pendingImages.isNotEmpty() }
            ui.sendButton.performClick()
            ui.waitUntil { bot.messages().any { it.role == MessageRole.ASSISTANT } && !bot.viewModel.streaming.value.active }
            val user = bot.messages().single { it.role == MessageRole.USER }
            assertEquals(IMAGE_REQUEST, user.content)
            assertEquals(1, user.imageBase64List.size)
            val request = bot.backgroundRequests.single()
            assertTrue(request.contains("image_url"))
            assertNoTools(request)
            assertTrue(bot.states().isEmpty())
        }

    @Test
    fun submittedReadOnlyReplyCommitsWhileTheScreenIsPaused() {
        val resumeResponse = CountDownLatch(1)
        try {
            withBot(beforeResponse = { resumeResponse.await(10, TimeUnit.SECONDS) }) { bot ->
                try {
                    ui.send(PLAN)
                    ui.waitUntil { bot.backgroundRequests.size == 1 }
                    compose.runOnIdle { bot.viewModel.setBotActionScreenActive(false) }
                    resumeResponse.countDown()
                    ui.waitUntil { bot.messages().any { it.role == MessageRole.ASSISTANT } }
                    assertEquals(listOf(PLAN), bot.messages().filter { it.role == MessageRole.USER }.map { it.content })
                    assertEquals(1, bot.messages().count { it.role == MessageRole.ASSISTANT })
                    assertTrue(bot.states().isEmpty())
                    assertNoTools(bot.backgroundRequests.single())
                } finally {
                    resumeResponse.countDown()
                }
            }
        } finally {
            resumeResponse.countDown()
        }
    }

    @Test
    fun stopReplyStopsOnlyTheInFlightReadOnlyQuestion() {
        val releaseResponse = CountDownLatch(1)
        try {
            withBot(beforeResponse = {
                releaseResponse.await(10, TimeUnit.SECONDS)
                false
            }) { bot ->
                try {
                    ui.send(PLAN)
                    ui.waitUntil { bot.backgroundRequests.size == 1 }
                    compose.runOnIdle { checkNotNull(bot.viewModel.foregroundReplyStopAction(bot.botId, bot.sessionId)).invoke() }
                    ui.waitUntil { !bot.viewModel.streaming.value.active }
                    releaseResponse.countDown()
                    assertEquals(listOf(PLAN), bot.messages().map { it.content })
                    assertTrue(bot.states().isEmpty())
                } finally {
                    releaseResponse.countDown()
                }
            }
        } finally {
            releaseResponse.countDown()
        }
    }

    private fun withBot(
        live: Boolean = false,
        seed: (BotLiveConversationDeviceFixture) -> Unit = {},
        beforeResponse: (String) -> Boolean = { true },
        test: (BotLiveConversationDeviceFixture) -> Unit,
    ) {
        ui.prepareWindow()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        BotLiveConversationDeviceFixture(context, beforeLoopbackResponse = beforeResponse).use { bot ->
            BotLiveFeatures.setEnabled(bot.botId, live)
            seed(bot)
            val mounted = mutableStateOf(true)
            compose.setContent { if (mounted.value) bot.Screen() }
            try {
                ui.waitUntil { bot.viewModel.boundSessionId.value == bot.sessionId && ui.editor.isDisplayed() }
                test(bot)
            } finally {
                compose.runOnIdle { mounted.value = false }
                compose.waitForIdle()
            }
        }
    }

    private fun assertNoTools(request: String) {
        val tools = Json.parseToJsonElement(request).jsonObject["tools"]
        assertTrue(tools == null || tools == JsonArray(emptyList()))
    }

    private companion object {
        const val RESEARCH = "帮我研究一下目前主流 Android AI 客户端的特点，整理成一份详细的 Markdown 报告，保存到工作区。"
        const val PREDICTION = "也比较一下离线能力"
        const val IMAGE_REQUEST = "帮我分析这张图"
        const val PLAN = "先别做，只给我计划"
        const val PIXEL = "iVBORw0KGgoAAAANSUhEUgAAAAIAAAACCAIAAAD91JpzAAAAE0lEQVR4nGP8//8/AwMDEwMYAAAkBgMBXaJOiAAAAABJRU5ErkJggg=="
    }
}
