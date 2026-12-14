package io.zer0.muse.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BriefingPaperMotionTest {
    @Test
    fun leftAndRightCommitOnlyAfterSettlement() {
        val motion = BriefingPaperMotion(hasPrevious = true, hasNext = true)
        motion.startDrag(-0.4f)
        assertFalse(motion.isIdle)
        assertNull(motion.settlement)
        motion.stopDrag(completed = true)
        val next = checkNotNull(motion.settlement)
        assertEquals(PaperTurn.Next, next.turn)
        assertFalse(motion.isIdle)
        assertTrue(motion.finish(next))

        motion.startDrag(0.4f)
        motion.stopDrag(completed = true)
        val previous = checkNotNull(motion.settlement)
        assertEquals(PaperTurn.Previous, previous.turn)
        assertTrue(motion.finish(previous))
        assertEquals(0f, motion.position, 0f)
        assertTrue(motion.isIdle)
    }

    @Test
    fun shortDragAndPointerCancellationRestoreTheCurrentSheet() {
        val motion = BriefingPaperMotion(hasPrevious = true, hasNext = true)
        motion.startDrag(-0.12f)
        motion.stopDrag(completed = true)
        val short = checkNotNull(motion.settlement)
        assertNull(short.turn)
        assertTrue(motion.finish(short))

        motion.startDrag(0.6f)
        motion.stopDrag(completed = false, velocity = 2f)
        val cancelled = checkNotNull(motion.settlement)
        assertNull(cancelled.turn)
        assertTrue(motion.finish(cancelled))
        assertTrue(motion.isIdle)
    }

    @Test
    fun aFlingMustAgreeWithTheDragDirection() {
        val motion = BriefingPaperMotion(hasPrevious = true, hasNext = true)
        motion.startDrag(-0.1f)
        motion.stopDrag(completed = true, velocity = 2f)
        val reversing = checkNotNull(motion.settlement)
        assertNull(reversing.turn)
        assertTrue(motion.finish(reversing))

        motion.startDrag(-0.1f)
        motion.stopDrag(completed = true, velocity = -2f)
        assertEquals(PaperTurn.Next, motion.settlement?.turn)
    }

    @Test
    fun boundsAndRepeatedAccessibleTurnsUseAvailableSheetsOnly() {
        val first = BriefingPaperMotion(hasPrevious = false, hasNext = true)
        first.startDrag(0.8f)
        first.stopDrag(completed = true)
        assertTrue(first.isIdle)
        assertFalse(first.request(PaperTurn.Previous))
        repeat(2) {
            assertTrue(first.request(PaperTurn.Next))
            assertFalse(first.request(PaperTurn.Next))
            assertTrue(first.finish(checkNotNull(first.settlement)))
        }

        val last = BriefingPaperMotion(hasPrevious = true, hasNext = false)
        last.startDrag(-0.8f)
        last.stopDrag(completed = true)
        assertTrue(last.isIdle)
        assertFalse(last.request(PaperTurn.Next))
        assertTrue(last.request(PaperTurn.Previous))

        val only = BriefingPaperMotion(hasPrevious = false, hasNext = false)
        assertFalse(only.request(PaperTurn.Previous))
        assertFalse(only.request(PaperTurn.Next))
    }

    @Test
    fun newDragContinuesTheMotionAndSupersedesTheOldSettlement() {
        val motion = BriefingPaperMotion(hasPrevious = true, hasNext = true)
        assertTrue(motion.request(PaperTurn.Next))
        val old = checkNotNull(motion.settlement)
        motion.animate(old, -0.3f)
        motion.startDrag(0.1f)
        motion.animate(old, -1f)
        assertFalse(motion.finish(old))
        assertEquals(-0.2f, motion.position, 0.001f)

        motion.dragBy(0.5f)
        motion.stopDrag(completed = true)
        assertEquals(PaperTurn.Previous, motion.settlement?.turn)
    }

    @Test
    fun downFreezesTheSheetAndANonDragReleasesItFromTheSamePosition() {
        val motion = BriefingPaperMotion(hasPrevious = true, hasNext = true)
        assertTrue(motion.request(PaperTurn.Next))
        val initial = checkNotNull(motion.settlement)
        motion.animate(initial, -0.55f)

        motion.hold()
        motion.animate(initial, -0.9f)
        assertEquals(-0.55f, motion.position, 0f)
        assertFalse(motion.isIdle)
        assertNull(motion.settlement)

        motion.resume()
        val resumed = checkNotNull(motion.settlement)
        assertEquals(PaperTurn.Next, resumed.turn)
        assertEquals(-0.55f, resumed.start, 0f)
        assertFalse(motion.finish(initial))
        assertTrue(motion.finish(resumed))
    }

    @Test
    fun reverseRequestTakesOverAndViewportResetDiscardsPendingTurns() {
        val motion = BriefingPaperMotion(hasPrevious = true, hasNext = true)
        assertTrue(motion.request(PaperTurn.Next))
        val initial = checkNotNull(motion.settlement)
        motion.animate(initial, -0.3f)

        assertTrue(motion.request(PaperTurn.Previous))
        val reverse = checkNotNull(motion.settlement)
        assertEquals(-0.3f, reverse.start, 0f)
        assertEquals(PaperTurn.Previous, reverse.turn)
        assertFalse(motion.finish(initial))

        motion.reset()
        motion.animate(reverse, 0.9f)
        assertFalse(motion.finish(reverse))
        assertEquals(0f, motion.position, 0f)
        assertTrue(motion.isIdle)
    }

    @Test
    fun normalAndFastTurnsKeepTheirDistanceGatesAndShortenOverTheRemainingTravel() {
        val motion = BriefingPaperMotion(hasPrevious = true, hasNext = true)
        motion.startDrag(-0.23f)
        motion.stopDrag(completed = true)
        val short = checkNotNull(motion.settlement)
        assertNull(short.turn)
        assertTrue(motion.finish(short))

        motion.startDrag(-0.24f)
        motion.stopDrag(completed = true)
        val full = checkNotNull(motion.settlement)
        assertEquals(PaperTurn.Next, full.turn)
        assertTrue(motion.finish(full))

        motion.startDrag(-0.059f)
        motion.stopDrag(completed = true, velocity = -2f)
        val tiny = checkNotNull(motion.settlement)
        assertNull(tiny.turn)
        assertTrue(motion.finish(tiny))

        motion.startDrag(-0.06f)
        motion.stopDrag(completed = true, velocity = -1.3f)
        val quick = checkNotNull(motion.settlement)
        assertEquals(PaperTurn.Next, quick.turn)
        assertTrue(quick.durationMillis() < full.durationMillis())
        assertTrue(
            PaperSettlement(PaperTurn.Next, start = -0.88f, quick = true).durationMillis() < quick.durationMillis(),
        )
    }
}
