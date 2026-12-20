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
 * Browser click/type follow the unified permission mode:
 * - Under ASK (default), browser_click / browser_type still require approval and deny when rejected.
 * - Under TRUSTED (完全放权), they auto-approve without popping a card unless explicitly overridden.
 * - Explicit ASK_EVERY_TIME / ALWAYS_DENY still take precedence under TRUSTED.
 * - Under ASK, session-allow or ALWAYS_ALLOW avoids repeated popups.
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
            coEvery { host.sessionPermissionStore.getMode(any(), any()) } returns mode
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
    fun `browser click auto approves under trusted without explicit override`() = runTest {
        val fixture = Fixture(
            scope = backgroundScope,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            initialPolicy = null,
            mode = SessionPermissionMode.TRUSTED,
        )
        val coordinator = ChatToolApprovalCoordinator(host = fixture.host)
        var cards = 0

        val result = coordinator.requestToolApprovalForSession(
            sessionId = fixture.sessionId,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            toolCallId = "call-click-trusted",
            argsPreview = """{"numberId":"1"}""",
            args = mapOf("numberId" to "1"),
        ) {
            cards++
        }

        assertEquals("TRUSTED 完全放权下不应弹审批卡", 0, cards)
        assertEquals(ToolApprovalState.Auto, result)
    }

    @Test
    fun `browser type auto approves under trusted without explicit override`() = runTest {
        val fixture = Fixture(
            scope = backgroundScope,
            toolName = BrowserAutomationTool.TOOL_TYPE,
            initialPolicy = null,
            mode = SessionPermissionMode.TRUSTED,
        )
        val coordinator = ChatToolApprovalCoordinator(host = fixture.host)
        var cards = 0

        val result = coordinator.requestToolApprovalForSession(
            sessionId = fixture.sessionId,
            toolName = BrowserAutomationTool.TOOL_TYPE,
            toolCallId = "call-type-trusted",
            argsPreview = """{"numberId":"1","text":"hello"}""",
            args = mapOf("numberId" to "1", "text" to "hello"),
        ) {
            cards++
        }

        assertEquals("TRUSTED 完全放权下不应弹审批卡", 0, cards)
        assertEquals(ToolApprovalState.Auto, result)
    }

    @Test
    fun `browser click and type still prompt under ask mode and deny when rejected`() = runTest {
        for (toolName in listOf(BrowserAutomationTool.TOOL_CLICK, BrowserAutomationTool.TOOL_TYPE)) {
            val fixture = Fixture(
                scope = backgroundScope,
                toolName = toolName,
                initialPolicy = null,
                mode = SessionPermissionMode.ASK,
            )
            val coordinator = ChatToolApprovalCoordinator(host = fixture.host)
            var cards = 0

            val result = coordinator.requestToolApprovalForSession(
                sessionId = fixture.sessionId,
                toolName = toolName,
                toolCallId = "call-ask-$toolName",
                argsPreview = """{"numberId":"1"}""",
                args = mapOf("numberId" to "1"),
            ) {
                cards++
                val card = fixture.host.pendingToolApprovalRecords.values.single()
                fixture.results.getValue(card.requestId).complete(ToolApprovalState.Denied("no"))
            }

            assertEquals("ASK 模式下 $toolName 必须弹审批卡", 1, cards)
            assertTrue("未获批准不可执行", result is ToolApprovalState.Denied)
        }
    }

    @Test
    fun `explicit ask every time and always deny still apply under trusted`() = runTest {
        val askFixture = Fixture(
            scope = backgroundScope,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            initialPolicy = ToolApprovalPolicy.ASK_EVERY_TIME,
            mode = SessionPermissionMode.TRUSTED,
        )
        val askCoordinator = ChatToolApprovalCoordinator(host = askFixture.host)
        var askCards = 0
        val askResult = askCoordinator.requestToolApprovalForSession(
            sessionId = askFixture.sessionId,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            toolCallId = "call-click-ask-override",
            argsPreview = """{"numberId":"1"}""",
            args = mapOf("numberId" to "1"),
        ) {
            askCards++
            val card = askFixture.host.pendingToolApprovalRecords.values.single()
            askFixture.results.getValue(card.requestId).complete(ToolApprovalState.Approved())
        }
        assertEquals("显式 ASK_EVERY_TIME 仍应弹卡", 1, askCards)
        assertTrue(askResult is ToolApprovalState.Approved)

        val denyFixture = Fixture(
            scope = backgroundScope,
            toolName = BrowserAutomationTool.TOOL_TYPE,
            initialPolicy = ToolApprovalPolicy.ALWAYS_DENY,
            mode = SessionPermissionMode.TRUSTED,
        )
        val denyCoordinator = ChatToolApprovalCoordinator(host = denyFixture.host)
        var denyCards = 0
        val denyResult = denyCoordinator.requestToolApprovalForSession(
            sessionId = denyFixture.sessionId,
            toolName = BrowserAutomationTool.TOOL_TYPE,
            toolCallId = "call-type-deny-override",
            argsPreview = """{"numberId":"1","text":"x"}""",
            args = mapOf("numberId" to "1", "text" to "x"),
        ) {
            denyCards++
        }
        assertEquals("显式 ALWAYS_DENY 不应弹卡", 0, denyCards)
        assertTrue(denyResult is ToolApprovalState.Denied)
    }

    @Test
    fun `session allow and always allow skip repeated click popups under ask`() = runTest {
        val sessionFixture = Fixture(
            scope = backgroundScope,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            initialPolicy = null,
            mode = SessionPermissionMode.ASK,
        )
        every { sessionFixture.host.sessionPermissionStore.isAllowedThisSession(sessionFixture.sessionId, BrowserAutomationTool.TOOL_CLICK) } returns true
        var sessionCards = 0
        val sessionResult = ChatToolApprovalCoordinator(host = sessionFixture.host).requestToolApprovalForSession(
            sessionId = sessionFixture.sessionId,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            toolCallId = "call-click-session",
            argsPreview = """{"numberId":"2"}""",
            args = mapOf("numberId" to "2"),
        ) {
            sessionCards++
        }
        assertEquals("本会话允许不应重复弹点击审批", 0, sessionCards)
        assertEquals(ToolApprovalState.Auto, sessionResult)

        val alwaysFixture = Fixture(
            scope = backgroundScope,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            initialPolicy = ToolApprovalPolicy.ALWAYS_ALLOW,
            mode = SessionPermissionMode.ASK,
        )
        var alwaysCards = 0
        val alwaysResult = ChatToolApprovalCoordinator(host = alwaysFixture.host).requestToolApprovalForSession(
            sessionId = alwaysFixture.sessionId,
            toolName = BrowserAutomationTool.TOOL_CLICK,
            toolCallId = "call-click-always",
            argsPreview = """{"numberId":"2"}""",
            args = mapOf("numberId" to "2"),
        ) {
            alwaysCards++
        }
        assertEquals("始终允许不应重复弹点击审批", 0, alwaysCards)
        assertEquals(ToolApprovalState.Auto, alwaysResult)
    }
}
