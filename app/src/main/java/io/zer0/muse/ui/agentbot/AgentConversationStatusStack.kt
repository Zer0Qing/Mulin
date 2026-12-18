package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors

@Composable
internal fun AgentConversationStatusStack(
    state: Ui106BotStatusState,
    items: List<Ui106BotStatusItem>,
    visibleItems: List<Ui106BotStatusItem>,
    hiddenKinds: Set<String>,
    onToggleKind: (ConversationStatusKind, Boolean) -> Unit,
    onOpenItem: (Ui106BotStatusItem) -> Unit,
) {
    val panel = state.panel ?: return
    val current = (panel as? Ui106BotStatusState.Panel.Current)?.let { selection ->
        visibleItems.firstOrNull { it.id == selection.id }
    }
    val hiddenItems = state.hidden(items)
    var showVisibility by rememberSaveable { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    MuseBottomSheet(
        onDismissRequest = state::close,
        headerContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = stringResource(
                        if (current == null) R.string.ui106_botstatus_all else R.string.ui106_botstatus_current,
                    ),
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(
                    onClick = state::close,
                    modifier = Modifier.size(MuseIconSizes.touchTarget).testTag("ui106-botstatus-close"),
                ) {
                    Icon(MuseIcons.x, contentDescription = stringResource(R.string.common_close))
                }
            }
        },
    ) {
        if (current != null) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = MuseSpacing.sm),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(current.title, style = MaterialTheme.typography.titleMedium)
                Ui106BotStatusMetadata(current)
                current.evidence?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                if (current.action != null && current.actionLabel != null) {
                    TextButton(onClick = { onOpenItem(current) }) { Text(current.actionLabel) }
                }
                if (!current.requiresAttention) {
                    TextButton(onClick = { state.hide(current) }) { Text(stringResource(R.string.chat_status_hide)) }
                }
                TextButton(onClick = state::openAll) { Text(stringResource(R.string.ui106_botstatus_all)) }
            }
        } else {
            if (visibleItems.isEmpty()) {
                Text(
                    stringResource(R.string.chat_status_empty),
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = MuseSpacing.md),
                )
            }
            visibleItems.forEachIndexed { index, item ->
                key(item.id) {
                    if (index > 0) MuseDivider()
                    Ui106BotStatusRow(item, onClick = {
                        if (item.requiresAttention) onOpenItem(item) else state.openCurrent(item)
                    }, onHide = { state.hide(item) })
                }
            }
            if (hiddenItems.isNotEmpty()) {
                Text(
                    stringResource(R.string.ui106_botstatus_hidden),
                    modifier = Modifier.padding(top = MuseSpacing.lg, bottom = MuseSpacing.xs)
                        .semantics { heading() },
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
                hiddenItems.forEach { item ->
                    key(item.id) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            Text(
                                item.title,
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextButton(
                                onClick = { state.restore(item) },
                                modifier = Modifier.testTag("ui106-botstatus-restore:${item.id}"),
                            ) {
                                Text(stringResource(R.string.ui106_botstatus_restore))
                            }
                        }
                    }
                }
            }
            TextButton(onClick = { showVisibility = !showVisibility }) {
                Text(stringResource(R.string.chat_status_visibility))
            }
            if (showVisibility) {
                ConversationStatusKind.entries.filterNot { it == ConversationStatusKind.ACTION }.forEach { kind ->
                    val label = stringResource(kind.label)
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            label,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        MuseSwitch(
                            checked = kind.name !in hiddenKinds,
                            onCheckedChange = { onToggleKind(kind, it) },
                            contentDescription = label,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106BotStatusRow(item: Ui106BotStatusItem, onClick: () -> Unit, onHide: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.weight(1f)
                .testTag("ui106-botstatus-item:${item.id}")
                .clickable(role = Role.Button, onClickLabel = item.actionLabel.takeIf { item.requiresAttention }, onClick = onClick)
                .heightIn(min = MuseIconSizes.touchTarget)
                .padding(vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                if (item.requiresAttention) MuseIcons.shield else item.kind.icon,
                contentDescription = null,
                tint = if (item.requiresAttention) MaterialTheme.accentColors.accent else colors.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall)
                Ui106BotStatusMetadata(item)
            }
            Icon(MuseIcons.chevronRight, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconTiny))
        }
        if (!item.requiresAttention) {
            IconButton(
                onClick = onHide,
                modifier = Modifier.size(MuseIconSizes.touchTarget).testTag("ui106-botstatus-hide:${item.id}"),
            ) {
                Icon(
                    MuseIcons.x,
                    contentDescription = stringResource(R.string.chat_status_hide),
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
            }
        }
    }
}

@Composable
private fun Ui106BotStatusMetadata(item: Ui106BotStatusItem) {
    val colors = MaterialTheme.colorScheme
    item.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
    item.progress?.let {
        Text(
            stringResource(R.string.ui106_botstatus_steps, it.completed, it.total),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}
