package io.zer0.muse.ui.chat

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComposerKeyboardStateTest {
    private val keyboard = ComposerKeyboardState()

    @Test
    fun candidateConfirmationKeepsBothKeyboardPathsFromSending() {
        keyboard.onCompositionChanged(true, 100L)
        assertEquals(EnterKeyAction.PASS_TO_IME, press(at = 150L))
        assertFalse(keyboard.canAcceptImeSend(150L))

        keyboard.onCompositionChanged(false, 151L)
        assertEquals(EnterKeyAction.PASS_TO_IME, press(at = 151L))
        assertFalse(keyboard.canAcceptImeSend(152L))
        assertEquals(EnterKeyAction.SEND_MESSAGE, press(at = 160L))
        assertTrue(keyboard.canAcceptImeSend(200L))
    }

    @Test
    fun physicalKeyboardKeepsNewlineAndDoesNotSubmitWhileRunning() {
        assertEquals(EnterKeyAction.INSERT_NEWLINE, press(at = 150L, shift = true))
        assertEquals(EnterKeyAction.INSERT_NEWLINE, press(at = 150L, enterSends = false))
        assertEquals(EnterKeyAction.BLOCKED_WHILE_STREAMING, press(at = 150L, streaming = true))
        keyboard.onCompositionChanged(true, 150L)
        keyboard.reset()
        assertEquals(EnterKeyAction.SEND_MESSAGE, press(at = 151L))
    }

    @Test
    fun composerLineBreakInsertsExactlyOneNewlineAndReplacesTheSelection() {
        val inserted = composerLineBreak(TextFieldValue("draft", TextRange(5)))
        assertEquals("draft\n", inserted.text)
        assertEquals(TextRange(6), inserted.selection)

        val replaced = composerLineBreak(TextFieldValue("Before replace after", TextRange(14, 7)))
        assertEquals("Before \n after", replaced.text)
        assertEquals(TextRange(8), replaced.selection)
    }

    private fun press(at: Long, shift: Boolean = false, enterSends: Boolean = true, streaming: Boolean = false) =
        keyboard.enter(at, shift, shortcut = false, enterSends, streaming, canSend = true)
}
