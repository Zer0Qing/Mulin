package io.zer0.muse.ui.chat

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.tools.DelegationContract.DelegationRequest.TargetType
import io.zer0.muse.tools.ExplicitDelegation
import io.zer0.muse.tools.ExplicitDelegationTarget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ChatDelegationRoutingTest {
    @Test
    fun plainSendStartsChatWithoutDispatchingDelegation() = runTest {
        val harness = Harness(backgroundScope)
        harness.send()

        assertTrue(harness.dispatched.isEmpty())
        verify(exactly = 1) { harness.generationManager.launchGeneration("chat", any(), any(), any(), any()) }
    }

    @Test
    fun confirmingDispatchesOnceToTheSelectedAssistant() = runTest {
        val harness = Harness(backgroundScope)
        val sheet = ChatSheetState()
        val selection = delegationSelection()
        sheet.delegationGoal = selection
        val confirmed = mutableListOf<ExplicitDelegation>()
        repeat(2) {
            sheet.finishDelegationGoal(selection) {
                confirmed += ExplicitDelegation(selection.target, "Confirmed goal", "default", "chat-owner")
            }
        }
        confirmed.forEach { harness.send(delegation = it) }

        assertEquals(listOf(selection.target), harness.dispatched.map { it.target })
        assertEquals("Confirmed goal", harness.dispatched.single().goal)
        assertNull(sheet.delegationGoal)
        verify(exactly = 0) { harness.generationManager.launchGeneration(any(), any(), any(), any(), any()) }
    }

    @Test
    fun cancelingTheSheetRejectsALateConfirmation() = runTest {
        val harness = Harness(backgroundScope)
        val sheet = ChatSheetState()
        val selection = delegationSelection()
        sheet.delegationGoal = selection
        sheet.finishDelegationGoal(selection)
        val confirmed = mutableListOf<ExplicitDelegation>()
        sheet.finishDelegationGoal(selection) {
            confirmed += ExplicitDelegation(selection.target, selection.initialGoal, "default", "chat-owner")
        }
        confirmed.forEach { harness.send(delegation = it) }

        assertNull(sheet.delegationGoal)
        assertTrue(harness.dispatched.isEmpty())
        verify(exactly = 0) { harness.generationManager.launchGeneration(any(), any(), any(), any(), any()) }
    }

    private fun delegationSelection() = DelegationGoalSelection(
        target = ExplicitDelegationTarget(TargetType.ASSISTANT, "research", "Research assistant"),
        recipient = "chat-owner",
        initialGoal = "Compare the sources",
        quotedMessageId = null,
        quotedText = null,
    )

    private class Harness(scope: CoroutineScope) {
        val dispatched = mutableListOf<ExplicitDelegation>()
        val generationManager = mockk<ChatGenerationManager>(relaxed = true)
        private val store = ChatStateStore()
        private var uiState = ChatUiState(sessionState = ChatSessionState(currentSessionId = "chat"))
        private val accessor = object : ChatStateAccessor {
            override val snapshot get() = uiState
            override val messagesSnapshot get() = store.messages.value
            override val coroutineScope = scope

            override fun update(transform: (ChatUiState) -> ChatUiState) {
                uiState = transform(uiState)
            }

            override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) {
                store.messages.value = transform(store.messages.value)
            }
        }
        private val settings = mockk<SettingsRepository>(relaxed = true)
        private val repository = mockk<SessionRepository>(relaxed = true)
        private val generationState = ChatGenerationState()
        private val deps = mockk<GenerationDeps>(relaxed = true)
        private val controller: ChatGenerationController

        init {
            every { settings.currentSpaceIdFlow } returns flowOf("default")
            every { deps.settings } returns settings
            every { deps.stateStore } returns store
            every { deps.generationState } returns generationState
            every { deps.sessionRepository } returns repository
            every { deps.dispatchExplicitDelegation } returns { request ->
                dispatched += checkNotNull(request.delegation)
                true
            }
            every { deps.maybeAutoRoute } returns { _, _, _ -> error("The regular chat already has a submitted route") }
            coEvery { repository.applyOutboxUserMessage(any(), any(), any(), any()) } answers { thirdArg<UIMessage>() }
            every { generationManager.activeGenerations } returns
                MutableStateFlow<Map<String, ChatGenerationManager.ActiveGeneration>>(emptyMap())
            every { generationManager.launchGeneration(any(), any(), any(), any(), any()) } answers {
                Job().apply { complete() }
            }
            controller = ChatGenerationController(
                deps = deps,
                accessor = accessor,
                chatGenerationManager = generationManager,
                sessionManager = mockk(relaxed = true),
                settings = settings,
                notificationManager = mockk(relaxed = true),
                onCancelAncillaryJobs = {},
                onCancelPendingApprovals = {},
            )
        }

        suspend fun send(delegation: ExplicitDelegation? = null) {
            val user = UIMessage(role = MessageRole.USER, content = delegation?.goal ?: "How are you?")
            val assistant = UIMessage(role = MessageRole.ASSISTANT, parentGroupId = user.id.toString(), content = "")
            store.messages.value = listOf(user, assistant)
            store.conversationTree.value = ConversationTree.build(store.messages.value)
            controller.consumeSendRequest(
                SendRequest(
                    sessionId = "chat",
                    userMessage = user,
                    assistantMessageId = assistant.id,
                    outboxId = Uuid.random().toString(),
                    submittedRoute = SubmittedChatRoute("provider", "model", taskRouted = false),
                    delegation = delegation,
                ),
            )
        }
    }
}
