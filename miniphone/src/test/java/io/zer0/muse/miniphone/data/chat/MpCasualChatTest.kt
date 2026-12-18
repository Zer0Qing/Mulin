package io.zer0.muse.miniphone.data.chat

import io.zer0.muse.miniphone.api.MpChatTurn
import io.zer0.muse.miniphone.data.db.MpActorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MpCasualChatTest {
    private val first = MpChatModel("p", "a")
    private val second = MpChatModel("q", "b")
    private fun lines(n: Int) = List(n) { i ->
        DialogueLine(i.toLong(), MpChatTurn(if (i % 2 == 0) MpActorType.CHARACTER else MpActorType.USER, "line-$i"))
    }

    @Test
    fun onlyPrimaryDefaultsVisible() {
        assertTrue(chatEntryVisible("a", "a", emptyMap()))
        assertFalse(chatEntryVisible("b", "a", emptyMap()))
    }

    @Test
    fun overridesSurvivePrimarySwitch() {
        val overrides = mapOf("a" to false, "b" to true)
        for (current in listOf("a", "b")) {
            assertFalse(chatEntryVisible("a", current, overrides))
            assertTrue(chatEntryVisible("b", current, overrides))
        }
    }

    @Test
    fun nineteenPreservesAll() {
        assertEquals(lines(19).map { it.turn }, rollingDialogue(lines(19)))
    }

    @Test
    fun twentyKeepsEightAndEarlierExcerpt() {
        val before = lines(20)
        val after = rollingDialogue(before)
        assertEquals(9, after.size)
        assertTrue(after.first().content.contains("line-0"))
        assertEquals(before.takeLast(8).map { it.turn }, after.drop(1))
        assertEquals(lines(20), before)
    }

    @Test
    fun fiftyFourDoesNotSplit() {
        val rows = lines(2).map { it.copy(time = it.time * 54 * 60_000) }
        assertEquals(rows.map { it.turn }, rollingDialogue(rows))
        assertEquals(first, segmentModel(first, 0L, rows.last().time, second))
    }

    @Test
    fun fiftyFiveStartsNewSegment() {
        assertFalse(sameSegment(0L, 55L * 60_000))
        assertEquals(second, segmentModel(first, 0L, 55L * 60_000, second))
    }

    @Test
    fun fiftySixSummarizesEvenShortTail() {
        val rows = lines(4).map { if (it.time == 3L) it.copy(time = 56L * 60_000) else it }
        val result = rollingDialogue(rows)
        assertEquals(2, result.size)
        assertEquals(rows.last().turn, result.last())
        assertEquals(second, segmentModel(first, 2L, rows.last().time, second))
    }

    @Test
    fun interruptedRebuildIsStableAndDeletionIsRespected() {
        val rows = lines(48)
        assertEquals(rollingDialogue(rows), rollingDialogue(rows.toList()))
        assertFalse(rollingDialogue(rows.drop(1)).any { it.content.contains("line-0") })
        assertEquals(first, segmentModel(first.copy(), 100L, 100L, second))
    }

    @Test
    fun lookupNeedsConsentAndDirectChat() {
        assertEquals("image", imageMarker(false, true, "image"))
        assertEquals("image", imageMarker(true, false, "image"))
        assertEquals(FINDABLE_IMAGE, imageMarker(true, true, "image"))
    }
}
