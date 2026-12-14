package io.zer0.muse.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch

class AccessibilityOperationsTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun capturePublishesOnlyCompletedNonEmptyOutput() {
        val target = File(folder.root, "output.png")
        target.writeText("old")
        assertFalse(saveCapture(target) { false })
        assertFalse(saveCapture(target) { true })
        assertFalse(
            saveCapture(target) {
                it.write(1)
                false
            },
        )
        assertThrows(IOException::class.java) {
            saveCapture(target) { throw java.net.SocketTimeoutException() }
        }
        assertEquals("old", target.readText())
        assertEquals(listOf(target), folder.root.listFiles()?.toList())
        assertTrue(
            saveCapture(target) {
                it.write("new".toByteArray())
                true
            },
        )
        assertEquals("new", target.readText())
    }

    @Test
    fun timeoutAfterDispatchIsUnconfirmed() {
        awaitDispatchedGesture(CountDownLatch(0), 0)
        assertThrows(GestureUnconfirmed::class.java) { awaitDispatchedGesture(CountDownLatch(1), 0) }
    }

    @Test
    fun finishingOneTaskDoesNotDisarmAnotherAndIdleKeysPassThrough() {
        assertFalse(VolumeAbort.press())
        val first = VolumeAbort.subscribe { false }
        var stops = 0
        val next = VolumeAbort.subscribe { stops++ == 0 }
        try {
            first.close()
            assertTrue(VolumeAbort.press())
            assertEquals(1, stops)
            assertFalse(VolumeAbort.press())
        } finally {
            first.close()
            next.close()
        }
        assertFalse(VolumeAbort.press())
    }
}
