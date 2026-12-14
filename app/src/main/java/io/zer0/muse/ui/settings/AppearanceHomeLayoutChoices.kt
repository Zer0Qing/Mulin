package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.screen.MuseClassicHomeTabLabels
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseHomeLayoutPreviewSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill

@get:StringRes
internal val HomeLayoutMode.labelResource: Int
    get() = when (this) {
        HomeLayoutMode.CLASSIC -> R.string.settings_home_layout_classic
        HomeLayoutMode.DRAWER -> R.string.settings_home_layout_drawer
        HomeLayoutMode.MUSE_CLASSIC -> R.string.settings_home_layout_muse_classic
    }

@Composable
internal fun MuseClassicHomeLayoutSketch(selected: Boolean, page: Int = 0) {
    val colors = MaterialTheme.colorScheme
    val rule = colors.outlineVariant
    val shape = MuseShapes.medium
    val startPage = page.coerceIn(MuseClassicHomeTabLabels.indices)
    Box(
        Modifier.fillMaxWidth().height(MuseHomeLayoutPreviewSizes.thumbnailHeight)
            .clip(shape)
            .background(colors.background)
            .border(MuseBorderWidth.thin, if (selected) colors.primary else rule, shape)
            .clearAndSetSemantics {},
    ) {
        Column(Modifier.fillMaxWidth().padding(MuseSpacing.sm), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(MuseIcons.user, null, Modifier.size(MuseSpacing.md), tint = colors.onSurfaceVariant)
                Row(
                    Modifier.weight(1f).clip(MuseShapes.pill)
                        .background(colors.surfaceContainer).padding(MuseSpacing.xxs),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                ) {
                    MuseClassicHomeTabLabels.indices.forEach { index ->
                        Box(
                            Modifier.weight(1f).height(MuseSpacing.sm).clip(MuseShapes.pill)
                                .background(if (index == startPage) MuseActionColors.container else rule),
                        )
                    }
                }
                if (startPage == 1) Icon(MuseIcons.computer, null, Modifier.size(MuseSpacing.md), tint = colors.onSurfaceVariant)
                Icon(MuseIcons.moreHorizontal, null, Modifier.size(MuseSpacing.md), tint = colors.onSurfaceVariant)
            }
            when (startPage) {
                0 -> {
                    Box(Modifier.fillMaxWidth(0.52f).height(MuseSpacing.sm).clip(MuseShapes.pill).background(rule))
                    Box(Modifier.fillMaxWidth(0.36f).height(MuseSpacing.xs).clip(MuseShapes.pill).background(rule))
                    Box(
                        Modifier.fillMaxWidth().height(MuseSpacing.xl).clip(shape).background(colors.surface)
                            .border(MuseBorderWidth.hairline, rule, shape),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        repeat(3) { Box(Modifier.size(MuseSpacing.sm).background(rule, CircleShape)) }
                    }
                    repeat(2) { Box(Modifier.fillMaxWidth().height(MuseSpacing.sm).background(colors.surfaceContainer, shape)) }
                }
                1 -> {
                    Box(Modifier.align(Alignment.CenterHorizontally).size(MuseSpacing.lg).background(rule, CircleShape))
                    Box(Modifier.fillMaxWidth(0.64f).height(MuseSpacing.lg).background(colors.surfaceContainer, shape))
                    Box(
                        Modifier.align(Alignment.End).fillMaxWidth(0.5f).height(MuseSpacing.md)
                            .background(MuseActionColors.container, shape),
                    )
                }
                2 -> repeat(3) {
                    Box(Modifier.fillMaxWidth().height(MuseSpacing.xl).background(colors.surfaceContainer, shape))
                }
            }
        }
        if (startPage == 0) {
            Row(
                Modifier.align(Alignment.BottomEnd).padding(MuseSpacing.xs).clip(MuseShapes.pill)
                    .background(colors.surfaceContainerHigh).padding(horizontal = MuseSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(MuseIcons.calendarTime, MuseIcons.edit, MuseIcons.languages).forEach { icon ->
                    Icon(icon, null, Modifier.size(MuseSpacing.sm), tint = colors.onSurfaceVariant)
                }
                Icon(
                    MuseIcons.plus,
                    null,
                    Modifier.size(MuseSpacing.lg).background(MuseActionColors.container, CircleShape).padding(MuseSpacing.xxs),
                    tint = MuseActionColors.content,
                )
            }
        } else if (startPage == 1) {
            Box(
                Modifier.align(Alignment.BottomCenter).padding(MuseSpacing.sm).fillMaxWidth().height(MuseSpacing.md)
                    .background(colors.surfaceContainer, MuseShapes.pill),
            )
        }
    }
}
