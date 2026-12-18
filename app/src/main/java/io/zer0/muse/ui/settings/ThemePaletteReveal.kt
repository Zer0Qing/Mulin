package io.zer0.muse.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import io.zer0.muse.ui.theme.LocalMuseThemeId
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.accentColors
import kotlin.math.hypot
import kotlin.math.max

@Stable
internal class ThemePreviewSelection {
    private var lastSelection by mutableStateOf<Pair<String, Offset?>?>(null)

    fun select(themeId: String, point: Offset?) {
        lastSelection = themeId to point
    }

    fun originFor(themeId: String?): Offset? = lastSelection?.takeIf { it.first == themeId }?.second
}

internal val LocalThemePreviewSelection = compositionLocalOf<ThemePreviewSelection?> { null }

private class ThemePreviewPosition {
    var coordinates: LayoutCoordinates? = null
}

@Composable
internal fun Modifier.themePreviewFeedback(mode: String? = null): Modifier {
    val themeId = LocalMuseThemeId.current
    val accent = MaterialTheme.accentColors.accent
    val origin = LocalThemePreviewSelection.current?.originFor(themeId)
    val palette = Triple(accent, MaterialTheme.colorScheme.background, MaterialTheme.colorScheme.onBackground)
    val strength = rememberSettingsFeedback(Triple(themeId, palette, mode))
    val position = remember { ThemePreviewPosition() }

    // The new colors are already visible. The outline acknowledges the choice on the same preview.
    return onGloballyPositioned { position.coordinates = it }.drawWithContent {
        drawContent()
        val opacity = strength.value
        if (opacity > 0f) {
            val local = origin?.takeIf { it.isSpecified && it.isFinite }
                ?.let { point -> position.coordinates?.takeIf { it.isAttached }?.windowToLocal(point) }
                ?.takeIf { it.isSpecified && it.isFinite }
            val anchor = local?.let { Offset(it.x.coerceIn(0f, size.width), it.y.coerceIn(0f, size.height)) } ?: center
            val radius = hypot(max(anchor.x, size.width - anchor.x), max(anchor.y, size.height - anchor.y))
            clipRect {
                drawCircle(
                    color = accent,
                    radius = radius * (1f - opacity),
                    center = anchor,
                    alpha = opacity * MuseAlpha.handle,
                    style = Stroke(MuseBorderWidth.thick.toPx()),
                )
            }
        }
    }
}
