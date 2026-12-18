package io.zer0.muse.schedule

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GroupGenerationTrackerTest {

    @Test
    fun pauseWaitsAtTheNextSpeakerAndResumeKeepsTheQueue() = runTest {
        val tracker = GroupGenerationTracker()
        tracker.start("round", "a", "a:round")
        tracker.prepareRound("round", listOf("First", "Second", "Third"))
        assertTrue(tracker.beginMember("round", "first", listOf("Second", "Third")))
        tracker.pause("round")
        assertEquals(GroupRoundPhase.PAUSE_REQUESTED, tracker.runs.value.getValue("round").roundPhase)
        assertEquals("first", tracker.runs.value.getValue("round").currentSpeakerId)

        val waiting = async { tracker.beginMember("round", "second", listOf("Third")) }
        runCurrent()

        val paused = tracker.runs.value.getValue("round")
        assertEquals(GroupRoundPhase.PAUSED, paused.roundPhase)
        assertEquals(listOf("Second", "Third"), paused.upcomingSpeakerNames)
        assertNull(paused.currentSpeakerId)
        assertFalse(waiting.isCompleted)
        tracker.resume("round")

        assertTrue(waiting.await())
        assertEquals("second", tracker.runs.value.getValue("round").currentSpeakerId)
        assertEquals(listOf("Third"), tracker.runs.value.getValue("round").upcomingSpeakerNames)
    }

    @Test
    fun skippingOrStoppingOneRoundCannotAffectOtherRunsOrTheNextRound() = runTest {
        val tracker = GroupGenerationTracker()
        tracker.start("a-old", "a", "a:round")
        tracker.start("a-summary", "a", "a:summary")
        tracker.start("b-round", "b", "b:round")
        tracker.prepareRound("a-old", listOf("Next"))
        tracker.prepareRound("b-round", listOf("Other"))
        tracker.pause("a-old")
        tracker.pause("a-summary")
        assertNull(tracker.runs.value.getValue("a-summary").roundPhase)

        val waiting = async { tracker.beginMember("a-old", "next", emptyList()) }
        runCurrent()
        tracker.skip("a-old")
        assertFalse(waiting.await())

        tracker.finish("a-old")
        assertEquals(setOf("a-summary", "b-round"), tracker.runs.value.keys)
        tracker.start("a-new", "a", "a:round")
        tracker.prepareRound("a-new", listOf("New"))
        tracker.pause("a-old")
        assertEquals(GroupRoundPhase.RUNNING, tracker.runs.value.getValue("a-new").roundPhase)
        tracker.pause("a-new")
        val newWaiting = async { tracker.beginMember("a-new", "fresh", emptyList()) }
        runCurrent()
        tracker.stop("a-new")

        assertFalse(newWaiting.await())
        assertTrue(tracker.beginMember("b-round", "other", emptyList()))
        tracker.pause("b-round")
        assertEquals(GroupRoundPhase.RUNNING, tracker.runs.value.getValue("b-round").roundPhase)
    }
}
