package io.zer0.muse.ui.settings

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.coroutines.launch
import kotlin.math.hypot
import kotlin.math.max

@Stable
internal class ThemePreviewSelection {
    private var lastSelection by mutableStateOf<Pair<String, Offset?>?>(null)

    fun select(themeId: String, point: Offset?) {
        lastSelection = themeId to point
    }

    fun originFor(themeId: String?): Offset? =
        lastSelection?.takeIf { it.first == themeId }?.second
}

internal val LocalThemePreviewSelection = compositionLocalOf<ThemePreviewSelection?> { null }

private class PaletteLayer<T>(
    val palette: T,
    val origin: Offset?,
) {
    val reveal = Animatable(0f)
}

/**
 * Each layer draws its entire palette, keeping text and icons paired with the
 * background they were designed for even at the moving boundary.
 */
@Composable
internal fun <T> ThemePaletteReveal(
    palette: T,
    originInWindow: Offset?,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.(T) -> Unit,
) {
    val reducedMotion = MuseMotion.isReducedMotion()
    val spec = MuseMotion.tween<Float>(MuseAnimation.NORMAL_MS)
    val scope = rememberCoroutineScope()
    var base by remember { mutableStateOf(palette) }
    val layers = remember { mutableStateListOf<PaletteLayer<T>>() }
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    LaunchedEffect(palette, reducedMotion) {
        if (reducedMotion) {
            layers.clear()
            base = palette
        } else if (palette != (layers.lastOrNull()?.palette ?: base)) {
            val origin = originInWindow?.takeIf { it.isSpecified && it.isFinite }
                ?.let { point -> coordinates?.takeIf { it.isAttached }?.windowToLocal(point) }
            val layer = PaletteLayer(palette, origin)
            layers.add(layer)
            scope.launch {
                layer.reveal.animateTo(1f, animationSpec = spec)
                val index = layers.indexOf(layer)
                if (index >= 0) {
                    base = layer.palette
                    layers.subList(0, index + 1).clear()
                }
            }
        }
    }
    if (reducedMotion) {
        Box(modifier, content = { content(palette) })
        return
    }
    Box(modifier.onGloballyPositioned { coordinates = it }) {
        Box(
            Modifier.then(
                if (layers.isEmpty()) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() },
            ),
        ) { content(base) }
        layers.forEachIndexed { index, layer ->
            key(layer) {
                val semantics = if (index == layers.lastIndex) Modifier
                else Modifier.clearAndSetSemantics { hideFromAccessibility() }
                Box(
                    Modifier
                        .matchParentSize()
                        .drawWithCache {
                            val center = layer.origin?.let {
                                Offset(it.x.coerceIn(0f, size.width), it.y.coerceIn(0f, size.height))
                            } ?: size.center
                            val radius = hypot(max(center.x, size.width - center.x), max(center.y, size.height - center.y))
                            val path = Path()
                            onDrawWithContent {
                                val fraction = layer.reveal.value
                                if (fraction >= 1f) {
                                    drawContent()
                                } else if (fraction > 0f) {
                                    path.rewind()
                                    path.addOval(Rect(center, radius * fraction))
                                    clipPath(path) { this@onDrawWithContent.drawContent() }
                                }
                            }
                        }
                        .then(semantics),
                ) { content(layer.palette) }
            }
        }
    }
}
