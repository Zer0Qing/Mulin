package io.zer0.muse.automation.ui

import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayInputDraftTest {
    @Test
    fun busySubmissionRejectsDuplicatesAndPreservesEditsEvenAfterReverting() {
        val draft = DisplayInputDraft()
        draft.edit("  ")
        assertFalse(draft.canSend)
        assertNull(draft.begin())
        draft.edit("first")
        val pending = requireNotNull(draft.begin())
        assertNull(draft.begin())
        draft.edit("second")
        draft.edit("first")
        draft.complete(pending, sent = true)
        assertEquals("first", draft.text)
        draft.complete(requireNotNull(draft.begin()), sent = true)
        assertEquals("", draft.text)
    }

    @Test
    fun invalidAndUnconfirmedInputRemainEditable() {
        val draft = DisplayInputDraft()
        draft.edit("a".repeat(501))
        assertNull(draft.begin())
        assertEquals(R.string.automation_guard_too_long, draft.error)
        draft.edit("a;b")
        assertNull(draft.begin())
        assertEquals(R.string.automation_guard_symbols, draft.error)
        draft.edit("valid")
        draft.complete(requireNotNull(draft.begin()), sent = false)
        assertEquals("valid", draft.text)
        assertEquals(R.string.automation_guard_input_failed, draft.error)
    }
}
