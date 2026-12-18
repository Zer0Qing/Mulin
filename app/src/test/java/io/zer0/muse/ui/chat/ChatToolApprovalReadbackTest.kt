package io.zer0.muse.ui.chat

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.core.UIMessage
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.ApprovalAnswerDevice
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.notification.ApprovalClosedStatus
import io.zer0.muse.notification.ApprovalNotificationClick
import io.zer0.muse.notification.ApprovalNotificationClickResolver
import io.zer0.muse.notification.ApprovalNotificationIdentity
import io.zer0.muse.notification.ApprovalNotificationState
import io.zer0.muse.notification.ApprovalNotificationStateSource
import io.zer0.muse.notification.ApprovalReceiptLocation
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.tools.DenySource
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.ConcurrentHashMap

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU])
class ChatToolApprovalReadbackTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val cipher = object : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String = "enc_test:${plain.reversed()}"

        override suspend fun decrypt(stored: String): String =
            stored.removePrefix("enc_test:").reversed()

        override suspend fun decryptOrNull(stored: String): String? =
            if (stored.startsWith("enc_test:")) stored.removePrefix("enc_test:").reversed() else stored
    }

    private class ScopedAccessor(
        initial: ChatUiState,
        override val coroutineScope: CoroutineScope,
    ) : ChatStateAccessor {
        private val state = MutableStateFlow(initial)
        override val snapshot: ChatUiState get() = state.value
        override fun update(transform: (ChatUiState) -> ChatUiState) = state.update(transform)
        override val messagesSnapshot: List<UIMessage> get() = emptyList()
        override fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>) = Unit
    }

    @Before
    fun setUp() {
        ApprovalAnswerDevice.clear()
        PendingToolCallStore.persistenceCipher = cipher
        PendingToolCallStore.init(context)
        runBlocking {
            PendingToolCallStore.clearForChat(SESSION)
            PendingToolCallStore.clearForChat(OTHER_SESSION)
        }
    }

    @After
    fun tearDown() {
        ApprovalAnswerDevice.clear()
        runBlocking {
            PendingToolCallStore.clearForChat(SESSION)
            PendingToolCallStore.clearForChat(OTHER_SESSION)
        }
        PendingToolCallStore.persistenceCipher = SecureKeyStore
    }

    private fun pending(
        requestId: String = REQUEST,
        toolCallId: String = CALL,
        sessionId: String = SESSION,
    ) = PendingToolApproval(
        toolCallId = toolCallId,
        toolName = "device_shell",
        argumentsPreview = "{\"command\":\"echo secret-arg\"}",
        argumentsFull = mapOf("command" to "echo secret-arg"),
        sessionId = sessionId,
        requestId = requestId,
    )

    private suspend fun savePending(
        chatId: String = SESSION,
        toolCallId: String = CALL,
    ) {
        PendingToolCallStore.save(
            PendingToolCallStore.PendingToolCall(
                chatId = chatId,
                toolCallId = toolCallId,
                toolName = "device_shell",
                arguments = "{\"command\":\"echo secret-arg\"}",
                createdAt = 1L,
                executionState = PendingToolCallStore.APPROVAL_PENDING,
                assistantMessageId = MESSAGE,
                approvalRequestId = REQUEST,
                approvalAssistantId = ASSISTANT,
            ),
        )
    }

    private fun identity(
        assistantId: String = ASSISTANT,
        sessionId: String = SESSION,
        approvalId: String = REQUEST,
        actionId: String = CALL,
        taskId: String = "",
    ) = ApprovalNotificationIdentity(
        assistantId = assistantId,
        sessionId = sessionId,
        approvalId = approvalId,
        actionId = actionId,
        taskId = taskId,
    )

    private fun coordinatorStateSource(): ApprovalNotificationStateSource {
        val host = mockk<ChatToolApprovalHostBridge>(relaxed = true)
        val state = ChatStateStore()
        val sessionsRepository = mockk<SessionRepository>(relaxed = true)
        coEvery { sessionsRepository.getSessionById(SESSION) } returns SessionEntity(
            id = SESSION,
            title = "fixture",
            createdAt = 1L,
            updatedAt = 2L,
            assistantId = ASSISTANT,
        )
        coEvery { sessionsRepository.getSessionById(OTHER_SESSION) } returns null
        val settings = mockk<SettingsRepository>(relaxed = true) {
            every { defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        }
        val toolRegistry = mockk<ToolRegistry>(relaxed = true) {
            every { getToolRiskLevel(any()) } returns ToolRiskLevel.HIGH
        }
        every { host.stateStore } returns state
        every { host.sessionRepository } returns sessionsRepository
        every { host.settings } returns settings
        every { host.sessionPermissionStore } returns mockk<SessionPermissionStore>(relaxed = true)
        every { host.toolRegistry } returns toolRegistry
        every { host.toolConfigStore } returns null
        every { host.toolApprovalResults } returns mutableMapOf<String, CompletableDeferred<ToolApprovalState>>()
        every { host.toolApprovalSessions } returns mutableMapOf<String, String>()
        every { host.pendingToolApprovalRecords } returns mutableMapOf<String, PendingToolApproval>()
        every { host.appContext } returns context
        every { host.notificationManager } returns MuseNotificationManager(context)
        return ChatToolApprovalCoordinator(host).approvalNotificationStateSource()
    }

    private suspend fun awaitStoreState(
        chatId: String,
        toolCallId: String,
        executionState: String,
    ) {
        withTimeout(5_000) {
            while (
                PendingToolCallStore.getForChat(chatId)
                    .singleOrNull { it.toolCallId == toolCallId }
                    ?.executionState != executionState
            ) {
                delay(10)
            }
        }
    }

    @Test
    fun denyWritesExistingStoreAndCoordinatorReadbackMatchesFullIdentity() = runBlocking {
        savePending()
        val approval = pending()
        val scope = CoroutineScope(Dispatchers.Default)
        val accessor = ScopedAccessor(
            ChatUiState().copy(currentSessionId = SESSION, pendingToolApprovals = listOf(approval)),
            scope,
        )
        val deferred = CompletableDeferred<ToolApprovalState>()
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results[REQUEST] = deferred
        val controller = ChatToolController(
            accessor = accessor,
            sessionPermissionStore = mockk(relaxed = true),
            approvalResults = results,
            toolConfigStore = null,
            records = mutableMapOf(REQUEST to approval),
        )

        controller.denyToolCall(REQUEST, "secret-reason")
        awaitStoreState(SESSION, CALL, PendingToolCallStore.ABORTED)

        val record = PendingToolCallStore.getForChat(SESSION).single { it.toolCallId == CALL }
        assertEquals("user_denied", record.abortReason)
        assertEquals("{\"command\":\"echo secret-arg\"}", record.arguments)
        assertNull(record.result)
        val outcome = deferred.getCompleted() as? ToolApprovalState.Denied ?: error("Expected a denied outcome")
        assertEquals(DenySource.USER, outcome.source)
        assertNotEquals(outcome.reason, record.abortReason)

        val source = coordinatorStateSource()
        val expectedReceipt = ApprovalReceiptLocation.ChatMessage(SESSION, MESSAGE)
        val localDevice = ApprovalAnswerDevice.localLabel()
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.DENIED,
                expectedReceipt,
                answeredDevice = localDevice,
            ),
            source.read(identity()),
        )
        assertEquals(
            ApprovalNotificationClick.OpenClosed(
                identity(),
                ApprovalClosedStatus.DENIED,
                expectedReceipt,
                answeredDevice = localDevice,
            ),
            ApprovalNotificationClickResolver(source).resolve(identity()),
        )
        assertEquals(
            ApprovalNotificationState.ScopeChanged,
            source.read(identity(assistantId = "other-assistant")),
        )
        assertEquals(
            ApprovalNotificationState.Missing,
            source.read(identity(sessionId = OTHER_SESSION)),
        )
        assertEquals(
            ApprovalNotificationState.Missing,
            source.read(identity(actionId = "other-call")),
        )
        assertEquals(
            ApprovalNotificationState.ScopeChanged,
            source.read(identity(taskId = "task-a")),
        )
        scope.cancel()
    }

    @Test
    fun approvalDoesNotOverwritePendingRecordAndReadbackNeverReportsApproved() = runBlocking {
        savePending()
        val approval = pending()

        persistChatApprovalDecision(approval, ToolApprovalState.Approved())

        val record = PendingToolCallStore.getForChat(SESSION).single { it.toolCallId == CALL }
        assertEquals(PendingToolCallStore.APPROVAL_PENDING, record.executionState)
        val source = coordinatorStateSource()
        val expectedReceipt = ApprovalReceiptLocation.ChatMessage(SESSION, MESSAGE)
        val pendingGone = source.read(identity())
        assertEquals(
            ApprovalNotificationState.Closed(ApprovalClosedStatus.NO_LONGER_ACTIONABLE, expectedReceipt),
            pendingGone,
        )
        assertNotEquals(
            ApprovalNotificationState.Closed(ApprovalClosedStatus.APPROVED, expectedReceipt),
            pendingGone,
        )

        PendingToolCallStore.updateState(CALL, PendingToolCallStore.ABORTED, "policy_denied", SESSION)
        val revoked = source.read(identity())
        assertEquals(
            ApprovalNotificationState.Closed(ApprovalClosedStatus.WITHDRAWN, expectedReceipt),
            revoked,
        )
    }

    @Test
    fun lateDecisionCannotOverwriteAlreadyTerminalStoreRecord() = runBlocking {
        savePending()
        val approval = pending()

        persistChatApprovalDecision(
            approval,
            ToolApprovalState.Denied("first", source = DenySource.USER),
        )
        persistChatApprovalDecision(
            approval,
            ToolApprovalState.Denied("late", source = DenySource.POLICY),
        )

        val record = PendingToolCallStore.getForChat(SESSION).single { it.toolCallId == CALL }
        assertEquals(PendingToolCallStore.ABORTED, record.executionState)
        assertEquals("user_denied", record.abortReason)
    }

    @Test
    fun denyOnlyTouchesMatchingSessionRecord() = runBlocking {
        savePending(chatId = SESSION, toolCallId = CALL)
        savePending(chatId = OTHER_SESSION, toolCallId = CALL)
        val approval = pending()
        val scope = CoroutineScope(Dispatchers.Default)
        val accessor = ScopedAccessor(
            ChatUiState().copy(currentSessionId = SESSION, pendingToolApprovals = listOf(approval)),
            scope,
        )
        val deferred = CompletableDeferred<ToolApprovalState>()
        val results = ConcurrentHashMap<String, CompletableDeferred<ToolApprovalState>>()
        results[REQUEST] = deferred
        val controller = ChatToolController(
            accessor = accessor,
            sessionPermissionStore = mockk(relaxed = true),
            approvalResults = results,
            toolConfigStore = null,
            records = mutableMapOf(REQUEST to approval),
        )

        controller.denyToolCall(REQUEST, "reason")
        awaitStoreState(SESSION, CALL, PendingToolCallStore.ABORTED)

        val original = PendingToolCallStore.getForChat(SESSION).single { it.toolCallId == CALL }
        val other = PendingToolCallStore.getForChat(OTHER_SESSION).single { it.toolCallId == CALL }
        assertEquals(PendingToolCallStore.ABORTED, original.executionState)
        assertEquals("user_denied", original.abortReason)
        assertEquals(PendingToolCallStore.APPROVAL_PENDING, other.executionState)
        assertNull(other.abortReason)
        scope.cancel()
    }

    private companion object {
        const val SESSION = "chat-approval-session"
        const val OTHER_SESSION = "chat-approval-other-session"
        const val ASSISTANT = "chat-approval-assistant"
        const val REQUEST = "chat-approval-request"
        const val CALL = "chat-approval-call"
        const val MESSAGE = "chat-approval-message"
    }
}