package io.zer0.muse.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.progressSemantics
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.ui.common.state.MuseProgressDefaults
import io.zer0.muse.ui.navigation.MuseTransitions
import io.zer0.muse.ui.onboarding.TransitionInputLayer
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors

private val settledFeedback: State<Float> = mutableStateOf(0f)

@Composable
internal fun <T> rememberSettingsFeedback(value: T, onFirstDisplay: Boolean = false): State<Float> {
    val reduced = MuseMotion.isReducedMotion()
    val fade = MuseMotion.tween<Float>(MuseAnimation.FAST_MS, easing = MuseAnimation.EaseOutCubic)
    val previous = remember { mutableStateOf(value) }
    val strength = remember { Animatable(if (onFirstDisplay && !reduced) 1f else 0f) }
    LaunchedEffect(value, reduced) {
        val changed = previous.value != value
        previous.value = value
        if (reduced) {
            strength.snapTo(0f)
        } else {
            if (changed) strength.snapTo(1f)
            if (strength.value > 0f) strength.animateTo(0f, fade)
        }
    }
    return if (reduced) settledFeedback else strength.asState()
}

internal fun Modifier.settingsFeedback(strength: State<Float>, color: Color): Modifier = drawWithContent {
    val alpha = strength.value * MuseAlpha.pressedOverlay
    if (alpha > 0f) drawRect(color.copy(alpha = alpha))
    drawContent()
}

@Composable
internal fun SettingsDownloadProgress(progress: Float?, modifier: Modifier = Modifier) {
    val fraction = progress?.takeIf(Float::isFinite)?.coerceIn(0f, 1f)
    val reduced = MuseMotion.isReducedMotion()
    val easing = MuseMotion.tween<Float>(MuseAnimation.FAST_MS, easing = MuseAnimation.EaseOutCubic)
    val bar = MaterialTheme.accentColors.accent
    val track = MuseActionColors.neutralContainer
    val target = fraction ?: 0f
    val fill = remember { Animatable(target) }
    val previous = remember { mutableStateOf(fraction) }
    LaunchedEffect(fraction, reduced) {
        val last = previous.value
        if (fraction == null || reduced || last == null || fraction <= last) {
            fill.snapTo(target)
            previous.value = fraction
        } else {
            previous.value = fraction
            fill.animateTo(target, easing)
        }
    }

    val progressModifier = if (fraction == null) Modifier.progressSemantics() else Modifier.progressSemantics(fraction)
    Canvas(modifier.then(progressModifier).fillMaxWidth().height(MuseProgressDefaults.trackHeight)) {
        val radius = CornerRadius(size.height / 2f)
        drawRoundRect(color = track, cornerRadius = radius)
        // Semantics and text report the latest receipt. A reset also takes effect in drawing before the effect runs.
        val last = previous.value
        val drawn = if (reduced || last == null || target < last) target else fill.value.coerceAtMost(target)
        if (drawn > 0f) {
            val width = size.width * drawn
            drawRoundRect(
                color = bar,
                topLeft = Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f, 0f),
                size = Size(width, size.height),
                cornerRadius = radius,
            )
        }
    }
}

@Composable
internal fun SettingsProgressStatus(
    message: String,
    modifier: Modifier = Modifier,
    progress: Float? = null,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(message, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        SettingsDownloadProgress(progress = progress)
    }
}

/** 只用于没有独立导航目的地的设置子页。 */
@Composable
internal fun <T : Any> SettingsSubPageTransition(destination: T, overview: T, content: @Composable (T) -> Unit) {
    val direction = LocalLayoutDirection.current
    val reduced = MuseMotion.isReducedMotion()
    val pages = rememberSaveableStateHolder()
    AnimatedContent(
        targetState = destination,
        transitionSpec = {
            val transform = when {
                reduced -> EnterTransition.None togetherWith ExitTransition.None
                targetState == overview -> MuseTransitions.horizontalPopEnter(direction) togetherWith
                    MuseTransitions.horizontalPushPopExit(direction)
                else -> MuseTransitions.horizontalPushEnter(direction) togetherWith
                    MuseTransitions.horizontalPushExit(direction)
            }
            transform.using(null)
        },
        label = "settingsSubPage",
    ) { page ->
        TransitionInputLayer(active = page == destination, restoreFocus = true) {
            pages.SaveableStateProvider(page) { content(page) }
        }
    }
}
