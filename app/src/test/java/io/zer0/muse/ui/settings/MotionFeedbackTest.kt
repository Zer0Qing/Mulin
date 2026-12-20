package io.zer0.muse.ui.settings

import io.zer0.muse.R
import io.zer0.muse.ui.channel.takeoverTailVisible
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.sheetScrimAlpha
import io.zer0.muse.ui.theme.MuseEdgeGlowIndication
import io.zer0.muse.ui.theme.MuseGlowTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionFeedbackTest {
    @Test
    fun repeatedToastOwnsANewTimeout() {
        try {
            MuseToast.show("repeat")
            val first = requireNotNull(MuseToast.message.value)
            MuseToast.show("repeat")
            val next = requireNotNull(MuseToast.message.value)
            assertNotEquals(first, next)
            MuseToast.clear(first)
            assertEquals(next, MuseToast.message.value)
            MuseToast.show("replacement")
            MuseToast.clear(next)
            assertEquals("replacement", MuseToast.message.value?.text)
        } finally {
            MuseToast.clear()
        }
    }

    @Test
    fun scrimTracksCurrentDragAndBackOpenness() {
        assertEquals(0.6f, sheetScrimAlpha(0.6f, -20f, 200f), 0f)
        assertEquals(0.3f, sheetScrimAlpha(0.6f, 100f, 200f), 0f)
        assertEquals(0f, sheetScrimAlpha(1f, 201f, 200f), 0f)
        assertEquals(1f, sheetScrimAlpha(1f, 20f, 0f), 0f)
    }

    @Test
    fun acknowledgementRequiresTheActualEndOfAMessage() {
        assertFalse(takeoverTailVisible(80, 40, 0, 100, following = true, moving = false))
        assertFalse(takeoverTailVisible(-40, 40, 0, 100, following = true, moving = false))
        assertFalse(takeoverTailVisible(30, 0, 0, 100, following = true, moving = false))
        assertTrue(takeoverTailVisible(60, 40, 0, 100, following = true, moving = false))
        assertTrue(takeoverTailVisible(-80, 180, 0, 100, following = true, moving = false))
    }

    @Test
    fun visibleEndWhileReadingHistoryOrFlingingDoesNotAcknowledge() {
        assertFalse(takeoverTailVisible(40, 40, 0, 100, following = false, moving = false))
        assertFalse(takeoverTailVisible(40, 40, 0, 100, following = true, moving = true))
        assertTrue(takeoverTailVisible(40, 40, 0, 100, following = true, moving = false))
    }

    @Test
    fun pressNodeRebindsForDarkAndReducedMotion() {
        assertTrue(MuseGlowTokens.forTheme(true).peakAlpha > 0f)
        assertTrue(MuseGlowTokens.forTheme(false).peakAlpha > 0f)
        assertNotEquals(MuseEdgeGlowIndication(), MuseEdgeGlowIndication(darkTheme = true))
        assertNotEquals(MuseEdgeGlowIndication(), MuseEdgeGlowIndication(reduced = true))
    }

    @Test
    fun repeatedTapDoesNotWriteAgainAndReadbackMismatchCanRetry() = runTest {
        val row = VerifiedSettingWrite(this)
        val read = CompletableDeferred<Boolean>()
        var writes = 0
        row.submit(false) { writes++; read.await() }
        row.submit(false) { writes++; false }
        assertTrue(row.pending)
        assertEquals(R.string.groupchat_saving, row.message)
        read.complete(true)
        testScheduler.runCurrent()
        assertEquals(1, writes)
        assertFalse(row.pending)
        assertEquals(R.string.settings_fix_save_failed, row.message)
        row.submit(false) { writes++; false }
        testScheduler.runCurrent()
        assertEquals(2, writes)
        assertNull(row.message)
    }

    @Test
    fun cancelledReadDoesNotLeaveASavingLabel() = runTest {
        val row = VerifiedSettingWrite(this)
        row.submit(false) { throw CancellationException("left") }
        testScheduler.runCurrent()
        assertFalse(row.pending)
        assertNull(row.message)
    }

    @Test
    fun aWaitingRowDoesNotBlockAnIndependentRow() = runTest {
        val master = VerifiedSettingWrite(this)
        val second = VerifiedSettingWrite(this)
        val read = CompletableDeferred<Boolean>()
        master.submit(true) { read.await() }
        second.submit(true) { true }
        testScheduler.runCurrent()
        assertTrue(master.pending)
        assertFalse(second.pending)
        assertNull(second.message)
        read.complete(true)
        testScheduler.runCurrent()
        assertNull(master.message)
    }
}
