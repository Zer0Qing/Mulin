package io.zer0.muse.widget

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WidgetChatPrivacyTest {
    private val preview = WidgetChatConfig("assistant-a", WidgetChatPreviewMode.RECENT_REPLY)
    private val reply = WidgetChatReplyTarget("session-a", "reply-a")

    @Test
    fun onlyExplicitPreviewPreferenceEnablesContent() {
        listOf(null, "", "preview", "true", "name_only").forEach { stored ->
            assertEquals(WidgetChatPreviewMode.NAME_ONLY, WidgetChatPreviewMode.fromPreference(stored))
        }
        assertEquals(WidgetChatPreviewMode.RECENT_REPLY, WidgetChatPreviewMode.fromPreference("recent_reply"))
    }

    @Test
    fun matchingVisibleReplyOpensOriginalSession() = runBlocking {
        val result = resolveWidgetChatTarget(preview, preview.assistantId, reply) { it == reply }
        assertEquals(WidgetChatClickTarget(preview.assistantId, reply), result)
    }

    @Test
    fun staleReplyAndMissingReplyOpenOnlyTheSameAssistantsList() = runBlocking {
        val expected = WidgetChatClickTarget(preview.assistantId, null)
        assertEquals(expected, resolveWidgetChatTarget(preview, preview.assistantId, reply) { false })
        assertEquals(expected, resolveWidgetChatTarget(preview, preview.assistantId, null) { error("No reply to verify") })
    }

    @Test
    fun nameOnlyIgnoresReplyInCachedClick() = runBlocking {
        val nameOnly = preview.copy(mode = WidgetChatPreviewMode.NAME_ONLY)
        val result = resolveWidgetChatTarget(nameOnly, nameOnly.assistantId, reply) { error("Private mode cannot read replies") }
        assertEquals(WidgetChatClickTarget(nameOnly.assistantId, null), result)
    }

    @Test
    fun replacedOrUnknownAssistantNeverOpensAnyIdentity() = runBlocking {
        listOf("assistant-b", null).forEach { clicked ->
            assertNull(resolveWidgetChatTarget(preview, clicked, reply) { error("Mismatched identity cannot read replies") })
        }
    }
}
