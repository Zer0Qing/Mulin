package io.zer0.muse.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.MuseCapsuleTab
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.GlassIsland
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
import io.zer0.muse.ui.theme.MuseTabSizes
import io.zer0.muse.ui.theme.pill

internal const val MUSE_CLASSIC_HOME_TABS_TAG = "muse-classic-home-tabs"
internal val MuseClassicHomeTabLabels = listOf(R.string.home_tab_tasks, R.string.home_tab_agent, R.string.home_tab_group_chat)

@Composable
internal fun MuseClassicHomeNavigation(
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    trailingButtons: Int,
    tabs: @Composable () -> Unit,
) {
    BoxWithConstraints(
        Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = MusePaddings.inputPadding, vertical = MusePaddings.contentGap),
    ) {
        val minInlineWidth = MuseTabSizes.homeMaxWidth + MuseIconSizes.touchTarget * (trailingButtons + 1) + MuseSpacing.xs * 2
        if (maxWidth >= minInlineWidth && LocalDensity.current.fontScale <= 1.3f) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                leading()
                Box(Modifier.weight(1f).padding(horizontal = MuseSpacing.xs), contentAlignment = Alignment.Center) { tabs() }
                trailing()
            }
        } else {
            Column(
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    leading()
                    trailing()
                }
                tabs()
            }
        }
    }
}

@Composable
internal fun MuseClassicHomeTabs(
    page: Int,
    onSelect: (Int) -> Unit,
    pageOffset: Float,
    dragging: Boolean,
    glassConfig: LiquidGlassConfig,
) {
    val labels = MuseClassicHomeTabLabels.map { stringResource(it) }
    val width = MuseTabSizes.homeMaxWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
    Box(Modifier.fillMaxWidth().testTag(MUSE_CLASSIC_HOME_TABS_TAG), contentAlignment = Alignment.Center) {
        MuseCapsuleTab(
            tabs = labels,
            selectedIndex = page,
            onSelect = onSelect,
            modifier = Modifier.widthIn(max = width).fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
            pageOffset = pageOffset,
            isDragging = dragging,
            glassActive = glassConfig.enabled,
            glassConfig = glassConfig,
        )
    }
}

@Composable
internal fun MuseClassicHomeActions(
    onOpenScheduledTasks: () -> Unit,
    onOpenQuickNotes: () -> Unit,
    onOpenQuickTranslate: () -> Unit,
    onCreate: () -> Unit,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    glassConfig: LiquidGlassConfig,
) {
    val dockColor = MaterialTheme.colorScheme.surfaceContainer
    val dockShape = MuseShapes.pill
    val dock: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedVisibility(
                visible = expanded,
                modifier = Modifier.weight(1f, fill = false),
                enter = MuseMotion.horizontalExpandEnter(Alignment.End),
                exit = MuseMotion.horizontalExpandExit(Alignment.End),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HomeCapsuleButton(MuseIcons.calendarTime, R.string.chat_list_scheduled_tasks, onOpenScheduledTasks)
                    HomeCapsuleDivider()
                    HomeCapsuleButton(MuseIcons.edit, R.string.chat_list_quick_notes, onOpenQuickNotes)
                    HomeCapsuleDivider()
                    HomeCapsuleButton(MuseIcons.languages, R.string.chat_list_quick_translate, onOpenQuickTranslate)
                    HomeCapsuleDivider()
                }
            }
            HomeCapsuleButton(
                icon = MuseIcons.plus,
                labelResource = R.string.chat_list_new_task,
                onClick = onCreate,
                onLongClick = onToggleExpanded,
                onLongClickLabel = stringResource(if (expanded) R.string.action_collapse else R.string.common_expand),
                containerColor = MuseActionColors.container,
                contentColor = MuseActionColors.content,
            )
        }
    }
    Box(
        modifier = Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .navigationBarsPadding()
            .padding(end = MuseSpacing.sm, bottom = MuseSpacing.lg),
        contentAlignment = Alignment.CenterEnd,
    ) {
        if (glassConfig.enabled) {
            GlassIsland(glassConfig, dockShape, dockColor) { dock() }
        } else {
            Surface(
                shape = dockShape,
                color = dockColor,
                tonalElevation = MuseElevation.medium,
                shadowElevation = MuseElevation.high,
            ) { dock() }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun HomeCapsuleButton(
    icon: ImageVector,
    @androidx.annotation.StringRes labelResource: Int,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
    containerColor: Color = Color.Transparent,
    contentColor: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    Column(
        modifier = Modifier
            .widthIn(min = MuseIconSizes.touchTarget, max = MuseBottomDockSizes.fabWidth)
            .heightIn(min = MuseIconSizes.touchTarget + MuseSpacing.sm)
            .background(containerColor)
            .combinedClickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onLongClick = onLongClick,
                onLongClickLabel = onLongClickLabel,
                onClick = onClick,
            )
            .background(if (pressed) contentColor.copy(alpha = MuseAlpha.pressedOverlay) else Color.Transparent)
            .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.sm),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(MuseIconSizes.iconMedium))
        Text(
            text = stringResource(labelResource),
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun HomeCapsuleDivider() {
    VerticalDivider(Modifier.height(MuseSpacing.xxl), thickness = MuseBorderWidth.thin)
}
