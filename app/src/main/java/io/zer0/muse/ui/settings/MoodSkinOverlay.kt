package io.zer0.muse.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import io.zer0.muse.ui.theme.MoodSkinColors
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion

/**
 * B6-02: pelle-d-umore 全屏情绪皮肤 overlay。
 *
 * 渲染在消息列表背后，按当前最后一条助手消息的 moodSkin 切换氛围色。
 * rage/rage2/desire/vuoto/moonlight 各有独立渐变，切换时只做一次轻微显现。
 */
@Composable
fun MoodSkinOverlay(skin: String?) {
    if (skin == null || skin == "off") return

    val colors = MoodSkinColors.overlays[skin] ?: MoodSkinColors.defaultOverlay
    val gradientBrush = remember(colors) { Brush.verticalGradient(colors) }

    val reduced = MuseMotion.isReducedMotion()
    val reveal = remember(skin, reduced) { Animatable(if (reduced) 1f else 0f) }
    val enter = MuseMotion.tween<Float>(MuseAnimation.SLOW_MS)
    LaunchedEffect(reveal) {
        if (!reduced) reveal.animateTo(1f, enter)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                drawRect(brush = gradientBrush, alpha = reveal.value)
            },
    )
}
