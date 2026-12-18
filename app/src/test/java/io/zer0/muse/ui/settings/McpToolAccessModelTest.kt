package io.zer0.muse.ui.settings

import io.zer0.muse.tools.ToolExposurePolicy.ToolAccessLevel

import io.zer0.muse.mcp.McpConnectionState
import io.zer0.muse.mcp.McpRegistry
import io.zer0.muse.mcp.McpServerConfig
import io.zer0.muse.mcp.McpTool
import io.zer0.muse.mcp.McpToolName
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolSchemaRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolAccessModelTest {
    @Test
    fun sameToolNameOnTwoServersUsesDistinctRequestNames() {
        val nameA = McpToolName.registeredName("server-a", "sync")
        val nameB = McpToolName.registeredName("server-b", "sync")

        assertNotEquals(nameA, nameB)
        assertTrue(ToolSchemaRules.localSelected(nameA, ToolSchemaRules.Criteria(mcpServerIds = setOf("server-a"))))
        assertFalse(ToolSchemaRules.localSelected(nameA, ToolSchemaRules.Criteria(mcpServerIds = setOf("server-b"))))
        assertFalse(ToolSchemaRules.localSelected(nameB, ToolSchemaRules.Criteria(mcpServerIds = setOf("server-a"))))
    }

    @Test
    fun assistantVisibilityUsesBindingAndExactToolSelection() {
        val connected = McpToolConnectionAccess.Connected
        val name = McpToolName.registeredName("server-a", "sync")

        assertEquals(
            McpToolAssistantAccess.NotBound,
            access(connected, mcpServerIds = emptySet(), configuredToolIds = emptySet()),
        )
        assertEquals(
            McpToolAssistantAccess.VisibleDefault,
            access(connected, mcpServerIds = setOf("server-a"), configuredToolIds = emptySet()),
        )
        assertEquals(
            McpToolAssistantAccess.NotSelected,
            access(connected, mcpServerIds = setOf("server-a"), configuredToolIds = setOf("other_tool")),
        )
        assertEquals(
            McpToolAssistantAccess.VisibleSelected,
            access(connected, mcpServerIds = setOf("server-a"), configuredToolIds = setOf(name)),
        )
    }

    @Test
    fun assistantWithOnlyAnotherServersToolCannotSeeThisTool() {
        val connection = McpToolConnectionAccess.Connected
        val nameA = McpToolName.registeredName("server-a", "sync")

        val access = McpToolAccessModel.assistant(
            connection = connection,
            assistantEnabled = true,
            serverId = "server-b",
            mcpServerIds = setOf("server-b"),
            configuredToolIds = setOf(nameA),
            policies = emptyMap(),
            registeredName = McpToolName.registeredName("server-b", "sync"),
        )

        assertEquals(McpToolAssistantAccess.NotSelected, access)
    }

    @Test
    fun connectionAndPolicyGatesStayIndependent() {
        val server = McpServerConfig(id = "server-a", name = "A", url = "https://example.test/mcp")
        val tool = McpTool(name = "sync")
        val connectedStatus = McpRegistry.ServerStatus(
            connection = McpConnectionState.CONNECTED,
            tools = listOf(tool),
        )
        val name = McpToolName.registeredName(server.id, tool.name)

        assertEquals(
            McpToolConnectionAccess.Connected,
            McpToolAccessModel.connection(server, connectedStatus, tool.name),
        )
        assertEquals(
            McpToolConnectionAccess.Disabled,
            McpToolAccessModel.connection(server.copy(enabled = false), connectedStatus, tool.name),
        )
        assertEquals(
            McpToolConnectionAccess.ToolUnavailable,
            McpToolAccessModel.connection(server, connectedStatus.copy(tools = emptyList()), tool.name),
        )
        assertEquals(
            McpToolConnectionAccess.ToolUnavailable,
            McpToolAccessModel.connection(server, connectedStatus, tool.name, registered = false),
        )
        assertEquals(
            McpToolAssistantAccess.ConnectionRequired,
            McpToolAccessModel.assistant(
                connection = McpToolConnectionAccess.Disabled,
                assistantEnabled = true,
                serverId = server.id,
                mcpServerIds = setOf(server.id),
                configuredToolIds = emptySet(),
                policies = emptyMap(),
                registeredName = name,
            ),
        )
        assertEquals(
            McpToolAssistantAccess.AssistantDisabled,
            McpToolAccessModel.assistant(
                connection = McpToolConnectionAccess.Connected,
                assistantEnabled = false,
                serverId = server.id,
                mcpServerIds = setOf(server.id),
                configuredToolIds = emptySet(),
                policies = emptyMap(),
                registeredName = name,
            ),
        )
        assertEquals(
            McpToolAssistantAccess.PoliciesLoading,
            access(
                McpToolConnectionAccess.Connected,
                mcpServerIds = setOf(server.id),
                configuredToolIds = emptySet(),
                policies = null,
            ),
        )
        assertEquals(
            McpToolAssistantAccess.Denied,
            access(
                McpToolConnectionAccess.Connected,
                mcpServerIds = setOf(server.id),
                configuredToolIds = emptySet(),
                policies = mapOf(name to ToolApprovalPolicy.ALWAYS_DENY),
            ),
        )
        assertEquals(
            McpToolAssistantAccess.PoliciesUnreadable,
            access(
                McpToolConnectionAccess.Connected,
                mcpServerIds = setOf(server.id),
                configuredToolIds = emptySet(),
                policies = mapOf(
                    ToolConfigStore.UNREADABLE to ToolApprovalPolicy.ALWAYS_DENY,
                ),
            ),
        )
    }

    @Test
    fun capabilityMapsActualAccessToFourLevels() {
        val visible = McpToolAssistantAccess.VisibleDefault
        assertEquals(ToolAccessLevel.UNAVAILABLE, McpToolAccessModel.capability(McpToolAssistantAccess.NotBound, null))
        assertEquals(ToolAccessLevel.UNAVAILABLE, McpToolAccessModel.capability(McpToolAssistantAccess.Denied, ToolApprovalPolicy.ALWAYS_ALLOW))
        assertEquals(ToolAccessLevel.UNAVAILABLE, McpToolAccessModel.capability(visible, ToolApprovalPolicy.ALWAYS_DENY))
        assertEquals(ToolAccessLevel.NEEDS_CONFIRMATION, McpToolAccessModel.capability(visible, ToolApprovalPolicy.ASK_EVERY_TIME))
        assertEquals(ToolAccessLevel.NEEDS_CONFIRMATION, McpToolAccessModel.capability(visible, ToolApprovalPolicy.AUTO_REVIEW))
        assertEquals(ToolAccessLevel.NEEDS_CONFIRMATION, McpToolAccessModel.capability(visible, null))
        assertEquals(ToolAccessLevel.ON_DEMAND, McpToolAccessModel.capability(visible, ToolApprovalPolicy.ALWAYS_ALLOW, onDemand = true, loaded = false))
        assertEquals(ToolAccessLevel.DIRECT, McpToolAccessModel.capability(visible, ToolApprovalPolicy.ALWAYS_ALLOW, onDemand = true, loaded = true))
        assertEquals(ToolAccessLevel.DIRECT, McpToolAccessModel.capability(visible, ToolApprovalPolicy.ALWAYS_ALLOW))
    }

    @Test
    fun repairKeepsDefaultScopeAndAddsOnlyTheSelectedToolToCustomScope() {
        val name = McpToolName.registeredName("server-a", "sync")

        assertTrue(McpToolAccessModel.repairedToolIds(emptyList(), name).isEmpty())
        assertEquals(setOf("other_tool", name), McpToolAccessModel.repairedToolIds(listOf("other_tool"), name))
    }

    private fun access(
        connection: McpToolConnectionAccess,
        mcpServerIds: Set<String>,
        configuredToolIds: Set<String>,
        policies: Map<String, ToolApprovalPolicy>? = emptyMap(),
    ): McpToolAssistantAccess = McpToolAccessModel.assistant(
        connection = connection,
        assistantEnabled = true,
        serverId = "server-a",
        mcpServerIds = mcpServerIds,
        configuredToolIds = configuredToolIds,
        policies = policies,
        registeredName = McpToolName.registeredName("server-a", "sync"),
    )
}
