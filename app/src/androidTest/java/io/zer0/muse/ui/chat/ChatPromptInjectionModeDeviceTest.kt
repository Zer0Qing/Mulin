package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.promptinjection.PromptInjectionEntity
import io.zer0.muse.data.promptinjection.PromptInjectionRepository
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ChatPromptInjectionModeDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun selectionFollowsItsConversationAndChangesTheOutgoingSystemRules() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val koin = GlobalContext.get()
        val db = koin.get<MuseDb>()
        val sessions = koin.get<SessionRepository>()
        val assistants = koin.get<AssistantRepository>()
        val rules = koin.get<PromptInjectionRepository>()
        val settings = koin.get<SettingsRepository>()
        val viewModel = koin.get<ChatViewModel>()
        val previous = viewModel.snapshot.currentSessionId
        val prefix = UUID.randomUUID().toString()
        val first = "$prefix-first"
        val second = "$prefix-second"
        val assistantId = "$prefix-assistant"
        val providerId = "$prefix-provider"
        val model = Model(id = "mode-fixture", providerId = providerId)
        val defaultRule =
            PromptInjectionEntity("$prefix-default", "Mode default fixture", "default", content = "Default fixture instructions")
        val creative = PromptInjectionEntity(
            "$prefix-creative",
            "Mode creative fixture",
            "creative",
            displayName = "Custom creative label",
            content = "Creative fixture instructions",
        )
        val unrelated = PromptInjectionEntity("$prefix-other", "Other fixture", "creative", content = "Excluded fixture instructions")

        fun open(id: String) {
            compose.runOnIdle { viewModel.switchSession(id) }
            compose.waitUntil(15_000) {
                val state = viewModel.snapshot
                effectiveChatSessionId(state) == id && !state.isSwitchingSession &&
                    state.currentAssistant?.id == assistantId && state.activeProviderId == providerId &&
                    state.selectedModelId == model.id
            }
        }

        fun chooseMode(label: String) {
            compose.onNodeWithContentDescription(context.getString(R.string.chat_tools_cd)).performClick()
            compose.tapChatSheetAction(context.getString(R.string.chat_prompt_mode_title))
            compose.tapChatSheetAction(label)
        }

        try {
            ChatReplyTestServer(List(6) { "Fixture answer" }).use { server ->
                runBlocking {
                    settings.upsertProvider(
                        ProviderConfig(
                            id = providerId,
                            displayName = "Mode fixture",
                            type = ProviderType.OPENAI,
                            baseUrl = server.baseUrl,
                            apiKey = "fixture",
                            models = listOf(model),
                        ),
                    )
                    assistants.upsert(
                        AssistantEntity(
                            assistantId,
                            "Mode fixture assistant",
                            modeInjectionIdsJson = AppJson.encodeToString(listOf(defaultRule.id, creative.id)),
                        ),
                    )
                    listOf(defaultRule, creative, unrelated).forEach { rules.upsert(it) }
                    listOf(first, second).forEach { id ->
                        settings.saveSessionProviderOverride(id, providerId)
                        settings.saveSessionModelOverride(id, model.id)
                        db.sessionDao().insert(SessionEntity(id, "Mode fixture chat", 1, 1, assistantId = assistantId))
                    }
                }
                compose.setContent { MuseTheme { ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) } }
                open(first)
                chooseMode(creative.displayName)
                compose.waitUntil(10_000) { runBlocking { sessions.getPromptInjectionMode(first) == "creative" } }

                fun send(question: String): String {
                    compose.runOnIdle { viewModel.updateInput(question) }
                    compose.onNodeWithContentDescription(context.getString(R.string.action_send)).performClick()
                    compose.waitUntil(15_000) { server.requests.any { it.contains(question) } && !viewModel.snapshot.isStreaming }
                    return server.requests.first { it.contains(question) }
                }

                open(second)
                assertEquals("default", runBlocking { sessions.getPromptInjectionMode(second) })
                val secondRequest = send("Second mode fixture question")
                assertTrue(secondRequest.contains(defaultRule.content))
                assertFalse(secondRequest.contains(creative.content))

                open(first)
                assertEquals("creative", runBlocking { sessions.getPromptInjectionMode(first) })
                val firstRequest = send("First mode fixture question")
                assertTrue(firstRequest.contains(creative.content))
                assertFalse(firstRequest.contains(defaultRule.content))
                assertFalse(firstRequest.contains(unrelated.content))
            }
        } finally {
            compose.runOnIdle { previous?.let(viewModel::switchSession) }
            runBlocking {
                listOf(first, second).forEach { id ->
                    settings.saveSessionModelOverride(id, null)
                    settings.saveSessionProviderOverride(id, null)
                    db.messageDao().deleteBySession(id)
                    db.sessionDao().deleteById(id)
                }
                settings.deleteProvider(providerId)
                listOf(defaultRule, creative, unrelated).forEach { rules.delete(it.id) }
                assistants.delete(assistantId)
            }
        }
    }
}
