package io.zer0.muse.tools

import android.content.Context
import io.mockk.mockk
import io.zer0.muse.mcp.McpConnectionState
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.mcp.McpTool
import io.zer0.muse.mcp.McpToolName
import io.zer0.muse.ui.settings.McpToolAccessModel
import io.zer0.muse.ui.settings.isVisible
import io.zer0.muse.ui.settings.McpToolAssistantAccess
import io.zer0.muse.ui.settings.McpToolConnectionAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * H76：MCP 重连不复用旧授权。
 *
 * 同一连接上分「能连」「能发现」「允许本助手调用」；同名重连换了注册或解析器未就绪时，
 * 旧的本会话审批不得接手；只读资源查询不依赖调用许可。
 */
class McpReconnectApprovalTest {

    private val session = "fixture-session"
    private val serverId = "fixture-connector"
    private val toolName = "shared"
    private val mcpName = McpToolName.registeredName(serverId, toolName)

    private fun grant(registration: ToolRegistry.Registration, selectionRevision: Long = 1L) =
        ToolRegistry.SessionGrant(
            assistantId = "alpha",
            assistantCreatedAt = 100L,
            registration = registration,
            selectionRevision = selectionRevision,
        )

    @Test
    fun `mcp session approval is denied while grant resolver is unavailable`() {
        val store = SessionPermissionStore(mockk<Context>(relaxed = true))
        store.allowToolForSession(session, mcpName)

        assertFalse("解析器未就绪不能沿用旧审批", store.isAllowedThisSession(session, mcpName))
        assertTrue(store.allowedToolsThisSession(session).isEmpty())
    }

    @Test
    fun `same-name reconnect with new registration cannot inherit old approval`() {
        val first = mockk<ToolRegistry.Registration>()
        val reconnected = mockk<ToolRegistry.Registration>()
        val store = SessionPermissionStore(mockk<Context>(relaxed = true))
        var current = grant(first)
        store.resolveGrant = { _, _ -> current }
        store.allowToolForSession(session, mcpName)
        assertTrue(store.isAllowedThisSession(session, mcpName))

        // 同名重连后注册对象变化（即使服务器 id / 工具名相同）。
        current = grant(reconnected)
        assertFalse(store.isAllowedThisSession(session, mcpName))
        assertTrue(store.allowedToolsThisSession(session).isEmpty())
    }

    @Test
    fun `discovered tool stays connected when assistant is not allowed to call it`() {
        val server = McpServerConfig(id = serverId, name = "Connector", url = "https://example.test/mcp")
        val status = McpRegistry.ServerStatus(
            connection = McpConnectionState.CONNECTED,
            tools = listOf(McpTool(name = toolName)),
        )

        val connection = McpToolAccessModel.connection(server, status, toolName)
        assertEquals(McpToolConnectionAccess.Connected, connection)
        val access = McpToolAccessModel.assistant(
            connection = connection,
            assistantEnabled = true,
            serverId = serverId,
            mcpServerIds = setOf(serverId),
            configuredToolIds = emptySet(),
            policies = mapOf(mcpName to ToolApprovalPolicy.ALWAYS_DENY),
            registeredName = mcpName,
        )
        assertEquals(McpToolAssistantAccess.Denied, access)
        assertFalse(access.isVisible)
        // 能连、能发现与允许调用是三层；调用被拒不影响连接/发现（只读资源仍可查询）。
        assertEquals(McpToolConnectionAccess.Connected, connection)
    }
}
