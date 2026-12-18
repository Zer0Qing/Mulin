package io.zer0.muse.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class McpEndpointValidationTest {
    @Test
    fun validatesKnownEndpointSyntaxWithoutRequiringDnsOrConnection() {
        assertEquals("server.example.invalid", parseMcpRemoteAddress("https://server.example.invalid/mcp")?.host)
        listOf(
            "server.example.invalid",
            "ftp://server.example.invalid",
            "https://server.example.invalid:70000",
            "https://server.example.invalid#fragment",
            "https://user@server.example.invalid",
        ).forEach {
            assertNull(parseMcpRemoteAddress(it))
        }
    }
}
