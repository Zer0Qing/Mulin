package io.zer0.muse.tools

import io.zer0.common.AppJson
import io.zer0.common.PiiEngine
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDataPrivacyStructureTest {
    @Test
    fun browserPersistenceKeepsPublicSelectorsAlongsideRedactedFields() {
        val raw = """{"selector":"#password","text":"fixture-input","api_key":"fixture-key","nested":{"selector":"#password-reset"}}"""
        val once = ToolDataPrivacy.safeArgumentsForPersistence("browser_type", raw)
        val parsed = AppJson.parseToJsonElement(once).jsonObject
        assertEquals("#password", parsed.getValue("selector").jsonPrimitive.content)
        assertEquals("#password-reset", parsed.getValue("nested").jsonObject.getValue("selector").jsonPrimitive.content)
        assertEquals("[REDACTED]", parsed.getValue("text").jsonPrimitive.content)
        assertEquals("[REDACTED]", parsed.getValue("api_key").jsonPrimitive.content)
        assertEquals(once, ToolDataPrivacy.safeArgumentsForPersistence("browser_type", once))
    }

    @Test
    fun persistedResultsAndLogsKeepNestedKeysAndEscapedUrlContext() {
        val raw = """{"nested":[{"refreshToken":"fixture\"credential","next":"https://example.invalid/page?refreshToken=fixture%2Fvalue&view=list"}],"passwordSelector":"#password-reset","tokenCount":12}"""
        for ((sink, marker) in listOf(
            ToolDataPrivacy::redactText to "[REDACTED]",
            PiiEngine::scrubForLogs to "[已脱敏]",
        )) {
            val once = sink(raw)
            assertFalse(once.contains("fixture"))
            val parsed = AppJson.parseToJsonElement(once).jsonObject
            val nested = parsed.getValue("nested").jsonArray.single().jsonObject
            assertEquals(marker, nested.getValue("refreshToken").jsonPrimitive.content)
            assertEquals(
                "https://example.invalid/page?refreshToken=$marker&view=list",
                nested.getValue("next").jsonPrimitive.content,
            )
            assertEquals("#password-reset", parsed.getValue("passwordSelector").jsonPrimitive.content)
            assertEquals("12", parsed.getValue("tokenCount").jsonPrimitive.content)
            assertEquals(once, sink(once))
        }
    }

    @Test
    fun escapedCredentialArgumentStillRejectsMcpLogin() {
        val raw = """{"server_id":"fixture","next":"https://example.invalid/page?refreshToken=fixture%2Fvalue"}"""
        assertTrue(ToolDataPrivacy.rejectsArguments("mcp_login", raw))
        assertEquals("[REDACTED]", ToolDataPrivacy.safeArgumentsForPersistence("mcp_login", raw))
        assertFalse(ToolDataPrivacy.rejectsArguments("mcp_login", """{"server_id":"fixture"}"""))
    }
}
