package io.zer0.muse.ui.common.form

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.kyant.backdrop.backdrops.LayerBackdrop
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.glassSurfaceModifier
import io.zer0.muse.ui.theme.pill

@Composable
internal fun MuseSearchBar(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    floating: Boolean = false,
    backdrop: LayerBackdrop? = null,
) {
    val shape = MaterialTheme.shapes.pill
    val colors = MaterialTheme.colorScheme
    val glassConfig = LocalLiquidGlass.current
    val surfaceColor = colors.surface
    val foreground = if (floating && glassConfig.enabled) colors.onSurface else colors.onSurfaceVariant
    val material = if (floating) {
        glassSurfaceModifier(shape, surfaceColor, glassConfig, backdrop = backdrop, role = io.zer0.muse.ui.theme.GlassRole.COMPOSER)
    } else {
        Modifier.background(surfaceColor, shape)
    }
    Box(
        modifier = modifier.fillMaxWidth().height(MusePaddings.searchBarHeight)
            .then(material).clip(shape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MuseSpacing.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MuseIcons.search,
                contentDescription = null,
                tint = foreground,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = foreground,
                modifier = Modifier.padding(start = MuseSpacing.sm),
            )
        }
    }
}
