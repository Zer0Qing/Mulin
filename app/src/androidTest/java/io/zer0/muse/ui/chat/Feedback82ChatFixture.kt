package io.zer0.muse.ui.chat

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.UserProfile
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.chat.ConversationTreeSnapshotStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.koin.core.context.GlobalContext
import java.util.UUID

internal class Feedback82ChatFixture(
    private val compose: ComposeContentTestRule,
    private val viewModel: ChatViewModel,
    private val sessions: SessionRepository,
    private val generations: ChatGenerationManager,
    val model: Model,
    val assistant: AssistantEntity,
    private val stream: Boolean,
) {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    val source = Chat("Sample reply conversation")
    val other = Chat("Separate sample conversation")
    val otherQuestion = UIMessage(role = MessageRole.USER, content = "The sample orchard belongs to this conversation.")
    val state get() = viewModel.snapshot

    data class Chat(val title: String, val id: String = UUID.randomUUID().toString())

    fun open(chat: Chat) {
        val label = context.getString(R.string.chat_switch_session_title)
        val picker = compose.onNode(
            SemanticsMatcher("Open the conversation picker") {
                it.config.getOrNull(SemanticsActions.OnClick)?.label == label
            },
        )
        compose.waitUntil(15_000) { picker.isDisplayed() && state.sessions.any { it.id == chat.id } }
        picker.performClick()
        val row = compose.onNode(hasText(chat.title) and hasAnyAncestor(isDialog()))
        compose.waitUntil(15_000) { row.isDisplayed() }
        row.performClick()
        compose.waitUntil(15_000) {
            val current = state
            !current.isSwitchingSession && !current.isAgentMode && current.currentSessionId == chat.id &&
                current.activeProviderId == model.providerId && current.selectedModelId == model.id &&
                current.providers.any { it.id == model.providerId } && current.chatPreferences.streamResponse == stream &&
                compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty()
        }
    }

    fun send(question: String) {
        compose.onNode(hasSetTextAction()).performTextReplacement(question)
        compose.onNodeWithContentDescription(context.getString(R.string.action_send)).assertIsDisplayed().performClick()
    }

    fun stop() {
        compose.onNodeWithContentDescription(context.getString(R.string.chat_stop_generation_cd)).assertIsDisplayed().performClick()
    }

    fun awaitTerminal(server: Feedback82LoopbackModel, minimumRequests: Int = 1) {
        compose.waitUntil(25_000) {
            server.requests.size >= minimumRequests && !state.isStreaming && !isActive(source)
        }
    }

    fun isActive(chat: Chat) = chat.id in generations.activeGenerations.value

    fun body(text: String) = compose.onNodeWithText(text, substring = true)

    fun reaction(emoji: String) = compose.onNodeWithContentDescription(
        context.getString(R.string.chat_reaction_by_assistant, assistant.name, emoji),
        useUnmergedTree = true,
    )

    fun transcript(chat: Chat = source) = runBlocking { sessions.getRecentMessages(chat.id, 30) }
    fun reactions(chat: Chat = source) = runBlocking { sessions.observeAssistantReactions(chat.id).first() }
    fun pending(chat: Chat = source) = runBlocking { PendingToolCallStore.getForChat(chat.id) }
}

