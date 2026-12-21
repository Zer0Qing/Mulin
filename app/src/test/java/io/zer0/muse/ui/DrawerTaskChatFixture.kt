package io.zer0.muse.ui

import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.muse.data.AccountState
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ThinkingPolicyResolver
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.promptinjection.PromptInjectionRepository
import io.zer0.muse.data.schedule.PendingMessageManager
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.proactive.ProactiveSessionPreferenceRepository
import io.zer0.muse.tools.BrowserManagerRegistry
import io.zer0.muse.tools.SkillMediaToolsImpl
import io.zer0.muse.ui.assistant.ChatModelPickerSelection
import io.zer0.muse.ui.chat.CallReceiptRetries
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.speech.PlaybackState
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.ui.speech.VoiceMessageStore
import io.zer0.muse.ui.theme.PluginSkinSource
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.koin.core.Koin
import org.koin.dsl.module

/** Keep the ordinary conversation mounted under the real HomeScreen drawer. */
internal fun Koin.installDrawerTaskChat(chat: ChatViewModel) {
    val pending = MutableStateFlow<Int?>(0)
    every { chat.pendingHomeTab } returns pending
    every { chat.consumePendingHomeTab() } answers { pending.value = null }
    every { chat.snapshot } answers { chat.state.value }
    every { chat.conversationTree } returns MutableStateFlow(ConversationTree())
    every { chat.messages } returns MutableStateFlow(emptyList())
    every { chat.citationPreview } returns MutableStateFlow(null)
    every { chat.composerQueueSaving } returns flowOf(false)
    every { chat.activeDrawings } returns MutableStateFlow(emptySet())
    every { chat.composerRecipient() } returns "fixture-task"
    every { chat.observeAssistantReactions(any()) } returns flowOf(emptyList())
    every { chat.observeExplicitDelegations(any(), any()) } returns flowOf(emptyMap())
    every { chat.restartRecoverySpace } returns MutableStateFlow<String?>("default")
    every { chat.runningToolReplies } returns flowOf(emptyMap())
    every { chat.interjectionRecipient } returns MutableStateFlow(null)
    every { chat.failedCallReceipts } returns CallReceiptRetries()
    every { chat.busyOutboxSessions } returns flowOf(emptySet())
    every { chat.messageLocation } returns MutableStateFlow(null)
    every { chat.replyChecklistDraft } returns MutableStateFlow(null)
    every { chat.replyPresentationDraft } returns MutableStateFlow(null)
    every { chat.replySourcePreview } returns MutableStateFlow(null)
    every { chat.modelPickerSelection(any()) } returns ChatModelPickerSelection(null, null, false)
    every { chat.missingFirstChatModelSetup(any()) } returns null
    every { chat.previewConversationReasoning(any()) } returns ThinkingPolicyResolver.resolve(
        ThinkingPolicyResolver.select(chat.state.value.chatPreferences, null, null), null, null,
    )
    val settings = get<SettingsRepository>()
    every { settings.accountStateFlow } returns flowOf(AccountState())
    every { settings.visionEnabledFlow } returns flowOf(false)
    every { settings.visionSelectionFlow } returns flowOf(null to null)
    val sessions = get<SessionRepository>()
    every { sessions.observePromptInjectionMode(any()) } returns flowOf(null)
    every { sessions.taskNotes.observe(any(), any(), any(), false, any()) } returns flowOf(emptyMap())
    val knowledge = get<KnowledgeDocDao>()
    every { knowledge.observeLibraryDocuments() } returns flowOf(emptyList())
    val tts = get<TtsManager>()
    every { tts.playbackState } returns MutableStateFlow(PlaybackState())
    every { tts.readingSpeed } returns MutableStateFlow(1f)
    val dependencies = module {
        single { mockk<VoiceMessageStore>(relaxed = true) }
        single { mockk<ChatService>(relaxed = true) }
        single { mockk<SkillMediaToolsImpl>(relaxed = true) }
        single { mockk<WorkspaceManager>(relaxed = true) }
        single { mockk<PluginManager>(relaxed = true) { every { loadSlotViews(any(), any()) } returns emptyList() } }
        single {
            mockk<AgentBotRepository>(relaxed = true) {
                every { handoffs } returns null
                every { observeUnavailableMentionTargets() } returns flowOf(emptySet())
            }
        }
        single {
            mockk<PluginSkinSource>(relaxed = true) {
                every { revisionFlow } returns flowOf(0)
                every { listInstalledSkins(any()) } returns emptyList()
            }
        }
        single { mockk<McpRegistry> { every { servers } returns MutableStateFlow(emptyList()) } }
        single { mockk<PromptInjectionRepository> { every { observeEnabledForAssistant(any()) } returns flowOf(emptyList()) } }
        single { mockk<ProactiveSessionPreferenceRepository> { every { observeMuted(any()) } returns flowOf(false) } }
        single {
            mockk<PendingMessageManager> {
                every { deliveredMessages } returns MutableSharedFlow()
                every { pendingMessagesFlow } returns flowOf(emptyList())
            }
        }
        single {
            mockk<BrowserManagerRegistry> {
                every { activeSessionIds } returns MutableStateFlow(emptySet())
                every { getIfActive(any()) } returns null
            }
        }
    }
    loadModules(listOf(dependencies))
}
