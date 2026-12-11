package io.zer0.muse.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.ui.common.safeFraction
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing

private const val WAVEFORM_BARS = 14

internal val VoiceComposerWaveWidth =
    (MuseIconSizes.waveformBarWidth + MusePaddings.tinyGap) * WAVEFORM_BARS

// Some engines set Listening during the handshake. Only PCM samples confirm capture.
internal fun hasVoiceCapture(status: ASRStatus, amplitudes: List<Float>): Boolean =
    amplitudes.isNotEmpty() && (status == ASRStatus.Listening || status == ASRStatus.Reconnecting)

@Composable
internal fun rememberVoiceComposerExpansion(captured: Boolean): State<Float> =
    animateFloatAsState(
        targetValue = if (captured) 1f else 0f,
        animationSpec = MuseMotion.tween(MuseAnimation.NORMAL_MS),
        label = "voiceComposerWave",
    )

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
internal fun Modifier.voiceComposerWave(
    expansion: State<Float>,
    amplitudes: List<Float>,
    cancelApproach: () -> Float,
    cancelling: Boolean,
): Modifier {
    val reducedMotion = MuseMotion.isReducedMotion()
    val color = if (cancelling) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    val previousSamples = remember { mutableStateOf(emptyList<Float>()) }
    SideEffect {
        if (amplitudes.isNotEmpty()) previousSamples.value = amplitudes.takeLast(WAVEFORM_BARS)
    }
    return drawWithContent {
        drawContent()
        val expanded = expansion.value
        if (expanded <= 0f) return@drawWithContent

        val tightening = if (reducedMotion) 1f else 1f - cancelApproach() * 0.78f
        val spread = expanded * tightening
        val anchorInset = MuseIconSizes.touchTarget.toPx() / 2f
        val startAtRight = layoutDirection == LayoutDirection.Ltr
        val anchor = if (startAtRight) size.width - anchorInset else anchorInset
        val direction = if (startAtRight) -1f else 1f
        val barWidth = MuseIconSizes.waveformBarWidth.toPx()
        val stride = minOf(
            barWidth + MusePaddings.tinyGap.toPx(),
            ((size.width - anchorInset) / (WAVEFORM_BARS - 1)).coerceAtLeast(0f),
        )
        val barRadius = CornerRadius(MuseIconSizes.waveformBarRadius.toPx())
        val samples = previousSamples.value
        repeat(WAVEFORM_BARS) { index ->
            val sample = if (reducedMotion) 0.24f
                else samples.getOrNull(samples.lastIndex - index)?.safeFraction(min = 0.16f, fallback = 0.16f) ?: 0.16f
            val height = MuseIconSizes.waveformHeight.toPx() * sample * expanded * tightening
            val center = anchor + direction * stride * index * spread
            drawRoundRect(
                color = color,
                topLeft = Offset(center - barWidth / 2f, (size.height - height) / 2f),
                size = Size(barWidth, height),
                cornerRadius = barRadius,
                alpha = expanded,
            )
        }
    }
}
