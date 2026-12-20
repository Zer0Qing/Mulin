package io.zer0.muse.ui.screen

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.Transition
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
    val isShowing by derivedStateOf { openness.value > 0f || isTracking }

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
    // 唯一开度同时驱动画布、侧板与遮罩。反向从当前帧继续，退出任务不写终点。
    val progress = remember { Animatable(if (open) 1f else 0f) }
    val motion = remember(transition, progress) { DrawerResumeMotion(transition, progress.asState()) }
    val settle = MuseMotion.tween<Float>(if (open) MuseAnimation.NORMAL_MS else MuseAnimation.FAST_NORMAL_MS)
    val tracking = motion.isTracking
    LaunchedEffect(open, reducedMotion, tracking, settle) {
        val target = if (open) 1f else 0f
        when {
            reducedMotion -> progress.snapTo(target)
            tracking -> motion.trackGesture { progress.snapTo(it) }
            progress.value != target -> progress.animateTo(target, settle)
        }
    }
    // 共享标题仍需可寻址的可见性作用域，只跟随开度，不能反过来决定面板位置。
    LaunchedEffect(state, progress) {
        snapshotFlow { progress.value }.collect { value ->
            when (value) {
                0f -> state.snapTo(false)
                1f -> state.snapTo(true)
                else -> {
                    val fromOpen = state.currentState
                    state.seekTo(if (fromOpen) 1f - value else value, targetState = !fromOpen)
                }
            }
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
