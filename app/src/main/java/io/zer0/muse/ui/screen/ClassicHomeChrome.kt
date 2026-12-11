package io.zer0.muse.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainHeight
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.GlassIsland
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseBottomDockSizes
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.classicHomeTitle
import io.zer0.muse.ui.theme.classicHomeWordmark
import io.zer0.muse.ui.theme.drawerWordmark
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.ui.theme.bodyLargeStrong
import kotlin.math.abs

@Composable
internal fun ClassicHomeHeaderLayout(
    leading: @Composable () -> Unit,
    center: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cutout = WindowInsets.displayCutout
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            Box(Modifier.windowInsetsPadding(cutout.only(WindowInsetsSides.Start)).padding(start = MusePaddings.screen)) {
                leading()
            }
            Box { center() }
            Box(Modifier.windowInsetsPadding(cutout.only(WindowInsetsSides.End)).padding(end = MusePaddings.screen)) {
                trailing()
            }
        },
    ) { (leadingSlot, centerSlot, trailingSlot), constraints ->
        val sideConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val start = leadingSlot.measure(sideConstraints)
        val end = trailingSlot.measure(sideConstraints.copy(maxWidth = constraints.maxWidth - start.width))
        // Reserve the wider side on both edges so the middle stays on the screen centerline.
        val reserve = maxOf(start.width, end.width) + MusePaddings.contentGap.roundToPx()
        val middle = centerSlot.measure(
            sideConstraints.copy(maxWidth = (constraints.maxWidth - 2 * reserve).coerceAtLeast(0)),
        )
        layout(constraints.maxWidth, constraints.constrainHeight(maxOf(start.height, middle.height, end.height))) {
            start.placeRelative(0, 0)
            middle.placeRelative((constraints.maxWidth - middle.width) / 2, 0)
            end.placeRelative(constraints.maxWidth - end.width, 0)
        }
    }
}

internal const val CLASSIC_HOME_WORDMARK_TAG = "classic-home-wordmark"

