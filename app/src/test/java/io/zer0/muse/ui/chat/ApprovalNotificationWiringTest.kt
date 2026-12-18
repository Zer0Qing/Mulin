package io.zer0.muse.ui.chat

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.intent.ShareIntentHandler
import io.zer0.muse.notification.ANSWERED_DEVICE_UNKNOWN
import io.zer0.muse.notification.ApprovalClickUnavailableReason
import io.zer0.muse.notification.ApprovalClosedStatus
import io.zer0.muse.notification.ApprovalNotificationClick
import io.zer0.muse.notification.ApprovalNotificationClickResolver
import io.zer0.muse.notification.ApprovalNotificationIdentity
import io.zer0.muse.notification.ApprovalNotificationPublisher
import io.zer0.muse.notification.ApprovalNotificationState
import io.zer0.muse.notification.ApprovalReceiptLocation
import io.zer0.muse.notification.ApprovalNotificationTarget
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.MuseNotificationTarget
import io.zer0.muse.notification.recordChatApprovalDecision
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.tools.AssistantToolPolicy
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.TIRAMISU])
class ApprovalNotificationWiringTest {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()
    private val platform: NotificationManager
        get() = context.getSystemService(NotificationManager::class.java)

    private val cipher = object : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String = "enc_test:${plain.reversed()}"

        override suspend fun decrypt(stored: String): String =
            stored.removePrefix("enc_test:").reversed()

