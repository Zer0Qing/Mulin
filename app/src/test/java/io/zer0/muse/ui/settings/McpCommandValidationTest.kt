package io.zer0.muse.ui.settings

import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 观察 07.10：stdio 命令语法错误到界面提示资源的映射。 */
class McpCommandValidationTest {

    @Test
    fun validCommandsHaveNoError() {
        assertNull(mcpCommandValidationRes("npx -y @modelcontextprotocol/server-filesystem ."))
        assertNull(mcpCommandValidationRes("node '/tmp/my dir/x.js' \"it's\""))
        assertNull(mcpCommandValidationRes("node C:\\Users\\me\\x.js"))
    }

    @Test
    fun syntaxErrorsMapToDedicatedMessages() {
        assertEquals(R.string.mcp_stdio_error_double_quote, mcpCommandValidationRes("npx -y \"some pkg"))
        assertEquals(R.string.mcp_stdio_error_single_quote, mcpCommandValidationRes("npx -y 'some pkg"))
        assertEquals(R.string.mcp_stdio_error_trailing_escape, mcpCommandValidationRes("npx -y \"pkg\\"))
        assertEquals(R.string.settings_mcp_stdio_command_required, mcpCommandValidationRes("'' --flag"))
        assertEquals(R.string.settings_mcp_stdio_command_required, mcpCommandValidationRes("   "))
    }
}
