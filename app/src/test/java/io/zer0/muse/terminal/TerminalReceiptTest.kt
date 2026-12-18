package io.zer0.muse.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalReceiptTest {
    @Test
    fun rollingOutputKeepsOnlyTheLatestCharactersAndPreservesSplitUtf8() {
        val chat = TerminalChatOrigin("chat", 0, 0)
        val turn = TerminalReceipt(3, "fixture", chat)
        turn.append("start".toByteArray())
        turn.append("a".repeat(50_000).toByteArray())
        val last = "最终错误".toByteArray()
        turn.append(last.copyOfRange(0, 5))
        turn.append(last.copyOfRange(5, last.size))
        assertEquals("a".repeat(3996) + "最终错误", turn.tail(3, chat))
    }

    @Test
    fun restartMissingChatAndChangedChatInvalidateTheReceipt() {
        val chat = TerminalChatOrigin("chat", 0, 0)
        val turn = TerminalReceipt(2, "fixture", chat)
        turn.append("output".toByteArray())
        assertNull(turn.tail(3, chat))
        assertNull(turn.tail(2, null))
        assertNull(turn.tail(2, chat.copy(sessionId = "another")))
        assertNull(TerminalReceipt(2, "fixture", null).tail(2, null))
        assertEquals("output", turn.tail(2, chat))
    }
}
