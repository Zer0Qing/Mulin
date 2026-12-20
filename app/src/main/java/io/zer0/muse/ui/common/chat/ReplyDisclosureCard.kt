package io.zer0.muse.ui.common.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.zer0.muse.ui.theme.LocalMuseHighContrast
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseShapes

internal val LocalMoodCardHasCustomBackdrop = compositionLocalOf { false }

internal enum class ReplyDisclosureSurfaceStyle {
    /** 带底板的对话块卡片。 */
    CARD,

    /** 无框轻声：去掉底板与描边；半透明背景开关打开时铺整块半透明遮罩，关闭时仅文字自带底衬。 */
    GHOST,
}

/** 轻声卡片只在「半透明背景」开关打开时铺整块半透明遮罩；关闭时仅由文字底衬保证可读。 */
internal fun ghostCardBackdrop(colors: MoodCardColors, translucentBackground: Boolean): Color? =
    colors.surface.takeIf { translucentBackground }

@Composable
internal fun ReplyDisclosureCard(
    translucentBackground: Boolean,
    modifier: Modifier = Modifier,
    style: ReplyDisclosureSurfaceStyle = ReplyDisclosureSurfaceStyle.CARD,
    content: @Composable (MoodCardColors) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val hasCustomBackdrop = LocalMoodCardHasCustomBackdrop.current
    val highContrast = LocalMuseHighContrast.current
    val neutral = MuseBubbleStyles.isMonoBubbleTheme()

    if (style == ReplyDisclosureSurfaceStyle.GHOST) {
        val base = if (highContrast) scheme.surface else scheme.background
        val ink = if (highContrast) scheme.onSurface else scheme.onBackground
        val colors = remember(base, ink, translucentBackground, hasCustomBackdrop) {
            resolveMoodCardColors(base, ink, translucentBackground, hasCustomBackdrop)
        }
        val container = if (ghostCardBackdrop(colors, translucentBackground) != null) {
            Modifier.background(colors.surface, MuseShapes.medium)
        } else {
            Modifier
        }
        Box(modifier = modifier.then(container)) {
            content(colors)
        }
        return
    }

    val base = when {
        !translucentBackground -> scheme.background
        highContrast -> scheme.surface
        neutral -> scheme.surfaceVariant
        else -> scheme.primaryContainer
    }
    val ink = when {
        !translucentBackground -> scheme.onBackground
        highContrast -> scheme.onSurface
        neutral -> scheme.onSurfaceVariant
        else -> scheme.onPrimaryContainer
    }
    val colors = remember(base, ink, translucentBackground, hasCustomBackdrop) {
        resolveMoodCardColors(base, ink, translucentBackground, hasCustomBackdrop)
    }
    val borderColor = when {
        highContrast -> scheme.outline
        neutral -> scheme.outlineVariant
        else -> scheme.primary.copy(alpha = MuseAlpha.statusTint)
    }

    Surface(
        color = colors.surface,
        contentColor = colors.foreground,
        shape = MuseShapes.medium,
        tonalElevation = MuseElevation.none,
        border = if (translucentBackground) BorderStroke(MuseBorderWidth.hairline, borderColor) else null,
        modifier = modifier,
    ) {
        content(colors)
    }
}
