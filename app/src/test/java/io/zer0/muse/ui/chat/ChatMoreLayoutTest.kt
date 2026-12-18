package io.zer0.muse.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatMoreLayoutTest {
    @Test
    fun actionsUseTwoColumnsForNarrowContainersOrLargeText() {
        assertEquals(2, chatQuickActionColumns(359f, 1f))
        assertEquals(4, chatQuickActionColumns(360f, 1f))
        assertEquals(2, chatQuickActionColumns(600f, 1.3f))
        assertEquals(4, chatQuickActionColumns(600f, 1.29f))
    }
}
