package io.zer0.muse.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McpApprovalIdentityConfigTest {

    private val base = McpServerConfig(
        id = "fixture",
        name = "Fixture",
        url = "https://example.test/mcp",
        headers = mapOf("X-Api-Key" to "first"),
    )

    @Test
    fun `same configuration has same identity`() {
        assertEquals(McpApprovalIdentity.of(base), McpApprovalIdentity.of(base.copy(name = "Renamed")))
    }

    @Test
    fun `url command headers auth and transport changes alter identity`() {
        val original = McpApprovalIdentity.of(base)
        assertNotEquals(original, McpApprovalIdentity.of(base.copy(url = "https://other.test/mcp")))
        assertNotEquals(original, McpApprovalIdentity.of(base.copy(headers = mapOf("X-Api-Key" to "second"))))
        assertNotEquals(original, McpApprovalIdentity.of(base.copy(authToken = "token-changed")))
        assertNotEquals(original, McpApprovalIdentity.of(base.copy(transportType = McpTransportType.SSE)))
        assertNotEquals(
            original,
            McpApprovalIdentity.of(base.copy(command = "npx -y server")),
        )
        assertNotEquals(
            original,
            McpApprovalIdentity.of(base.copy(oauthConfig = McpOAuthConfig(enabled = true, clientId = "c"))),
        )
    }

    @Test
    fun `forTool resolves only tools belonging to a configured server`() {
        val toolName = McpToolName.registeredName(base.id, "sync")
        assertEquals(McpApprovalIdentity.of(base), McpApprovalIdentity.forTool(toolName, listOf(base)))
        assertNull(McpApprovalIdentity.forTool(toolName, emptyList()))
        assertNull(McpApprovalIdentity.forTool("not_an_mcp_tool", listOf(base)))
    }
}
