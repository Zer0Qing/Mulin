package io.zer0.muse.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackLogPreviewRedactionTest {

    @Test
    fun `preview removes keys and tokens before export`() {
        val log = "2026-12-15T00:00:00Z WARN [other] event=- error=Authorization: Bearer secret-token-12345 site=-\n" +
            "2026-12-15T00:00:01Z INFO [other] event=api_key=sk-abcdefghijk site=-\n"

        val preview = feedbackLogExportPreview(log)
        val joined = preview.chunks.joinToString("")

        assertFalse(joined.contains("secret-token-12345"))
        assertFalse(joined.contains("sk-abcdefghijk"))
        assertTrue(joined.contains("[redacted]"))
        assertTrue(preview.redactedFields.contains("authorization"))
        assertTrue(preview.redactedFields.contains("bearer"))
        assertTrue(preview.redactedFields.contains("credential"))
        assertTrue(preview.chunks.all { it.length <= FEEDBACK_LOG_CHUNK_CHARS })
    }

    @Test
    fun `clean log keeps fields and reports nothing redacted`() {
        val log = "Mulin debug log\nfields=timestamp,level,module,event,error,site\n2026-12-15T00:00:00Z INFO [other] event=- error=none site=-\n"

        val preview = feedbackLogExportPreview(log)

        assertEquals(emptyList<String>(), preview.redactedFields)
        assertEquals(log, preview.chunks.joinToString(""))
    }
}
