package io.zer0.muse.ui.screen

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.constrainHeight
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.GlassIsland
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LiquidGlassConfig
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBottomDockSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSpringTier
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.classicHomeTitle
import io.zer0.muse.ui.theme.classicHomeWordmark
import io.zer0.muse.ui.theme.drawerWordmark
import io.zer0.muse.ui.theme.pill
import kotlin.math.abs
import kotlin.math.roundToInt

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
        val end = trailingSlot.measure(sideConstraints.copy(maxWidth = (constraints.maxWidth - start.width).coerceAtLeast(0)))
        // 两侧对称预留较宽一侧的空间，中心槽位才能稳定落在屏幕正中且不压住固定按钮。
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
    val name = stringResource(R.string.app_name)
    val style = if (inDrawer) MaterialTheme.typography.drawerWordmark else MaterialTheme.typography.classicHomeWordmark
    val measuredWidth = rememberTextMeasurer().measure(name, style, maxLines = 1).size.width
    BoxWithConstraints(modifier, contentAlignment = if (inDrawer) Alignment.CenterStart else Alignment.Center) {
        val density = androidx.compose.ui.platform.LocalDensity.current
        val markWidth = with(density) { (MuseIconSizes.iconSmall + MuseSpacing.smTight).roundToPx() }
        val fits = constraints.maxWidth >= measuredWidth + markWidth &&
            constraints.maxWidth >= with(density) { MuseIconSizes.touchTarget.roundToPx() } + markWidth
        Row(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.smTight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(R.drawable.onboarding_mulin_mark),
                contentDescription = if (fits) null else name,
                colorFilter = ColorFilter.tint(ink),
                modifier = Modifier.size(if (fits) MuseIconSizes.iconSmall else MuseIconSizes.iconLarge),
            )
            if (fits) {
                Text(name, style = style, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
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
    pageOffset: () -> Float,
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
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup()
                        .height(MuseBottomDockSizes.dockHeight)
                        .padding(MuseBottomDockSizes.innerPadding),
                ) {
                    if (tabs.isNotEmpty()) {
                        val segmentWidth = (maxWidth - tabGap * (tabs.size - 1).coerceAtLeast(0)) / tabs.size.toFloat()
                        val trackWidth = constraints.maxWidth
                        val indicatorPosition = (selectedIndex + pageOffset()).coerceIn(0f, tabs.lastIndex.toFloat())
                        Surface(
                            shape = MuseShapes.pill,
                            color = colors.surfaceContainer,
                            contentColor = colors.onSurface,
                            modifier = Modifier
                                .offset {
                                    // 用同一次像素取整确定两端，避免末项多出一道缝。
                                    val travel = trackWidth - segmentWidth.roundToPx()
                                    IntOffset((travel * indicatorPosition / tabs.lastIndex.coerceAtLeast(1)).roundToInt(), 0)
                                }
                                .width(segmentWidth)
                                .fillMaxHeight(),
                        ) {}
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(tabGap),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            tabs.forEachIndexed { index, label ->
                                val selected = selectedIndex == index
                                val fraction = (1f - abs(indicatorPosition - index)).coerceIn(0f, 1f)
                                val interactionSource = remember(index) { MutableInteractionSource() }
                                val pressed by interactionSource.collectIsPressedAsState()
                                val emphasis = if (pressed) 1f - fraction else fraction
                                Surface(
                                    shape = MuseShapes.pill,
                                    color = Color.Transparent,
                                    contentColor = lerp(colors.onSurfaceVariant, colors.onSurface, emphasis),
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .clip(MuseShapes.pill)
                                        .selectable(
                                            selected = selected,
                                            interactionSource = interactionSource,
                                            indication = null,
                                            role = Role.Tab,
                                            onClick = { onSelect(index) },
                                        ),
                                ) {
                                    ClassicHomeTabLabel(
                                        label = label,
                                        icon = ClassicHomeTabIcons[index],
                                    )
                                }
                            }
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
            // 页面改变时销毁旧点击节点，未抬手的按压随原目标取消。
            if (createLabel != null) key(selectedIndex) {
                val createInteraction = remember { MutableInteractionSource() }
                val createPressed by createInteraction.collectIsPressedAsState()
                val reducedMotion = MuseMotion.isReducedMotion()
                val createScale by animateFloatAsState(
                    targetValue = if (createPressed && !reducedMotion) 0.94f else 1f,
                    animationSpec = MuseMotion.spring(MuseSpringTier.RESPONSIVE),
                    label = "home_create_scale",
                )
                Box(
                    modifier = Modifier
                        .width(createWidth)
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .clickable(
                            interactionSource = createInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onCreate,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = MuseShapes.pill,
                        color = MuseActionColors.container,
                        contentColor = if (createPressed && reducedMotion) {
                            lerp(MuseActionColors.content, MuseActionColors.container, MuseAlpha.handle)
                        } else {
                            MuseActionColors.content
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(MuseBottomDockSizes.fabHeight)
                            .graphicsLayer {
                                scaleX = createScale
                                scaleY = createScale
                            },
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