        override suspend fun decryptOrNull(stored: String): String? =
            if (stored.startsWith("enc_test:")) stored.removePrefix("enc_test:").reversed() else stored
    }

    @Before
    fun setUp() {
        PendingToolCallStore.persistenceCipher = cipher
        PendingToolCallStore.init(context)
        runBlocking {
            PendingToolCallStore.clearForChat(SESSION)
            PendingToolCallStore.clearForChat(OTHER_SESSION)
        }
        platform.cancelAll()
        MuseNotificationManager(context).ensureChannels()
    }

    @After
    fun tearDown() {
        platform.cancelAll()
        runBlocking {
            PendingToolCallStore.clearForChat(SESSION)
            PendingToolCallStore.clearForChat(OTHER_SESSION)
        }
        PendingToolCallStore.persistenceCipher = SecureKeyStore
    }

    @Test
    fun `share handler passes only a complete chat approval notice`() = runTest {
        val identity = identity()
        val open = when (
            val result = ShareIntentHandler(context).handle(Intent(Intent.ACTION_VIEW, ApprovalNotificationTarget(identity).deepLink))
        ) {
            is ShareIntentHandler.ShareResult.OpenSession -> result
            else -> error("Expected an approval session target, got $result")
        }
        assertEquals(identity, open.approvalNotice)
        assertEquals(identity.approvalId, open.approvalCallId)
        assertEquals(SESSION, open.sessionId)

        assertEquals(
            ShareIntentHandler.ShareResult.None,
            ShareIntentHandler(context).handle(
                Intent(Intent.ACTION_VIEW, ApprovalNotificationTarget(identity.copy(taskId = "task-a")).deepLink),
            ),
        )
        assertEquals(
            ShareIntentHandler.ShareResult.None,
            ShareIntentHandler(context).handle(
                Intent(Intent.ACTION_VIEW, ApprovalNotificationTarget(identity.copy(actionId = "")).deepLink),
            ),
        )
        val missingAssistant = Uri.parse("muse://session/$SESSION").buildUpon()
            .appendQueryParameter(ApprovalNotificationIdentity.PARAM_APPROVAL_ID, identity.approvalId)
            .appendQueryParameter(ApprovalNotificationIdentity.PARAM_ACTION_ID, identity.actionId)
            .build()
        assertEquals(
            ShareIntentHandler.ShareResult.None,
            ShareIntentHandler(context).handle(Intent(Intent.ACTION_VIEW, missingAssistant)),
        )

        val legacy = MuseNotificationTarget.ToolApproval(SESSION, "legacy-approval").deepLink
        val legacyOpen = ShareIntentHandler(context).handle(Intent(Intent.ACTION_VIEW, legacy))
            as? ShareIntentHandler.ShareResult.OpenSession
            ?: error("Legacy approval link must remain readable")
        assertEquals("legacy-approval", legacyOpen.approvalCallId)
        assertNull(legacyOpen.approvalNotice)
    }

    @Test
    fun `real coordinator notification and click source share one conservative state`() = runTest {
        val fixture = coordinatorFixture()
        PendingToolCallStore.save(
            PendingToolCallStore.PendingToolCall(
                chatId = SESSION,
                toolCallId = CALL,
                toolName = TOOL,
                arguments = "{}",
                createdAt = 1L,
                executionState = PendingToolCallStore.APPROVAL_PENDING,
                assistantMessageId = MESSAGE,
            ),
        )
        assertTrue(PendingToolCallStore.bindChatApproval(SESSION, CALL, fixture.identity.approvalId, fixture.identity.assistantId))
        val source = fixture.coordinator.approvalNotificationStateSource()
        val publisher = ApprovalNotificationPublisher(
            context = context,
            notifications = MuseNotificationManager(context),
            states = source,
        )

        assertTrue(
            fixture.coordinator.reconcileApprovalNotification(
                publisher = publisher,
                target = fixture.identity,
                deferred = fixture.deferred,
                appForeground = false,
                posted = false,
            ),
        )
        val active = platform.activeNotifications
        assertEquals(1, active.size)
        val notice = active.single()
        assertEquals(ApprovalNotificationTarget(fixture.identity).requestKey, notice.tag)
        assertEquals(Notification.VISIBILITY_SECRET, notice.notification.visibility)
        assertNull(notice.notification.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertTrue(notice.notification.actions.isNullOrEmpty())

        val resolver = ApprovalNotificationClickResolver(source)
        assertEquals(
            ApprovalNotificationClick.OpenPending(
                fixture.identity,
                ApprovalReceiptLocation.ChatMessage(SESSION, MESSAGE),
            ),
            resolver.resolve(fixture.identity),
        )
        assertEquals(
            ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.MISSING),
            resolver.resolve(fixture.identity.copy(sessionId = OTHER_SESSION)),
        )
        assertEquals(
            ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.SCOPE_CHANGED),
            resolver.resolve(fixture.identity.copy(assistantId = "assistant-b")),
        )
        assertEquals(
            ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.SCOPE_CHANGED),
            resolver.resolve(fixture.identity.copy(taskId = "task-a")),
        )
        assertEquals(
            ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.SCOPE_CHANGED),
            resolver.resolve(fixture.identity.copy(approvalId = "different-request")),
        )
        fixture.policy.value = AssistantToolPolicy.DENY
        assertEquals(
            ApprovalNotificationClick.OpenClosed(
                fixture.identity,
                ApprovalClosedStatus.WITHDRAWN,
                ApprovalReceiptLocation.ChatMessage(SESSION, MESSAGE),
            ),
            resolver.resolve(fixture.identity),
        )
        fixture.policy.value = AssistantToolPolicy.INHERIT
        assertEquals(
            ApprovalNotificationClick.OpenPending(
                fixture.identity,
                ApprovalReceiptLocation.ChatMessage(SESSION, MESSAGE),
            ),
            resolver.resolve(fixture.identity),
        )

        fixture.results.clear()
        fixture.sessions.clear()
        fixture.records.clear()
        assertFalse(
            fixture.coordinator.reconcileApprovalNotification(
                publisher = publisher,
                target = fixture.identity,
                deferred = fixture.deferred,
                appForeground = true,
                posted = true,
            ),
        )
        assertTrue(platform.activeNotifications.isEmpty())
        assertEquals(
            ApprovalNotificationClick.OpenClosed(
                fixture.identity,
                ApprovalClosedStatus.NO_LONGER_ACTIONABLE,
                ApprovalReceiptLocation.ChatMessage(SESSION, MESSAGE),
            ),
            resolver.resolve(fixture.identity),
        )

        PendingToolCallStore.updateState(
            CALL,
            PendingToolCallStore.ABORTED,
            "approval_timed_out",
            SESSION,
        )
        assertEquals(
            ApprovalNotificationClick.OpenClosed(
                fixture.identity,
                ApprovalClosedStatus.EXPIRED,
                ApprovalReceiptLocation.ChatMessage(SESSION, MESSAGE),
                expiredReason = "timeout",
            ),
            resolver.resolve(fixture.identity),
        )

        PendingToolCallStore.clearForChat(SESSION)
        assertEquals(
            ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.MISSING),
            resolver.resolve(fixture.identity),
        )
        assertEquals(ApprovalNotificationState.ScopeChanged, source.read(fixture.identity.copy(taskId = "task-a")))
    }

    @Test
    fun `host call sites keep the notice path wired`() {
        assertContains("intent/ShareIntentHandler.kt", "approvalNotice = notice")
        assertContains("intent/ShareIntentHandler.kt", "notice.taskId.isNotEmpty() || notice.actionId.isEmpty()")
        assertContains("MainActivity.kt", "result.approvalNotice")
        assertContains("ui/chat/ChatViewModel.kt", "readApprovalNotificationState(it)")
        assertContains("ui/chat/ChatViewModel.kt", "openSearchResult(receipt.sessionId, receipt.messageId)")
        assertContains("ui/chat/ChatToolApprovalCoordinator.kt", "reconcileApprovalNotification(")
        assertContains("ui/chat/ChatToolApprovalCoordinator.kt", "posted = reconcileApprovalNotification(")
        assertContains(
            "ui/chat/ChatToolApprovalCoordinator.kt",
            "watchApprovalNotification(notificationPublisher, approvalIdentity, deferred)",
        )
        assertContains("ui/chat/ChatToolApprovalCoordinator.kt", "publisher.publish(target)")
        val coordinator = source("ui/chat/ChatToolApprovalCoordinator.kt")
        val lockAt = coordinator.indexOf("val action = synchronized(host.toolApprovalResults)")
        val useActionAt = coordinator.indexOf("return when (action)", lockAt)
        val publishAt = coordinator.indexOf("publisher.publish(target)", lockAt)
        assertTrue(
            "Publishing must remain outside the approval lock",
            lockAt >= 0 && useActionAt > lockAt && publishAt > useActionAt,
        )
    }

    @Test
    fun terminalApprovalSurvivesTurnCleanupAndRejectsAnotherRequest() = runTest {
        val journalDir = File(context.cacheDir, "chat-approval-journal")
        val journal = WorkflowJournal(journalDir)
        val fixture = coordinatorFixture(journal)
        PendingToolCallStore.save(
            PendingToolCallStore.PendingToolCall(
                chatId = SESSION, toolCallId = CALL, toolName = TOOL, arguments = "{}", createdAt = 1L,
                executionState = PendingToolCallStore.APPROVAL_PENDING,
            ),
        )
        assertTrue(PendingToolCallStore.bindChatApproval(SESSION, CALL, APPROVAL, ASSISTANT))
        assertFalse(PendingToolCallStore.resolveChatApproval(SESSION, CALL, "wrong", ASSISTANT, "user_denied"))
        assertTrue(PendingToolCallStore.resolveChatApproval(SESSION, CALL, APPROVAL, ASSISTANT, "user_denied"))
        assertFalse(PendingToolCallStore.resolveChatApproval(SESSION, CALL, APPROVAL, ASSISTANT, "approval_cancelled"))
        journal.recordChatApprovalDecision(fixture.identity, "user_denied")
        journal.recordChatApprovalDecision(fixture.identity, "approval_cancelled")
        PendingToolCallStore.clearForChat(SESSION)

        val reopened = coordinatorFixture(WorkflowJournal(journalDir)).coordinator.approvalNotificationStateSource()
        assertEquals(
            ApprovalNotificationState.Closed(
                ApprovalClosedStatus.DENIED,
                ApprovalReceiptLocation.ChatConversation(SESSION),
                answeredDevice = ANSWERED_DEVICE_UNKNOWN,
            ),
            reopened.read(fixture.identity),
        )
        assertEquals(ApprovalNotificationState.Missing, reopened.read(fixture.identity.copy(approvalId = "wrong")))
    }

    private fun coordinatorFixture(journal: WorkflowJournal? = null): CoordinatorFixture {
        val host = mockk<ChatToolApprovalHostBridge>(relaxed = true)
        val state = ChatStateStore()
        state.state.value = state.state.value.copy(
            currentSessionId = SESSION,
            sessionPermissionMode = SessionPermissionMode.ASK,
            isSwitchingSession = false,
            appRunAllowAllTools = false,
        )
        val results = mutableMapOf<String, CompletableDeferred<ToolApprovalState>>()
        val sessions = mutableMapOf<String, String>()
        val records = mutableMapOf<String, PendingToolApproval>()
        val deferred = CompletableDeferred<ToolApprovalState>()
        results[APPROVAL] = deferred
        sessions[APPROVAL] = SESSION
        records[APPROVAL] = PendingToolApproval(
            sessionId = SESSION,
            requestId = APPROVAL,
            secondsLeft = MutableStateFlow(30),
            toolCallId = CALL,
            toolName = TOOL,
            argumentsPreview = "{}",
            argumentsFull = emptyMap(),
        )
        val sessionsRepository = mockk<SessionRepository>()
        coEvery { sessionsRepository.getSessionById(OTHER_SESSION) } returns null
        coEvery { sessionsRepository.getSessionById(SESSION) } returns SessionEntity(
            id = SESSION,
            title = "fixture",
            createdAt = 1L,
            updatedAt = 2L,
            assistantId = ASSISTANT,
        )
        val settings = mockk<SettingsRepository>(relaxed = true) {
            every { defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.ASK)
        }
        val permissionStore = mockk<SessionPermissionStore>(relaxed = true) {
            every { isAllowedThisSession(any(), any()) } returns false
        }
        val toolRegistry = mockk<ToolRegistry>(relaxed = true) {
            every { getToolRiskLevel(any()) } returns ToolRiskLevel.HIGH
        }
        every { host.stateStore } returns state
        every { host.sessionRepository } returns sessionsRepository
        every { host.settings } returns settings
        every { host.sessionPermissionStore } returns permissionStore
        every { host.toolRegistry } returns toolRegistry
        every { host.toolConfigStore } returns null
        every { host.toolApprovalResults } returns results
        every { host.toolApprovalSessions } returns sessions
        every { host.pendingToolApprovalRecords } returns records
        every { host.appContext } returns context
        every { host.notificationManager } returns MuseNotificationManager(context)

        val policy = PolicySwitch()
        return CoordinatorFixture(
            coordinator = ChatToolApprovalCoordinator(
                host = host,
                assistantPolicy = { _, _ -> policy.value },
                terminalJournal = journal,
            ),
            identity = identity(),
            deferred = deferred,
            results = results,
            sessions = sessions,
            records = records,
            policy = policy,
        )
    }

    private fun identity() = ApprovalNotificationIdentity(
        assistantId = ASSISTANT,
        sessionId = SESSION,
        approvalId = APPROVAL,
        actionId = CALL,
    )

    private fun assertContains(relativePath: String, expected: String) {
        assertTrue("$relativePath must contain $expected", source(relativePath).contains(expected))
    }

    private fun source(relativePath: String): String =
        File("src/main/java/io/zer0/muse/$relativePath").readText()

    private class CoordinatorFixture(
        val coordinator: ChatToolApprovalCoordinator,
        val identity: ApprovalNotificationIdentity,
        val deferred: CompletableDeferred<ToolApprovalState>,
        val results: MutableMap<String, CompletableDeferred<ToolApprovalState>>,
        val sessions: MutableMap<String, String>,
        val records: MutableMap<String, PendingToolApproval>,
        val policy: PolicySwitch,
    )

    private class PolicySwitch(var value: AssistantToolPolicy = AssistantToolPolicy.INHERIT)

    private companion object {
        const val SESSION = "approval-notice-session"
        const val OTHER_SESSION = "other-approval-session"
        const val ASSISTANT = "approval-notice-assistant"
        const val APPROVAL = "approval-notice-request"
        const val CALL = "approval-notice-call"
        const val MESSAGE = "approval-notice-message"
        const val TOOL = "device_shell"
    }
}
