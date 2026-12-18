package io.zer0.muse.schedule

import android.content.Context
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.AccountState
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GROUP_MISSING_REPLY
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.groupchat.GroupMissingReply
import io.zer0.muse.session.ConversationSessionManager
import io.zer0.muse.ui.groupchat.GroupChatActivityHub
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class GroupChatWhisperSchedulerTest {
    @Test
    fun unsavedWhisperNeverReachesModelAndEachFailedStreamKeepsTheOriginalRequest() = runTest {
        val chat = GroupChatEntity(id = "g", name = "Review", memberIdsJson = """["a"]""")
        val model = Model("test-chat", providerId = "test-provider")
        val provider = ProviderConfig(model.providerId, "Test provider", models = listOf(model))
        val recipient = AssistantEntity(
            id = "a",
            name = "Reviewer",
            reasoningLevel = "OFF",
            providerId = provider.id,
            modelId = model.id,
            personaDefinition = "Unscoped persona fixture",
        )
        val groups = mockk<GroupChatRepository>().apply { stubDefaultParticipation(chat.id) }
        coEvery { groups.getChat(chat.id) } returns chat
        every { groups.parseMemberIds(chat) } returns listOf(recipient.id)
        val persisted = mutableMapOf<String, GroupChatMessageEntity>()
        coEvery { groups.readMessageInGroup(chat.id, any()) } answers { persisted[secondArg<String>()] }
        var canSave = false
        coEvery {
            groups.sendMessage(
                chat.id, "user", "local_user", "User", "Private fixture",
                whisperTargetId = recipient.id, messageId = "request", expectedWriteGeneration = any(),
                expectedWhisperMemberId = recipient.id,
            )
        } answers {
            if (!canSave) return@answers null
            persisted["request"] = GroupChatMessageEntity(
                "request", chat.id, "user", "local_user", "User", "Private fixture", whisperTargetId = recipient.id,
            )
            "request"
        }
        val replyId = UUID.nameUUIDFromBytes("group-whisper-reply:request".encodeToByteArray()).toString()
        coEvery {
            groups.sendMessage(
                chat.id, "assistant", recipient.id, recipient.name, any(),
                whisperTargetId = "local_user", replyToId = "request", messageType = GROUP_MISSING_REPLY,
                messageId = replyId, expectedWriteGeneration = any(), expectedWhisperMemberId = recipient.id,
                expectedWhisperSourceId = "request",
            )
        } answers {
            persisted[replyId] = GroupChatMessageEntity(
                replyId, chat.id, "assistant", recipient.id, recipient.name, arg(4), whisperTargetId = "local_user",
                replyToId = "request", messageType = GROUP_MISSING_REPLY,
            )
            replyId
        }
        coEvery {
            groups.sendMessage(
                chat.id, "assistant", recipient.id, recipient.name, "Complete reply",
                mood = any(), reasoning = any(), reasoningDurationMs = any(),
                whisperTargetId = "local_user", messageId = replyId, expectedWriteGeneration = any(),
                expectedWhisperMemberId = recipient.id, expectedWhisperSourceId = "request", reasoningReceiptJson = any(),
            )
        } answers {
            persisted[replyId] = GroupChatMessageEntity(
                replyId, chat.id, "assistant", recipient.id, recipient.name, "Complete reply", whisperTargetId = "local_user",
            )
            replyId
        }
        val assistants = mockk<AssistantRepository>()
        coEvery { assistants.getById(recipient.id) } returns recipient
        val service = mockk<ChatService>()
        val replies = listOf(
            listOf(ChatStreamEvent.ContentDelta("Partial text"), ChatStreamEvent.Error("Fixture disconnect")),
            listOf(ChatStreamEvent.ContentDelta("Partial text"), ChatStreamEvent.StreamInterrupted("Fixture disconnect")),
            listOf(ChatStreamEvent.ContentDelta("Partial text"), ChatStreamEvent.Done("length")),
            listOf(ChatStreamEvent.ContentDelta("Partial text")),
            listOf(ChatStreamEvent.ContentDelta("Partial text"), ChatStreamEvent.Done("safety")),
            listOf(ChatStreamEvent.Done("stop"), ChatStreamEvent.ContentDelta("Trailing text")),
            listOf(ChatStreamEvent.ContentDelta("Complete reply"), ChatStreamEvent.Done("stop")),
        )
        var modelRequests = 0
        coEvery {
            service.streamChat(
                messages = any(), model = model, temperature = any(), maxTokens = any(),
                providerConfig = provider, reasoningLevel = ReasoningLevel.OFF,
                singleAttempt = any(), requireCurrentBinding = any(),
            )
        } answers {
            assertEquals("Private fixture", persisted["request"]?.body)
            val request = firstArg<List<UIMessage>>()
            assertTrue(request.any { "Private fixture" in it.content })
            assertTrue(request.none { recipient.personaDefinition in it.content })
            val events = replies.getOrElse(modelRequests++) { replies.last() }
            flowOf(*events.toTypedArray())
        }
        val settings = mockk<SettingsRepository>()
        every { settings.accountStateFlow } returns flowOf(AccountState(userName = "User"))
        every { settings.providersFlow } returns flowOf(listOf(provider))
        every { settings.activeProviderIdFlow } returns flowOf(null)
        every { settings.selectedModelIdFlow } returns flowOf(null)
        every { settings.defaultChatBindingFlow } returns flowOf(null)
        coEvery { settings.getChatPreferences() } returns ChatPreferences()
        val context = mockk<Context>()
        every { context.getString(R.string.groupchat_whisper_running) } returns "Waiting for private reply"
        every { context.getString(R.string.groupchat_reply_retry_running) } returns "Retrying"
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
                messages = any(),
                model = any(),
                temperature = any(),
                maxTokens = any(),
                providerConfig = any(),
                reasoningLevel = any(),
                singleAttempt = any(),
                requireCurrentBinding = any(),
            )
        }

        canSave = true
        repeat(replies.lastIndex) { attempt ->
            assertNull(scheduler.sendWhisper(chat.id, recipient.id, "Private fixture", "request", replyIssues::add))
            runCurrent()
            assertEquals(attempt + 1, modelRequests)
            assertEquals(setOf("request", replyId), persisted.keys)
            val pending = persisted.getValue(replyId)
            assertEquals(GROUP_MISSING_REPLY, pending.messageType)
            assertEquals(attempt == 4, pending.body.isBlank())
            assertNull(scheduler.sendWhisper(chat.id, recipient.id, "Private fixture", "request", replyIssues::add))
            runCurrent()
            assertEquals(attempt + 1, modelRequests)
            persisted.remove(replyId)
        }
        coVerify(exactly = 0) {
            groups.sendMessage(
                chat.id, "assistant", any(), any(), any(), mood = any(), reasoning = any(),
                reasoningDurationMs = any(), whisperTargetId = any(), messageId = any(),
                expectedWriteGeneration = any(), expectedWhisperMemberId = any(), expectedWhisperSourceId = any(), reasoningReceiptJson = any(),
            )
        }

        repeat(2) {
            assertNull(scheduler.sendWhisper(chat.id, recipient.id, "Private fixture", "request", replyIssues::add))
            runCurrent()
            assertEquals(replies.size, modelRequests)
            assertEquals(listOf("Complete reply"), persisted.values.filter { it.senderType == "assistant" }.map { it.body })
            assertEquals(0, replyIssues.size)
        }

        val pending = persisted.getValue(replyId).copy(messageType = GROUP_MISSING_REPLY, replyToId = "request")
        val recovery = GroupMissingReply(pending, persisted.getValue("request"), ModelReference.of(model))
        var canRetry = false
        coEvery { groups.readMissingReply(chat.id, replyId, any()) } answers {
            if (canRetry) recovery else null
        }
        coEvery {
            groups.completeMissingReply(recovery, "Complete reply", any(), any(), any(), any(), any(), any(), canCommit = any())
        } returns true
        val retryIssues = mutableListOf<Int>()

        assertNull(scheduler.retryMissingReply(chat.id, replyId, whisper = true, isVisible = { true }, onIssue = retryIssues::add))
        runCurrent()
        assertEquals(listOf(R.string.groupchat_reply_retry_unavailable), retryIssues)
        assertEquals(replies.size, modelRequests)

        canRetry = true
        retryIssues.clear()
        assertNull(scheduler.retryMissingReply(chat.id, replyId, whisper = true, isVisible = { true }, onIssue = retryIssues::add))
        runCurrent()
        assertEquals(replies.size + 1, modelRequests)
        assertEquals(emptyList<Int>(), retryIssues)
    }
}
