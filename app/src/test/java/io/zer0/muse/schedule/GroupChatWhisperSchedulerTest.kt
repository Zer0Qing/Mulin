package io.zer0.muse.schedule

import android.content.Context
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.muse.R
import io.zer0.muse.data.AccountState
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.session.ConversationSessionManager
import io.zer0.muse.ui.groupchat.GroupChatActivityHub
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupChatWhisperSchedulerTest {
    @Test
    fun unsavedWhisperNeverReachesModelAndFailedStreamRemainsUnanswered() = runTest {
        val chat = GroupChatEntity(id = "g", name = "Review", memberIdsJson = """["a"]""")
        val model = Model("test-chat", providerId = "test-provider")
        val provider = ProviderConfig(model.providerId, "Test provider", models = listOf(model))
        val recipient = AssistantEntity(
            id = "a", name = "Reviewer", reasoningLevel = "OFF", providerId = provider.id, modelId = model.id,
        )
        val groups = mockk<GroupChatRepository>()
        coEvery { groups.getChat(chat.id) } returns chat
        every { groups.parseMemberIds(chat) } returns listOf(recipient.id)
        coEvery { groups.readMessageInGroup(chat.id, any()) } returns null
        var canSave = false
        coEvery {
            groups.sendMessage(
                chat.id, "user", "local_user", "User", "Private fixture",
                whisperTargetId = recipient.id, messageId = "request", expectedWriteGeneration = any(),
                expectedWhisperMemberId = recipient.id,
            )
        } answers { "request".takeIf { canSave } }
        val assistants = mockk<AssistantRepository>()
        coEvery { assistants.getById(recipient.id) } returns recipient
        val service = mockk<ChatService>()
        coEvery {
            service.streamChat(
                messages = any(), model = model, temperature = any(), maxTokens = any(),
                providerConfig = provider, reasoningLevel = ReasoningLevel.OFF,
            )
        } returns flowOf(ChatStreamEvent.ContentDelta("Partial text"), ChatStreamEvent.Error("Fixture disconnect"))
        val settings = mockk<SettingsRepository>()
        every { settings.accountStateFlow } returns flowOf(AccountState(userName = "User"))
        every { settings.providersFlow } returns flowOf(listOf(provider))
        every { settings.activeProviderIdFlow } returns flowOf(null)
        every { settings.selectedModelIdFlow } returns flowOf(null)
        val context = mockk<Context>()
        every { context.getString(R.string.groupchat_whisper_running) } returns "Waiting for private reply"
        val scheduler = GroupChatScheduler(
            groups, assistants, service, settings, backgroundScope, context,
            ChatGenerationManager(this, ConversationSessionManager(backgroundScope)),
            visionBridge = mockk(), ragService = mockk(), skillExecutor = mockk(), activityHub = GroupChatActivityHub(),
        )
        val replyIssues = mutableListOf<GroupWhisperIssue>()

        assertEquals(
            GroupWhisperIssue.SEND_FAILED,
            scheduler.sendWhisper(chat.id, recipient.id, "Private fixture", "request", replyIssues::add),
        )
        runCurrent()
        coVerify(exactly = 0) {
            service.streamChat(
                messages = any(), model = any(), temperature = any(), maxTokens = any(),
                providerConfig = any(), reasoningLevel = ReasoningLevel.OFF,
            )
        }

        canSave = true
        assertNull(scheduler.sendWhisper(chat.id, recipient.id, "Private fixture", "request", replyIssues::add))
        runCurrent()
        assertEquals(listOf(GroupWhisperIssue.REPLY_FAILED), replyIssues)
        coVerify(exactly = 1) {
            service.streamChat(
                messages = any(), model = model, temperature = any(), maxTokens = any(),
                providerConfig = provider, reasoningLevel = ReasoningLevel.OFF,
            )
        }
        coVerify(exactly = 0) {
            groups.sendMessage(
                chat.id, "assistant", any(), any(), any(), mood = any(), reasoning = any(),
                reasoningDurationMs = any(), whisperTargetId = any(), messageId = any(),
                expectedWriteGeneration = any(), expectedWhisperMemberId = any(),
            )
        }
    }
}
