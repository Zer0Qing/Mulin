package io.zer0.muse.ui.common.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.minimumReadableCoverage
import io.zer0.muse.ui.theme.readableTextColor

internal data class MoodCardColors(
    val surface: Color,
    val foreground: Color,
    val contentBackdrop: Color,
    val textSurface: Color,
)

internal fun resolveMoodCardColors(base: Color, ink: Color, translucent: Boolean, hasCustomBackdrop: Boolean): MoodCardColors {
    val solid = base.copy(alpha = 1f)
    val foreground = readableTextColor(ink.copy(alpha = 1f), solid)
    if (!translucent && !hasCustomBackdrop) {
        return MoodCardColors(Color.Transparent, foreground, Color.Unspecified, solid)
    }
    // Artwork scrolls behind the card, so use the lowest-contrast composite for Markdown colors.
    val coverage = minimumReadableCoverage(solid, foreground, MuseAlpha.glassSurface, reflection = 0f)
    val tint = solid.copy(alpha = coverage)
    val leastReadableBackdrop = if (solid.luminance() > foreground.luminance()) Color.Black else Color.White
    val textSurface = tint.compositeOver(leastReadableBackdrop)
    return if (translucent) {
        MoodCardColors(tint, foreground, Color.Unspecified, textSurface)
    } else {
        MoodCardColors(Color.Transparent, foreground, tint, textSurface)
    }
}
