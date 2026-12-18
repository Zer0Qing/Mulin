package io.zer0.muse.ui.settings

import io.zer0.muse.mcp.McpServerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpHeaderDraft107Test {
    @Test
    fun savedValuesStayOutOfTheEditorAndSurviveAnUnrelatedEdit() {
        val saved = mapOf("Authorization" to "Bearer test-value")
        val draft = McpDraftCredentials.from(McpServerConfig(id = "fixture", name = "Fixture", headers = saved))

        assertEquals(McpHeaderAction.KEEP, draft.headerAction)
        assertTrue(draft.headersText.isEmpty())
        assertEquals(saved, resolveMcpDraftHeaders(saved, draft.headerAction, draft.headersText))
        assertEquals(emptyMap<String, String>(), resolveMcpDraftHeaders(emptyMap(), draft.headerAction, draft.headersText))
    }

    @Test
    fun replacingRequiresNewHeadersAndRemovingIsExplicit() {
        val saved = mapOf("Authorization" to "Bearer old-value", "X-Key" to "old-test-value")

        assertNull(resolveMcpDraftHeaders(saved, McpHeaderAction.REPLACE, ""))
        assertEquals(
            mapOf("X-Key" to "new-test-value"),
            resolveMcpDraftHeaders(saved, McpHeaderAction.REPLACE, "X-Key: new-test-value"),
        )
        assertEquals(emptyMap<String, String>(), resolveMcpDraftHeaders(saved, McpHeaderAction.REMOVE, ""))
    }
}
