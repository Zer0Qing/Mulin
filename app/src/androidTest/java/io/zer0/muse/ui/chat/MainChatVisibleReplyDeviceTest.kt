package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MainChatVisibleReplyDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Context>()
    private val koin get() = GlobalContext.get()
    private val vm get() = koin.get<ChatViewModel>()
    private val sessions get() = koin.get<SessionRepository>()
    private val manager get() = koin.get<ChatGenerationManager>()

    @Test
    fun streamingReactionOnlyGetsOneToolFreeReplyOnTheOriginalMessage() {
        val answer = "The fixture is ready."
        ChatReplyTestServer(
            listOf("", answer),
            streamFrames = { index ->
                if (index == 0) {
                    listOf(
                        """{"choices":[{"index":0,"delta":{"reasoning_content":"$DRAFT"}}]}""",
                        """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"fixture-reaction","type":"function","function":{"name":"react_message","arguments":"{\"emoji\":\"👍\"}"}}]},"finish_reason":"tool_calls"}]}""",
                    )
                } else {
                    emptyList()
                }
            },
        ).use { server ->
            withFixture(server, streaming = true) { sessionId, model ->
                send()
                expectFinished(sessionId, server, 2, answer)
                compose.onNodeWithText(answer).assertIsDisplayed()
                val (question, reply) = chatPair()
                assertEquals(answer, runBlocking { sessions.getMessageById(reply.id.toString()) }?.content)
                val reactions = runBlocking { sessions.observeAssistantReactions(sessionId).first() }
                assertEquals(listOf(question.id.toString()), reactions.map { it.targetMessageId })
                assertTrue(server.requests.first().contains("react_message"))
                assertRecoveryRequest(server.requests.last(), model)
                server.awaitResponses()
                assertEquals(2, server.requests.size)
            }
        }
    }

    @Test
    fun nonStreamingEmptyRecoveryPersistsAndRetriesTheSameReply() {
        val answer = "Yes."
        ChatReplyTestServer(
            listOf("", "", answer),
            jsonResponse = { index ->
                when (index) {
                    0 -> """{"choices":[{"message":{"role":"assistant","content":"<think>$DRAFT</think>","reasoning_content":"$DRAFT"},"finish_reason":"stop"}]}"""
                    1 -> """{"choices":[{"message":{"role":"assistant","content":"\u200b"},"finish_reason":"stop"}]}"""
                    else -> null // After the two synthetic empty replies the server uses the scripted success body.
                }
            },
        ).use { server ->
            withFixture(server, streaming = false) { sessionId, model ->
                send()
                expectFinished(sessionId, server, 2, MessageMarkers.NO_VISIBLE_REPLY)
                val (question, reply) = chatPair()
                assertEquals(MessageMarkers.NO_VISIBLE_REPLY, runBlocking { sessions.getMessageById(reply.id.toString()) }?.content)
                assertEquals("", InternalMarkupSanitizer.exportContent(reply.content))
                compose.onNodeWithText(MessageMarkers.NO_VISIBLE_REPLY, substring = true).assertDoesNotExist()
                assertRecoveryRequest(server.requests[1], model)
                assertTrue("Saving the recovery card must not raise a chat error", vm.snapshot.errors.isEmpty())
                compose.onNodeWithText(app.getString(R.string.chat_reply_missing)).assertIsDisplayed()
                compose.onNodeWithText(app.getString(R.string.chat_reply_missing_retry))
                    .assertIsDisplayed().assertIsEnabled().performClick()
                expectFinished(sessionId, server, 3, answer)
                assertEquals(question.id to reply.id, chatPair().let { it.first.id to it.second.id })
                assertEquals(answer, runBlocking { sessions.getMessageById(reply.id.toString()) }?.content)
                compose.onNodeWithText(app.getString(R.string.chat_reply_missing)).assertDoesNotExist()
                assertTrue("Saving the retried answer must not raise a chat error", vm.snapshot.errors.isEmpty())
                assertRecoveryRequest(server.requests.last(), model)
                server.awaitResponses()
                assertEquals(3, server.requests.size)
            }
        }
    }

    private fun withFixture(server: ChatReplyTestServer, streaming: Boolean, block: (String, Model) -> Unit) {
        val settings = koin.get<SettingsRepository>()
        val assistants = koin.get<AssistantRepository>()
        val previousSession = vm.snapshot.currentSessionId
        val prefs = runBlocking { settings.getChatPreferences() }
        val rag = runBlocking { settings.getRagConfig() }
        val search = runBlocking { settings.webSearchConfigFlow.first() }
        val fixture = UUID.randomUUID().toString()
        val model = Model("visible-reply-fixture", providerId = fixture, abilities = setOf(ModelAbility.TOOL))
        val assistant = AssistantEntity(fixture, "Visible reply fixture", providerId = fixture, modelId = model.id, memoryEnabled = false)
        try {
            runBlocking {
                settings.upsertProvider(
                    ProviderConfig(fixture, "Loopback fixture", ProviderType.OPENAI, server.baseUrl, "fixture", listOf(model)),
                )
                settings.saveSessionProviderOverride(fixture, fixture)
                settings.saveSessionModelOverride(fixture, model.id)
                settings.updateChatPreferences { it.copy(streamResponse = streaming, pauseToolExecution = false) }
                settings.saveRagConfig(rag.copy(enabled = false))
                settings.saveWebSearchConfig(search.copy(enabled = false))
                assistants.upsert(assistant)
                koin.get<MuseDb>().sessionDao().insert(SessionEntity(fixture, "Visible reply fixture", 1, 1, assistantId = assistant.id))
            }
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = vm) } }
            compose.runOnIdle { vm.switchSession(fixture) }
            compose.waitUntil(15_000) {
                effectiveChatSessionId(vm.snapshot) == fixture && !vm.snapshot.isSwitchingSession &&
                    vm.snapshot.selectedModelId == model.id && vm.snapshot.chatPreferences.streamResponse == streaming
            }
            block(fixture, model)
        } finally {
            compose.runOnIdle { previousSession?.let(vm::switchSession) }
            runBlocking {
                manager.stopAndAwait(fixture)
                sessions.deleteSession(fixture)
                settings.saveSessionModelOverride(fixture, null)
                settings.saveSessionProviderOverride(fixture, null)
                settings.deleteProvider(fixture)
                settings.updateChatPreferences {
                    it.copy(streamResponse = prefs.streamResponse, pauseToolExecution = prefs.pauseToolExecution)
                }
                settings.saveRagConfig(rag)
                settings.saveWebSearchConfig(search)
                assistants.delete(assistant.id)
            }
        }
    }

    private fun send() = compose.runOnIdle {
        vm.updateInput(QUESTION)
        vm.send()
    }

    private fun expectFinished(sessionId: String, server: ChatReplyTestServer, count: Int, body: String) {
        compose.waitUntil(25_000) {
            server.requests.size == count && sessionId !in manager.activeGenerations.value &&
                vm.messages.value.any { it.content == body }
        }
    }

    private fun chatPair(): Pair<UIMessage, UIMessage> = vm.messages.value.let { messages ->
        messages.single { it.role == MessageRole.USER } to messages.single { it.role == MessageRole.ASSISTANT }
    }

    private fun assertRecoveryRequest(body: String, model: Model) {
        val payload = AppJson.parseToJsonElement(body).jsonObject
        assertEquals(model.id, payload.getValue("model").jsonPrimitive.content)
        assertTrue(payload["tools"]?.jsonArray.orEmpty().isEmpty())
        assertTrue(body.contains(QUESTION))
        assertFalse(body.contains(DRAFT))
    }

    private companion object {
        const val QUESTION = "Is the fixture ready?"
        const val DRAFT = "internal-fixture-draft"
    }
}
