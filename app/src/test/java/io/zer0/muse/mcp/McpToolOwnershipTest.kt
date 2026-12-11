package io.zer0.muse.mcp

import android.content.Context
import io.mockk.mockk
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import io.zer0.muse.tools.ToolSchemaRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolOwnershipTest {
    @Test
    fun `ambiguous legacy pair gets distinct aliases and unregister uses exact owner`() {
        val first = McpToolName.registeredName("alpha", "beta__read")
        val second = McpToolName.registeredName("alpha__beta", "read")
        assertNotEquals(first, second)
        assertEquals(64, first.length)
        assertEquals(64, second.length)
        assertEquals("mcp_alpha__read", McpToolName.registeredName("alpha", "read"))
        val criteria = ToolSchemaRules.Criteria(mcpServerIds = setOf("alpha"))
        assertTrue(ToolSchemaRules.localSelected(first, criteria))
        assertFalse(ToolSchemaRules.localSelected(second, criteria))

        val registry = ToolRegistry(mockk<Context>())
        fun definition(name: String, server: String, remote: String) = ToolRegistry.ToolDef(
            name = name,
            description = remote,
            parameters = emptyMap(),
            required = emptySet(),
            riskLevel = ToolRiskLevel.NORMAL,
            mcpOrigin = ToolRegistry.McpToolOrigin(server, remote, ""),
        )
        assertTrue(registry.registerJson(definition(first, "alpha", "beta__read")) { "first" })
        assertTrue(registry.registerJson(definition(second, "alpha__beta", "read")) { "second" })
        assertFalse(registry.registerJson(definition(second, "alpha", "another")) { "must not overwrite" })
        registry.unregisterMcpTools("alpha")
        assertEquals(null, registry.findCatalogTool(first))
        assertEquals("alpha__beta", registry.findCatalogTool(second)?.mcpOrigin?.serverId)
    }
}
