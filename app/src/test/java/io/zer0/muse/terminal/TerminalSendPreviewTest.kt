package io.zer0.muse.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TerminalSendPreviewTest {
    private val target = TerminalChatTarget(TerminalChatOrigin("chat-a", 4, 2), "Time zones")

    @Test
    fun capturedTailIsBoundToTheExactReceiptAndUsesTheExistingWindow() {
        val receipt = TerminalReceipt(7, "date -u", target.origin)
        receipt.append(("discard " + "x".repeat(3995) + "😀now").toByteArray())
        val preview = requireNotNull(TerminalSendPreview.capture(receipt, 7, target))

        assertEquals("date -u", preview.command)
        assertEquals("x".repeat(3995) + "😀now", preview.output)
        assertEquals(target, preview.target)
        assertEquals(TerminalSendPreview.Match.SAME, preview.compareWith(TerminalSendPreview.capture(receipt, 7, target)))

        val differentTurn = TerminalReceipt(7, receipt.command, target.origin)
        differentTurn.append(preview.output.toByteArray())
        assertEquals(TerminalSendPreview.Match.INVALID, preview.compareWith(TerminalSendPreview.capture(differentTurn, 7, target)))
    }

    @Test
    fun lateOutputAndConversationRenameRequireFreshReview() {
        val receipt = TerminalReceipt(7, "date -u", target.origin)
        receipt.append("start\n".toByteArray())
        val preview = requireNotNull(TerminalSendPreview.capture(receipt, 7, target))

        receipt.append("more\r\n".toByteArray())
        val fresh = requireNotNull(TerminalSendPreview.capture(receipt, 7, target))
        assertEquals("start", preview.output)
        assertEquals("start\nmore", fresh.output)
        assertEquals(TerminalSendPreview.Match.UPDATED, preview.compareWith(fresh))

        val renamed = TerminalSendPreview.capture(receipt, 7, target.copy(title = "Renamed"))
        assertEquals(TerminalSendPreview.Match.UPDATED, fresh.compareWith(renamed))
    }

    @Test
    fun noActiveTargetSwitchedChatReturnToSameIdRestoreRestartAndClearInvalidate() {
        val receipt = TerminalReceipt(7, "date -u", target.origin)
        val preview = requireNotNull(TerminalSendPreview.capture(receipt, 7, target))

        val stale = listOf(
            TerminalSendPreview.capture(receipt, 7, null),
            TerminalSendPreview.capture(receipt, 7, target.copy(origin = target.origin.copy(sessionId = "chat-b"))),
            TerminalSendPreview.capture(receipt, 7, target.copy(origin = target.origin.copy(switchToken = 6))),
            TerminalSendPreview.capture(receipt, 7, target.copy(origin = target.origin.copy(restoreGeneration = 3))),
            TerminalSendPreview.capture(receipt, 8, target),
            TerminalSendPreview.capture(null, 7, target),
        )
        stale.forEach {
            assertNull(it)
            assertEquals(TerminalSendPreview.Match.INVALID, preview.compareWith(it))
        }
    }
}
