package io.zer0.muse.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McpConfigImportTest {
    @Test
    fun mixedBatchPreservesExplicitDisabledFlagsAndDefault() {
        val servers = checkNotNull(
            McpConfigImport.parse(
                """{"mcpServers":{
                "local":{"command":"node","enabled":false},
                "remote":{"url":"https://example.test/mcp","disabled":true},
                "active":{"command":"node","enabled":true,"disabled":false},
                "default":{"url":"https://example.test/mcp"}
            }}""",
            ),
        )
        assertEquals(listOf(false, false, true, true), servers.map { it.enabled })
        assertEquals(listOf("active", "default"), servers.filter { it.isConnectable() }.map { it.name })
    }

    @Test
    fun malformedOrContradictoryFlagsRejectTheWholeBatch() {
        listOf(""""enabled":true,"disabled":true""", """"disabled":"true"""", """"enabled":null""", """"enabled":0""")
            .forEach { flag ->
                assertNull(McpConfigImport.parse("""{"mcpServers":{"one":{"command":"node"},"two":{"command":"node",$flag}}}"""))
            }
    }

    @Test
    fun `imports a collection without starting servers and keeps native command arguments`() {
        val input = """
            {"mcpServers":{
              "Remote":{"url":"https://example.com/mcp","type":"streamable-http","headers":{"X-Custom":"value"}},
              "Local":{"command":"npx","args":["two words","","a\"b"],"env":{"SAMPLE":"test"}}
            }}
        """.trimIndent()
        val ids = listOf("remote", "local").iterator()
        val configs = checkNotNull(McpConfigImport.parse(input, ids::next))
        val remote = configs[0]
        val local = configs[1]

        assertEquals(McpTransportType.STREAMABLE_HTTP, remote.transportType)
        assertEquals(mapOf("X-Custom" to "value"), remote.headers)
        assertEquals(McpTransportType.STDIO, local.transportType)
        assertEquals(listOf("npx", "two words", "", "a\"b"), McpStdioCommand.tokenize(local.command))
        assertEquals(mapOf("SAMPLE" to "test"), local.environment)
    }

    @Test
    fun `rejects ambiguous addresses invalid environment names and malformed config`() {
        assertNull(McpConfigImport.parse("""{"url":"ftp://example.com/mcp"}"""))
        assertNull(McpConfigImport.parse("""{"url":"https://user:pass@example.com/mcp"}"""))
        assertNull(McpConfigImport.parse("""{"command":"node","env":{"BAD NAME":"value"}}"""))
        assertNull(McpConfigImport.parse("""{"mcpServers":[]}"""))
    }
}
