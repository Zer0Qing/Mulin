package io.zer0.muse.ui.chat

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.ai.core.CallOutput
import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.CallReceiptStatus
import io.zer0.ai.core.CallSpeaker
import io.zer0.muse.R
import io.zer0.muse.data.session.cardSourceKey
import io.zer0.muse.data.session.expandableTurns
import io.zer0.muse.data.session.hasRemovableTranscript
import io.zer0.muse.data.session.toCardContent
import io.zer0.muse.data.session.toPlainText
import io.zer0.muse.data.sharing.takeCodePoints
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.markdown.CardAction
import io.zer0.muse.ui.markdown.CardLibrary
import kotlinx.coroutines.launch

private const val PREVIEW_CODE_POINTS = 160

@Composable
internal fun ChatCallReceiptCard(
    receipt: CallReceipt,
    selecting: Boolean,
    selected: Boolean,
    onSelect: () -> Unit,
    onKeep: ((String) -> Boolean)?,
    onDelete: (() -> Unit)?,
    /** 逐字原话授权；撤权后不展开原话，只保留时长、摘要与已确认任务。 */
    verbatimApproved: Boolean,
    /** 把已确认任务选存进卡片库；重复保存由卡片库幂等 id 去重。 */
    onSaveCard: ((CallOutput) -> Unit)? = null,
    /** 用户确认仅移除逐字稿（保留摘要与已确认任务）；为 null 时只展示不提供入口。 */
    onRemoveTranscript: (() -> Unit)? = null,
) {
    var showDetails by remember(receipt.callId) { mutableStateOf(false) }
    var confirmDelete by remember(receipt.callId) { mutableStateOf(false) }
    var confirmRemoveTranscript by remember(receipt.callId) { mutableStateOf(false) }
    // 原话保留由用户控制：默认折叠，用户点开才展开；撤权（verbatimApproved=false）后即使点开也不展开。
    var verbatimExpanded by remember(receipt.callId, verbatimApproved) { mutableStateOf(false) }
    val showVerbatim = verbatimApproved && verbatimExpanded
    val scope = rememberCoroutineScope()
    // 未注入回调时直接走已注册的卡片库；同一任务重复保存由卡片库的幂等 id 去重。
    val saveCard: (CallOutput) -> Unit = onSaveCard ?: { output ->
        val library = org.koin.core.context.GlobalContext.getOrNull()?.getOrNull<CardLibrary>()
        if (library != null) {
            scope.launch {
                library.store(
                    sourceId = output.cardSourceKey(receipt),
                    action = CardAction.Save("markdown", output.toCardContent()),
                )
            }
        }
    }
    val title = stringResource(
        when (receipt.status) {
            CallReceiptStatus.COMPLETED -> R.string.call_receipt_completed
            CallReceiptStatus.INTERRUPTED -> R.string.call_receipt_interrupted
        },
    )
    val duration = DateUtils.formatElapsedTime(receipt.durationMs / 1_000)
    val durationDescription = stringResource(R.string.call_receipt_duration, duration)
    val colors = MaterialTheme.colorScheme
    val interaction = if (selecting) {
        Modifier.toggleable(value = selected, role = Role.Checkbox, onValueChange = { onSelect() })
    } else {
        Modifier.clickable(
            role = Role.Button,
            onClickLabel = stringResource(R.string.call_receipt_view),
            onClick = { showDetails = true },
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen)
            .clip(MuseShapes.medium)
            .background(if (selecting && selected) colors.secondaryContainer else colors.surfaceVariant)
            .then(interaction)
            .heightIn(min = MuseIconSizes.touchTarget)
            .padding(MusePaddings.contentGap),
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MuseIcons.phone, contentDescription = null, tint = colors.primary, modifier = Modifier.size(MuseIconSizes.iconMedium))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                duration,
                modifier = Modifier.clearAndSetSemantics { contentDescription = durationDescription },
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
            receipt.preview?.takeIf { showVerbatim || receipt.summary != null || receipt.outputs.isNotEmpty() }?.let { preview ->
                Text(
                    preview.takeCodePoints(PREVIEW_CODE_POINTS),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val indicator = when {
            !selecting -> MuseIcons.chevronRight
            selected -> MuseIcons.circleCheck
            else -> MuseIcons.circle
        }
        Icon(indicator, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
    }

    if (showDetails && !selecting) {
        CallReceiptDetails(
            receipt = receipt,
            title = title,
            duration = duration,
            onDismiss = { showDetails = false },
            onKeep = onKeep,
            verbatimApproved = showVerbatim,
            onToggleVerbatim = if (verbatimApproved) ({ verbatimExpanded = !verbatimExpanded }) else null,
            onSaveCard = saveCard,
            onRequestRemoveTranscript = onRemoveTranscript?.takeIf { receipt.hasRemovableTranscript() }?.let {
                {
                    showDetails = false
                    confirmRemoveTranscript = true
                }
            },
            onRequestDelete = onDelete?.let {
                {
                    showDetails = false
                    confirmDelete = true
                }
            },
        )
    }
    if (confirmRemoveTranscript && onRemoveTranscript != null) {
        MuseDialog(
            onDismissRequest = { confirmRemoveTranscript = false },
            title = stringResource(R.string.audit06_call_remove_transcript),
            content = { Text(stringResource(R.string.audit06_call_remove_transcript_body)) },
            confirmText = stringResource(R.string.audit06_call_remove_transcript_confirm),
            onConfirm = {
                confirmRemoveTranscript = false
                onRemoveTranscript()
            },
            destructive = true,
        )
    }
    if (confirmDelete && onDelete != null) {
        MuseDialog(
            onDismissRequest = { confirmDelete = false },
            title = stringResource(R.string.call_receipt_delete),
            content = { Text(stringResource(R.string.call_receipt_delete_body)) },
            confirmText = stringResource(R.string.common_delete),
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            destructive = true,
        )
    }
}

@Composable
private fun CallReceiptDetails(
    receipt: CallReceipt,
    title: String,
    duration: String,
    onDismiss: () -> Unit,
    onKeep: ((String) -> Boolean)?,
    verbatimApproved: Boolean,
    onToggleVerbatim: (() -> Unit)?,
    onSaveCard: ((CallOutput) -> Unit),
    onRequestRemoveTranscript: (() -> Unit)?,
    onRequestDelete: (() -> Unit)?,
) {
    val user = stringResource(R.string.call_receipt_you)
    val assistant = stringResource(R.string.call_receipt_assistant)
    val copy = remember(receipt, user, assistant, verbatimApproved) {
        val visible = receipt.copy(turns = receipt.expandableTurns(verbatimApproved))
        visible.toPlainText(user, assistant)
    }
    val turns = remember(receipt, verbatimApproved) { receipt.expandableTurns(verbatimApproved) }
    val addFailed = stringResource(R.string.call_receipt_add_failed)
    MuseBottomSheet(
        onDismissRequest = onDismiss,
        scrollContent = false,
        headerContent = {
            Text(
                stringResource(R.string.call_receipt_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            Text(stringResource(R.string.call_receipt_details_meta, title, duration), style = MaterialTheme.typography.bodyMedium)
        },
        footerContent = {
            if (copy.isNotBlank() && onKeep != null) {
                MuseCapsuleButton(text = stringResource(R.string.call_receipt_add_to_draft), onClick = {
                    if (onKeep(copy)) onDismiss() else MuseToast.show(addFailed)
                })
            }
        },
    ) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
            receipt.summary?.takeIf(String::isNotBlank)?.let { summary ->
                item { Text(summary, style = MaterialTheme.typography.bodyMedium) }
            }
            item {
                Text(
                    stringResource(R.string.call_receipt_transcript),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleSmall,
                )
                if (onToggleVerbatim != null) MuseActionSheetRow(
                    text = stringResource(
                        if (verbatimApproved) R.string.audit06_call_hide_verbatim else R.string.audit06_call_show_verbatim,
                    ),
                    icon = MuseIcons.messages,
                    onClick = onToggleVerbatim,
                )
            }
            if (turns.isEmpty() && (verbatimApproved || onToggleVerbatim == null)) {
                item {
                    Text(
                        stringResource(
                            if (verbatimApproved) R.string.call_receipt_transcript_empty else R.string.audit06_call_transcript_revoked,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            items(turns) { turn ->
                val speaker = when (turn.role) {
                    CallSpeaker.USER -> user
                    CallSpeaker.ASSISTANT -> assistant
                }
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Text(speaker, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(turn.text, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (receipt.outputs.isNotEmpty()) {
                item {
                    Text(
                        stringResource(R.string.call_receipt_saved_checklists),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleSmall,
                    )
                }
                items(receipt.outputs, key = { it.id }) { output ->
                    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                        Text(output.title, style = MaterialTheme.typography.labelLarge)
                        output.items.forEach { item -> Text(item, style = MaterialTheme.typography.bodyMedium) }
                        MuseActionSheetRow(
                            text = stringResource(R.string.audit06_call_save_card, output.title),
                            icon = MuseIcons.clipboard,
                            onClick = { onSaveCard(output) },
                        )
                        // 已有任务卡：一次点存，重复保存不多一份。
                    }
                }
            }
            onRequestRemoveTranscript?.let {
                item {
                    MuseActionSheetRow(
                        text = stringResource(R.string.audit06_call_remove_transcript),
                        icon = MuseIcons.trash,
                        contentColor = MaterialTheme.colorScheme.error,
                        onClick = it,
                    )
                }
            }
            onRequestDelete?.let {
                item {
                    MuseActionSheetRow(
                        text = stringResource(R.string.call_receipt_delete),
                        icon = MuseIcons.trash,
                        contentColor = MaterialTheme.colorScheme.error,
                        onClick = it,
                    )
                }
            }
        }
    }
}
