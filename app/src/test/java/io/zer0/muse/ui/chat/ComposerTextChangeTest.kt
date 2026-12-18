package io.zer0.muse.ui.chat

import androidx.compose.ui.text.TextRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ComposerTextChangeTest {
    @Test
    fun partialPastePreservesTheDraftOnBothSidesOfTheInsertion() {
        val pasted = "x".repeat(6_000)
        val change = ComposerTextChange.between("before  after", "before $pasted after", TextRange(7))

        assertEquals(pasted, change.insertedText)
        assertEquals(INPUT_TEXT_MAX_LENGTH - "before  after".length, change.inlineInsertedLength)
        assertEquals("before ${pasted.take(change.inlineInsertedLength)} after", change.inlineText)
    }

    @Test
    fun deferredPartialReplacementUsesTheOriginalSelectedDraftAndHonorsTheLimit() {
        val original = "Before old selection after"
        val pasted = "z".repeat(6_000)
        val selected = TextRange("Before ".length, original.length - " after".length)
        val change = ComposerTextChange.between(original, "Before $pasted after", selected)

        val room = INPUT_TEXT_MAX_LENGTH - "Before  after".length
        assertEquals("Before ${pasted.take(room)} after", change.partialPasteInto(original))
        assertNull(change.partialPasteInto("A newer draft"))
    }

    @Test
    fun replacementDetectsTheEntireInsertionWhenTheDraftGetsShorter() {
        val pasted = "y".repeat(2_500)
        val change = ComposerTextChange.between("before ${"x".repeat(3_000)} after", "before $pasted after")

        assertEquals(pasted, change.insertedText)
        assertEquals("before $pasted after", change.inlineText)
    }

    @Test
    fun partialPasteKeepsEmojiPairsIntact() {
        val prefix = "x".repeat(INPUT_TEXT_MAX_LENGTH - 2)
        val change = ComposerTextChange.between("${prefix}z", "${prefix}🙂z")

        assertEquals(0, change.inlineInsertedLength)
        assertEquals("${prefix}z", change.inlineText)
    }

    @Test
    fun replacingAnEmojiDoesNotExposeOnlyHalfOfTheNewEmoji() {
        val change = ComposerTextChange.between("Before 😀 after", "Before 😁 after")

        assertEquals("😁", change.insertedText)
    }

    @Test
    fun repeatedCharactersUseTheInsertionAtTheOriginalCursor() {
        val change = ComposerTextChange.between("aaR", "aabaR", TextRange(1))

        assertEquals("ab", change.insertedText)
    }
}
