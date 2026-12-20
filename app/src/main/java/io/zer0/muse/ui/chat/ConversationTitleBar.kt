package io.zer0.muse.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.remember
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton
import io.zer0.muse.ui.theme.GlassIsland
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LocalIsDarkTheme
import io.zer0.muse.ui.theme.LocalLayerBackdrop
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseFloatingIslandSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.canRenderProgressiveHeaderBlur
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.progressiveHeaderBlur
import io.zer0.muse.ui.theme.titleSmallStrong

internal const val CHAT_TOPBAR_GRADIENT_TAG = "chat_topbar_gradient"
internal const val CHAT_TOPBAR_CLASSIC_LEFT_ISLAND_TAG = "chat_topbar_classic_left_island"
internal const val CHAT_TOPBAR_CLASSIC_CENTER_ISLAND_TAG = "chat_topbar_classic_center_island"
internal const val CHAT_TOPBAR_CLASSIC_RIGHT_ISLAND_TAG = "chat_topbar_classic_right_island"

@Composable
internal fun ConversationTitleBar(
    onBack: (() -> Unit)?,
    menuOpen: Boolean,
    onOpenMenu: () -> Unit,
    titleModifier: Modifier = Modifier,
    trailingAction: (@Composable () -> Unit)? = null,
    museClassic: Boolean = false,
    title: @Composable () -> Unit,
) {
    val headerBackdrop = LocalLayerBackdrop.current
    val useProgressiveBlur = !museClassic && canRenderProgressiveHeaderBlur(headerBackdrop)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (museClassic) {
                    Modifier
                } else {
                    Modifier.testTag(CHAT_TOPBAR_GRADIENT_TAG)
                },
            ),
    ) {
        if (!museClassic) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {},
                    )
                    .then(
                        if (useProgressiveBlur && headerBackdrop != null) {
                            Modifier.progressiveHeaderBlur(headerBackdrop)
                        } else {
                            Modifier
                        },
                    )
                    .background(conversationHeaderGradient(liveBlur = useProgressiveBlur)),
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(
                    start = MusePaddings.screen,
                    end = MusePaddings.screen,
                    top = MuseSpacing.xs,
                    bottom = if (museClassic) MuseSpacing.xs else MuseSpacing.lg,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            if (onBack == null) {
                Spacer(Modifier.width(MuseIconSizes.touchTarget))
            } else if (museClassic) {
                DrawerFloatingCircleButton(
                    icon = MuseIcons.arrowLeft,
                    contentDescription = stringResource(R.string.action_back),
                    onClick = onBack,
                    modifier = Modifier.testTag(CHAT_TOPBAR_CLASSIC_LEFT_ISLAND_TAG),
                )
            } else {
                DrawerFloatingCircleButton(MuseIcons.arrowLeft, stringResource(R.string.action_back), onBack)
            }

            if (museClassic) {
                val glassConfig = LocalLiquidGlass.current
                val islandShape = MuseShapes.largeCard
                val islandColor = MaterialTheme.colorScheme.surface
                val centerModifier = Modifier
                    .weight(1f)
                    .heightIn(min = MuseFloatingIslandSizes.pillHeight)
                    .testTag(CHAT_TOPBAR_CLASSIC_CENTER_ISLAND_TAG)
                if (glassConfig.enabled) {
                    GlassIsland(
                        config = glassConfig,
                        shape = islandShape,
                        solidColor = islandColor,
                        role = GlassRole.NAVIGATION,
                        modifier = centerModifier,
                        contentPadding = PaddingValues(),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = MuseIconSizes.touchTarget)
                                .clip(islandShape)
                                .then(titleModifier)
                                .padding(horizontal = MuseSpacing.sm),
                            contentAlignment = Alignment.Center,
                        ) {
                            title()
                        }
                    }
                } else {
                    Surface(
                        shape = islandShape,
                        color = islandColor,
                        shadowElevation = MuseElevation.low,
                        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
                        modifier = centerModifier,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = MuseIconSizes.touchTarget)
                                .clip(islandShape)
                                .then(titleModifier)
                                .padding(horizontal = MuseSpacing.sm),
                            contentAlignment = Alignment.Center,
                        ) {
                            title()
                        }
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .then(titleModifier),
                    contentAlignment = Alignment.Center,
                ) {
                    title()
                }
            }

            trailingAction?.invoke()

            if (museClassic) {
                DrawerFloatingCircleButton(
                    icon = MuseIcons.moreVertical,
                    contentDescription = stringResource(R.string.chat_top_menu_cd),
                    onClick = onOpenMenu,
                    active = menuOpen,
                    modifier = Modifier.testTag(CHAT_TOPBAR_CLASSIC_RIGHT_ISLAND_TAG),
                )
            } else {
                DrawerFloatingCircleButton(
                    icon = MuseIcons.moreHorizontal,
                    contentDescription = stringResource(R.string.chat_top_menu_cd),
                    onClick = onOpenMenu,
                    active = menuOpen,
                )
            }
        }
    }
}

