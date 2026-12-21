package io.zer0.muse.ui.chat

import android.app.NotificationManager
import android.content.Context
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.DenySource
import io.zer0.muse.tools.MemoryConfigTool
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolApprovalScope
import io.zer0.muse.tools.ToolApprovalScopeFactory
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.tools.WorkspaceTool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ApprovalScopeRevalidationTest {

    @Before
    fun installMainDispatcher() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun restoreMainDispatcher() = Dispatchers.resetMain()

    private class Fixture(
        scope: CoroutineScope,
        toolName: String,
        initialPolicy: ToolApprovalPolicy?,
        mode: SessionPermissionMode,
    ) {
        val sessionId = "session-a"
        val assistantId = "assistant-a"
        val state = ChatStateStore()
        val host = mockk<ChatToolApprovalHostBridge>(relaxed = true)
        val context = mockk<Context>()
        val config = mockk<ToolConfigStore>()
        val registry = mockk<ToolRegistry>()
        val sessions = mockk<SessionRepository>()
        val session = mockk<SessionEntity>(relaxed = true)
        val results = mutableMapOf<String, kotlinx.coroutines.CompletableDeferred<ToolApprovalState>>()
        var policy = initialPolicy

        init {
            state.state.value = state.state.value.copy(
                currentSessionId = sessionId,
                currentAssistant = AssistantEntity(assistantId, "Synthetic"),
                sessionPermissionMode = mode,
            )
            // 真实会话的 deletedAt 是 null；relaxed mock 对可空 Long 会给 0，
            // 那等于“已删除”，审批会在发卡前被正确拒绝。
            every { session.deletedAt } returns null
            every { session.assistantId } returns assistantId
            coEvery { sessions.getSessionById(sessionId) } returns session
            every { context.getSystemService(NotificationManager::class.java) } returns null
            every { context.getString(io.zer0.muse.R.string.chat_approval_permission_changed) } returns "Permission changed"
            every { host.appContext } returns context
            every { host.stateStore } returns state
            every { host.currentSessionIdForApproval() } returns sessionId
            every { host.sessionRepository } returns sessions
            every { host.settings.defaultSessionPermissionModeFlow } returns flowOf(mode)
            every { host.toolConfigStore } returns config
            every { host.toolRegistry } returns registry
            coEvery { host.sessionPermissionStore.getMode(any(), any()) } returns mode
            every { host.sessionPermissionStore.isAllowedThisSession(any(), any()) } returns false
            every { host.sessionManager.runtime(any()) } returns null
            every { host.toolApprovalResults } returns results
            every { host.toolApprovalSessions } returns mutableMapOf()
            every { host.pendingToolApprovalRecords } returns mutableMapOf()
            every { host.appInForeground } returns true
            every { host.coroutineScope } returns scope
            every { registry.getToolRiskLevel(toolName) } returns ToolRiskLevel.HIGH
            every { registry.requiresFreshMcpApproval(toolName) } returns false
            coEvery { registry.screenAutomationBlock(any()) } returns null
            coEvery { config.getConfiguredPolicy(toolName) } coAnswers { policy }
        }
    }

    @Test
    fun `permission revoked after the user decision cannot return an executable approval`() = runTest {
        val args = mapOf("path" to "notes.txt")
        val fixture = Fixture(
            scope = backgroundScope,
            toolName = WorkspaceTool.NAME_WRITE,
            initialPolicy = ToolApprovalPolicy.ASK_EVERY_TIME,
            mode = SessionPermissionMode.ASK,
        )
        val coordinator = ChatToolApprovalCoordinator(
            host = fixture.host,
            resourceVersionProvider = { _, _, _ -> "resource-1" },
        )
        val scope = ToolApprovalScope(
            assistantId = fixture.assistantId,
            sessionId = fixture.sessionId,
            argumentsHash = ToolApprovalScopeFactory.argumentsHash(args),
            resourceVersion = "resource-1",
            deviceId = ToolApprovalScope.NO_DEVICE,
            permissionRevision = ToolApprovalScope.LIVE_POLICY,
        )

        val result = coordinator.requestToolApprovalForScope(
            scope = scope,
            toolName = WorkspaceTool.NAME_WRITE,
            toolCallId = "call-1",
            argsPreview = """{"path":"notes.txt"}""",
            args = args,
        ) {
            fixture.policy = ToolApprovalPolicy.ALWAYS_DENY
            val card = fixture.host.pendingToolApprovalRecords.values.single()
            fixture.results.getValue(card.requestId).complete(ToolApprovalState.Approved())
        }

        assertTrue(result is ToolApprovalState.Denied)
        assertEquals(DenySource.POLICY, (result as ToolApprovalState.Denied).source)
    }

    @Test
    fun `memory config write still requires a card under trusted explicit allow`() = runTest {
        val fixture = Fixture(
            scope = backgroundScope,
            toolName = MemoryConfigTool.NAME_SET,
            initialPolicy = ToolApprovalPolicy.ALWAYS_ALLOW,
            mode = SessionPermissionMode.TRUSTED,
        )
        val coordinator = ChatToolApprovalCoordinator(
            host = fixture.host,
            resourceVersionProvider = { _, _, _ -> ToolApprovalScope.NO_RESOURCE },
        )
        var cards = 0

        val result = coordinator.requestToolApprovalForSession(
            sessionId = fixture.sessionId,
            toolName = MemoryConfigTool.NAME_SET,
            toolCallId = "call-2",
            argsPreview = "{}",
            args = emptyMap(),
        ) {
            cards++
            val card = fixture.host.pendingToolApprovalRecords.values.single()
            fixture.results.getValue(card.requestId).complete(ToolApprovalState.Denied("reject"))
        }

        assertEquals(1, cards)
        assertTrue(result is ToolApprovalState.Denied)
    }
}
