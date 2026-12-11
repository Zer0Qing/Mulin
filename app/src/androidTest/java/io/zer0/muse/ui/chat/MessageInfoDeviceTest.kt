package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.theme.MuseTheme
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext

@RunWith(AndroidJUnit4::class)
class MessageInfoDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun usageStaysWithTheToolRoundAndTheReplyKeepsItsModelAfterSwitching() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val settings = koin.get<SettingsRepository>()
        val assistants = koin.get<AssistantRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previousSession = viewModel.snapshot.currentSessionId
        val preferences = runBlocking { settings.getChatPreferences() }
        val sessionId = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val model = Model("usage-model-$providerId", "Recorded reply model", providerId, abilities = setOf(ModelAbility.TOOL))
        val replacement = Model("later-model-$providerId", "Later selected model", providerId)
        val assistant = AssistantEntity(id = UUID.randomUUID().toString(), name = "Usage fixture", toolIdsJson = "[\"echo\"]", toolModelId = model.id)
        val toolText = "I will check the echo fixture before replying."
        val reply = "The echo fixture returned its answer."
        val firstRound = listOf(
            """{"choices":[{"delta":{"content":"$toolText","tool_calls":[{"index":0,"id":"fixture-echo","type":"function","function":{"name":"echo","arguments":"{\"text\":\"usage fixture\"}"}}]},"finish_reason":"tool_calls"}]}""",
            """{"choices":[],"usage":{"prompt_tokens":81,"completion_tokens":15,"total_tokens":96}}""",
        )
        try {
            ChatReplyTestServer(listOf(toolText, reply), streamFrames = { if (it == 0) firstRound else emptyList() }).use { server ->
                runBlocking {
                    settings.upsertProvider(ProviderConfig(providerId, "Usage fixture", ProviderType.OPENAI, server.baseUrl, "fixture", listOf(model, replacement)))
                    settings.saveSessionProviderOverride(sessionId, providerId)
                    settings.saveSessionModelOverride(sessionId, model.id)
                    settings.updateChatPreferences { it.copy(showModelName = true, pauseToolExecution = false) }
                    assistants.upsert(assistant)
                    database.sessionDao().insert(SessionEntity(sessionId, "Message info fixture", 1, 1, assistantId = assistant.id))
                }
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
                compose.runOnIdle { viewModel.switchSession(sessionId) }
                compose.waitUntil(15_000) {
                    val state = viewModel.snapshot
                    effectiveChatSessionId(state) == sessionId && state.selectedModelId == model.id &&
                        state.providers.any { it.id == providerId } && state.currentAssistant?.id == assistant.id &&
                        state.chatPreferences.showModelName
                }
                compose.runOnIdle {
                    viewModel.updateInput("Use the echo tool to echo usage fixture")
                    viewModel.send()
                }
                compose.waitUntil(45_000) {
                    server.requests.size == 2 && !viewModel.snapshot.isStreaming &&
                        viewModel.messages.value.any { it.content == reply && it.durationMs != null }
                }
                server.awaitResponses()
                val persisted = runBlocking { database.messageDao().getRecentBySession(sessionId, 20) }
                val toolReply = persisted.single { it.content == toolText }
                val finalReply = persisted.single { it.content == reply }
                assertEquals(81, toolReply.promptTokens)
                assertEquals(15, toolReply.completionTokens)
                assertNull(finalReply.promptTokens)
                assertNull(finalReply.completionTokens)
                assertEquals(model.id, finalReply.modelId)
                assertTrue(server.requests[1].contains("\"role\":\"tool\""))

                compose.runOnIdle { viewModel.setSelectedModel(replacement.id) }
                compose.waitUntil(15_000) { viewModel.snapshot.selectedModelId == replacement.id }
                assertTrue(compose.onAllNodes(hasText(model.name)).fetchSemanticsNodes().isNotEmpty())
                compose.onNodeWithText(reply, useUnmergedTree = true).performTouchInput { longClick() }
                compose.onNodeWithText(context.getString(R.string.action_more)).performClick()
                compose.onNodeWithText(context.getString(R.string.msg_info_title)).performScrollTo().performClick()
                compose.onNode(hasText(model.id) and hasAnyAncestor(isDialog())).assertIsDisplayed()
                compose.onNode(hasText(context.getString(R.string.msg_info_estimated)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
                compose.onNode(hasText(context.getString(R.string.msg_info_measured)) and hasAnyAncestor(isDialog())).assertDoesNotExist()
            }
        } finally {
            compose.runOnIdle { previousSession?.let(viewModel::switchSession) }
            runBlocking {
                settings.updateChatPreferences { it.copy(showModelName = preferences.showModelName, pauseToolExecution = preferences.pauseToolExecution) }
                settings.saveSessionModelOverride(sessionId, null)
                settings.saveSessionProviderOverride(sessionId, null)
                settings.deleteProvider(providerId)
                database.messageDao().deleteBySession(sessionId)
                database.sessionDao().deleteById(sessionId)
                assistants.delete(assistant.id)
                database.openHelper.writableDatabase.execSQL("DELETE FROM usage_records WHERE model_id = ?", arrayOf(model.id))
            }
        }
    }
}
