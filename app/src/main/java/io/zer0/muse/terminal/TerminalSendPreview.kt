package io.zer0.muse.terminal

internal data class TerminalChatOrigin(val sessionId: String, val switchToken: Int, val restoreGeneration: Long)

internal data class TerminalChatTarget(val origin: TerminalChatOrigin, val title: String)

internal class TerminalSendPreview private constructor(
    private val receipt: TerminalReceipt,
    val target: TerminalChatTarget,
    private val tail: String,
) {
    val command: String get() = receipt.command
    // The message envelope has always trimmed trailing whitespace at submission.
    val output: String = tail.trimEnd()

    fun compareWith(current: TerminalSendPreview?): Match = when {
        current == null || receipt !== current.receipt || target.origin != current.target.origin -> Match.INVALID
        target != current.target || tail != current.tail -> Match.UPDATED
        else -> Match.SAME
    }

    enum class Match { INVALID, UPDATED, SAME }

    companion object {
        fun capture(receipt: TerminalReceipt?, generation: Long, target: TerminalChatTarget?): TerminalSendPreview? {
            if (receipt == null || target == null) return null
            val tail = receipt.tail(generation, target.origin) ?: return null
            return TerminalSendPreview(receipt, target, tail)
        }
    }
}