internal fun withFeedback82Chat(
    compose: ComposeContentTestRule,
    server: Feedback82LoopbackModel,
    stream: Boolean = false,
    useBuiltInAssistant: Boolean = false,
    test: Feedback82ChatFixture.() -> Unit,
) {
    val koin = GlobalContext.get()
    val settings = koin.get<SettingsRepository>()
    val database = koin.get<MuseDb>()
    val sessions = koin.get<SessionRepository>()
    val generations = koin.get<ChatGenerationManager>()
    val assistants = koin.get<AssistantRepository>()
    val snapshots = koin.get<ConversationTreeSnapshotStore>()
    val viewModel = compose.runOnIdle { koin.get<ChatViewModel>() }
    val priorSession = runBlocking { settings.getViewedSessionId() }
    val priorPrefs = runBlocking { settings.getChatPreferences() }
    val priorRag = runBlocking { settings.getRagConfig() }
    val model = Model(
        id = "feedback82-offline-${UUID.randomUUID()}",
        providerId = UUID.randomUUID().toString(),
        abilities = setOf(ModelAbility.TOOL),
    )
    val assistant = if (useBuiltInAssistant) {
        compose.waitUntil(15_000) { runBlocking { assistants.getById("default") != null } }
        runBlocking {
            check(settings.getUserProfile() == UserProfile()) { "The persona test needs a fresh offline test profile" }
            requireNotNull(assistants.getById("default")).also {
                // A seeded assistant keeps its original language when the app locale subsequently changes.
                val assets = ApplicationProvider.getApplicationContext<Context>().assets
                check(
                    listOf("zh", "en").any { language ->
                        val template = assets.open("prompt_templates/default_persona_$language.prompt")
                            .bufferedReader().use { reader -> reader.readText() }
                        it.systemPrompt.trim() == template.trim().replace("\r\n", "\n")
                    },
                ) {
                    "The persona test needs an unedited built-in assistant"
                }
            }
        }
    } else {
        AssistantEntity(
            id = UUID.randomUUID().toString(), name = "Sample creative partner",
            systemPrompt = "Help answer sample questions clearly.", providerId = model.providerId, modelId = model.id,
            toolModelId = model.id, memoryEnabled = false, enablePinnedInjection = false, enableRecentChatsReference = false,
        )
    }
    val fixture = Feedback82ChatFixture(compose, viewModel, sessions, generations, model, assistant, stream)
    val chats = listOf(fixture.source, fixture.other)
    val mounted = mutableStateOf(true)
    try {
        runBlocking {
            settings.upsertProvider(
                ProviderConfig(
                    id = model.providerId,
                    displayName = "Sample loopback model",
                    type = ProviderType.OPENAI,
                    baseUrl = server.baseUrl,
                    apiKey = "fixture",
                    models = listOf(model),
                ),
            )
            settings.saveRagConfig(priorRag.copy(enabled = false))
            settings.updateChatPreferences {
                it.copy(
                    streamResponse = stream,
                    showReasoning = true,
                    reasoningExpandedByDefault = false,
                    autoScrollToBottom = true,
                    pauseToolExecution = false,
                    carryOverEnabled = false,
                    fastReplyMode = true,
                )
            }
            if (!useBuiltInAssistant) assistants.upsert(assistant)
            val now = System.currentTimeMillis()
            chats.forEach { chat ->
                database.sessionDao().insert(
                    SessionEntity(chat.id, chat.title, now, now, assistantId = assistant.id, ignoreMemory = true),
                )
                settings.saveSessionProviderOverride(chat.id, model.providerId)
                settings.saveSessionModelOverride(chat.id, model.id)
            }
            sessions.appendMessage(fixture.other.id, fixture.otherQuestion)
        }
        compose.setContent {
            MuseTheme { if (mounted.value) ChatScreen(onOpenProviderSettings = {}, viewModel = viewModel) }
        }
        fixture.open(fixture.source)
        fixture.test()
    } finally {
        compose.runOnIdle { mounted.value = false }
        runBlocking {
            chats.forEach { chat ->
                generations.stopAndAwait(chat.id)
                PendingToolCallStore.clearForChat(chat.id)
                sessions.deleteSession(chat.id)
                snapshots.delete(chat.id)
                settings.saveSessionModelOverride(chat.id, null)
                settings.saveSessionProviderOverride(chat.id, null)
            }
            settings.saveViewedSessionId(priorSession)
            settings.updateChatPreferences { priorPrefs }
            settings.saveRagConfig(priorRag)
            settings.deleteProvider(model.providerId)
            if (!useBuiltInAssistant) assistants.delete(assistant.id)
        }
    }
}
