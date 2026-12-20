package io.zer0.muse.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Transition
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatConversationMenuState
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun DrawerConversationTopBar(
    drawerButton: @Composable () -> Unit,
    drawerTransition: Transition<Boolean>,
    resumedTitleId: String?,
    title: String,
    modelLabel: String,
    showModelName: Boolean,
    onOpenModelSheet: () -> Unit,
    menu: ChatConversationMenuState,
    onOpenSearch: () -> Unit,
    insets: WindowInsets = WindowInsets.safeDrawing,
) {
    Layout(
        modifier = Modifier.fillMaxWidth()
            .windowInsetsPadding(insets.only(WindowInsetsSides.Top))
            .padding(vertical = MuseSpacing.sm),
        content = {
            Box { drawerButton() }
            DrawerConversationTitle(drawerTransition, resumedTitleId, title, modelLabel.takeIf { showModelName }, onOpenModelSheet)
            DrawerConversationActions(menu, onOpenSearch)
        },
    ) { (drawerSlot, titleSlot, actionSlot), constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val drawer = drawerSlot.measure(loose)
        val actions = actionSlot.measure(loose)
        val left = insets.getLeft(this, layoutDirection)
        val right = insets.getRight(this, layoutDirection)
        val start = if (layoutDirection == LayoutDirection.Ltr) left else right
        val end = if (layoutDirection == LayoutDirection.Ltr) right else left
        val spare = (width - start - end - drawer.width - actions.width).coerceAtLeast(0)
        val margin = minOf(MusePaddings.screen.roundToPx(), spare / 2)
        // Reserve the larger occupied edge on both sides, including asymmetric cutouts.
        val edge = maxOf(start + drawer.width, end + actions.width) + margin + MusePaddings.contentGap.roundToPx()
        val stacked = width - 2 * edge < MuseIconSizes.touchTarget.roundToPx()
        val titleInset = if (stacked) maxOf(left, right) + margin else edge
        val controlsHeight = maxOf(drawer.height, actions.height)
        val heading = titleSlot.measure(
            loose.copy(maxWidth = (width - 2 * titleInset).coerceAtLeast(0)),
        )
        val height = constraints.constrainHeight(
            if (stacked) controlsHeight + heading.height else maxOf(controlsHeight, heading.height),
        )
        val rowHeight = if (stacked) controlsHeight else height
        layout(width, height) {
            drawer.placeRelative(start + margin, (rowHeight - drawer.height) / 2)
            heading.place((width - heading.width) / 2, if (stacked) rowHeight else (height - heading.height) / 2)
            actions.placeRelative(width - end - margin - actions.width, (rowHeight - actions.height) / 2)
        }
    }
}

@Composable
private fun DrawerConversationTitle(
    transition: Transition<Boolean>,
    resumedTitleId: String?,
    title: String,
    modelLabel: String?,
    onOpenModelSheet: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(MuseShapes.small)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.home_drawer_switch_model_cd),
                onClick = onOpenModelSheet,
            )
            .sizeIn(minWidth = MuseIconSizes.touchTarget, minHeight = MuseIconSizes.touchTarget),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs, Alignment.CenterVertically),
    ) {
        if (resumedTitleId == null) {
            DrawerCanvasTitle(title, Modifier)
        } else {
            Box(contentAlignment = Alignment.Center) {
                DrawerCanvasTitle(title, Modifier.alpha(0f).clearAndSetSemantics { hideFromAccessibility() })
                transition.AnimatedVisibility(
                    visible = { !it },
                    enter = MuseMotion.fadeEnter(),
                    exit = MuseMotion.fadeExit(MuseAnimation.FAST_MS),
                ) {
                    DrawerCanvasTitle(title, Modifier.drawerResumeTitle(resumedTitleId, this))
                }
            }
        }
        if (!modelLabel.isNullOrBlank()) {
            Text(
                text = modelLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                textAlign = TextAlign.Center,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
