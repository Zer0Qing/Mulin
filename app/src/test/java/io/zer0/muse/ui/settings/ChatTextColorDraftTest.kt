package io.zer0.muse.ui.settings

import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.ChatTextColorMode
import io.zer0.muse.ui.theme.BubbleRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTextColorDraftTest {
    private val purple = 0xFF734BC2.toInt()
    private val amber = 0xFFAB5E13.toInt()

    @Test
    fun `custom mode keeps its color when switching modes`() {
        val custom = ChatTextColorDraft(ChatTextColorMode.CUSTOM, purple, "hsl(260 49% 53%)")
        val automatic = custom.selectMode(ChatTextColorMode.AUTO)
        val themed = automatic.selectMode(ChatTextColorMode.THEME)

        assertNull(automatic.input)
        assertEquals(purple, automatic.colorForSave(amber))
        assertEquals(purple, themed.colorForSave(amber))
        assertEquals(purple, themed.selectMode(ChatTextColorMode.CUSTOM).colorForSave(amber))
    }

    @Test
    fun `invalid HSL blocks only a custom save and leaves the last valid color available`() {
        val invalid = ChatTextColorDraft(ChatTextColorMode.CUSTOM, purple, "hsl(361 50% 50%)")
        assertFalse(invalid.canConfirm)
        assertEquals(invalid, invalid.selectMode(ChatTextColorMode.CUSTOM))

        val automatic = invalid.selectMode(ChatTextColorMode.AUTO)
        assertTrue(automatic.canConfirm)
        assertEquals(purple, automatic.colorForSave(amber))
        assertTrue(automatic.selectMode(ChatTextColorMode.CUSTOM).canConfirm)
        assertTrue(invalid.copy(input = "hsl(260 50% 50%)").canConfirm)
    }

    @Test
    fun `default draft clears the remembered color and a first custom save uses the shown color`() {
        val defaults = ChatTextColorDraft()
        assertEquals(ChatTextColorMode.THEME, defaults.mode)
        assertNull(defaults.colorForSave(purple))
        assertNull(defaults.selectMode(ChatTextColorMode.AUTO).colorForSave(purple))
        assertEquals(purple, defaults.selectMode(ChatTextColorMode.CUSTOM).colorForSave(purple))
    }

    @Test
    fun `saving or resetting one role preserves the other role and other appearance choices`() {
        val latest = ChatPreferences(assistantBubbleless = true, showUserAvatar = true, userBubbleColorArgb = amber)
            .withTextColor(BubbleRole.USER, ChatTextColorMode.CUSTOM, purple)
        val saved = latest.withTextColor(BubbleRole.ASSISTANT, ChatTextColorMode.AUTO, amber)
        assertEquals(ChatTextColorDraft(ChatTextColorMode.CUSTOM, purple), saved.textColorDraft(BubbleRole.USER))
        assertEquals(ChatTextColorDraft(ChatTextColorMode.AUTO, amber), saved.textColorDraft(BubbleRole.GROUP_ASSISTANT))

        val reset = saved.withTextColor(BubbleRole.USER, ChatTextColorMode.THEME, null)
        assertEquals(ChatTextColorDraft(), reset.textColorDraft(BubbleRole.USER))
        assertEquals(saved.textColorDraft(BubbleRole.ASSISTANT), reset.textColorDraft(BubbleRole.ASSISTANT))
        assertEquals(amber, reset.userBubbleColorArgb)
        assertTrue(reset.assistantBubbleless)
        assertTrue(reset.showUserAvatar)
    }
}
