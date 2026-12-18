package io.zer0.muse.ui.chat

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import io.zer0.ai.core.MessageRole
import io.zer0.muse.R
import io.zer0.muse.data.chat.ConversationTree
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun MessageVersionSelector(
    branch: ConversationTree.BranchInfo,
    role: MessageRole,
    enabled: Boolean,
    onStep: (Int) -> Unit,
    onCompare: (() -> Unit)? = null,
) {
    val followsRtlUserBubble = role == MessageRole.USER && LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        modifier = Modifier.fillMaxWidth().then(
            if (role == MessageRole.USER) Modifier.padding(top = MuseSpacing.xxs) else Modifier,
        ),
        horizontalArrangement = if (followsRtlUserBubble) Arrangement.Start else Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BranchSelector(
            currentIndex = branch.selectIndex,
            totalCount = branch.branchCount,
            enabled = enabled,
            onPrevious = { onStep(-1) },
            onNext = { onStep(1) },
            onCompare = onCompare,
        )
    }
}

/**
 * 分支选择器 UI。
 *
 * Displays left/right arrows with "1/3" indicator to switch between
 * alternative assistant responses at the same conversation position.
 *
 * 仅在存在多个分支时可见(hasBranches = true)。
 */
@Composable
fun BranchSelector(
    currentIndex: Int,
    totalCount: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onCompare: (() -> Unit)? = null,
) {
    if (totalCount <= 1) return

    val backdropInk = chatWallpaperActionColor()
    val arrowTint = if (hasDisplayedChatWallpaper()) backdropInk else MaterialTheme.colorScheme.onSurface
    val versionDescription = stringResource(R.string.ux89_wall_version_position, currentIndex + 1, totalCount)
    val compareLabel = stringResource(R.string.ui107_chat_compare_versions)
    val comparisonTarget = if (onCompare != null) {
        Modifier.sizeIn(minWidth = MuseIconSizes.touchTarget, minHeight = MuseIconSizes.touchTarget)
            .clickable(role = Role.Button, onClickLabel = compareLabel, onClick = onCompare)
    } else {
        Modifier
    }
    Row(
        modifier = modifier.padding(vertical = MuseSpacing.xxs).chatWallpaperActionBackdrop(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
    ) {
        MuseTactileButton(
            icon = MuseIcons.chevronLeft,
            onClick = onPrevious,
            contentDescription = stringResource(R.string.branch_previous),
            tint = arrowTint,
            enabled = enabled && currentIndex > 0,
            size = MuseIconSizes.touchTarget,
            iconSize = MuseIconSizes.iconSmall,
        )

        AnimatedContent(
            targetState = "${currentIndex + 1}/$totalCount",
            modifier = comparisonTarget.semantics(mergeDescendants = true) {
                contentDescription = versionDescription
                liveRegion = LiveRegionMode.Polite
            },
            transitionSpec = { MuseMotion.fadeEnter() togetherWith MuseMotion.fadeExit() },
            contentAlignment = Alignment.Center,
            label = "branch-indicator",
        ) { text ->
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = backdropInk,
            )
        }

        MuseTactileButton(
            icon = MuseIcons.chevronRight,
            onClick = onNext,
            contentDescription = stringResource(R.string.branch_next),
            tint = arrowTint,
            enabled = enabled && currentIndex < totalCount - 1,
            size = MuseIconSizes.touchTarget,
            iconSize = MuseIconSizes.iconSmall,
        )
    }
}
