package io.zer0.muse.tools

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalScopeWireTest {

    private class RecordingBridge : ToolApprovalBridge {
        var seenScope: ToolApprovalScope? = null

        override suspend fun requestToolApproval(
            toolName: String,
            toolCallId: String,
            argsPreview: String,
            args: Map<String, Any?>,
        ): ToolApprovalState = error("legacy request must not be used")

        override suspend fun requestToolApproval(
            toolName: String,
            toolCallId: String,
            argsPreview: String,
            args: Map<String, Any?>,
            scope: ToolApprovalScope,
        ): ToolApprovalState {
            seenScope = scope
            return ToolApprovalState.Approved()
        }

        override suspend fun isToolApprovalScopeCurrent(
            toolName: String,
            toolCallId: String,
            scope: ToolApprovalScope,
        ): Boolean = true
    }

    @Test
    fun `arguments hash matches parsed typed arguments`() {
        val json = """{"b":2,"a":"x"}"""
        val parsed = toolArgsToMap(parseToolArguments(json))

        assertEquals(
            ToolApprovalScopeFactory.argumentsHash(json),
            ToolApprovalScopeFactory.argumentsHash(parsed),
        )
    }

    @Test
    fun `unknown workspace version is not replaced with no resource`() = runTest {
        val args = mapOf("path" to "notes.txt")

        assertNull(
            ToolApprovalScopeFactory.resourceVersion(
                sessionId = "session-a",
                toolName = WorkspaceTool.NAME_WRITE,
                args = args,
                workspaceProvider = { null },
            ),
        )
        assertNull(
            ToolApprovalScopeFactory.create(
                assistantId = "assistant-a",
                sessionId = "session-a",
                toolName = WorkspaceTool.NAME_WRITE,
                args = args,
                resourceVersionResolver = { _, _, _ -> null },
            ),
        )
        assertEquals(
            ToolApprovalScope.NO_RESOURCE,
            ToolApprovalScopeFactory.resourceVersion(
                sessionId = "session-a",
                toolName = "notify",
                args = emptyMap(),
                workspaceProvider = { error("resource-free tool must not read a workspace") },
            ),
        )
    }

    @Test
    fun `scoped gate rejects changed arguments before calling the bridge`() = runTest {
        val bridge = RecordingBridge()
        val router = ToolApprovalRouter().also { it.delegate = bridge }
        val gate = ToolCallGate(
            approvalRouter = router,
            toolRegistry = mockk<ToolRegistry>(relaxed = true),
            toolConfigStore = mockk<ToolConfigStore>(relaxed = true),
        )
        val oldHash = ToolApprovalScopeFactory.argumentsHash("""{"value":"old"}""")
        val scope = ToolApprovalScope(
            assistantId = "assistant-a",
            sessionId = "session-a",
            argumentsHash = oldHash,
            resourceVersion = ToolApprovalScope.NO_RESOURCE,
            deviceId = ToolApprovalScope.NO_DEVICE,
            permissionRevision = ToolApprovalScope.LIVE_POLICY,
        )

        val outcome = gate.gateScoped(
            scope = scope,
            toolName = "notify",
            toolCallId = "call-1",
            argumentsJson = """{"value":"new"}""",
            subject = "测试",
        )

        assertFalse(outcome.allowed)
        assertNull(bridge.seenScope)
    }

    @Test
    fun `scoped gate validates resource-free binding and forwards the exact scope`() = runTest {
        val bridge = RecordingBridge()
        val router = ToolApprovalRouter().also { it.delegate = bridge }
        val gate = ToolCallGate(
            approvalRouter = router,
            toolRegistry = mockk<ToolRegistry>(relaxed = true),
            toolConfigStore = mockk<ToolConfigStore>(relaxed = true),
        )
        val argumentsJson = """{"value":"same"}"""
        val scope = ToolApprovalScope(
            assistantId = "assistant-a",
            sessionId = "session-a",
            argumentsHash = ToolApprovalScopeFactory.argumentsHash(argumentsJson),
            resourceVersion = ToolApprovalScope.NO_RESOURCE,
            deviceId = ToolApprovalScope.NO_DEVICE,
            permissionRevision = ToolApprovalScope.LIVE_POLICY,
        )

        val outcome = gate.gateScoped(scope, "notify", "call-1", argumentsJson, "测试")

        assertTrue(outcome.allowed)
        assertSame(scope, bridge.seenScope)
    }

    @Test
    fun `memory config write cannot bypass confirmation through trusted or explicit allow`() = runTest {
        val settings = mockk<SettingsRepository>()
        val config = mockk<ToolConfigStore>()
        val registry = mockk<ToolRegistry>()
        every { settings.defaultSessionPermissionModeFlow } returns flowOf(SessionPermissionMode.TRUSTED)
        coEvery { config.getConfiguredPolicy(MemoryConfigTool.NAME_SET) } returns ToolApprovalPolicy.ALWAYS_ALLOW
        every { registry.getToolRiskLevel(MemoryConfigTool.NAME_SET) } returns ToolRiskLevel.NORMAL
        val gate = ToolCallGate(
            approvalRouter = ToolApprovalRouter(),
            toolRegistry = registry,
            toolConfigStore = config,
            settings = settings,
        )

        assertFalse(gate.gate(MemoryConfigTool.NAME_SET, "call-1", "{}", "测试").allowed)
    }
}
