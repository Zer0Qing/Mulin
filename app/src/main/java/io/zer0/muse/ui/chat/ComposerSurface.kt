package io.zer0.muse.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import io.zer0.muse.ui.common.form.inputOutline
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.composer
import io.zer0.muse.ui.theme.glassSurfaceModifier

/** 普通对话与助手共用输入栏外框，内部编辑器保持透明。 */
@Composable
internal fun ComposerSurface(
    modifier: Modifier,
    focused: Boolean,
    glassConfig: LiquidGlassConfig?,
    useTonalContainer: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val shape = MuseShapes.composer
    val container = if (useTonalContainer) colors.surfaceContainerLow else colors.surface
    val glass = glassConfig?.takeIf { it.enabled }
    val material = if (glass == null) {
        Modifier
    } else {
        glassSurfaceModifier(
            shape = shape,
            surfaceColor = if (useTonalContainer) colors.surfaceContainer else colors.surface,
            config = glass,
            role = GlassRole.COMPOSER,
        )
    }
    Surface(
        modifier = modifier.then(material),
        shape = shape,
        color = if (glass == null) container else Color.Transparent,
        contentColor = colors.onSurface,
        border = if (glass != null) null else BorderStroke(
            width = if (focused) MuseBorderWidth.thin else MuseBorderWidth.hairline,
            color = colors.inputOutline(focused),
        ),
        shadowElevation = if (glass == null) MuseElevation.medium else MuseElevation.none,
        content = content,
    )
}
