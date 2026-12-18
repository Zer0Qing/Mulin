package io.zer0.muse.ui.chat

import android.app.NotificationManager
import android.content.Context
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.BrowserAutomationTool
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * H72：浏览器点击/输入（browser_click / browser_type）每次都必须真人逐次审批。
 * 即使工具被设为「始终允许」、会话是 TRUSTED，或同一会话刚允许过，也要弹审批卡；
 * 未获真人批准不可执行；点击与输入互不共用授权。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowserPerCallApprovalTest {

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
        val sessionId = "session-b"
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
                currentAssistant = AssistantEntity("assistant-b", "Synthetic"),
                sessionPermissionMode = mode,
            )
            every { session.deletedAt } returns null
            every { session.assistantId } returns "assistant-b"
            coEvery { sessions.getSessionById(sessionId) } returns session
            every { context.getSystemService(NotificationManager::class.java) } returns null
            every { host.appContext } returns context
            every { host.stateStore } returns state
            every { host.currentSessionIdForApproval() } returns sessionId
            every { host.sessionRepository } returns sessions
            every { host.settings.defaultSessionPermissionModeFlow } returns flowOf(mode)
            every { host.toolConfigStore } returns config
            every { host.toolRegistry } returns registry
            every { host.sessionPermissionStore.isAllowedThisSession(any(), any()) } returns false
            every { host.sessionManager.runtime(any()) } returns null
            every { host.toolApprovalResults } returns results
            every { host.toolApprovalSessions } returns mutableMapOf()
            every { host.pendingToolApprovalRecords } returns mutableMapOf()
            every { host.appInForeground } returns true
            every { host.coroutineScope } returns scope
            every { registry.getToolRiskLevel(toolName) } returns ToolRiskLevel.HIGH
            coEvery { registry.screenAutomationBlock(any()) } returns null
            coEvery { config.getConfiguredPolicy(toolName) } coAnswers { policy }
        }
    }

    @Test
    fun `click and type require per call approval helpers`() {
        assertTrue(BrowserAutomationTool.requiresPerCallApproval(BrowserAutomationTool.TOOL_CLICK))
        assertTrue(BrowserAutomationTool.requiresPerCallApproval(BrowserAutomationTool.TOOL_TYPE))
        assertFalse(BrowserAutomationTool.requiresPerCallApproval(BrowserAutomationTool.TOOL_NAVIGATE))
    }

    @Test
    fun `browser click always shows approval card even under trusted always allow`() = runTest {
        val fixture = Fixture(
            scope = backgroundScope,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            initialPolicy = ToolApprovalPolicy.ALWAYS_ALLOW,
            mode = SessionPermissionMode.TRUSTED,
        )
        val coordinator = ChatToolApprovalCoordinator(host = fixture.host)
        var cards = 0

        val result = coordinator.requestToolApprovalForSession(
            sessionId = fixture.sessionId,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            toolCallId = "call-click",
            argsPreview = """{"numberId":"1"}""",
            args = mapOf("numberId" to "1"),
        ) {
            cards++
            val card = fixture.host.pendingToolApprovalRecords.values.single()
            fixture.results.getValue(card.requestId).complete(ToolApprovalState.Approved())
        }

        assertEquals("TRUSTED + ALWAYS_ALLOW 也不能跳过点击审批", 1, cards)
        assertTrue("真人批准后返回 Approved", result is ToolApprovalState.Approved)
    }

    @Test
    fun `browser type without human approval is denied and never auto approved`() = runTest {
        val fixture = Fixture(
            scope = backgroundScope,
            toolName = BrowserAutomationTool.TOOL_TYPE,
            initialPolicy = ToolApprovalPolicy.ALWAYS_ALLOW,
            mode = SessionPermissionMode.TRUSTED,
        )
        val coordinator = ChatToolApprovalCoordinator(host = fixture.host)
        var cards = 0

        val result = coordinator.requestToolApprovalForSession(
            sessionId = fixture.sessionId,
            toolName = BrowserAutomationTool.TOOL_TYPE,
            toolCallId = "call-type",
            argsPreview = """{"numberId":"1","text":"hello"}""",
            args = mapOf("numberId" to "1", "text" to "hello"),
        ) {
            cards++
            val card = fixture.host.pendingToolApprovalRecords.values.single()
            fixture.results.getValue(card.requestId).complete(ToolApprovalState.Denied("no"))
        }

        assertEquals("输入也必须弹审批卡", 1, cards)
        assertTrue("未获真人批准不可执行", result is ToolApprovalState.Denied)
    }

    @Test
    fun `session allow does not bypass click approval`() = runTest {
        val fixture = Fixture(
            scope = backgroundScope,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            initialPolicy = null,
            mode = SessionPermissionMode.TRUSTED,
        )
        every { fixture.host.sessionPermissionStore.isAllowedThisSession(fixture.sessionId, BrowserAutomationTool.TOOL_CLICK) } returns true
        val coordinator = ChatToolApprovalCoordinator(host = fixture.host)
        var cards = 0

        coordinator.requestToolApprovalForSession(
            sessionId = fixture.sessionId,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            toolCallId = "call-click-session",
            argsPreview = """{"numberId":"2"}""",
            args = mapOf("numberId" to "2"),
        ) {
            cards++
            val card = fixture.host.pendingToolApprovalRecords.values.single()
            fixture.results.getValue(card.requestId).complete(ToolApprovalState.Denied("no"))
        }

        assertEquals("本会话允许也不能跳过点击审批", 1, cards)
    }
}
