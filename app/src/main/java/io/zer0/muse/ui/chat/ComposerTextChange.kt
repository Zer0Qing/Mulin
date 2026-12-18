package io.zer0.muse.ui.chat

import androidx.compose.ui.text.TextRange

internal const val INPUT_TEXT_MAX_LENGTH = 5_000

internal class ComposerTextChange private constructor(
    private val original: String,
    private val text: String,
    private val start: Int,
    private val end: Int,
) {
    val insertedLength: Int get() = end - start
    val insertedText: String get() = text.substring(start, end)

    val inlineEnd: Int
        get() {
            val remaining = (INPUT_TEXT_MAX_LENGTH - start - (text.length - end)).coerceAtLeast(0)
            val limit = start + minOf(insertedLength, remaining)
            // Keep a surrogate pair intact at the truncation boundary.
            return if (limit in (start + 1) until end && text[limit - 1].isHighSurrogate() &&
                text[limit].isLowSurrogate()
            ) {
                limit - 1
            } else {
                limit
            }
        }

    val inlineInsertedLength: Int get() = inlineEnd - start
    val inlineText: String get() = text.removeRange(inlineEnd, end)

    fun matchesDraft(draft: String): Boolean = draft == original

    fun partialPasteInto(draft: String): String? =
        if (matchesDraft(draft) && inlineInsertedLength > 0) inlineText else null

    companion object {
        fun between(previous: String, current: String, selection: TextRange? = null): ComposerTextChange {
            if (selection != null && selection.min >= 0 && selection.max <= previous.length) {
                val suffixLength = previous.length - selection.max
                val end = current.length - suffixLength
                // Repeated characters can make a text diff move the insertion away from the cursor.
                if (end >= selection.min && previous.regionMatches(0, current, 0, selection.min) &&
                    previous.regionMatches(selection.max, current, end, suffixLength)
                ) {
                    return ComposerTextChange(previous, current, selection.min, end)
                }
            }
            val sharedLength = minOf(previous.length, current.length)
            var start = 0
            while (start < sharedLength && previous[start] == current[start]) start++
            if (splitsSurrogatePair(previous, start) || splitsSurrogatePair(current, start)) start--
            var suffix = 0
            while (suffix < sharedLength - start &&
                previous[previous.lastIndex - suffix] == current[current.lastIndex - suffix]
                ) suffix++
            if (splitsSurrogatePair(previous, previous.length - suffix) ||
                splitsSurrogatePair(current, current.length - suffix)
            ) {
                suffix--
            }
            return ComposerTextChange(previous, current, start, current.length - suffix)
        }

        private fun splitsSurrogatePair(text: String, at: Int): Boolean =
            at in 1 until text.length && text[at - 1].isHighSurrogate() && text[at].isLowSurrogate()
    }
}
