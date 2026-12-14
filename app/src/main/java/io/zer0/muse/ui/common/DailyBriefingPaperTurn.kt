package io.zer0.muse.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import io.zer0.muse.ui.theme.MuseAnimation
import kotlin.math.abs
import kotlin.math.roundToInt

private const val PAPER_TURN_DISTANCE = 0.24f
private const val PAPER_FLING_DISTANCE = 0.06f
private const val PAPER_FLING_SPEED = 1.3f
private const val PAPER_CORNER_CLEARANCE = 0.05f

internal enum class PaperTurn(val indexOffset: Int, val position: Float) {
    Previous(-1, 1f),
    Next(1, -1f),
}

internal class PaperSettlement(val turn: PaperTurn?, val start: Float, val quick: Boolean = false) {
    val position: Float get() = turn?.position ?: 0f

    fun durationMillis(): Int {
        val limit = if (quick) MuseAnimation.FAST_NORMAL_MS else MuseAnimation.SLOW_MS
        return (limit * abs(position - start)).roundToInt().coerceIn(MuseAnimation.FAST_MS / 2, limit)
    }
}

internal class BriefingPaperMotion(
    val hasPrevious: Boolean,
    val hasNext: Boolean,
) {
    private val minimum = if (hasNext) PaperTurn.Next.position else 0f
    private val maximum = if (hasPrevious) PaperTurn.Previous.position else 0f
    var position by mutableFloatStateOf(0f)
        private set
    var settlement by mutableStateOf<PaperSettlement?>(null)
        private set
    private var held by mutableStateOf<PaperSettlement?>(null)
    private var dragging by mutableStateOf(false)
    val isIdle: Boolean get() = !dragging && settlement == null && held == null

    fun hold() {
        held = settlement
        settlement = null
    }

    fun resume() {
        // A new request prevents a frame from the interrupted animation taking ownership again.
        held?.let { settlement = PaperSettlement(it.turn, position, it.quick) }
        held = null
    }

    fun canDrag(change: Float): Boolean = (position + change).coerceIn(minimum, maximum) != position

    fun startDrag(change: Float) {
        settlement = null
        held = null
        dragging = true
        dragBy(change)
    }

    fun dragBy(change: Float) {
        if (dragging) position = (position + change).coerceIn(minimum, maximum)
    }

    fun stopDrag(completed: Boolean, velocity: Float = 0f) {
        if (!dragging) return
        dragging = false
        if (position == 0f) return
        val turn = if (position < 0f) PaperTurn.Next else PaperTurn.Previous
        val distance = abs(position)
        val fling = distance >= PAPER_FLING_DISTANCE && velocity * turn.position >= PAPER_FLING_SPEED
        val commits = completed && (distance >= PAPER_TURN_DISTANCE || fling)
        settlement = PaperSettlement(turn.takeIf { commits }, position, quick = completed && fling)
    }

    fun request(turn: PaperTurn): Boolean {
        val exists = when (turn) {
            PaperTurn.Previous -> hasPrevious
            PaperTurn.Next -> hasNext
        }
        if (!exists || dragging || held != null || settlement?.turn == turn) return false
        settlement = PaperSettlement(turn, position, quick = true)
        return true
    }

    fun animate(request: PaperSettlement, value: Float) {
        if (settlement === request) position = value.coerceIn(minimum, maximum)
    }

    fun finish(request: PaperSettlement): Boolean {
        if (settlement !== request) return false
        reset()
        return true
    }

    fun reset() {
        position = 0f
        settlement = null
        held = null
        dragging = false
    }
}

internal fun paperTravel(width: Float, height: Float): Float = (width + height * PAPER_CORNER_CLEARANCE).coerceAtLeast(1f)

internal fun Modifier.briefingPaperDrag(motion: BriefingPaperMotion): Modifier = pointerInput(motion) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        motion.hold()
        var locked = false
        val start = try {
            awaitBriefingHorizontalSlop(down, motion)?.also { locked = true }
        } finally {
            if (!locked) motion.resume()
        } ?: return@awaitEachGesture
        val width = size.width.toFloat().coerceAtLeast(1f)
        val velocity = VelocityTracker()
        velocity.addPosition(down.uptimeMillis, down.position)
        velocity.addPosition(start.uptimeMillis, start.position)
        motion.startDrag((start.position.x - down.position.x) / width)
        var completed = false
        var speed = 0f
        try {
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (change.isConsumed) break
                velocity.addPosition(change.uptimeMillis, change.position)
                motion.dragBy(change.positionChange().x / width)
                change.consume()
                if (!change.pressed) {
                    speed = velocity.calculateVelocity().x / width
                    completed = true
                    break
                }
            }
        } finally {
            motion.stopDrag(completed, speed)
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitBriefingHorizontalSlop(
    down: PointerInputChange,
    motion: BriefingPaperMotion,
): PointerInputChange? {
    val slop = viewConfiguration.touchSlop
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: return null
        if (!change.pressed || change.isConsumed) return null
        val delta = change.position - down.position
        if (abs(delta.y) >= slop && abs(delta.y) >= abs(delta.x)) return null
        if (abs(delta.x) >= slop) {
            if (!motion.canDrag(delta.x)) return null
            change.consume()
            return change
        }
    }
}
