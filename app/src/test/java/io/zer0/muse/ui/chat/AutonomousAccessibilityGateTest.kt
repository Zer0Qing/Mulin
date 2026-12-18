package io.zer0.muse.ui.chat

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.automation.core.AutomationAction
import io.zer0.muse.automation.core.AutonomousAccessibilityGrant
import io.zer0.muse.automation.core.AutonomousAccessibilityRuntimeSnapshot
import io.zer0.muse.automation.core.AutonomousAccessibilityTaskScope
import io.zer0.muse.automation.core.AutonomousAccessibilityWindow
import io.zer0.muse.automation.core.PersistentAutonomousAccessibilityRuntime
import io.zer0.muse.tools.SessionPermissionMode
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolPermissionResolver
import io.zer0.muse.tools.ToolRiskLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AutonomousAccessibilityGateTest {
    @Before
    fun installMainDispatcher() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun restoreMainDispatcher() = Dispatchers.resetMain()

    private val task = "打开 com.xingin.xhs 浏览小红书"
    private val session = "s1"
    private val packageName = "com.xingin.xhs"
    private val nowMinute = 15 * 60
    private val today = "2026-11-03"
    private val grant =
        AutonomousAccessibilityGrant(
            sessionId = session,
            packageName = packageName,
            taskFingerprint = AutonomousAccessibilityTaskScope.fingerprint(task),
            confirmedAtMillis = 1,
        )
    private val snapshot =
        AutonomousAccessibilityRuntimeSnapshot(
            window = AutonomousAccessibilityWindow(
                enabled = true,
                startMinuteOfDay = 14 * 60,
                endMinuteOfDay = 17 * 60,
                allowedPackages = setOf(packageName),
                allowedActions = setOf(AutomationAction.READ_SCREEN, AutomationAction.SCROLL),
                maxRunsPerDay = 3,
            ),
            grant = grant,
            currentPackage = packageName,
            minuteOfDay = nowMinute,
            dateKey = today,
            runCountToday = 0,
            latestUserMessage = task,
        )

    @Test
    fun matchingTaskCanPromoteSwipeButNeverInputOrExplicitAsk() = kotlinx.coroutines.test.runTest {
        val host = mockk<ChatToolApprovalHostBridge>(relaxed = true)
        val config = mockk<io.zer0.muse.tools.ToolConfigStore>()
        val runtime = mockk<PersistentAutonomousAccessibilityRuntime>()
        val state = ChatStateStore()
        state.state.value = state.state.value.copy(currentSessionId = session)
        every { host.settings.defaultSessionPermissionModeFlow } returns kotlinx.coroutines.flow.flowOf(
            state.state.value.sessionPermissionMode,
        )
        val results = mutableMapOf<String, kotlinx.coroutines.CompletableDeferred<ToolApprovalState>>()
        var policy: ToolApprovalPolicy? = null
        var facts = snapshot.copy(window = snapshot.window.copy(allowedActions = AutomationAction.entries.toSet()))
        every { host.stateStore } returns state
        every { host.coroutineScope } returns backgroundScope
        every { host.currentSessionIdForApproval() } returns session
        every { host.appInForeground } returns true
        every { host.appContext.getSystemService(android.app.NotificationManager::class.java) } returns null
        every { host.toolApprovalResults } returns results
        every { host.toolApprovalSessions } returns mutableMapOf()
        every { host.pendingToolApprovalRecords } returns mutableMapOf()
        every { host.toolConfigStore } returns config
        every { host.autonomousAccessibilityRuntime } returns runtime
        every { host.sessionManager.runtime(session) } returns null
        coEvery { host.sessionRepository.getSessionById(session) } returns
            io.zer0.muse.data.session.SessionEntity(session, "test", 1L, 1L, assistantId = "default")
        coEvery { host.sessionPermissionStore.getMode(session, any()) } returns state.state.value.sessionPermissionMode
        every { host.toolRegistry.getToolRiskLevel(any()) } returns ToolRiskLevel.HIGH
        every { host.sessionPermissionStore.isAllowedThisSession(any(), any()) } returns false
        coEvery { host.toolRegistry.screenAutomationBlock(any()) } returns null
        coEvery { config.getConfiguredPolicy(any()) } coAnswers { policy }
        coEvery { runtime.snapshot(session) } coAnswers { facts }
        val coordinator = ChatToolApprovalCoordinator(host)
        var cards = 0
        suspend fun request(tool: String): ToolApprovalState =
            coordinator.requestToolApprovalForSession(session, tool, tool, "{}", emptyMap(), allowAutonomous = true) {
                cards++
                val card = host.pendingToolApprovalRecords.values.single { it.toolCallId == tool }
                results.getValue(card.requestId).complete(ToolApprovalState.Denied("reject"))
            }
        val allowed = request("screen_swipe") as? ToolApprovalState.Approved
        val authorization = requireNotNull(allowed?.autonomousAccessibility)
        org.junit.Assert.assertTrue(authorization.isCurrent())
        assertEquals(0, cards)
        org.junit.Assert.assertTrue(request("screen_input") is ToolApprovalState.Denied)
        assertEquals(1, cards)
        policy = ToolApprovalPolicy.ASK_EVERY_TIME
        org.junit.Assert.assertFalse(authorization.isCurrent())
        org.junit.Assert.assertTrue(request("screen_swipe") is ToolApprovalState.Denied)
        assertEquals(2, cards)
        policy = ToolApprovalPolicy.ALWAYS_DENY
        org.junit.Assert.assertTrue(request("screen_swipe") is ToolApprovalState.Denied)
        assertEquals(2, cards)
        policy = null
        facts = facts.copy(grant = null)
        org.junit.Assert.assertTrue(request("screen_swipe") is ToolApprovalState.Denied)
        assertEquals(3, cards)
    }

    @Test
    fun explicitPolicyOverridesEvenAMatchingTask() {
        for (mode in listOf(SessionPermissionMode.ASK, SessionPermissionMode.TRUSTED)) {
            for (policy in listOf(ToolApprovalPolicy.ASK_EVERY_TIME, ToolApprovalPolicy.ALWAYS_DENY)) {
                val resolved = ToolPermissionResolver.resolve("screen_swipe", ToolRiskLevel.HIGH, mode, policy)
                if (policy == ToolApprovalPolicy.ASK_EVERY_TIME) {
                    assertSame(ToolApprovalState.Pending, resolved)
                } else {
                    org.junit.Assert.assertTrue(resolved is ToolApprovalState.Denied)
                }
                org.junit.Assert.assertFalse(AutonomousAccessibilityGate.canPromote(policy))
            }
        }
        org.junit.Assert.assertTrue(AutonomousAccessibilityGate.canPromote(null))
    }

    @Test
    fun `complete task grant and runtime state upgrade pending screen tool`() = kotlinx.coroutines.runBlocking {
        val result =
            AutonomousAccessibilityGate.resolve(
                sessionId = session,
                toolName = "screen_swipe",
                pending = io.zer0.muse.tools.ToolApprovalState.Pending,
                snapshot = snapshot,
            )

        assertEquals(io.zer0.muse.tools.ToolApprovalState.Auto, result.approval)
    }

    @Test
    fun `wrong session package or message fingerprint leaves the card pending`() = kotlinx.coroutines.runBlocking {
        val wrongSession =
            AutonomousAccessibilityGate.resolve(
                "other",
                "screen_swipe",
                io.zer0.muse.tools.ToolApprovalState.Pending,
                snapshot,
            )
        val wrongPackage =
            AutonomousAccessibilityGate.resolve(
                session,
                "screen_swipe",
                io.zer0.muse.tools.ToolApprovalState.Pending,
                snapshot.copy(currentPackage = "com.example.other"),
            )
        val wrongTask =
            AutonomousAccessibilityGate.resolve(
                session,
                "screen_swipe",
                io.zer0.muse.tools.ToolApprovalState.Pending,
                snapshot.copy(latestUserMessage = "删除 com.xingin.xhs 小红书"),
            )

        assertSame(io.zer0.muse.tools.ToolApprovalState.Pending, wrongSession.approval)
        assertSame(io.zer0.muse.tools.ToolApprovalState.Pending, wrongPackage.approval)
        assertSame(io.zer0.muse.tools.ToolApprovalState.Pending, wrongTask.approval)
    }

    @Test
    fun `missing grant cannot widen a plan setting into silence`() = kotlinx.coroutines.runBlocking {
        val result =
            AutonomousAccessibilityGate.resolve(
                session,
                "screen_swipe",
                io.zer0.muse.tools.ToolApprovalState.Pending,
                snapshot.copy(grant = null),
            )

        assertSame(io.zer0.muse.tools.ToolApprovalState.Pending, result.approval)
    }

    @Test
    fun `existing deny and non-screen tools are never widened`() = kotlinx.coroutines.runBlocking {
        val deny = io.zer0.muse.tools.ToolApprovalState.Denied("user disabled")
        val denied =
            AutonomousAccessibilityGate.resolve(session, "screen_swipe", deny, snapshot)
        val nonScreen =
            AutonomousAccessibilityGate.resolve(
                session,
                "web_search",
                io.zer0.muse.tools.ToolApprovalState.Pending,
                snapshot,
            )

        assertSame(deny, denied.approval)
        assertSame(io.zer0.muse.tools.ToolApprovalState.Pending, nonScreen.approval)
    }

    @Test
    fun `a click grant never extends to multi-step agent or workflow tools`() {
        val clickable = snapshot.copy(window = snapshot.window.copy(allowedActions = setOf(AutomationAction.CLICK)))
        val pending = io.zer0.muse.tools.ToolApprovalState.Pending
        assertSame(
            io.zer0.muse.tools.ToolApprovalState.Auto,
            AutonomousAccessibilityGate.resolve(session, "screen_tap", pending, clickable).approval,
        )
        for (name in listOf("ui_agent", "automation_workflow")) {
            assertSame(pending, AutonomousAccessibilityGate.resolve(session, name, pending, clickable).approval)
        }
    }
}
