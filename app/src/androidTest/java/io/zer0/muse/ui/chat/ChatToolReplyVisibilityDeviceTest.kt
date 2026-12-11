package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.tools.CoreToolsRegistrar
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class ChatToolReplyVisibilityDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun finalReplyFollowsToolFailureRecoveryWithoutReopening() {
        verifyReply(batches = listOf(listOf(true, true), listOf(false, false), listOf(false)), withMood = false)
    }

    @Test
    fun streamedReplyWithMoodSurvivesFinalizationAndReopening() {
        verifyReply(batches = listOf(listOf(true, false)), withMood = true)
    }

    private fun verifyReply(batches: List<List<Boolean>>, withMood: Boolean) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val viewModel = koin.get<ChatViewModel>()
        val settings = koin.get<SettingsRepository>()
        val sessions = koin.get<SessionRepository>()
        val assistants = koin.get<AssistantRepository>()
        val database = koin.get<MuseDb>()
        val tools = koin.get<ToolRegistry>()
        val echo = tools.listTools().single { it.name == "echo" }
        val previousSession = viewModel.snapshot.currentSessionId
        val (previousPrefs, previousRag) = runBlocking { settings.getChatPreferences() to settings.getRagConfig() }
        val sessionId = id()
        val otherSessionId = id()
        val model = Model("fixture-tool-reply", providerId = id(), abilities = setOf(ModelAbility.TOOL))
        val assistant = AssistantEntity(
            id = id(), name = "Tool reply fixture", providerId = model.providerId, modelId = model.id,
            toolIdsJson = "[\"echo\"]", toolModelId = model.id,
        )
        val question = "Run the fixture checks and give me the result."
        val prefix = "The fixture checks are complete."
        val tail = "Here is the verified answer."
        val finalFrames = buildString {
            repeat(10) { index ->
                append("\n\nFixture item ${index + 1} was reviewed using synthetic inputs and recorded for this comparison.")
            }
            append("\n\n$tail")
        }
        val answer = prefix + finalFrames
        val mood = "Vibe: calm"
        val allowFinalFrames = CountDownLatch(1)
        val chatMounted = mutableStateOf(true)
        val fallbackRequests = if (withMood) 1 else 0
        val finalRequest = batches.size + fallbackRequests
        val invocations = ConcurrentLinkedQueue<String>()
        tools.registerOutcome(echo) { args ->
            val text = args.getValue("text")
            invocations.add(text)
            if (text.startsWith("Check passed")) ToolOutcome.ok(text) else ToolOutcome.error(text)
        }
        try {
            val prefixFrame = if (withMood) "<mood>$mood</mood>\n$prefix" else prefix
            ChatReplyTestServer(
                List(finalRequest + 1) { answer },
                streamFrames = { index ->
                    when {
                        index == finalRequest -> listOf(textFrame(prefixFrame), textFrame(finalFrames, "stop"))
                        withMood && index == 0 -> listOf(
                            """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"malformed","function":{"name":"","arguments":"{}"}}]},"finish_reason":"tool_calls"}]}""",
                        )
                        else -> {
                            val round = index - fallbackRequests
                            val calls = toolCalls(round, batches[round])
                            listOf("""{"choices":[{"delta":{"tool_calls":$calls},"finish_reason":"tool_calls"}]}""")
                        }
                    }
                },
                jsonResponse = { index ->
                    if (withMood && index == 1) {
                        val calls = toolCalls(0, batches.first())
                        """{"choices":[{"message":{"role":"assistant","content":"","tool_calls":$calls},"finish_reason":"tool_calls"}]}"""
                    } else null
                },
                afterStreamFrame = { index, frame ->
                    if (index == finalRequest && frame == 0) check(allowFinalFrames.await(45, TimeUnit.SECONDS))
                },
            ).use { server ->
                try {
                    runBlocking {
                        settings.upsertProvider(ProviderConfig(model.providerId, "Tool reply fixture", ProviderType.OPENAI, server.baseUrl, "fixture", listOf(model)))
                        settings.saveSessionProviderOverride(sessionId, model.providerId)
                        settings.saveSessionModelOverride(sessionId, model.id)
                        settings.saveRagConfig(previousRag.copy(enabled = false))
                        settings.updateChatPreferences {
                            it.copy(streamResponse = true, autoScrollToBottom = true, pauseToolExecution = false, showToolCallDetails = true, showMoodBlock = true)
                        }
                        assistants.upsert(assistant)
                        database.sessionDao().insert(SessionEntity(sessionId, "Tool reply fixture", 1, 1, assistantId = assistant.id))
                        database.sessionDao().insert(SessionEntity(otherSessionId, "Other test conversation", 1, 1, assistantId = assistant.id))
                    }
                    compose.setContent {
                        MuseTheme { if (chatMounted.value) ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) }
                    }
                    compose.runOnIdle { viewModel.switchSession(sessionId) }
                    compose.waitUntil(15_000) {
                        val state = viewModel.snapshot
                        effectiveChatSessionId(state) == sessionId && !state.isSwitchingSession &&
                            state.currentAssistant?.id == assistant.id && state.selectedModelId == model.id &&
                            state.providers.any { it.id == model.providerId } && state.chatPreferences.streamResponse
                    }
                    compose.runOnIdle { viewModel.updateInput(question) }
                    compose.onNodeWithContentDescription(context.getString(R.string.action_send)).performClick()

                    val partial = compose.onNodeWithText(prefix, substring = true, useUnmergedTree = true)
                    compose.waitUntil(30_000) {
                        server.requests.size == finalRequest + 1 && viewModel.snapshot.isStreaming &&
                            viewModel.messages.value.any { it.content.trim() == prefix }
                    }
                    val live = viewModel.messages.value
                    val replyId = live.single { it.content.trim() == prefix }.id
                    val questionId = live.single { it.role == MessageRole.USER && it.content == question }.id
                    val initialCards = live.filter { it.toolCallInfo != null }
                    assertEquals(batches.flatten().size, initialCards.map { it.id }.toSet().size)
                    assertEquals(batches.flatten(), initialCards.map { it.toolCallInfo?.isSuccess })
                    assertTrue(initialCards.all { it.parentMessageId == replyId.toString() })
                    assertEquals(replyId.toString(), viewModel.snapshot.taskCards[replyId.toString()]?.id)
                    assertEquals(replyId, live.last().id)
                    compose.waitUntil(10_000) { partial.isDisplayed() }

                    allowFinalFrames.countDown()
                    val finalText = compose.onNodeWithText(tail, substring = true, useUnmergedTree = true)
                    compose.waitUntil(30_000) { !viewModel.snapshot.isStreaming && finalText.isDisplayed() }
                    server.awaitResponses()
                    val modes = server.requests.map {
                        AppJson.parseToJsonElement(it).jsonObject["stream"]?.jsonPrimitive?.boolean == true
                    }
                    assertEquals(if (withMood) listOf(true, false, true) else List(finalRequest + 1) { true }, modes)
                    val expectedInvocations = batches.flatMapIndexed { round, successes ->
                        successes.mapIndexed { index, success -> toolInput(round, index, success) }
                    }
                    assertEquals(expectedInvocations.sorted(), invocations.sorted())
                    assertEquals(sessionId, effectiveChatSessionId(viewModel.snapshot))
                    val final = viewModel.messages.value.single { it.id == replyId }
                    val dbReply = runBlocking { sessions.getMessageAsUiMessage(sessionId, replyId.toString()) }
                    assertEquals(answer, final.content.trim())
                    assertEquals(final.content, dbReply?.content)
                    assertEquals(mood.takeIf { withMood }, final.mood?.trim())
                    assertEquals(final.mood, dbReply?.mood)
                    assertEquals(questionId.toString(), final.parentGroupId)
                    assertEquals(final.variantGroupId, dbReply?.variantGroupId)
                    assertEquals(initialCards.map { it.id }, viewModel.messages.value.filter { it.toolCallInfo != null }.map { it.id })
                    assertTrue(viewModel.conversationTree.value.displayMessages.any { it.id == replyId && it.content == final.content })
                    assertTrue(server.requests.last().contains("\"role\":\"tool\""))

                    compose.runOnIdle {
                        chatMounted.value = false
                        viewModel.switchSession(otherSessionId)
                    }
                    compose.waitUntil(15_000) { effectiveChatSessionId(viewModel.snapshot) == otherSessionId && !viewModel.snapshot.isSwitchingSession }
                    compose.runOnIdle { viewModel.switchSession(sessionId) }
                    compose.waitUntil(15_000) { effectiveChatSessionId(viewModel.snapshot) == sessionId && !viewModel.snapshot.isSwitchingSession }
                    compose.runOnIdle { chatMounted.value = true }
                    compose.waitUntil(10_000) { partial.isDisplayed() || finalText.isDisplayed() }
                    if (!finalText.isDisplayed()) finalText.performScrollTo()
                    finalText.assertIsDisplayed()
                    val reopened = viewModel.messages.value.single { it.id == replyId }
                    assertEquals(final.content, reopened.content)
                    assertEquals(final.mood, reopened.mood)
                    assertEquals(final.parentGroupId, reopened.parentGroupId)
                    assertEquals(final.variantGroupId, reopened.variantGroupId)
                    assertEquals(initialCards.map { it.id }, viewModel.messages.value.filter { it.toolCallInfo != null }.map { it.id })
                } finally {
                    allowFinalFrames.countDown()
                }
            }
        } finally {
            CoreToolsRegistrar(context, tools)
            compose.runOnIdle {
                chatMounted.value = false
                previousSession?.let(viewModel::switchSession)
            }
            runBlocking {
                koin.get<ChatGenerationManager>().stopAndAwait(sessionId)
                sessions.deleteSession(sessionId)
                sessions.deleteSession(otherSessionId)
                settings.saveSessionProviderOverride(sessionId, null)
                settings.saveSessionModelOverride(sessionId, null)
                settings.updateChatPreferences {
                    it.copy(
                        streamResponse = previousPrefs.streamResponse, autoScrollToBottom = previousPrefs.autoScrollToBottom,
                        pauseToolExecution = previousPrefs.pauseToolExecution, showToolCallDetails = previousPrefs.showToolCallDetails,
                        showMoodBlock = previousPrefs.showMoodBlock,
                    )
                }
                settings.saveRagConfig(previousRag)
                settings.deleteProvider(model.providerId)
                assistants.delete(assistant.id)
            }
        }
    }

    private fun toolCalls(round: Int, successes: List<Boolean>): String =
        successes.mapIndexed { index, success ->
            val input = toolInput(round, index, success)
            val arguments = JsonPrimitive("""{"text":"$input"}""")
            """{"index":$index,"id":"call-$round-$index","type":"function","function":{"name":"echo","arguments":$arguments}}"""
        }.joinToString(",", prefix = "[", postfix = "]")

    private fun toolInput(round: Int, index: Int, success: Boolean): String =
        (if (success) "Check passed" else "Check failed") + " ($round-$index)"

    private fun textFrame(text: String, finish: String? = null): String =
        """{"choices":[{"delta":{"content":${JsonPrimitive(text)}},"finish_reason":${finish?.let(::JsonPrimitive)}}]}"""

    private fun id(): String = UUID.randomUUID().toString()
}
