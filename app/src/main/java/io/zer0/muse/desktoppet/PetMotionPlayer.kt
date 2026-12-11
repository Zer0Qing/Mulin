package io.zer0.muse.desktoppet

import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal enum class PetPose { STAND, BLINK, WAVE_IN, WAVE_OUT, LISTEN, IDEA, STRETCH, TIPTOE }

internal enum class PetMotion(val key: String, val pose: PetPose, val durationMs: Long) {
    BLINK("blink", PetPose.BLINK, 145),
    WAVE("wave", PetPose.WAVE_IN, 140),
    LISTEN("listen", PetPose.LISTEN, 690),
    IDEA("idea", PetPose.IDEA, 670),
    STRETCH("stretch", PetPose.STRETCH, 750),
    TIPTOE("tiptoe", PetPose.TIPTOE, 460),
}

internal enum class PetIdleMode(val key: String) { QUIET("quiet"), RANDOM("random"), FIXED("fixed") }

internal data class PetMotionOptions(
    val mode: PetIdleMode = PetIdleMode.RANDOM,
    val pool: Set<PetMotion> = PetMotion.entries.toSet(),
    val fixed: PetMotion = PetMotion.BLINK,
    val blink: Boolean = true,
    val clickWave: Boolean = true,
)

internal data class PetPresentation(val pose: PetPose = PetPose.STAND, val feedback: Boolean = false)

internal class PetMotionPlayer(
    private val scope: CoroutineScope,
    private val render: (PetPresentation) -> Unit,
    private val random: Random = Random.Default,
) {
    private var options = PetMotionOptions()
    private var available = emptySet<PetMotion>()
    private var attached = false
    private var reduced = false
    private var dragging = false
    private var userMotion = false
    private var pending: Job? = null
    private var lastIdle: PetMotion? = null
    private var lastTap: PetMotion? = null

    fun configure(options: PetMotionOptions, available: Set<PetMotion>) {
        if (this.options == options && this.available == available) return
        this.options = options
        this.available = available
        restart()
    }

    fun setVisibility(visible: Boolean, reduceMotion: Boolean) {
        if (attached == visible && reduced == reduceMotion) return
        attached = visible
        reduced = reduceMotion
        restart()
    }

    fun setDragging(active: Boolean) {
        if (dragging == active) return
        dragging = active
        restart()
    }

    fun click(feedbackIfQuiet: Boolean = false) {
        if (!attached || dragging || userMotion) return
        val choices = TAP_MOTIONS.filter { motion ->
            motion in available && (motion != PetMotion.WAVE || options.clickWave) &&
                (motion != PetMotion.BLINK || options.blink)
        }
        val previous = lastTap?.let(choices::indexOf) ?: -1
        val next = if (choices.isEmpty()) null else choices[(previous + 1) % choices.size]
        if (next != null) {
            lastTap = next
            playUserFeedback(next)
        } else if (reduced || feedbackIfQuiet) {
            playUserFeedback(null)
        }
    }

    fun preview(motion: PetMotion) {
        if (!attached || dragging || motion !in available) return
        if (motion == PetMotion.WAVE && userMotion) return
        playUserFeedback(motion)
    }

    fun greet() {
        if (!attached || dragging) return
        playUserFeedback(PetMotion.WAVE.takeIf { it in available })
    }

    private fun playUserFeedback(motion: PetMotion?) {
        stop()
        userMotion = true
        pending = scope.launch {
            if (reduced || motion == null) {
                render(PetPresentation(feedback = true))
                delay(150)
            } else {
                play(motion)
            }
            render(PetPresentation())
            userMotion = false
            scheduleIdle()
        }
    }

    private fun restart() {
        stop()
        scheduleIdle()
    }

    private fun stop() {
        pending?.cancel()
        pending = null
        userMotion = false
        render(PetPresentation())
    }

    private fun scheduleIdle() {
        pending = null
        if (!attached || reduced || dragging) return
        val pool = when (options.mode) {
            PetIdleMode.QUIET -> emptySet()
            PetIdleMode.RANDOM -> options.pool
            PetIdleMode.FIXED -> setOf(options.fixed)
        }.filter { it in available && (options.blink || it != PetMotion.BLINK) }
        if (pool.isEmpty()) return

        pending = scope.launch {
            delay(random.nextLong(6_000, 13_001))
            val choices = if (pool.size > 1) pool.filterNot { it == lastIdle } else pool
            val motion = choices.random(random)
            lastIdle = motion
            play(motion)
            render(PetPresentation())
            scheduleIdle()
        }
    }

    private companion object {
        val TAP_MOTIONS = listOf(PetMotion.WAVE, PetMotion.LISTEN, PetMotion.IDEA, PetMotion.STRETCH, PetMotion.TIPTOE, PetMotion.BLINK)
    }

    private suspend fun play(motion: PetMotion) {
        render(PetPresentation(motion.pose))
        delay(motion.durationMs)
        if (motion == PetMotion.WAVE) {
            render(PetPresentation(PetPose.WAVE_OUT))
            delay(150)
            render(PetPresentation(PetPose.WAVE_IN))
            delay(125)
            render(PetPresentation(PetPose.WAVE_OUT))
            delay(150)
        }
    }
}
