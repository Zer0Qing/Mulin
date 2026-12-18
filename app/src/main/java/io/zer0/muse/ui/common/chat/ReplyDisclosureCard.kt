package io.zer0.muse.ui.common.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import io.zer0.muse.ui.theme.LocalMuseHighContrast
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBubbleStyles
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseShapes

internal val LocalMoodCardHasCustomBackdrop = compositionLocalOf { false }

@Composable
internal fun ReplyDisclosureCard(
    translucentBackground: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (MoodCardColors) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val hasCustomBackdrop = LocalMoodCardHasCustomBackdrop.current
    val highContrast = LocalMuseHighContrast.current
    val neutral = MuseBubbleStyles.isMonoBubbleTheme()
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
