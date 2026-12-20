package io.zer0.muse.ui.agentbot

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.lerp
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.chat.ChatMoreMenuButton
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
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
import io.zer0.muse.ui.theme.botNamePill
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.titleSmallStrong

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
    profileModifier: Modifier = Modifier,
    avatarMotion: AgentProfileAvatarMotion? = null,
) {
    val profileLabel = stringResource(R.string.agent_profile_open)
    val homeNavigation = LocalAgentHomeNavigation.current
    val menu: @Composable () -> Unit = {
        ChatMoreMenuButton(
            quickActions,
            sessionRows,
            toolRows,
            hasActivity,
            onSearch = if (homeNavigation == null) onOpenSearch else null,
        )
    }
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
            menu()
        }
    }
    AgentHeaderLayout(leading, trailing, compactIdentity, modifier) { expandedWidth, compactWidth, progress ->
        AgentIdentity(
            assistant = assistant,
            expandedWidth = expandedWidth,
            compactWidth = compactWidth,
            progress = progress,
            classic = museClassic,
            duration = duration,
            presence = presenceState,
            profileModifier = profileModifier,
            avatarMotion = avatarMotion,
            profileAction = Modifier.clip(MuseShapes.pill)
                .clickable(role = Role.Button, onClickLabel = profileLabel, onClick = onOpenProfile),
        )
    }
}

@Composable
private fun AgentHeaderLayout(
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    compactIdentity: Boolean,
    modifier: Modifier,
    identity: @Composable (Dp, Dp, Float) -> Unit,
) {
    val cutout = WindowInsets.displayCutout
    val startSlot: @Composable () -> Unit = {
        Box(Modifier.windowInsetsPadding(cutout.only(WindowInsetsSides.Start)).padding(start = MusePaddings.screen)) {
            leading()
        }
    }
    val endSlot: @Composable () -> Unit = {
        Box(Modifier.windowInsetsPadding(cutout.only(WindowInsetsSides.End)).padding(end = MusePaddings.screen)) {
            trailing()
        }
    }
    val progress = if (compactIdentity) 1f else LocalAgentHeaderProgress.current.coerceIn(0f, 1f)
    SubcomposeLayout(modifier.fillMaxWidth()) { constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val width = constraints.maxWidth
        val start = subcompose("leading", startSlot).single().measure(loose)
        val end = subcompose("trailing", endSlot).single().measure(loose.copy(maxWidth = width - start.width))
        val gap = MuseSpacing.xs.roundToPx()
        val left = (start.width + gap).coerceAtMost(width - end.width)
        val right = (width - end.width - gap).coerceAtLeast(left)
        val reserve = maxOf(start.width, end.width) + MusePaddings.contentGap.roundToPx()
        val symmetric = (width - reserve * 2).coerceIn(0, right - left)
        // Borrow the unused space next to the smaller control only when necessary.
        val expanded = maxOf(symmetric, minOf(MuseIconSizes.touchTarget.roundToPx(), right - left))
        val compact = right - left
        val spread = (progress * 2).coerceAtMost(1f)
        val center = subcompose("identity") {
            identity(expanded.toDp(), compact.toDp(), progress)
        }.single().measure(loose.copy(maxWidth = lerp(expanded, compact, spread)))
        val x = ((width - center.width) / 2).coerceIn(left, right - center.width)
        layout(width, constraints.constrainHeight(maxOf(start.height, center.height, end.height))) {
            start.placeRelative(0, 0)
            center.placeRelative(x, 0)
            end.placeRelative(width - end.width, 0)
        }
    }
}

