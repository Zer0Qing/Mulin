package io.zer0.muse.ui.theme

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/** Floating controls share the same fill and keep their theme foreground. */
@Suppress("FunctionNaming", "LongParameterList")
@Composable
fun GlassIsland(
    config: LiquidGlassConfig,
    shape: Shape,
    solidColor: Color,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    role: GlassRole = GlassRole.CONTROL,
    content: @Composable BoxScope.() -> Unit,
) {
    val base = glassSurfaceModifier(shape, solidColor, config, role = role)
    val contentColor = if (config.enabled || config.highContrast) MaterialTheme.colorScheme.onSurface else LocalContentColor.current
    Box(modifier = modifier.then(base).clip(shape).padding(contentPadding)) {
        CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
    }
}
