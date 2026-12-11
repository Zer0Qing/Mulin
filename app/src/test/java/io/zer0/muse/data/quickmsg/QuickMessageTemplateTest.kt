package io.zer0.muse.data.quickmsg

import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickMessageTemplateTest {
    private val repository = QuickMessageRepository(mockk())

    @Test
    fun spacedInputVariableWrapsTheDraftOnce() {
        assertEquals("Translate: existing draft", repository.insertInDraft("Translate: {{ input }}", "existing draft", ""))
    }

    @Test
    fun clipboardIsRequestedOnlyForTheSupportedVariable() {
        assertFalse(quickMessageUsesClipboard("A fixed message"))
        assertFalse(quickMessageUsesClipboard("{{ clipboard_history }}"))
        assertTrue(quickMessageUsesClipboard("Summarize {{ clipboard }}"))
        assertEquals("Draft", repository.insertInDraft("{{ clipboard }}", "Draft", ""))
    }

    @Test
    fun insertedTextIsRenderedInOnePass() {
        assertEquals("Read {{clipboard}}", repository.insertInDraft("Read {{input}}", "{{clipboard}}", "private"))
        assertEquals("Draft\n\nReminder", repository.insertInDraft("Reminder", "Draft", ""))
    }
}