@Composable
private fun AgentIdentity(
    assistant: AssistantEntity,
    expandedWidth: Dp,
    compactWidth: Dp,
    progress: Float,
    classic: Boolean,
    duration: String?,
    presence: AgentPresenceState,
    profileModifier: Modifier,
    avatarMotion: AgentProfileAvatarMotion?,
    profileAction: Modifier,
) {
    val expandedSize = minOf(expandedWidth, if (classic) MuseAvatarSize.list else MuseBotHeaderSizes.centerAvatar)
    val nameStyle = if (classic) MaterialTheme.typography.titleSmallStrong else MaterialTheme.typography.botNamePill
    val measured = rememberTextMeasurer().measure(assistant.name, nameStyle, maxLines = 1)
    val nameWidth = with(LocalDensity.current) { measured.size.width.toDp() }
    val dot = if (presence != AgentPresenceState.IDLE) MuseBotHeaderSizes.statusDot + MusePaddings.tightGap else 0.dp
    val narrow = nameWidth + dot + MuseAvatarSize.inline + MusePaddings.contentGap * 2 + MusePaddings.tightGap > compactWidth
    val compactSize = minOf(compactWidth, if (narrow) MuseIconSizes.iconLarge else MuseAvatarSize.inline)
    val compactPadding = if (narrow) MusePaddings.tightGap else MusePaddings.contentGap
    val size = lerp(expandedSize, compactSize, progress)
    val padding = lerp(MusePaddings.contentGap, compactPadding, progress)
    // Make room beside the name first, then extend the pill underneath the avatar.
    val slide = (progress * 2).coerceAtMost(1f)
    val join = (progress * 2 - 1f).coerceAtLeast(0f)
    val slot = (size + padding) * slide
    val inset = slot * join
    val outside = slot - inset
    val arrowWidth = MusePaddings.contentGap * 2 + MusePaddings.tinyGap + MuseIconSizes.iconTiny
    val showArrow = !classic && nameWidth + dot + arrowWidth <= expandedWidth
    Layout(
        content = {
            // Keep Coil's decode size stable. The layout supplies the visible diameter.
            AssistantAvatar(
                assistant,
                modifier = profileModifier.agentProfileAvatar(avatarMotion).then(profileAction)
                    .testTag(AGENT_HEADER_AVATAR_TAG).scaleAgentAvatar(expandedSize),
                avatarSize = expandedSize,
            )
            AgentNamePill(
                assistant.name, measured.size.height, duration, presence, classic, progress, padding, inset, showArrow, profileAction,
            )
        },
    ) { (avatarSlot, pillSlot), constraints ->
        val diameter = size.roundToPx().coerceAtMost(constraints.maxHeight)
        val avatar = avatarSlot.measure(Constraints.fixed(diameter, diameter))
        val margin = outside.roundToPx().coerceAtMost(constraints.maxWidth)
        val pill = pillSlot.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = constraints.maxWidth - margin))
        val width = maxOf(avatar.width, margin + pill.width)
        val top = if (classic) MuseSpacing.xs else (MuseIconSizes.touchTarget - MuseFloatingIslandSizes.circleSize) / 2
        val gap = if (classic) MuseSpacing.xs else -MuseBotHeaderSizes.namePillOverlap
        val bottom = if (classic) MuseSpacing.xs else 0.dp
        val pillY = lerp((top + expandedSize + gap).roundToPx().coerceAtLeast(0), 0, progress)
        val avatarY = lerp(top.roundToPx(), ((pill.height - compactSize.roundToPx()) / 2).coerceAtLeast(0), progress)
        val avatarX = lerp((width - diameter) / 2, padding.roundToPx().coerceAtMost(width - diameter), slide)
        val pillX = (width - pill.width + margin) / 2
        val height = maxOf(pillY + pill.height + (bottom * (1f - progress)).roundToPx(), avatarY + diameter)
        layout(width, constraints.constrainHeight(height)) {
            avatar.placeRelative(avatarX, avatarY, zIndex = if (join > 0f) 1f else 0f)
            pill.placeRelative(pillX, pillY)
        }
    }
}

