package io.zer0.muse.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseHomeLayoutPreviewSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.rememberMusePreviewColorScheme
import io.zer0.muse.ui.theme.semiLarge

@Composable
internal fun HomeLayoutSection(settings: SettingsRepository, layoutMode: HomeLayoutMode?, defaultPage: Int) {
    if (layoutMode == null) return
    val scope = rememberCoroutineScope()
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    var previewOverride by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val previewDark = previewOverride ?: LocalIsDarkTheme.current
    val previewScheme = rememberMusePreviewColorScheme(previewDark)

    CardGroup(title = { Text(stringResource(R.string.settings_home_layout_title)) }) {
        content(key = "home_layout_choices") {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                MusePropertyOptions(
                    title = stringResource(R.string.settings_home_layout_preview),
                    options = listOf(
                        stringResource(R.string.settings_home_layout_preview_light),
                        stringResource(R.string.settings_home_layout_preview_dark),
                    ),
                    selectedIndex = if (previewDark) 1 else 0,
                    onSelect = { previewOverride = it == 1 },
                )
                MaterialTheme(colorScheme = previewScheme) {
                    HomeLayoutPreviewChoices(layoutMode, defaultPage) { target ->
                        persistAppearanceChoice(scope, saveFailure) { settings.saveHomeLayoutMode(target) }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeLayoutPreviewChoices(selectedMode: HomeLayoutMode, defaultPage: Int, onSelectMode: (HomeLayoutMode) -> Unit) {
    val largeText = LocalDensity.current.fontScale > 1.3f
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val stacked = largeText || maxWidth < MuseHomeLayoutPreviewSizes.minTwoColumnWidth
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            maxItemsInEachRow = if (stacked) 1 else 2,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            HomeLayoutMiniPreviewCard(
                label = stringResource(R.string.settings_home_layout_classic),
                description = stringResource(R.string.settings_home_layout_classic_desc),
                selected = selectedMode == HomeLayoutMode.CLASSIC,
                onClick = { onSelectMode(HomeLayoutMode.CLASSIC) },
                modifier = Modifier.weight(1f),
            ) {
                ClassicLayoutThumbnail()
            }
            HomeLayoutMiniPreviewCard(
                label = stringResource(R.string.settings_home_layout_drawer),
                description = stringResource(R.string.settings_home_layout_drawer_desc),
                selected = selectedMode == HomeLayoutMode.DRAWER,
                onClick = { onSelectMode(HomeLayoutMode.DRAWER) },
                modifier = Modifier.weight(1f),
            ) {
                DrawerLayoutThumbnail()
            }
            HomeLayoutMiniPreviewCard(
                label = stringResource(HomeLayoutMode.MUSE_CLASSIC.labelResource),
                description = stringResource(R.string.settings_home_layout_muse_classic_desc),
                selected = selectedMode == HomeLayoutMode.MUSE_CLASSIC,
                onClick = { onSelectMode(HomeLayoutMode.MUSE_CLASSIC) },
                modifier = Modifier.weight(1f),
            ) {
                MuseClassicHomeLayoutSketch(selected = selectedMode == HomeLayoutMode.MUSE_CLASSIC, page = defaultPage)
            }
        }
    }
}

@Composable
private fun HomeLayoutMiniPreviewCard(
    label: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    thumbnail: @Composable () -> Unit,
) {
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.background,
        border = BorderStroke(
            width = if (selected) MuseBorderWidth.thick else MuseBorderWidth.thin,
            color = if (selected) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            },
        ),
        modifier = modifier
            .clip(MuseShapes.semiLarge)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            Box(Modifier.clearAndSetSemantics {}) { thumbnail() }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.titleSmall,
                        color = if (selected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = MuseIcons.check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                }
            }
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ClassicLayoutThumbnail() {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(MuseHomeLayoutPreviewSizes.thumbnailHeight)
            .clip(MuseShapes.medium)
            .background(colors.surfaceContainerLow)
            .padding(MuseSpacing.smTight),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Box(
                modifier = Modifier
                    .size(MuseSpacing.md)
                    .clip(CircleShape)
                    .background(colors.surfaceContainerHigh),
            )
            Box(
                modifier = Modifier
                    .size(MuseSpacing.md)
                    .clip(CircleShape)
                    .background(colors.surfaceContainerHigh),
            )
        }

        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(0.55f)
                    .height(MuseSpacing.sm)
                    .clip(MuseShapes.small)
                    .background(colors.onSurface.copy(alpha = MuseAlpha.statusTint)),
            )
            repeat(3) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(MuseSpacing.md)
                        .clip(MuseShapes.small)
                        .background(colors.surface),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f).clip(MuseShapes.pill)
                    .background(colors.surfaceContainerHigh).padding(MuseSpacing.xxs),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
            ) {
                listOf(MuseIcons.chat, MuseIcons.robot, MuseIcons.users).forEachIndexed { index, icon ->
                    val selected = index == 0
                    Box(
                        modifier = Modifier.weight(1f).height(MuseSpacing.lg)
                            .clip(MuseShapes.pill)
                            .background(if (selected) colors.primaryContainer else colors.surfaceContainerHigh),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                            modifier = Modifier.size(MuseSpacing.md),
                        )
                    }
                }
            }
            Box(
                modifier = Modifier.size(MuseSpacing.xl).clip(CircleShape).background(colors.inverseSurface),
                contentAlignment = Alignment.Center,
            ) {
                Icon(MuseIcons.plus, null, tint = colors.inverseOnSurface, modifier = Modifier.size(MuseSpacing.md))
            }
        }
    }
}

