package io.zer0.muse.desktoppet

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class PetMotionPlayerTest {
    @Test
    fun fixedPoseReturnsToStandAndRandomDoesNotRepeatWhileAlternativesExist() = runTest {
        val presented = mutableListOf<PetPresentation>()
        val player = PetMotionPlayer(backgroundScope, { presented.add(it) }, Random(24))
        val available = PetMotion.entries.toSet()
        player.configure(PetMotionOptions(mode = PetIdleMode.FIXED, fixed = PetMotion.STRETCH), available)
        player.setVisibility(visible = true, reduceMotion = false)
        advanceTimeBy(40_000)
        val fixed = presented.map { it.pose }.filter { it != PetPose.STAND }
        assertTrue(fixed.size >= 2)
        assertTrue(fixed.all { it == PetPose.STRETCH })
        assertTrue(presented.zipWithNext().any { (first, second) -> first.pose == PetPose.STRETCH && second.pose == PetPose.STAND })

        presented.clear()
        player.configure(PetMotionOptions(mode = PetIdleMode.RANDOM, pool = setOf(PetMotion.LISTEN, PetMotion.IDEA)), available)
        advanceTimeBy(85_000)
        val random = presented.map { it.pose }.filter { it != PetPose.STAND }
        assertTrue(random.size >= 5)
        assertEquals(setOf(PetPose.LISTEN, PetPose.IDEA), random.toSet())
        assertTrue(random.zipWithNext().all { (first, second) -> first != second })
    }

    @Test
    fun clickInterruptsIdleWithOneWaveAndDraggingAndHidingCancelIt() = runTest {
        val presented = mutableListOf<PetPresentation>()
        val player = PetMotionPlayer(
            backgroundScope,
            { presented.add(it) },
            object : Random() {
                override fun nextBits(bitCount: Int): Int = 0
            },
        )
        player.configure(PetMotionOptions(mode = PetIdleMode.FIXED, fixed = PetMotion.LISTEN), PetMotion.entries.toSet())
        player.setVisibility(visible = true, reduceMotion = false)
        advanceTimeBy(6_002)
        assertEquals(PetPose.LISTEN, presented.last().pose)
        repeat(3) { player.click() }
        runCurrent()
        assertEquals(PetPose.WAVE_IN, presented.last().pose)
        advanceTimeBy(700)
        assertEquals(
            listOf(PetPose.WAVE_IN, PetPose.WAVE_OUT, PetPose.WAVE_IN, PetPose.WAVE_OUT),
            presented.map { it.pose }
                .filter { it == PetPose.WAVE_IN || it == PetPose.WAVE_OUT },
        )
        assertEquals(PetPose.STAND, presented.last().pose)

        player.click()
        runCurrent()
        player.setDragging(true)
        val afterGrab = presented.size
        player.click()
        advanceTimeBy(20_000)
        assertEquals(afterGrab, presented.size)
        assertEquals(PetPose.STAND, presented.last().pose)
        player.setDragging(false)
        advanceTimeBy(6_002)
        assertEquals(PetPose.LISTEN, presented.last().pose)
        player.setVisibility(visible = false, reduceMotion = false)
        val afterHide = presented.size
        advanceTimeBy(30_000)
        assertEquals(afterHide, presented.size)
        assertEquals(PetPose.STAND, presented.last().pose)
    }

    @Test
    fun clicksCycleOnlyMotionsAvailableInTheSelectedArtwork() = runTest {
        val presented = mutableListOf<PetPresentation>()
        val player = PetMotionPlayer(backgroundScope, { presented.add(it) })
        player.configure(
            PetMotionOptions(mode = PetIdleMode.QUIET, clickWave = false),
            setOf(PetMotion.WAVE, PetMotion.STRETCH, PetMotion.TIPTOE),
        )
        player.setVisibility(visible = true, reduceMotion = false)
        player.click()
        runCurrent()
        assertEquals(PetPose.STRETCH, presented.last().pose)
        advanceTimeBy(800)
        player.click()
        runCurrent()
        assertEquals(PetPose.TIPTOE, presented.last().pose)
    }

    @Test
    fun quietModeStillPreviewsEveryMotionAndGreetingHonorsReducedMotion() = runTest {
        val presented = mutableListOf<PetPresentation>()
        val player = PetMotionPlayer(backgroundScope, { presented.add(it) }, Random(3))
        player.configure(PetMotionOptions(mode = PetIdleMode.QUIET, blink = false, clickWave = false), PetMotion.entries.toSet())
        player.setVisibility(visible = true, reduceMotion = false)
        advanceTimeBy(30_000)
        assertEquals(listOf(PetPose.STAND, PetPose.STAND), presented.map { it.pose })

        for (motion in PetMotion.entries) {
            player.preview(motion)
            runCurrent()
            assertEquals(motion.pose, presented.last().pose)
            advanceTimeBy(900)
            assertEquals(PetPresentation(), presented.last())
        }

        player.greet()
        runCurrent()
        assertEquals(PetPose.WAVE_IN, presented.last().pose)
        advanceTimeBy(PetMotion.WAVE.durationMs + 1)
        assertEquals(PetPose.WAVE_OUT, presented.last().pose)
        player.setVisibility(visible = true, reduceMotion = true)
        assertEquals(PetPresentation(), presented.last())
        player.greet()
        runCurrent()
        assertEquals(PetPresentation(feedback = true), presented.last())
        advanceTimeBy(200)
        assertEquals(PetPresentation(), presented.last())
    }

    @Test
    fun reducedMotionUsesStaticFeedbackAndUnavailableCustomPosesStayOnBase() = runTest {
        val presented = mutableListOf<PetPresentation>()
        val player = PetMotionPlayer(backgroundScope, { presented.add(it) }, Random(12))
        val options = PetMotionOptions(mode = PetIdleMode.RANDOM, pool = PetMotion.entries.toSet())
        player.configure(options, PetMotion.entries.toSet())
        player.setVisibility(visible = true, reduceMotion = true)
        advanceTimeBy(40_000)
        assertTrue(presented.all { it.pose == PetPose.STAND && !it.feedback })
        player.click()
        runCurrent()
        assertEquals(PetPresentation(feedback = true), presented.last())
        advanceTimeBy(155)
        assertEquals(PetPresentation(), presented.last())

        player.configure(options, emptySet())
        player.setVisibility(visible = true, reduceMotion = false)
        presented.clear()
        player.preview(PetMotion.BLINK)
        player.click()
        advanceTimeBy(30_000)
        assertTrue(presented.isEmpty())

        player.configure(options.copy(blink = false), setOf(PetMotion.BLINK))
        presented.clear()
        advanceTimeBy(30_000)
        assertTrue(presented.isEmpty())
        player.configure(options, setOf(PetMotion.BLINK))
        advanceTimeBy(18_000)
        assertTrue(presented.any { it.pose == PetPose.BLINK })
        assertFalse(presented.any { it.pose == PetPose.WAVE_IN })
    }
}
