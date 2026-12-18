package io.zer0.muse.ui.chat

import androidx.compose.animation.core.Animatable
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawOutline
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseShapes
import kotlinx.coroutines.delay

@Composable
internal fun rememberChatMessageLocationCue(rowKey: String?): Modifier {
    val strength = remember(rowKey) { Animatable(0f) }
    val reducedMotion = MuseMotion.isReducedMotion()
    val rise = MuseMotion.tween<Float>(MuseAnimation.FAST_MS, easing = MuseAnimation.EaseOutCubic)
    val fade = MuseMotion.tween<Float>(MuseAnimation.NORMAL_MS)
    LaunchedEffect(rowKey, reducedMotion, rise, fade) {
        if (rowKey != null && !reducedMotion) {
            strength.animateTo(1f, rise)
            delay(MuseAnimation.FAST_NORMAL_MS.toLong())
            strength.animateTo(0f, fade)
        }
    }
    val tint = MaterialTheme.colorScheme.primary
    return Modifier.drawBehind {
        val fraction = if (reducedMotion) 1f else strength.value
        if (rowKey != null && fraction > 0f) {
            drawOutline(
                outline = MuseShapes.medium.createOutline(size, layoutDirection, this),
                color = tint.copy(alpha = MuseAlpha.statusTint * fraction),
            )
        }
    }
}
