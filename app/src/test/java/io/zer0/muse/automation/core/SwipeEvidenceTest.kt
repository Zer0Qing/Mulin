package io.zer0.muse.automation.core

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeEvidenceTest {
    private fun screen(offset: Int, names: List<String> = listOf("A", "B")) = ScreenInfo(
        packageName = "fixture", activityName = "List",
        nodes = names.mapIndexed { i, name ->
            val y = 200 + i * 100 + offset
            UiNode(text = name, boundsLeft = 10, boundsRight = 200, boundsTop = y, boundsBottom = y + 50)
        },
    )

    @Test fun displacementHasToMatchTheGesture() {
        assertEquals(SwipeEvidence.MOVED, swipeEvidence(screen(0), screen(-90), 1, -100))
        assertEquals(SwipeEvidence.REVERSED, swipeEvidence(screen(0), screen(90), 1, -100))
        assertEquals(SwipeEvidence.STILL, swipeEvidence(screen(0), screen(0), 0, 80))
        assertEquals(SwipeEvidence.UNCERTAIN, swipeEvidence(screen(0), screen(-90), 100, 0))
    }

    @Test fun refreshedLabelsAndPartialSnapshotsDoNotProveScrolling() {
        val repeated = listOf("A", "A")
        assertEquals(SwipeEvidence.UNCERTAIN, swipeEvidence(screen(0, repeated), screen(90, repeated), 0, 100))
        assertEquals(SwipeEvidence.UNCERTAIN, swipeEvidence(screen(0), screen(0, listOf("B", "C")), 0, 100))
        assertEquals(SwipeEvidence.UNCERTAIN, swipeEvidence(screen(0), screen(90).copy(incompleteReason = "cut"), 0, 100))
        assertEquals(SwipeEvidence.UNCERTAIN, swipeEvidence(screen(0), screen(90).copy(packageName = "other"), 0, 100))
    }

    @Test fun waitRequiresBothRequestedFields() = runTest {
        var reads = 0
        val reached = WaitPrimitives.waitForWindowChange("old", "start", "fixture", "List", {
            reads++
            ScreenSnapshot(when (reads) {
                1 -> screen(0).copy(packageName = "other")
                2 -> screen(0).copy(activityName = "wrong")
                else -> screen(0)
            })
        }, timeoutMs = 1500, pollIntervalMs = 1)
        assertTrue(reached)
        assertEquals(3, reads)
    }

    @Test fun partialReadsCannotConfirmIdleOrDisappearance() = runTest {
        val provider = suspend { ScreenSnapshot(screen(0).copy(incompleteReason = "cut")) }
        assertFalse(WaitPrimitives.waitForText("other", false, provider, 40, 2))
        assertFalse(WaitPrimitives.waitForIdle(provider, 40, 2, 5))
    }
}
