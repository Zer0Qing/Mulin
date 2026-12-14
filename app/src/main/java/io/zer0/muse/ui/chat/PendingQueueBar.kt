package io.zer0.muse.ui.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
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
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

@Composable
internal fun PendingQueueBar(
    queue: List<PendingMessage>,
    canSend: Boolean,
    canEdit: Boolean,
    saving: Boolean,
    onSend: (Uuid) -> Unit,
    onSendGroup: (List<Uuid>) -> Unit,
    onEdit: suspend (Uuid, String) -> Boolean,
    onRemove: (Uuid) -> Unit,
    onClear: () -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }
    var editId by remember { mutableStateOf<Uuid?>(null) }
    var removeId by remember { mutableStateOf<Uuid?>(null) }

    MuseSurface(
        shape = MuseShapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(horizontal = MuseSpacing.sm)) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.chat_draft_unsent),
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(horizontal = MuseSpacing.xs),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MuseTextAction(
                        text = stringResource(if (queue.size == 1) R.string.action_send else R.string.chat_draft_send_together),
                        enabled = canSend && !saving && queue.all(PendingMessage::hasContent),
                        onClick = { onSendGroup(queue.map(PendingMessage::id)) },
                    )
                    if (queue.size > 1) {
                        MuseTactileButton(
                            icon = MuseIcons.trash,
                            iconSize = MuseIconSizes.iconSmall,
                            contentDescription = stringResource(R.string.chat_draft_clear),
                            enabled = !saving,
                            onClick = { confirmClear = true },
                        )
                    }
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = MusePaddings.maxMessageFieldHeight)
                    .verticalScroll(rememberScrollState()).padding(bottom = MuseSpacing.xs),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                queue.forEach { item ->
                    key(item.id) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            DraftPreviewBubble(
                                text = item.text,
                                quote = item.replyOverride?.takeIf(String::isNotBlank) ?: item.replySource?.content,
                                imageCount = item.images.size,
                                documentNames = item.documents.map(PendingDocument::name),
                                maxLines = 2,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            DraftItemMenu(
                                canSend = canSend && item.hasContent && queue.size > 1,
                                canEdit = canEdit,
                                saving = saving,
                                onSend = { onSend(item.id) },
                                onEdit = { editId = item.id },
                                onRemove = { removeId = item.id },
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        MuseDialog(
            title = stringResource(R.string.chat_draft_clear_title),
            content = {},
            confirmText = stringResource(R.string.chat_draft_clear),
            confirmEnabled = !saving,
            onConfirm = {
                confirmClear = false
                onClear()
            },
            onDismissRequest = { confirmClear = false },
            destructive = true,
        )
    }
    queue.firstOrNull { it.id == editId }?.let { item ->
        DraftEditDialog(item, saving, onEdit) { editId = null }
    }
    queue.firstOrNull { it.id == removeId }?.let { item ->
        MuseDialog(
            title = stringResource(R.string.chat_draft_delete_title),
            content = {
                DraftPreviewBubble(
                    item.text,
                    item.replyOverride ?: item.replySource?.content,
                    item.images.size,
                    item.documents.map(PendingDocument::name),
                    maxLines = 3,
                )
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !saving,
            onConfirm = {
                removeId = null
                onRemove(item.id)
            },
            onDismissRequest = { removeId = null },
            destructive = true,
        )
    }
}

@Composable
private fun DraftItemMenu(
    canSend: Boolean,
    canEdit: Boolean,
    saving: Boolean,
    onSend: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        MuseTactileButton(
            icon = MuseIcons.moreHorizontal,
            iconSize = MuseIconSizes.iconSmall,
            contentDescription = stringResource(R.string.chat_draft_item_actions),
            enabled = !saving,
            onClick = { open = true },
        )
        MuseAnchoredMenu(expanded = open && !saving, onDismissRequest = { open = false }, alignEnd = true) {
            if (canEdit) {
                MuseListItem(
                    headlineContent = { Text(stringResource(R.string.common_edit)) },
                    onClick = {
                        open = false
                        onEdit()
                    },
                )
            }
            if (canSend) {
                MuseListItem(
                    headlineContent = { Text(stringResource(R.string.chat_pending_send_cd)) },
                    onClick = {
                        open = false
                        onSend()
                    },
                )
            }
            MuseListItem(
                headlineContent = { Text(stringResource(R.string.common_delete)) },
                onClick = {
                    open = false
                    onRemove()
                },
            )
        }
    }
}

@Composable
private fun DraftEditDialog(item: PendingMessage, saving: Boolean, onEdit: suspend (Uuid, String) -> Boolean, onClose: () -> Unit) {
    var text by remember(item.id) { mutableStateOf(item.text) }
    var confirming by remember(item.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    MuseDialog(
        title = stringResource(R.string.chat_draft_edit),
        content = {
            MuseTextField(
                value = text,
                onValueChange = { text = it },
                label = { Text(stringResource(R.string.chat_draft_message)) },
                enabled = !saving && !confirming,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving && !confirming &&
            (text.isNotBlank() || item.images.isNotEmpty() || item.documents.isNotEmpty()),
        onConfirm = {
            confirming = true
            scope.launch {
                try {
                    if (onEdit(item.id, text)) onClose()
                } finally {
                    confirming = false
                }
            }
        },
        onDismissRequest = { if (!confirming) onClose() },
    )
}

@Composable
internal fun DraftPreviewBubble(
    text: String,
    quote: String?,
    imageCount: Int,
    documentNames: List<String>,
    maxLines: Int = Int.MAX_VALUE,
    modifier: Modifier = Modifier,
) {
    MuseSurface(
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            if (!quote.isNullOrBlank()) {
                Text(
                    stringResource(R.string.chat_draft_quote, quote),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (text.isNotBlank()) {
                Text(text, maxLines = maxLines, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            }
            if (imageCount > 0) {
                Text(stringResource(R.string.chat_draft_image_count, imageCount), style = MaterialTheme.typography.bodySmall)
            }
            if (documentNames.isNotEmpty()) {
                Text(
                    documentNames.joinToString(" · "),
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
