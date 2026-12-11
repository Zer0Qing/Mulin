package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.animation.MuseInkGlyph
import io.zer0.muse.ui.common.chat.ConversationStatusEvent
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.labelLargeStrong
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.pill

@Composable
internal fun AgentConversationStatusStack(
    conversationKey: String,
    events: List<ConversationStatusEvent>,
    onHideEvent: (String) -> Unit,
    modifier: Modifier = Modifier,
    hiddenKinds: Set<String> = emptySet(),
    onToggleKind: ((ConversationStatusKind, Boolean) -> Unit)? = null,
) {
    val first = events.firstOrNull() ?: return
    key(conversationKey) {
        var sheetOpen by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(events.isEmpty()) {
            if (events.isEmpty()) sheetOpen = false
        }

        val colors = MaterialTheme.colorScheme
        val isThinking = first.kind == ConversationStatusKind.THINKING
        val remaining = events.size - 1
        val pillLabel = when {
            events.size == 1 -> first.detail
            isThinking -> first.detail
            else -> pluralStringResource(R.plurals.agent_status_count, events.size, events.size)
        }
        val expandLabel = stringResource(R.string.agent_status_expand)
        val hideLabel = stringResource(R.string.chat_status_hide)

        // 顶栏严格收拢为单行轻盈胶囊，不在正文上方原地展开多行卡片。
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(top = MuseSpacing.xs, bottom = MuseSpacing.xs),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = MusePaddings.supportCodeMaxWidth),
                shape = MuseShapes.pill,
                color = colors.surface,
                contentColor = colors.onSurface,
                tonalElevation = MuseElevation.none,
                shadowElevation = MuseElevation.low,
                border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                    modifier = Modifier.padding(start = MuseSpacing.md, end = MuseSpacing.xs),
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(MuseShapes.pill)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = expandLabel,
                                onClick = { sheetOpen = true },
                            )
                            .padding(vertical = MuseSpacing.smTight),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        if (isThinking) {
                            MuseInkGlyph(
                                Modifier.size(MuseIconSizes.iconTiny),
                                color = colors.onSurfaceVariant,
                                animate = !MuseMotion.isReducedMotion(),
                            )
                        } else {
                            Icon(
                                imageVector = first.kind.icon,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconTiny),
                            )
                        }
                        Text(
                            text = pillLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (isThinking && remaining > 0) {
                            Text(
                                text = pluralStringResource(R.plurals.chat_status_remaining, remaining, remaining),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                        Icon(
                            imageVector = MuseIcons.chevronRight,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconTiny),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = hideLabel,
                                onClick = {
                                    events.forEach { onHideEvent(it.id) }
                                },
                            )
                            .padding(MuseSpacing.smTight),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = MuseIcons.x,
                            contentDescription = hideLabel,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconTiny),
                        )
                    }
                }
            }
        }

        if (sheetOpen) {
            AgentStatusBottomSheet(
                events = events,
                hiddenKinds = hiddenKinds,
                onDismiss = { sheetOpen = false },
                onHideEvent = { id ->
                    onHideEvent(id)
                    if (events.size <= 1) sheetOpen = false
                },
                onToggleKind = onToggleKind,
            )
        }
    }
}

@Composable
private fun AgentStatusBottomSheet(
    events: List<ConversationStatusEvent>,
    hiddenKinds: Set<String>,
    onDismiss: () -> Unit,
    onHideEvent: (String) -> Unit,
    onToggleKind: ((ConversationStatusKind, Boolean) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        headerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.chat_status_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = pluralStringResource(R.plurals.agent_status_count, events.size, events.size),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            events.forEach { event ->
                key(event.id) {
                    AgentStatusSheetCard(
                        event = event,
                        onHide = { onHideEvent(event.id) },
                        onSelect = event.action?.let { action ->
                            {
                                onDismiss()
                                action()
                            }
                        },
                    )
                }
            }

            if (onToggleKind != null) {
                Text(
                    text = stringResource(R.string.chat_status_visibility),
                    style = MaterialTheme.typography.labelMediumStrong,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(top = MuseSpacing.md, start = MuseSpacing.xs),
                )
                MuseSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MuseShapes.largeCard,
                    color = colors.surface,
                    border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        ConversationStatusKind.entries.forEachIndexed { index, kind ->
                            if (index > 0) MuseDivider()
                            val label = stringResource(kind.label)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = MuseIconSizes.touchTarget)
                                    .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                            ) {
                                Icon(
                                    imageVector = kind.icon,
                                    contentDescription = null,
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                                )
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                MuseSwitch(
                                    checked = kind.name !in hiddenKinds,
                                    onCheckedChange = { enabled -> onToggleKind(kind, enabled) },
                                    contentDescription = label,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgentStatusSheetCard(
    event: ConversationStatusEvent,
    onHide: () -> Unit,
    onSelect: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val hide by rememberUpdatedState(onHide)
    val state = rememberSwipeToDismissBoxState(
        confirmValueChange = { value ->
            if (value != SwipeToDismissBoxValue.Settled) hide()
            false
        },
        positionalThreshold = { width -> width / 3f },
    )
    val hideLabel = stringResource(R.string.chat_status_hide)
    SwipeToDismissBox(
        state = state,
        modifier = Modifier.fillMaxWidth().clipToBounds(),
        enableDismissFromStartToEnd = false,
        backgroundContent = {},
    ) {
        MuseSurface(
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    customActions = listOf(CustomAccessibilityAction(hideLabel) { hide(); true })
                },
            shape = MuseShapes.largeCard,
            color = colors.surface,
            border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (onSelect != null) {
                                Modifier.clickable(role = Role.Button, onClickLabel = event.actionLabel, onClick = onSelect)
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.md),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                ) {
                    if (event.kind == ConversationStatusKind.THINKING) {
                        MuseInkGlyph(
                            Modifier.padding(top = MuseSpacing.xxs).size(MuseIconSizes.iconSmall),
                            color = colors.onSurfaceVariant,
                            animate = !MuseMotion.isReducedMotion(),
                        )
                    } else {
                        Icon(
                            imageVector = event.kind.icon,
                            contentDescription = null,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier
                                .padding(top = MuseSpacing.xxs)
                                .size(MuseIconSizes.iconSmall),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            text = event.detail,
                            style = MaterialTheme.typography.titleSmall,
                            color = colors.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        event.statusNote?.takeIf { it.isNotBlank() }?.let { note ->
                            Text(
                                text = note,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                MuseDivider(startIndent = MuseElevation.none)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .padding(horizontal = MuseSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (onSelect != null && event.actionLabel != null) {
                        Box(
                            modifier = Modifier
                                .clip(MuseShapes.small)
                                .clickable(role = Role.Button, onClick = onSelect)
                                .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.smTight),
                        ) {
                            Text(
                                text = event.actionLabel,
                                style = MaterialTheme.typography.labelLargeStrong,
                                color = MaterialTheme.accentColors.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Box(Modifier.weight(1f))
                    }
                    Box(
                        modifier = Modifier
                            .clip(MuseShapes.small)
                            .clickable(role = Role.Button, onClick = onHide)
                            .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.smTight),
                    ) {
                        Text(
                            text = hideLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
