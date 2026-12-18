package io.zer0.muse.ui.common.surface

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.glassSurfaceModifier
import io.zer0.muse.ui.theme.semiLarge

/**
 * Muse 岛规范组件 — 所有悬浮式 UI 组件(引用块/提示条/工具胶囊等)统一用此样式。
 */
@Composable
fun MuseIsland(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = MuseShapes.semiLarge,
    backgroundAlpha: Float = 0.45f,
    content: @Composable BoxScope.() -> Unit,
) {
    val glassConfig = LocalLiquidGlass.current
    val glassMod = if (glassConfig.enabled) {
        glassSurfaceModifier(
            shape = shape,
            surfaceColor = MaterialTheme.colorScheme.surface,
            config = glassConfig,
            role = GlassRole.CONTROL,
        )
    } else {
        Modifier
    }
    Surface(
        color = if (glassConfig.enabled) Color.Transparent else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = backgroundAlpha),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = shape,
        tonalElevation = if (glassConfig.enabled) MuseElevation.none else MuseElevation.low,
        shadowElevation = if (glassConfig.enabled) MuseElevation.none else MuseElevation.medium,
        modifier = modifier.then(glassMod),
    ) {
        Box(modifier = Modifier, content = content)
    }
}
