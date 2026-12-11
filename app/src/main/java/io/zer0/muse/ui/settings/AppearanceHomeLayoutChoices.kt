package io.zer0.muse.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseHomeLayoutPreviewSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceHomeLayoutChoices(
    selectedMode: HomeLayoutMode,
    modifier: Modifier = Modifier,
    onSelect: (HomeLayoutMode) -> Unit,
) {
    val largeText = LocalDensity.current.fontScale > 1.3f
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val stacked = largeText || maxWidth < MuseHomeLayoutPreviewSizes.minTwoColumnWidth
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            maxItemsInEachRow = if (stacked) 1 else 2,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            HomeLayoutMode.entries.forEach { mode ->
                val selected = mode == selectedMode
                Column(
                    modifier = Modifier.weight(1f)
                        .selectable(selected = selected, role = Role.RadioButton, onClick = { onSelect(mode) }),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    HomeLayoutSketch(drawer = mode == HomeLayoutMode.DRAWER, selected = selected)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            text = when (mode) {
                                HomeLayoutMode.CLASSIC -> stringResource(R.string.settings_home_layout_classic)
                                HomeLayoutMode.DRAWER -> stringResource(R.string.settings_home_layout_drawer)
                            },
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                        if (selected) {
                            Icon(MuseIcons.check, null, Modifier.size(MuseIconSizes.iconSmallTiny))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeLayoutSketch(drawer: Boolean, selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    val border = if (selected) colors.primary else colors.outlineVariant
    Box(
        modifier = Modifier.fillMaxWidth().aspectRatio(2f)
            .clip(MuseShapes.medium)
            .background(colors.surfaceContainer)
            .border(MuseBorderWidth.thin, border, MuseShapes.medium),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(0.68f).padding(MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            listOf(1f, 0.75f, 1f).forEach { width ->
                Box(Modifier.fillMaxWidth(width).height(MuseSpacing.xs).background(colors.outlineVariant))
            }
        }
        Row(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = MuseSpacing.sm)
                .fillMaxWidth(0.64f).height(MuseSpacing.md)
                .clip(MuseShapes.pill).background(colors.surface),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(3) { index ->
                val color = if (index == 0) colors.onSurface else colors.outlineVariant
                Box(Modifier.size(MuseSpacing.xxs).clip(CircleShape).background(color))
            }
        }
        if (drawer) {
            Column(
                modifier = Modifier.fillMaxWidth(0.6f).fillMaxHeight()
                    .background(colors.surface).padding(MuseSpacing.xs),
                verticalArrangement = Arrangement.SpaceEvenly,
            ) {
                repeat(4) {
                    Box(Modifier.fillMaxWidth().height(MuseBorderWidth.thin).background(colors.outlineVariant))
                }
            }
        }
    }
}
