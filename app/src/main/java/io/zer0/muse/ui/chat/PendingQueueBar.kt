package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import kotlin.uuid.Uuid
import kotlinx.coroutines.launch

@Composable
internal fun PendingQueueBar(
    queue: List<PendingMessage>,
    canSend: Boolean,
    canEdit: Boolean,
    saving: Boolean,
    hasComposerDraft: () -> Boolean,
    onSend: (Uuid) -> Unit,
    onEdit: suspend (Uuid, Boolean) -> Boolean,
    onRemove: (Uuid) -> Unit,
    onClear: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var editId by remember { mutableStateOf<Uuid?>(null) }
    var removeId by remember { mutableStateOf<Uuid?>(null) }
    val scope = rememberCoroutineScope()
    val title = stringResource(R.string.chat_pending_queue_title)

    MuseSurface(
        onClick = { open = true },
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MuseIcons.stack,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
            Text(
                title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Surface(
                shape = MuseShapes.pill,
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
            ) {
                Text(
                    stringResource(R.string.chat_pending_count, queue.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
                )
            }
            Icon(
                imageVector = MuseIcons.chevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconSmall),
            )
        }
    }

    if (open) {
        MuseBottomSheet(
            onDismissRequest = {
                open = false
                confirmClear = false
                editId = null
                removeId = null
            },
            headerContent = { Text(title, style = MaterialTheme.typography.titleLarge) },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                queue.forEach { item ->
                    key(item.id) {
                        PendingQueueItem(
                            item = item,
                            canSend = canSend && !saving,
                            canEdit = canEdit && !saving,
                            canRemove = !saving,
                            onSend = { onSend(item.id) },
                            onEdit = {
                                if (hasComposerDraft()) {
                                    editId = item.id
                                } else {
                                    scope.launch { if (onEdit(item.id, false)) open = false }
                                }
                            },
                            onRemove = { removeId = item.id },
                        )
                    }
                }
            }
            MuseTextAction(
                text = stringResource(R.string.chat_pending_clear),
                onClick = { confirmClear = true },
                enabled = !saving,
                destructive = true,
            )
        }
    }
    if (open && confirmClear) {
        MuseDialog(
            title = stringResource(R.string.chat_pending_clear_title),
            content = { Text(stringResource(R.string.chat_pending_clear_confirm)) },
            confirmText = stringResource(R.string.chat_pending_clear),
            confirmEnabled = !saving,
            onConfirm = {
                confirmClear = false
                open = false
                onClear()
            },
            onDismissRequest = { confirmClear = false },
            destructive = true,
        )
    }
    val pendingEditId = editId
    if (open && pendingEditId != null && queue.any { it.id == pendingEditId }) {
        MuseDialog(
            title = stringResource(R.string.chat_pending_edit_title),
            content = { Text(stringResource(R.string.chat_pending_edit_body)) },
            confirmText = stringResource(R.string.chat_pending_edit_keep),
            confirmEnabled = !saving,
            onConfirm = {
                editId = null
                scope.launch { if (onEdit(pendingEditId, true)) open = false }
            },
            onDismissRequest = { editId = null },
        )
    }
    val pendingRemoval = queue.firstOrNull { it.id == removeId }
    if (open && pendingRemoval != null) {
        MuseDialog(
            title = stringResource(R.string.chat_pending_remove_title),
            content = { Column { PendingQueuePreview(pendingRemoval) } },
            confirmText = stringResource(R.string.chat_pending_remove_cd),
            confirmEnabled = !saving,
            onConfirm = {
                removeId = null
                onRemove(pendingRemoval.id)
            },
            onDismissRequest = { removeId = null },
            destructive = true,
        )
    }
}

@Composable
private fun PendingQueueItem(
    item: PendingMessage,
    canSend: Boolean,
    canEdit: Boolean,
    canRemove: Boolean,
    onSend: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    MuseSurface(
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            PendingQueuePreview(item)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                MuseTextAction(
                    text = stringResource(R.string.chat_pending_send_cd),
                    onClick = onSend,
                    enabled = canSend && item.hasContent,
                )
                MuseTextAction(
                    text = stringResource(R.string.common_edit),
                    onClick = onEdit,
                    enabled = canEdit,
                )
                MuseTextAction(
                    text = stringResource(R.string.chat_pending_remove_cd),
                    onClick = onRemove,
                    enabled = canRemove,
                    destructive = true,
                )
            }
        }
    }
}

@Composable
private fun PendingQueuePreview(item: PendingMessage) {
    val attachments = item.documents.map { it.name } +
        listOfNotNull(stringResource(R.string.chat_pending_image_only).takeIf { item.images.isNotEmpty() })
    Text(
        text = item.text.ifBlank {
            attachments.joinToString(" · ").ifBlank { item.replyOverride ?: item.replySource?.content.orEmpty() }
        },
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
    )
    if (item.text.isNotBlank() && attachments.isNotEmpty()) {
        Text(
            text = attachments.joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
