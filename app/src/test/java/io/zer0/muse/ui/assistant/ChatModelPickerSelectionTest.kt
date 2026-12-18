package io.zer0.muse.ui.assistant

import io.zer0.ai.core.ModelReference
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatModelPickerSelectionTest {
    @Test
    fun searchStartsOpenButRespectsManualCollapse() {
        assertFalse(modelGroupCollapsed(searching = true, selection = null))
        assertTrue(modelGroupCollapsed(searching = true, selection = true))
        assertFalse(modelGroupCollapsed(searching = true, selection = false))
        assertTrue(modelGroupCollapsed(searching = false, selection = null))
    }

    @Test
    fun marksGlobalAndSessionModelsByProviderAsWellAsModelId() {
        val selection = ChatModelPickerSelection(
            globalDefault = ModelReference("provider-a", "shared"),
            current = ModelReference("provider-b", "shared"),
            hasSessionOverride = true,
        )

        assertEquals(listOf(R.string.model_switch_global_default), selection.labels("provider-a", "shared"))
        assertEquals(listOf(R.string.model_switch_chat_override), selection.labels("provider-b", "shared"))
        assertEquals(emptyList<Int>(), selection.labels("provider-c", "shared"))
        assertFalse(selection.isCurrent("provider-a", "shared"))
        assertTrue(selection.isCurrent("provider-b", "shared"))
    }

    @Test
    fun distinguishesInheritanceFromPinningTheSamePair() {
        val pair = ModelReference("legacy", "fixture-beta")
        val inherited = ChatModelPickerSelection(pair, pair, hasSessionOverride = false)
        val pinned = inherited.copy(hasSessionOverride = true)

        assertEquals(emptyList<Int>(), inherited.labels("legacy", "fixture-alpha"))
        assertEquals(listOf(R.string.model_switch_global_default), inherited.labels("legacy", "fixture-beta"))
        assertEquals(
            listOf(R.string.model_switch_global_default, R.string.model_switch_chat_override),
            pinned.labels("legacy", "fixture-beta"),
        )
    }
}
