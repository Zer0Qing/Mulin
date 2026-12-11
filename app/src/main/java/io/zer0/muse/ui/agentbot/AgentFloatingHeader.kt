package io.zer0.muse.ui.agentbot

import io.zer0.muse.ui.chat.ChatMoreMenuButton
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.GlassIsland
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.material3.LocalContentColor
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.LiveMissionProgressBus
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.screen.ClassicHomeHeaderLayout
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton
import io.zer0.muse.ui.screen.DrawerFloatingMenuButton
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBotHeaderSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseFloatingIslandSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.botNamePill
import io.zer0.muse.ui.theme.pill

/** Keeps the classic pager’s header anchored to the window during horizontal swipes. */
internal class AgentHeaderHost {
    var content by androidx.compose.runtime.mutableStateOf<(@Composable () -> Unit)?>(null)
    var height by androidx.compose.runtime.mutableStateOf(MuseBotHeaderSizes.centerAvatar)
}

internal const val AGENT_HEADER_AVATAR_TAG = "agent-header-avatar"
internal const val AGENT_HEADER_NAME_TAG = "agent-header-name"

@Composable
internal fun AgentFloatingHeader(
    assistant: AssistantEntity,
    leadingIcon: ImageVector,
    leadingLabel: String,
    onLeadingClick: () -> Unit,
    onOpenProfile: () -> Unit,
    onOpenSearch: () -> Unit,
    quickActions: List<ChatQuickAction>,
    sessionRows: List<ChatMoreRow>,
    toolRows: List<ChatMoreRow>,
    hasActivity: Boolean,
    modifier: Modifier = Modifier,
    leadingUnread: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val name = assistant.name
    val profileLabel = stringResource(R.string.agent_profile_open)
    val leading: @Composable () -> Unit = {
        DrawerFloatingMenuButton(
            icon = leadingIcon,
            contentDescription = leadingLabel,
            onClick = onLeadingClick,
            showDot = leadingUnread,
        )
    }
    val center: @Composable (Modifier) -> Unit = { centerModifier ->
        Column(
            modifier = centerModifier
                .padding(top = (MuseIconSizes.touchTarget - MuseFloatingIslandSizes.circleSize) / 2)
                .clickable(role = Role.Button, onClickLabel = profileLabel, onClick = onOpenProfile),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(-MuseBotHeaderSizes.namePillOverlap),
        ) {
            BoxWithConstraints {
                AssistantAvatar(
                    assistant,
                    modifier = Modifier.testTag(AGENT_HEADER_AVATAR_TAG),
                    avatarSize = minOf(MuseBotHeaderSizes.centerAvatar, maxWidth),
                )
            }
            Surface(
                modifier = Modifier.testTag(AGENT_HEADER_NAME_TAG),
                shape = MuseShapes.pill,
                color = colors.surface,
                shadowElevation = MuseElevation.low,
                border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
            ) {
                Row(
                    modifier = Modifier.heightIn(min = MuseBotHeaderSizes.namePillHeight)
                        .padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.compactChipVertical),
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        name,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.botNamePill,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Icon(
                        MuseIcons.chevronRight,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(MuseIconSizes.iconTiny),
                    )
                }
            }
        }
    }
    val trailing: @Composable () -> Unit = {
        ChatMoreMenuButton(quickActions, sessionRows, toolRows, hasActivity, onSearch = onOpenSearch)
    }
    ClassicHomeHeaderLayout(leading, { center(Modifier) }, trailing, modifier)
}

@Composable
internal fun AgentActionMenu(
    items: List<MuseFloatingActionItem>,
    modifier: Modifier = Modifier,
    hasActivity: Boolean = false,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        DrawerFloatingCircleButton(MuseIcons.moreHorizontal, stringResource(R.string.action_more), { expanded = true })
        if (hasActivity) {
            Box(
                Modifier.align(Alignment.TopEnd)
                    .padding(MusePaddings.tinyGap)
                    .size(MuseBotHeaderSizes.statusDot)
                    .background(MaterialTheme.accentColors.accent, CircleShape),
            )
        }
        if (expanded) {
            MuseFloatingActionMenu(
                items.map { item -> item.copy(onClick = { expanded = false; item.onClick() }) },
                onDismiss = { expanded = false },
            )
        }
    }
}

internal fun agentProfileAssistant(
    assistant: AssistantEntity?,
    name: String,
    avatarUri: String?,
): AssistantEntity = assistant ?: AssistantEntity(
    id = AssistantRepository.BUILT_IN_ASSISTANT_ID,
    name = name,
    avatarImageUrl = avatarUri.orEmpty(),
)

/**
 * 顶栏下方按需浮现的灵动状态条。
 *
 * 平时完全隐藏以保持纯净对话画布；仅在有后台任务、活跃虚拟屏或待拍板审批时滑出。
 */
@Composable
fun AgentLiveActivityStrip(
    approvalCount: Int,
    activeVirtualDisplay: LiveMissionProgressBus.ActiveVirtualDisplay?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visible = approvalCount > 0 || activeVirtualDisplay != null
    val reducedMotion = MuseMotion.isReducedMotion()
    AnimatedVisibility(
        visible = visible,
        enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
        exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
        modifier = modifier,
    ) {
        val summaryParts = buildList {
            if (activeVirtualDisplay != null) {
                add(stringResource(R.string.bot_live_display))
            }
            if (approvalCount > 0) {
                add(stringResource(R.string.agent_hub_live_approvals, approvalCount))
            }
        }
        val primaryLine = summaryParts.joinToString(" · ")
        val glassConfig = LocalLiquidGlass.current

        GlassIsland(
            config = glassConfig,
            shape = MuseShapes.pill,
            solidColor = MaterialTheme.colorScheme.surface,
            role = io.zer0.muse.ui.theme.GlassRole.NAVIGATION,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusePaddings.inputIslandHorizontal, vertical = MusePaddings.tinyGap)
                .clip(MuseShapes.pill)
                .clickable(onClick = onClick),
        ) {
            Row(
                modifier = Modifier.padding(
                    horizontal = MusePaddings.inputPadding,
                    vertical = MusePaddings.contentGap,
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Box(
                    modifier = Modifier
                        .size(MuseBotHeaderSizes.statusDot)
                        .background(MaterialTheme.accentColors.accent, CircleShape),
                )
                Text(
                    text = primaryLine,
                    style = MaterialTheme.typography.labelMedium,
                    color = LocalContentColor.current,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.size(MusePaddings.tinyGap))
                Icon(
                    imageVector = MuseIcons.chevronRight,
                    contentDescription = null,
                    tint = LocalContentColor.current.copy(alpha = MuseAlpha.subtleBorder),
                    modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                )
            }
        }
    }
}