@Composable
internal fun ClassicHomeWordmark(modifier: Modifier = Modifier, inDrawer: Boolean = false) {
    val ink = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(
            MuseSpacing.smTight,
            if (inDrawer) Alignment.Start else Alignment.CenterHorizontally,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(R.drawable.onboarding_mulin_mark),
            contentDescription = null,
            colorFilter = ColorFilter.tint(ink),
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
        Text(
            text = stringResource(R.string.app_name),
            style = if (inDrawer) MaterialTheme.typography.drawerWordmark else MaterialTheme.typography.classicHomeWordmark,
            color = ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun ClassicHomePageTitle(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.classicHomeTitle,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
internal fun PaperHomeResources(tools: List<DrawerTool>, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Box(Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs)) {
                DrawerFloatingCircleButton(MuseIcons.chevronLeft, stringResource(R.string.action_back), onBack)
            }
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f).testTag("paper_home_resources"),
                contentPadding = PaddingValues(
                    horizontal = MuseSpacing.xxl,
                    vertical = MuseSpacing.lg,
                ),
            ) {
                item("tools_title") {
                    ClassicHomePageTitle(stringResource(R.string.home_drawer_hub_title))
                }
                tools.groupBy(DrawerTool::group).forEach { (group, entries) ->
                    item("heading_$group") {
                        Text(
                            text = stringResource(group),
                            style = MaterialTheme.typography.titleSmallStrong,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(top = MuseSpacing.xxl, bottom = MuseSpacing.sm)
                                .semantics { heading() },
                        )
                    }
                    items(entries, key = DrawerTool::title) { tool ->
                        HomeDirectoryRow(
                            stringResource(tool.title),
                            tool.onClick,
                            icon = tool.icon,
                            selected = tool.selected,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomeDirectoryRow(
    title: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
    supporting: String? = null,
    selected: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MuseIconSizes.touchTarget + MuseSpacing.sm)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { if (selected) this.selected = true }
            .padding(vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, null, modifier = Modifier.size(MuseIconSizes.iconMedium))
        Text(
            title,
            style = MaterialTheme.typography.bodyLargeStrong,
            modifier = Modifier.weight(1f),
        )
        if (supporting != null) {
            Text(
                supporting,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                modifier = Modifier.widthIn(max = MuseIconSizes.touchTarget * 2),
            )
        }
        Icon(
            if (selected) MuseIcons.check else MuseIcons.chevronRight,
            null,
            modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
            tint = colors.onSurfaceVariant,
        )
    }
    PaperHomeRule()
}

@Composable
internal fun PaperHomeRule(modifier: Modifier = Modifier) {
    MuseDivider(
        modifier = modifier,
        startIndent = MuseElevation.none,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

private val ClassicHomeTabIcons = listOf(MuseIcons.chat, MuseIcons.sparkle, MuseIcons.users)

@Composable
internal fun ClassicHomeBottomBar(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    createLabel: String?,
    onCreate: () -> Unit,
    pageOffset: Float,
    isDragging: Boolean,
    glassConfig: LiquidGlassConfig,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
            .padding(top = MuseSpacing.sm, bottom = MuseBottomDockSizes.bottomOffset),
        contentAlignment = Alignment.Center,
    ) {
        val tabGap = MuseSpacing.xs
        val islandGap = MuseSpacing.smTight + MuseSpacing.xs
        val tabsMinWidth = MuseIconSizes.touchTarget * tabs.size + MuseBottomDockSizes.innerPadding * 2 +
            tabGap * (tabs.size - 1).coerceAtLeast(0)
        val preferredWidth = if (createLabel == null) {
            tabsMinWidth
        } else {
            tabsMinWidth + MuseBottomDockSizes.fabWidth + islandGap
        }
        val sidePadding = if (maxWidth >= preferredWidth + MusePaddings.screen * 2) {
            MusePaddings.screen
        } else {
            MuseSpacing.xs
        }
        val createWidth = (maxWidth - tabsMinWidth - sidePadding * 2 - islandGap)
            .coerceIn(MuseIconSizes.touchTarget, MuseBottomDockSizes.fabWidth)
        // The surrounding layout leaves the scrolling page visible around both islands.
        Row(
            modifier = Modifier.padding(horizontal = sidePadding)
                .widthIn(max = MuseBottomDockSizes.maxWidth)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(islandGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tabRow: @Composable () -> Unit = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .heightIn(min = MuseBottomDockSizes.dockHeight)
                        .padding(horizontal = MuseBottomDockSizes.innerPadding),
                    horizontalArrangement = Arrangement.spacedBy(tabGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    tabs.forEachIndexed { index, label ->
                        val selected = selectedIndex == index
                        val animatedFraction by animateFloatAsState(
                            targetValue = if (selected) 1f else 0f,
                            animationSpec = MuseMotion.tween(MuseAnimation.TACTILE_MS),
                            label = "classic_home_tab",
                        )
                        val fraction = if (isDragging) {
                            (1f - abs(selectedIndex + pageOffset - index)).coerceIn(0f, 1f)
                        } else {
                            animatedFraction
                        }
                        Surface(
                            shape = MuseShapes.pill,
                            color = colors.surfaceContainer.copy(alpha = fraction),
                            contentColor = lerp(colors.onSurfaceVariant, colors.onSurface, fraction),
                            modifier = Modifier
                                .weight(1f)
                                .clip(MuseShapes.pill)
                                .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(index) }),
                        ) {
                            ClassicHomeTabLabel(
                                label = label,
                                icon = ClassicHomeTabIcons[index],
                            )
                        }
                    }
                }
            }
            if (glassConfig.enabled) {
                GlassIsland(
                    config = glassConfig,
                    shape = MuseShapes.pill,
                    solidColor = colors.surface,
                    role = GlassRole.NAVIGATION,
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(),
                ) { tabRow() }
            } else {
                Surface(
                    shape = MuseShapes.pill,
                    color = colors.surface,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    shadowElevation = MuseElevation.medium,
                    modifier = Modifier.weight(1f),
                ) { tabRow() }
            }
            if (createLabel != null) {
                Box(
                    modifier = Modifier
                        .width(createWidth)
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .clip(MuseShapes.pill)
                        .clickable(role = Role.Button, onClick = onCreate),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = MuseShapes.pill,
                        color = MuseActionColors.container,
                        contentColor = MuseActionColors.content,
                        modifier = Modifier.fillMaxWidth().height(MuseBottomDockSizes.fabHeight),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = MuseIcons.plus,
                                contentDescription = createLabel,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClassicHomeTabLabel(label: String, icon: ImageVector) {
    Column(
        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget)
            .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xxs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

