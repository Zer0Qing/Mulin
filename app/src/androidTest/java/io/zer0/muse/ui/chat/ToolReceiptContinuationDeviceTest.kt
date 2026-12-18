package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ToolReceiptContinuationDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun scheduledReceiptsSurviveAFailedContinuationAndResumeTheSameReplyWithoutTools() {
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val repository = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previousSession = effectiveChatSessionId(viewModel.snapshot)
        val session = UUID.randomUUID().toString()
        val provider = UUID.randomUUID().toString()
        val model = Model(id = "tool-recovery-fixture", providerId = provider)
        val question = UIMessage(role = MessageRole.USER, content = "Set up the two reminders.")
        val reply = UIMessage(
            role = MessageRole.ASSISTANT,
            content = MessageMarkers.markInterrupted("The reminders"),
            parentGroupId = question.id.toString(),
        )
        val context = ApplicationProvider.getApplicationContext<Context>()
        val continueLabel = context.getString(R.string.ux89_reply_use_saved_results)
        val summary = context.getString(R.string.chat_tool_resume_summary, 2, 2)
        val text = "The reminders are ready."
        try {
            ChatReplyTestServer(listOf(null, " are ready.")).use { server ->
                runBlocking {
                    settings.upsertProvider(
                        ProviderConfig(
                            id = provider,
                            displayName = "Tool recovery fixture",
                            type = ProviderType.OPENAI,
                            baseUrl = server.baseUrl,
                            apiKey = "fixture",
                            models = listOf(model),
                        ),
                    )
                    settings.saveSessionProviderOverride(session, provider)
                    settings.saveSessionModelOverride(session, model.id)
                    database.sessionDao().insert(SessionEntity(session, "Tool recovery fixture", 1, 1))
                    repository.appendMessage(session, question)
                    repository.appendMessage(session, reply)
                    repeat(2) { index ->
                        val callId = "saved-schedule-$index"
                        PendingToolCallStore.save(
                            PendingToolCallStore.PendingToolCall(
                                session, callId, "scheduled_task_create", "{}", System.currentTimeMillis(),
                                turnId = "tool-recovery-fixture-turn", generationId = "tool-recovery-fixture-generation",
                                assistantMessageId = reply.id.toString(), questionMessageId = question.id.toString(),
                            ),
                        )
                        PendingToolCallStore.recordResult(session, callId, "Fixture receipt $index")
                    }
                }
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
                compose.runOnIdle { viewModel.switchSession(session) }
                compose.waitUntil(15_000) {
                    val state = viewModel.snapshot
                    effectiveChatSessionId(state) == session && !state.isSwitchingSession &&
                        state.activeProviderId == provider && state.selectedModelId == model.id && state.pendingToolCallCount == 2
                }
                compose.onNodeWithText(summary).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.chat_tool_resume_install)).assertDoesNotExist()
                compose.onNodeWithText(continueLabel).performClick()
                compose.waitUntil(15_000) {
                    server.requests.size == 1 && !viewModel.snapshot.isStreaming && viewModel.snapshot.errors.isNotEmpty()
                }
                assertEquals(2, runBlocking { PendingToolCallStore.getForChat(session) }.size)
                compose.onNodeWithText(summary).assertIsDisplayed()
                compose.onNodeWithText(continueLabel).performClick()
                compose.waitUntil(15_000) {
                    server.requests.size == 2 && !viewModel.snapshot.isStreaming && viewModel.snapshot.pendingToolCallCount == 0
                }
                server.awaitResponses()

                assertEquals(text, runBlocking { repository.getMessageById(reply.id.toString()) }?.content)
                assertEquals(
                    listOf(reply.id),
                    viewModel.messages.value.filter { it.role == MessageRole.ASSISTANT }.map { it.id },
                )
                assertTrue(runBlocking { PendingToolCallStore.getForChat(session) }.isEmpty())
                server.requests.forEach { body ->
                    val request = Json.parseToJsonElement(body).jsonObject
                    assertTrue(request["tools"]?.jsonArray.orEmpty().isEmpty())
                    assertTrue(body.contains("Fixture receipt 0"))
                    assertTrue(body.contains("Fixture receipt 1"))
                }
            }
        } finally {
            compose.runOnIdle { previousSession?.let(viewModel::switchSession) }
            runBlocking {
                PendingToolCallStore.clearForChat(session)
                settings.saveSessionModelOverride(session, null)
                settings.saveSessionProviderOverride(session, null)
                settings.deleteProvider(provider)
                database.messageDao().deleteBySession(session)
                database.sessionDao().deleteById(session)
            }
        }
    }
}
