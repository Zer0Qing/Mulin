package io.zer0.muse.live

import io.zer0.muse.quicktask.QuickTaskInboxMaterial
import io.zer0.muse.quicktask.QuickTaskLibrary
import org.junit.Assert.assertEquals
import org.junit.Test

class CallMaterialRecoveryTest {
    private val item = QuickTaskInboxMaterial("id", "hello", 1L, false, chatSessionId = "session")
    private val library = QuickTaskLibrary(materials = List(8) { item.copy(id = "new-$it") } + item)

    @Test
    fun permissionReturnWaitsForSelectionAndChecksBeyondPreview() {
        assertEquals(CallMaterial.Loading, resolveCallMaterial(null, "id"))
        assertEquals(CallMaterial.Ready("hello"), resolveCallMaterial(library, "id"))
        assertEquals(CallMaterial.Missing, resolveCallMaterial(QuickTaskLibrary(), "id"))
        assertEquals(CallMaterial.Ready(null), resolveCallMaterial(null, null))
    }

    @Test
    fun deletingSavedCaptionAllowsResavingInItsOriginalSession() {
        assertEquals("hello", savedCallCaption(library, "session", "hello"))
        assertEquals("", savedCallCaption(library, "other", "hello"))
        assertEquals("", savedCallCaption(QuickTaskLibrary(), "session", "hello"))
        assertEquals("", savedCallCaption(library, "session", "new"))
    }
}
