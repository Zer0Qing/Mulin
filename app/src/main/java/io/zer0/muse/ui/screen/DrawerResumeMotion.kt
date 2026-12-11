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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import io.zer0.muse.ui.common.animation.LocalMuseSharedScope
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

internal class DrawerResumeMotion(
    val transition: Transition<Boolean>,
    val openness: State<Float>,
)

@Composable
internal fun rememberDrawerResumeMotion(
    open: Boolean,
    canReturnToDrawer: Boolean,
    onReturnToDrawer: () -> Unit,
): DrawerResumeMotion {
    val state = remember { SeekableTransitionState(open) }
    val scope = rememberCoroutineScope()
    val transition = rememberTransition(state, label = "resumeDrawer")
    val reducedMotion = MuseMotion.isReducedMotion()
    val openness = transition.animateFloat(
        transitionSpec = { MuseMotion.tweenSpec(MuseAnimation.NORMAL_MS, easing = LinearEasing) },
        label = "drawerOpenness",
    ) { shown -> if (shown) 1f else 0f }
    val settle = MuseMotion.tween<Float>(MuseAnimation.NORMAL_MS)
    LaunchedEffect(open, reducedMotion) {
        if (reducedMotion) state.snapTo(open) else state.animateTo(open, settle)
    }
    PredictiveBackHandler(enabled = canReturnToDrawer && !open) { events ->
        try {
            events.collect { event ->
                if (!reducedMotion) state.seekTo(event.progress.coerceIn(0f, 1f), targetState = true)
            }
            onReturnToDrawer()
        } catch (cancelled: CancellationException) {
            if (!reducedMotion) {
                scope.launch { state.animateTo(false, settle) }
            }
            throw cancelled
        }
    }
    return remember(transition, openness) { DrawerResumeMotion(transition, openness) }
}

@Composable
internal fun Modifier.drawerResumeTitle(
    sessionId: String?,
    visibilityScope: AnimatedVisibilityScope?,
): Modifier {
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
