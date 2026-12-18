package io.zer0.muse.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.ui.common.safeFraction
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

private const val WAVEFORM_BARS = 14
private const val MINIMUM_SAMPLE_HEIGHT = 0.16f
private const val CANCEL_WAVE_COMPRESSION = 0.70f
private const val WAVEFORM_WIDTH_FRACTION = 0.25f

@Composable
internal fun Modifier.voiceDraftArrival(arrival: Int): Modifier {
    if (MuseMotion.isReducedMotion()) return this
    val shown = remember { Animatable(1f) }
    val spec = MuseMotion.tween<Float>(MuseAnimation.NORMAL_MS)
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    LaunchedEffect(arrival) {
        if (arrival != 0) {
            shown.snapTo(0f)
            shown.animateTo(1f, spec)
        }
    }
    return graphicsLayer {
        translationX = MuseSpacing.md.toPx() * (1f - shown.value) * direction
    }
}

@Composable
internal fun VoiceComposerWave(amplitudes: State<List<Float>>, cancelApproach: () -> Float) {
    if (MuseMotion.isReducedMotion()) return
    val expansion = remember { Animatable(0f) }
    val spec = MuseMotion.tween<Float>(MuseAnimation.FAST_NORMAL_MS, easing = MuseAnimation.EaseOutCubic)
    val colors = MaterialTheme.colorScheme
    LaunchedEffect(spec) { expansion.animateTo(1f, spec) }

    Canvas(Modifier.fillMaxWidth(WAVEFORM_WIDTH_FRACTION).height(MuseIconSizes.waveformHeight)) {
        val expanded = expansion.value
        val samples = amplitudes.value
        if (expanded <= 0f || samples.isEmpty()) return@Canvas

        val approach = cancelApproach()
        val color = lerp(colors.primary, colors.onErrorContainer, approach)
        val spread = expanded * (1f - approach * CANCEL_WAVE_COMPRESSION)
        val barWidth = MuseIconSizes.waveformBarWidth.toPx().coerceAtMost(size.width)
        val stride = minOf(
            barWidth + MusePaddings.tinyGap.toPx(),
            (size.width - barWidth) / (WAVEFORM_BARS - 1),
        )
        val rtl = layoutDirection == LayoutDirection.Rtl
        val radius = CornerRadius(MuseIconSizes.waveformBarRadius.toPx())
        repeat(minOf(samples.size, WAVEFORM_BARS)) { index ->
            val sample = samples[samples.lastIndex - index].safeFraction(MINIMUM_SAMPLE_HEIGHT, MINIMUM_SAMPLE_HEIGHT)
            val height = size.height * sample * spread
            val distance = stride * index * spread
            val x = if (rtl) distance else size.width - barWidth - distance
            drawRoundRect(
                color = color,
                topLeft = Offset(x, (size.height - height) / 2f),
                size = Size(barWidth, height),
                cornerRadius = radius,
                alpha = expanded,
            )
        }
    }
}