// Scale the fallback glyph and border together with the portrait, keeping the hit area at its placed size.
private fun Modifier.scaleAgentAvatar(expandedSize: Dp) = layout { measurable, constraints ->
    val source = expandedSize.roundToPx().coerceAtLeast(1)
    val image = measurable.measure(Constraints.fixed(source, source))
    val diameter = minOf(constraints.constrainWidth(source), constraints.constrainHeight(source))
    val scale = diameter.toFloat() / source
    layout(diameter, diameter) {
        image.placeWithLayer(0, 0) {
            transformOrigin = TransformOrigin(0f, 0f)
            scaleX = scale
            scaleY = scale
        }
    }
}

@Composable
private fun AgentNamePill(
    name: String,
    lineHeight: Int,
    duration: String?,
    presence: AgentPresenceState,
    classic: Boolean,
    progress: Float,
    padding: Dp,
    inset: Dp,
    showArrow: Boolean,
    action: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val vertical = if (classic) lerp(MuseSpacing.xs, MusePaddings.compactChipVertical, progress) else MusePaddings.compactChipVertical
    Surface(
        shape = MuseShapes.pill,
        color = if (classic) colors.surfaceVariant else colors.surface,
        shadowElevation = if (classic) 0.dp else MuseElevation.low,
        border = if (classic) null else BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
    ) {
        Box(action.padding(start = inset)) {
            Row(
                modifier = Modifier.testTag(AGENT_HEADER_NAME_TAG)
                    .heightIn(min = lerp(MuseBotHeaderSizes.namePillHeight, MuseIconSizes.touchTarget, progress))
                    .padding(
                        start = lerp(padding, MusePaddings.tightGap, progress),
                        end = padding,
                        top = vertical,
                        bottom = vertical,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AnimatedVisibility(
                    visible = presence != AgentPresenceState.IDLE,
                    enter = MuseMotion.scaleFadeEnter(MuseAnimation.FAST_MS, initialScale = 0.5f),
                    exit = MuseMotion.scaleFadeExit(MuseAnimation.FAST_MS, targetScale = 0.5f),
                ) {
                    val gap = lerp(MusePaddings.tinyGap, MusePaddings.tightGap, progress)
                    val scale = if (classic) progress else 1f
                    Box(Modifier.padding(end = gap * scale).size(MuseBotHeaderSizes.statusDot * scale)) {
                        AgentPresenceDot(presence)
                    }
                }
                Column(Modifier.weight(1f, fill = false), horizontalAlignment = Alignment.CenterHorizontally) {
                    AgentNameText(name, lineHeight, classic, duration, progress)
                }
                if (showArrow && progress < 1f) {
                    Icon(
                        MuseIcons.chevronRight,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = MusePaddings.tinyGap * (1f - progress))
                            .size(MuseIconSizes.iconTiny * (1f - progress)),
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentNameText(name: String, lineHeight: Int, classic: Boolean, duration: String?, progress: Float) {
    val style = if (classic) MaterialTheme.typography.titleSmallStrong else MaterialTheme.typography.botNamePill
    val twoLines = classic && progress < 1f
    Text(
        name,
        modifier = if (twoLines) {
            Modifier.clipToBounds().layout { measurable, constraints ->
                val text = measurable.measure(constraints)
                val firstLine = minOf(text.height, lineHeight)
                layout(text.width, lerp(text.height, firstLine, progress)) { text.placeRelative(0, 0) }
            }
        } else {
            Modifier
        },
        style = style,
        maxLines = if (twoLines) 2 else 1,
        textAlign = TextAlign.Center,
        overflow = TextOverflow.Ellipsis,
    )
    if (twoLines && duration != null) {
        Text(
            duration,
            modifier = Modifier.clipToBounds().layout { measurable, constraints ->
                val text = measurable.measure(constraints)
                layout(lerp(text.width, 0, progress), lerp(text.height, 0, progress)) {
                    text.placeRelative(-lerp(0, text.width / 2, progress), 0)
                }
            },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
