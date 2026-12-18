package io.zer0.muse.ui.agentbot

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.chat.ChatMoreMenuButton
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.chat.MuseClassicConversationTitle
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.screen.ClassicHomeHeaderLayout
import io.zer0.muse.ui.screen.DrawerFloatingCircleButton
import io.zer0.muse.ui.screen.DrawerFloatingMenuButton
import io.zer0.muse.ui.theme.LocalMuseAccentColors
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBotHeaderSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseFloatingIslandSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSpringTier
import io.zer0.muse.ui.theme.botNamePill
import io.zer0.muse.ui.theme.pill

/** Keeps the classic pager’s header anchored to the window during horizontal swipes. */
internal class AgentHeaderHost {
    var content by androidx.compose.runtime.mutableStateOf<(@Composable () -> Unit)?>(null)
    var height by androidx.compose.runtime.mutableStateOf(MuseBotHeaderSizes.centerAvatar)
}

internal val LocalAgentHomeNavigation = compositionLocalOf<(@Composable (@Composable () -> Unit) -> Unit)?> { null }

internal const val AGENT_HEADER_AVATAR_TAG = "agent-header-avatar"
internal const val AGENT_HEADER_NAME_TAG = "agent-header-name"
internal const val AGENT_HEADER_PRESENCE_DOT_TAG = "agent-header-presence-dot"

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
    museClassic: Boolean = false,
    compactIdentity: Boolean = false,
    duration: String? = null,
    presenceState: AgentPresenceState = AgentPresenceState.IDLE,
) {
    val colors = MaterialTheme.colorScheme
    val name = assistant.name
    val profileLabel = stringResource(R.string.agent_profile_open)
    val homeNavigation = LocalAgentHomeNavigation.current
    val menu: @Composable () -> Unit = { ChatMoreMenuButton(quickActions, sessionRows, toolRows, hasActivity) }
    homeNavigation?.invoke(menu)
    val leading: @Composable () -> Unit = {
        if (homeNavigation == null) {
            DrawerFloatingMenuButton(
                icon = leadingIcon,
                contentDescription = leadingLabel,
                onClick = onLeadingClick,
                showDot = leadingUnread,
            )
        }
    }
    val trailing: @Composable () -> Unit = {
        if (homeNavigation == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                DrawerFloatingCircleButton(
                    icon = MuseIcons.search,
                    contentDescription = stringResource(R.string.home_drawer_global_search),
                    onClick = onOpenSearch,
                )
                menu()
            }
        }
    }
    val profileAction = Modifier.clip(MuseShapes.pill)
        .clickable(role = Role.Button, onClickLabel = profileLabel, onClick = onOpenProfile)
    val nameWidth = rememberTextMeasurer().measure(
        name,
        MaterialTheme.typography.botNamePill,
        maxLines = 1,
    ).size.width
    AnimatedContent(
        targetState = compactIdentity,
        modifier = modifier,
        transitionSpec = {
            (MuseMotion.scaleFadeEnter(MuseAnimation.FAST_MS, initialScale = 0.94f) togetherWith
                MuseMotion.scaleFadeExit(MuseAnimation.FAST_MS, targetScale = 0.96f))
                .using(SizeTransform(clip = false) { _, _ -> MuseMotion.springSpec(MuseSpringTier.STEADY) })
        },
        label = "agent_header_identity_mode",
    ) { isCompact ->
        if (isCompact) {
            CompactAgentHeaderLayout(
                leading = leading,
                center = { CompactAgentIdentity(assistant, profileLabel, onOpenProfile, presenceState) },
                trailing = trailing,
                modifier = Modifier,
            )
        } else if (museClassic) {
            ClassicHomeHeaderLayout(
                leading = leading,
                center = {
                    Column(
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget).padding(vertical = MuseSpacing.xs),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        BoxWithConstraints {
                            AssistantAvatar(
                                assistant,
                                modifier = profileAction.testTag(AGENT_HEADER_AVATAR_TAG),
                                avatarSize = minOf(MuseAvatarSize.list, maxWidth),
                            )
                        }
                        Surface(
                            modifier = Modifier.testTag(AGENT_HEADER_NAME_TAG),
                            shape = MuseShapes.pill,
                            color = colors.surfaceVariant,
                        ) {
                            Box(profileAction) { MuseClassicConversationTitle(title = name, duration = duration) }
                        }
                    }
                },
                trailing = trailing,
                modifier = Modifier,
            )
        } else {
            val center: @Composable (Modifier) -> Unit = { centerModifier ->
                Column(
                    modifier = centerModifier
                        .padding(top = (MuseIconSizes.touchTarget - MuseFloatingIslandSizes.circleSize) / 2),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(-MuseBotHeaderSizes.namePillOverlap),
                ) {
                    BoxWithConstraints {
                        AssistantAvatar(
                            assistant,
                            modifier = profileAction.testTag(AGENT_HEADER_AVATAR_TAG),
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
                        BoxWithConstraints {
                            val hasPresenceDot = presenceState != AgentPresenceState.IDLE
                            val dotOverhead = if (hasPresenceDot) MuseBotHeaderSizes.statusDot + MusePaddings.tinyGap else 0.dp
                            val compact = nameWidth + with(LocalDensity.current) {
                                (MusePaddings.contentGap * 2 + MusePaddings.tinyGap + MuseIconSizes.iconTiny + dotOverhead).roundToPx()
                            } > constraints.maxWidth
                            Row(
                                modifier = profileAction.heightIn(min = MuseBotHeaderSizes.namePillHeight)
                                    .padding(
                                        horizontal = MusePaddings.contentGap,
                                        vertical = MusePaddings.compactChipVertical,
                                    ),
                                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AnimatedVisibility(
                                    visible = hasPresenceDot,
                                    enter = MuseMotion.scaleFadeEnter(MuseAnimation.FAST_MS, initialScale = 0.5f),
                                    exit = MuseMotion.scaleFadeExit(MuseAnimation.FAST_MS, targetScale = 0.5f),
                                ) {
                                    AgentPresenceDot(presenceState)
                                }
                                Text(
                                    name,
                                    modifier = Modifier.weight(1f, fill = false),
                                    style = MaterialTheme.typography.botNamePill,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!compact) {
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
                }
            }
            ClassicHomeHeaderLayout(leading, { center(Modifier) }, trailing, Modifier)
        }
    }
}

@Composable
private fun CompactAgentHeaderLayout(
    leading: @Composable () -> Unit,
    center: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    modifier: Modifier,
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
        val slotConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val start = leadingSlot.measure(slotConstraints)
        val width = constraints.maxWidth
        val end = trailingSlot.measure(slotConstraints.copy(maxWidth = width - start.width))
        val gap = MuseSpacing.xs.roundToPx()
        val identityStart = (start.width + gap).coerceAtMost(width - end.width)
        val identityEnd = (width - end.width - gap).coerceAtLeast(identityStart)
        val identity = centerSlot.measure(slotConstraints.copy(maxWidth = identityEnd - identityStart))
        // Center when the name fits and use spare space towards the leading control on narrow screens.
        val identityLeft = ((width - identity.width) / 2).coerceIn(identityStart, identityEnd - identity.width)
        val height = constraints.constrainHeight(maxOf(start.height, identity.height, end.height))
        layout(width, height) {
            start.placeRelative(0, (height - start.height) / 2)
            identity.placeRelative(identityLeft, (height - identity.height) / 2)
            end.placeRelative(width - end.width, (height - end.height) / 2)
        }
    }
}

@Composable
private fun CompactAgentIdentity(
    assistant: AssistantEntity,
    profileLabel: String,
    onOpenProfile: () -> Unit,
    presenceState: AgentPresenceState = AgentPresenceState.IDLE,
) {
    val colors = MaterialTheme.colorScheme
    val nameStyle = MaterialTheme.typography.botNamePill
    val nameWidthPx = rememberTextMeasurer().measure(assistant.name, nameStyle, maxLines = 1).size.width
    val hasPresenceDot = presenceState != AgentPresenceState.IDLE
    BoxWithConstraints {
        val dotOverhead = if (hasPresenceDot) MuseBotHeaderSizes.statusDot + MusePaddings.tightGap else 0.dp
        val standardOverhead = MuseAvatarSize.inline + MusePaddings.contentGap * 2 + MusePaddings.tightGap + dotOverhead
        val nameWidth = with(LocalDensity.current) { nameWidthPx.toDp() }
        val narrow = nameWidth + standardOverhead > maxWidth
        Surface(
            shape = MuseShapes.pill,
            color = colors.surface,
            shadowElevation = MuseElevation.low,
            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        ) {
            Row(
                modifier = Modifier
                    .sizeIn(minWidth = MuseIconSizes.touchTarget, minHeight = MuseIconSizes.touchTarget)
                    .clickable(role = Role.Button, onClickLabel = profileLabel, onClick = onOpenProfile)
                    .padding(horizontal = if (narrow) MusePaddings.tightGap else MusePaddings.contentGap),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AssistantAvatar(
                    assistant,
                    modifier = Modifier.testTag(AGENT_HEADER_AVATAR_TAG),
                    avatarSize = if (narrow) MuseIconSizes.iconLarge else MuseAvatarSize.inline,
                )
                if (hasPresenceDot) {
                    AgentPresenceDot(presenceState)
                }
                Text(
                    text = assistant.name,
                    modifier = Modifier.weight(1f, fill = false).testTag(AGENT_HEADER_NAME_TAG),
                    style = nameStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AgentPresenceDot(state: AgentPresenceState) {
    val dotColor = when (state) {
        AgentPresenceState.WORKING -> LocalMuseAccentColors.current.accent
        AgentPresenceState.NEEDS_ATTENTION -> MaterialTheme.colorScheme.error
        AgentPresenceState.IDLE -> return
    }
    Box(
        modifier = Modifier
            .testTag(AGENT_HEADER_PRESENCE_DOT_TAG)
            .size(MuseBotHeaderSizes.statusDot)
            .clip(CircleShape)
            .background(dotColor),
    )
}

internal fun agentProfileAssistant(assistant: AssistantEntity?, name: String, avatarUri: String?): AssistantEntity =
    assistant ?: AssistantEntity(
        id = AssistantRepository.BUILT_IN_ASSISTANT_ID,
        name = name,
        avatarImageUrl = avatarUri.orEmpty(),
    )
