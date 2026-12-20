package io.zer0.muse.mcp

import io.zer0.common.AppJson
import io.zer0.muse.tools.ToolDataPrivacy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpLoginBoundaryTest {
    @Test
    fun encodedNestedStringsAndCredentialKeysAreProtected() {
        val cases = listOf(
            """{"note":"https:\/\/example.invalid\/connect?ticket=MARK"}""",
            """{"payload":"{\"access_token\":\"MARK\"}"}""",
            """{"rows":[{"authorization":"MARK"}]}""",
            """{"payload":{"access\u005ftoken":"MARK"}}""",
            """{"data":"{\"extra\":\"{\\\"cookie\\\":\\\"MARK\\\"}\"}"}""",
            """{"data":"[{"}""",
        )
        for (raw in cases) {
            val name = "mcp_demo__read"
            assertTrue(McpLoginPolicy.protectedArguments(name, raw))
            assertTrue(McpLoginPolicy.sensitiveResult(raw))
            assertFalse("MARK" in ToolDataPrivacy.safeArgumentsForPreview(name, raw))
            assertFalse("MARK" in ToolDataPrivacy.safeResultForPersistence(name, raw))
        }
        val deep = (1..18).fold("safe") { inner, _ -> JsonPrimitive(inner).toString() }
        assertTrue(McpLoginPolicy.sensitiveResult(deep))
    }

    @Test
    fun publicLinkAndStructuredNumericDataStillWork() {
        val name = "mcp_demo__read"
        val raw = """{"page":"https:\/\/example.invalid\/docs","nested":"{\"count\":123456}"}"""
        assertFalse(McpLoginPolicy.protectedArguments(name, raw))
        assertFalse(McpLoginPolicy.sensitiveResult(raw))
        val value = AppJson.parseToJsonElement(raw)
        val output = McpToolResultPresentation.formatToolResult(McpToolCallResult(structuredContent = value))
        assertTrue("123456" in output)
        assertTrue("https://example.invalid/docs" in ToolDataPrivacy.safeResultForPersistence(name, output))
    }

    @Test
    fun invalidBearerCannotRequestNewPermissions() {
        val cfg = McpServerConfig("demo", "Example")
        for (header in listOf(
            "Bearer scope=\"read",
            "Bearer scope=\"  \"",
            "Bearer scope=\"read\", scope=\"admin\"",
            "Bearer scope=\"read  write\"",
            "Bearer scope=\"write\",",
        )) {
            assertEquals(McpAccess.MANUAL, McpLoginPolicy.classify(cfg, 401, header))
            assertEquals(McpAccess.REFUSED, McpLoginPolicy.classify(cfg, 403, header))
        }
        assertNull(McpLoginPolicy.scopes("read\twrite"))
        assertEquals("", McpDynamicRegistration.scopeFromChallenge("Bearer scope=\"\""))
    }

    @Test
    fun missingLegacyScopeAndExplicitEmptyNeverInheritConfiguration() {
        val old = AppJson.decodeFromString(McpTokenInfo.serializer(), """{"accessToken":"fixture"}""")
        assertEquals("", old.scope)
        assertEquals("", old.grantId)
        val empty = old.copy(grantId = "confirmed")
        val saved = AppJson.encodeToString(McpTokenInfo.serializer(), empty)
        assertEquals(empty, AppJson.decodeFromString(McpTokenInfo.serializer(), saved))
        assertFalse(McpLoginPolicy.validLoginArguments(JsonObject(mapOf("code" to JsonPrimitive("MARK")))))
    }
}
