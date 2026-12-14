package io.zer0.muse.ui.onboarding

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion

@Composable
internal fun <Destination> OnboardingTransition(
    destination: Destination,
    label: String,
    order: ((Destination) -> Int)? = null,
    content: @Composable (Destination, Boolean) -> Unit,
) {
    val reducedMotion = MuseMotion.isReducedMotion()
    val startToEnd = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    AnimatedContent(
        targetState = destination,
        modifier = Modifier.fillMaxSize().clipToBounds(),
        transitionSpec = {
            if (reducedMotion) {
                (EnterTransition.None togetherWith ExitTransition.None).using(null)
            } else {
                val direction = if (order != null && order(targetState) < order(initialState)) -startToEnd else startToEnd
                val enter = MuseMotion.fadeEnter(MuseAnimation.NAV_HORIZONTAL_MS)
                val exit = MuseMotion.fadeExit(MuseAnimation.NAV_HORIZONTAL_MS)
                if (order == null) {
                    (enter togetherWith exit).using(null)
                } else {
                    val slide = MuseMotion.tweenSpec<IntOffset>(
                        MuseAnimation.NAV_HORIZONTAL_MS,
                        MuseAnimation.EaseOutCubic,
                    )
                    val enterSlide = slideInHorizontally(slide) { width ->
                        (width * MuseAnimation.SLIDE_FRACTION_PAGE * direction).toInt()
                    }
                    val exitSlide = slideOutHorizontally(slide) { width ->
                        (-width * MuseAnimation.SLIDE_FRACTION_PAGE * direction).toInt()
                    }
                    ((enter + enterSlide) togetherWith (exit + exitSlide)).using(null)
                }
            }
        },
        label = label,
    ) { displayed ->
        val active = displayed == destination
        OnboardingTransitionLayer(active, restoreFocus = order != null) { content(displayed, active) }
    }
}

@Composable
private fun OnboardingTransitionLayer(active: Boolean, restoreFocus: Boolean, content: @Composable () -> Unit) {
    val owner = LocalOnBackPressedDispatcherOwner.current
    // Keep the old composition for an interrupted transition without exposing its back handlers.
    val inactiveOwner = remember(owner) {
        owner?.let { current ->
            object : OnBackPressedDispatcherOwner {
                override val lifecycle get() = current.lifecycle
                override val onBackPressedDispatcher = OnBackPressedDispatcher()
            }
        }
    }
    val inactiveInput = if (active) {
        Modifier
    } else {
        Modifier
            .clearAndSetSemantics { hideFromAccessibility() }
            .onPreviewKeyEvent { true }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
            }
    }
    val focus = if (restoreFocus) Modifier.focusRestorer(FocusRequester.Default).focusGroup() else Modifier
    val layer: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize().then(inactiveInput).then(focus)) { content() }
    }
    val dispatcherOwner = if (active) owner else inactiveOwner
    if (dispatcherOwner != null) {
        CompositionLocalProvider(LocalOnBackPressedDispatcherOwner provides dispatcherOwner, content = layer)
    } else {
        layer()
    }
}
