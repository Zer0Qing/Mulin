package io.zer0.muse.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolDataPrivacyTest {

    @Test
    fun persistenceArgumentsRedactInputAndCredentialFields() {
        val safe = ToolDataPrivacy.safeArgumentsForPersistence(
            toolName = "browser_type",
            arguments = """{"selector":"#password","text":"super-secret","api_key":"sk-live-secret"}""",
        )

        assertFalse(safe.contains("super-secret"))
        assertFalse(safe.contains("sk-live-secret"))
        assertTrue(safe.contains("[REDACTED]"))
        assertTrue(safe.contains("#password"))
    }

    @Test
    fun persistenceResultsDoNotKeepClipboardOrGeneratedPassword() {
        val clipboard = ToolDataPrivacy.safeResultForPersistence(
            toolName = "clipboard_read",
            result = "clipboard content: bank-password-123",
        )
        val password = ToolDataPrivacy.safeResultForPersistence(
            toolName = "generate_password",
            result = "generated password: P@ssw0rd",
        )

        assertFalse(clipboard.contains("bank-password-123"))
        assertFalse(password.contains("P@ssw0rd"))
        assertTrue(clipboard.contains("omitted"))
        assertTrue(password.contains("omitted"))
    }

    @Test
    fun aggregatedPhoneContextIsNotRetainedInReceipts() {
        val safe = ToolDataPrivacy.safeResultForPersistence("phone_context", "private calendar and contact")
        assertFalse(safe.contains("private"))
        assertTrue(safe.contains("omitted"))
    }

    @Test
    fun persistenceKeepsTheCompleteNonSensitiveToolResult() {
        val result = "ordinary tool output ".repeat(1_000)

        assertEquals(result, ToolDataPrivacy.safeResultForPersistence("read_file", result))
    }

    @Test
    fun rawResultCredentialsAreMaskedBeforeExpansionAndCopy() {
        val source = """{"nested":{"refreshToken":"example\"value","pin":1234},"status":"ok"}
Authorization: Bearer sampleValue
Cookie: first=one; second=two
public line"""
        val safe = ToolDataPrivacy.safeResultForPersistence("read_file", source)
        assertEquals("""{"nested":{"refreshToken":"[REDACTED]","pin":"[REDACTED]"},"status":"ok"}
Authorization: [REDACTED]
Cookie: [REDACTED]
public line""", safe)
        assertEquals(safe, ToolDataPrivacy.redactText(safe))
    }

    @Test
    fun malformedArgumentPreviewIsNotCopiedVerbatim() {
        val preview = ToolDataPrivacy.safeArgumentsForPreview(
            toolName = "browser_type",
            arguments = "malformed super-secret-password",
        )

        assertFalse(preview.contains("super-secret-password"))
        assertTrue(preview.contains("malformed arguments"))
    }
}