@Composable
private fun DrawerLayoutThumbnail() {
    val colors = MaterialTheme.colorScheme
    val previewLine = colors.onSurface.copy(alpha = MuseAlpha.statusTint)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(MuseHomeLayoutPreviewSizes.thumbnailHeight)
            .clip(MuseShapes.medium)
            .background(colors.surfaceContainerHigh),
    ) {
        // Keep conversation history visible below the drawer actions.
        Column(
            modifier = Modifier
                .weight(0.62f)
                .fillMaxHeight()
                .background(colors.surface)
                .padding(MuseSpacing.smTight),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MuseShapes.small)
                    .background(colors.surfaceContainerHigh)
                    .padding(MuseSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                Icon(MuseIcons.search, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(MuseSpacing.md))
                Box(
                    Modifier.fillMaxWidth(0.7f).height(MuseSpacing.xs)
                        .clip(MuseShapes.pill).background(previewLine),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
            ) {
                repeat(3) { index ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = MuseSpacing.md)
                            .clip(MuseShapes.small)
                            .background(
                                if (index == 2) colors.primary else previewLine,
                            ),
                    )
                }
            }
            MuseDivider(startIndent = 0.dp, color = previewLine)
            repeat(3) { index ->
                Box(
                    modifier = Modifier
                        .fillMaxWidth(if (index % 2 == 0) 0.87f else 0.65f)
                        .height(MuseSpacing.smTight)
                        .clip(MuseShapes.small)
                        .background(previewLine),
                )
            }
        }

        // Right active chat canvas
        Column(
            modifier = Modifier
                .weight(0.38f)
                .fillMaxHeight()
                .padding(MuseSpacing.smTight),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.smTight)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(MuseSpacing.xl)
                            .heightIn(min = MuseSpacing.sm)
                            .clip(MuseShapes.pill)
                            .background(previewLine),
                    )
                    Box(
                        modifier = Modifier
                            .size(MuseSpacing.sm)
                            .clip(CircleShape)
                            .background(colors.primary),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.85f)
                        .heightIn(min = MuseSpacing.lg)
                        .clip(MuseShapes.medium)
                        .background(colors.surface),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(0.7f)
                            .heightIn(min = MuseSpacing.lg)
                            .clip(MuseShapes.medium)
                            .background(previewLine),
                    )
                }
            }

            Surface(
                shape = MuseShapes.pill,
                color = colors.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = MuseSpacing.sm),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xxs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Icon(MuseIcons.plus, null, tint = colors.onSurfaceVariant, modifier = Modifier.size(MuseSpacing.md))
                    Box(Modifier.weight(1f).height(MuseSpacing.xs).clip(MuseShapes.pill).background(previewLine))
                }
            }
        }
    }
}