@Composable
internal fun museClassicHeaderColor() = MaterialTheme.colorScheme.surface

@Composable
internal fun conversationHeaderGradientStops(
    base: Color,
    dark: Boolean,
    liveBlur: Boolean = false,
): Array<Pair<Float, Color>> {
    val topAlpha = if (liveBlur) (if (dark) 0.72f else 0.76f) else (if (dark) 0.90f else 0.92f)
    val midAlpha = if (liveBlur) (if (dark) 0.44f else 0.48f) else (if (dark) 0.68f else 0.72f)
    val lowAlpha = if (liveBlur) (if (dark) 0.14f else 0.16f) else (if (dark) 0.28f else 0.30f)
    return arrayOf(
        0.00f to base.copy(alpha = topAlpha),
        0.48f to base.copy(alpha = midAlpha),
        0.78f to base.copy(alpha = lowAlpha),
        1.00f to Color.Transparent,
    )
}

@Composable
private fun conversationHeaderGradient(liveBlur: Boolean = false): Brush {
    val base = MaterialTheme.colorScheme.background
    return Brush.verticalGradient(colorStops = conversationHeaderGradientStops(base, LocalIsDarkTheme.current, liveBlur))
}

@Composable
internal fun MuseClassicConversationTitle(
    title: String,
    duration: String?,
    subtitle: String? = null,
    subtitleModifier: Modifier = Modifier,
) {
    Column(
        modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ConversationTitleText(title)
        if (subtitle != null) MuseClassicTitleDetail(subtitle, subtitleModifier)
        if (duration != null) MuseClassicTitleDetail(duration)
    }
}

@Composable
private fun MuseClassicTitleDetail(text: String, modifier: Modifier = Modifier) {
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        textAlign = TextAlign.Center,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun ConversationTitleText(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmallStrong,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        textAlign = TextAlign.Center,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/** Fade only the scrolled list under the fixed status strip. Its first item keeps the measured inset. */
@Composable
internal fun Modifier.drawerConversationFade(
    enabled: Boolean,
    statusVisible: Boolean,
    top: androidx.compose.foundation.layout.PaddingValues,
): Modifier {
    if (!enabled) return this
    val base = MaterialTheme.colorScheme.background
    val stops = conversationHeaderGradientStops(base, LocalIsDarkTheme.current)
    return drawWithCache {
        val height = top.calculateTopPadding().toPx().coerceIn(0f, size.height)
        val fade = minOf(height, MuseIconSizes.touchTarget.toPx())
        val solid = if (statusVisible) (height - fade * 0.2f) else height - fade
        val brush = Brush.verticalGradient(colorStops = stops, startY = solid, endY = maxOf(height, solid + 1f))
        onDrawWithContent {
            drawContent()
            if (solid > 0f) drawRect(base, size = androidx.compose.ui.geometry.Size(size.width, solid))
            if (fade > 0f) drawRect(
                brush,
                topLeft = androidx.compose.ui.geometry.Offset(0f, solid),
                size = androidx.compose.ui.geometry.Size(size.width, height - solid),
            )
        }
    }
}
