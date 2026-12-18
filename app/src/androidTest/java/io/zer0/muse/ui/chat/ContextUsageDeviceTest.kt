package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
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
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.text.NumberFormat
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ContextUsageDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun composerOpensATokenEstimateForTheCurrentDraftAndModel() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val database = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previousSession = viewModel.snapshot.currentSessionId
        val wasEnabled = runBlocking { settings.tokenEstimateEnabledFlow.first() }
        val sessionId = UUID.randomUUID().toString()
        val providerId = UUID.randomUUID().toString()
        val model = Model("fixture-window-$providerId", "Window fixture", providerId, contextWindow = 16_000)
        val unknown = Model("fixture-unknown-$providerId", "Unknown window fixture", providerId)
        val draft = "A draft in progress."
        val usage = context.getString(R.string.chat_token_usage)
        val title = context.getString(R.string.chat_token_menu_title)
        val remaining = context.getString(R.string.chat_token_remaining)
        val number = NumberFormat.getIntegerInstance(context.resources.configuration.locales[0])
        fun insideSheet(text: String) = compose.onNode(hasText(text) and hasAnyAncestor(isDialog()))

        try {
            runBlocking {
                settings.upsertProvider(
                    ProviderConfig(
                        providerId,
                        "Context fixture",
                        ProviderType.OPENAI,
                        baseUrl = "https://context.invalid/v1",
                        apiKey = "fixture",
                        models = listOf(model, unknown),
                    ),
                )
                settings.saveSessionProviderOverride(sessionId, providerId)
                settings.saveSessionModelOverride(sessionId, model.id)
                settings.saveTokenEstimateEnabled(true)
                database.sessionDao().insert(SessionEntity(sessionId, "Context fixture", 1, 1))
                sessions.appendMessage(sessionId, UIMessage(role = MessageRole.USER, content = "One question"))
                sessions.appendMessage(
                    sessionId,
                    UIMessage(
                        role = MessageRole.ASSISTANT,
                        content = "A short reply",
                        modelId = model.id,
                        promptTokens = 50_000,
                        completionTokens = 5,
                    ),
                )
            }
            compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
            compose.runOnIdle { viewModel.switchSession(sessionId) }
            compose.waitUntil(15_000) {
                val state = viewModel.snapshot
                effectiveChatSessionId(state) == sessionId && !state.isSwitchingSession &&
                    state.activeProviderId == providerId && state.selectedModelId == model.id && state.tokenEstimateEnabled &&
                    state.providers.any { it.id == providerId && it.canSubmitChat() }
            }
            compose.runOnIdle { viewModel.updateInput(draft) }
            compose.onNodeWithText(usage).assertIsDisplayed().performClick()
            compose.waitUntil(
                15_000,
            ) { compose.onAllNodes(hasText(model.name) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
            insideSheet(title).assertIsDisplayed()
            insideSheet(model.name).assertIsDisplayed()
            insideSheet(number.format(16_000)).assertIsDisplayed()
            insideSheet(context.getString(R.string.chat_token_input)).assertIsDisplayed()
            val draftTokens = ContextTokenUsage.estimateMessages(listOf(UIMessage(role = MessageRole.USER, content = draft)))
            insideSheet(number.format(draftTokens)).assertIsDisplayed()
            insideSheet(remaining).assertIsDisplayed()
            insideSheet(number.format(50_000)).assertDoesNotExist()

            compose.runOnIdle { viewModel.setSelectedModel(unknown.id) }
            compose.waitUntil(15_000) { viewModel.snapshot.selectedModelId == unknown.id }
            insideSheet(title).assertDoesNotExist()
            compose.onNodeWithText(usage).performClick()
            compose.waitUntil(
                15_000,
            ) { compose.onAllNodes(hasText(unknown.name) and hasAnyAncestor(isDialog())).fetchSemanticsNodes().isNotEmpty() }
            insideSheet(unknown.name).assertIsDisplayed()
            insideSheet(context.getString(R.string.msg_info_unknown)).assertIsDisplayed()
            insideSheet(remaining).assertDoesNotExist()
        } finally {
            runBlocking { settings.saveTokenEstimateEnabled(wasEnabled) }
            compose.runOnIdle { previousSession?.let(viewModel::switchSession) }
            runBlocking {
                settings.saveSessionModelOverride(sessionId, null)
                settings.saveSessionProviderOverride(sessionId, null)
                settings.deleteProvider(providerId)
                database.messageDao().deleteBySession(sessionId)
                database.sessionDao().deleteById(sessionId)
            }
        }
    }
}
