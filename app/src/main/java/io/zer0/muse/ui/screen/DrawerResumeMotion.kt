package io.zer0.muse.ui.screen

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import io.zer0.muse.ui.common.animation.LocalMuseSharedScope
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull

internal class DrawerResumeMotion(
    val transition: Transition<Boolean>,
    val openness: State<Float>,
) {
    private var gestureOpenness by mutableStateOf<Float?>(null)
    private var gestureStart = 0f
    val isTracking by derivedStateOf { gestureOpenness != null }

    fun beginGesture() {
        gestureStart = openness.value
        gestureOpenness = gestureStart
    }

    fun dragBy(delta: Float) {
        gestureOpenness = ((gestureOpenness ?: return) + delta).coerceIn(0f, 1f)
    }

    fun seekBack(progress: Float, opening: Boolean) {
        gestureOpenness = drawerBackOpenness(gestureStart, progress, opening)
    }

    fun shouldClose(threshold: Float): Boolean = gestureStart - (gestureOpenness ?: gestureStart) >= threshold

    fun endGesture() {
        gestureOpenness = null
    }

    suspend fun trackGesture(seek: suspend (Float) -> Unit) {
        snapshotFlow { gestureOpenness }.filterNotNull().collect { seek(it) }
    }
}

internal fun drawerBackOpenness(start: Float, progress: Float, opening: Boolean): Float {
    val end = if (opening) 1f else 0f
    return start + (end - start) * progress.coerceIn(0f, 1f)
}

@Composable
internal fun rememberDrawerResumeMotion(open: Boolean, canReturnToDrawer: Boolean, onReturnToDrawer: () -> Unit): DrawerResumeMotion {
    val state = remember { SeekableTransitionState(open) }
    val transition = rememberTransition(state, label = "resumeDrawer")
    val reducedMotion = MuseMotion.isReducedMotion()
    val openness = transition.animateFloat(
        transitionSpec = { MuseMotion.tweenSpec(MuseAnimation.NORMAL_MS, easing = LinearEasing) },
        label = "drawerOpenness",
    ) { shown -> if (shown) 1f else 0f }
    val motion = remember(transition, openness) { DrawerResumeMotion(transition, openness) }
    val settle = MuseMotion.tween<Float>(if (open) MuseAnimation.NORMAL_MS else MuseAnimation.FAST_NORMAL_MS)
    val tracking = motion.isTracking
    LaunchedEffect(open, reducedMotion, tracking, settle) {
        when {
            reducedMotion -> state.snapTo(open)
            tracking -> motion.trackGesture { value ->
                val fromOpen = state.currentState
                state.seekTo(if (fromOpen) 1f - value else value, targetState = !fromOpen)
            }
            else -> state.animateTo(open, settle)
        }
    }
    DrawerPredictiveBack(enabled = canReturnToDrawer && !open, opening = true, motion = motion, onCommit = onReturnToDrawer)
    return motion
}

@Composable
internal fun DrawerPredictiveBack(enabled: Boolean, opening: Boolean, motion: DrawerResumeMotion, onCommit: () -> Unit) {
    val commit by rememberUpdatedState(onCommit)
    PredictiveBackHandler(enabled = enabled) { events ->
        motion.beginGesture()
        try {
            events.collect { motion.seekBack(it.progress, opening) }
            commit()
        } finally {
            motion.endGesture()
        }
    }
}

@Composable
internal fun Modifier.drawerResumeTitle(sessionId: String?, visibilityScope: AnimatedVisibilityScope?): Modifier {
    val shared = LocalMuseSharedScope.current ?: return this
    if (sessionId.isNullOrBlank() || visibilityScope == null || MuseMotion.isReducedMotion()) return this
    val bounds = MuseMotion.tween<Rect>(MuseAnimation.NORMAL_MS)
    return with(shared) {
        sharedBounds(
            sharedContentState = rememberSharedContentState("drawer-resume-$sessionId"),
            animatedVisibilityScope = visibilityScope,
            enter = MuseMotion.fadeEnter(MuseAnimation.NORMAL_MS),
            exit = MuseMotion.fadeExit(MuseAnimation.NORMAL_MS),
            boundsTransform = BoundsTransform { _, _ -> bounds },
        )
    }
}
