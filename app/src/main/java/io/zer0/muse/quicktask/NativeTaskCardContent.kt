package io.zer0.muse.quicktask

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.navigation.NativeChatLinkSource
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Composable
internal fun NativeTaskCardContent(payload: String, source: NativeChatLinkSource, readOnly: Boolean) {
    when (val card = remember(payload) { NativeTaskCard.parse(payload) }) {
        is NativeTaskCardResult.Ready -> {
            val context = LocalContext.current.applicationContext
            val store = remember(context) { QuickTaskStore(context) }
            val libraryFlow = remember(store) {
                store.library.map<QuickTaskLibrary, Result<QuickTaskLibrary>> { Result.Success(it) }.catch {
                    Logger.w("NativeTaskCard", "Could not read the task library", it)
                    emit(Result.Error("Could not read the task library", it))
                }
            }
            val library: Result<QuickTaskLibrary>? by libraryFlow.collectAsStateWithLifecycle(initialValue = null)
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (card.surfaces.isEmpty()) Text(stringResource(R.string.native_task_card_withdrawn))
                card.surfaces.forEach { surface ->
                    NativeTaskCardNode(surface.root, surface.id, source, library, store, readOnly)
                }
            }
        }
        NativeTaskCardResult.Unsupported -> Text(stringResource(R.string.native_task_card_unsupported))
        NativeTaskCardResult.Invalid -> Text(stringResource(R.string.native_task_card_invalid))
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun NativeTaskCardNode(
    node: NativeTaskNode,
    surfaceId: String,
    source: NativeChatLinkSource,
    library: Result<QuickTaskLibrary>?,
    store: QuickTaskStore,
    readOnly: Boolean,
) {
    when (node) {
        is NativeTaskNode.Text -> Text(node.value)
        is NativeTaskNode.Group -> {
            val content = @Composable {
                node.children.forEach { NativeTaskCardNode(it, surfaceId, source, library, store, readOnly) }
            }
            when (node.layout) {
                NativeTaskNode.Group.Layout.CARD -> {
                    MuseSurface(shape = MuseShapes.medium, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(MusePaddings.cardInner), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            content()
                        }
                    }
                }
                NativeTaskNode.Group.Layout.COLUMN -> Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) { content() }
                NativeTaskNode.Group.Layout.ROW -> FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) { content() }
            }
        }
        is NativeTaskNode.Proposal -> {
            val proposal = node.value
            val review = remember(proposal, surfaceId, source.messageId, source.taskCardSessionId) {
                source.taskCardSessionId?.let { sessionId ->
                    NativeTaskCardReview(proposal, proposal.origin(source.messageId, surfaceId), sessionId)
                }
            }
            NativeTaskProposalCard(proposal, review, library, store, readOnly)
        }
        NativeTaskNode.Unavailable -> Text(
            stringResource(R.string.native_task_card_unsupported),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private data class NativeTaskConfirmation(val revision: String?, val generation: Long)

@Composable
private fun NativeTaskProposalCard(
    proposal: NativeTaskProposal,
    review: NativeTaskCardReview?,
    libraryState: Result<QuickTaskLibrary>?,
    store: QuickTaskStore,
    readOnly: Boolean,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val library = libraryState?.getOrNull()
    var confirmation by remember(review) { mutableStateOf<NativeTaskConfirmation?>(null) }
    var discardSummary by remember(review) { mutableStateOf(false) }
    var saving by remember(review) { mutableStateOf(false) }
    val saved = if (library != null) review?.savedDestination(library) else null
    val revision = if (library != null) review?.latestRevision(library) else null
    val changed = saved == null && revision != null && revision != review?.origin?.revision
    val action = when (proposal.kind) {
        NativeTaskKind.MATERIAL -> R.string.quick_task_inbox_save
        NativeTaskKind.CHECKLIST -> R.string.quick_task_save_list
        NativeTaskKind.CALENDAR -> R.string.quick_task_save_draft
    }
    val open: (NativeTaskDestination) -> Unit = { destination ->
        when (destination) {
            is NativeTaskDestination.Material -> QuickTaskActivity.openInbox(context, destination.id)
            is NativeTaskDestination.Receipt -> QuickTaskActivity.open(context, destination.id)
        }
    }

    val kindIcon = when (proposal.kind) {
        NativeTaskKind.MATERIAL -> MuseIcons.inbox
        NativeTaskKind.CHECKLIST -> MuseIcons.fileText
        NativeTaskKind.CALENDAR -> MuseIcons.calendar
    }

    MuseSurface(shape = MuseShapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(MusePaddings.cardInner), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Surface(
                    shape = MuseShapes.medium,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Icon(
                        imageVector = kindIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(MuseSpacing.xs)
                            .size(MuseIconSizes.iconSmall),
                    )
                }
                Text(
                    text = proposal.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
            NativeTaskPreview(proposal, compact = true)
            if (changed) {
                Text(
                    text = stringResource(R.string.native_task_card_updated),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            when {
                saved != null -> MuseCapsuleButton(
                    text = stringResource(
                        if (saved is NativeTaskDestination.Material) {
                            R.string.quick_task_inbox_open_material
                        } else {
                            R.string.native_task_card_open_receipt
                        },
                    ),
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Compact,
                    leadingIcon = kindIcon,
                    enabled = !readOnly,
                    onClick = { open(saved) },
                )
                readOnly || review == null -> Text(
                    stringResource(R.string.native_task_card_read_only),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                libraryState is Result.Error -> Text(
                    stringResource(R.string.quick_task_storage_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                else -> MuseCapsuleButton(
                    text = stringResource(if (proposal.requiresApproval) R.string.native_task_card_review else action),
                    variant = IosCapsuleButtonVariant.Primary,
                    size = MuseButtonSize.Compact,
                    leadingIcon = kindIcon,
                    enabled = library != null && !saving && !ProcessWriteGate.restoring,
                    onClick = { confirmation = NativeTaskConfirmation(revision, ProcessWriteGate.generation) },
                )
            }
        }
    }

    val requested = confirmation
    if (requested != null && review != null && !readOnly) {
        MuseDialog(
            title = stringResource(R.string.native_task_card_review),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(proposal.title, style = MaterialTheme.typography.titleSmall)
                    NativeTaskProposalChanges(proposal)
                }
            },
            confirmText = stringResource(action),
            onConfirm = {
                confirmation = null
                saving = true
                scope.launch {
                    try {
                        resultOf { store.saveReviewedCard(review, requested.revision, requested.generation) }
                            .onSuccess(open)
                            .onError { _, failure ->
                                Logger.w("NativeTaskCard", "Could not save the confirmed draft", failure)
                                val message = when (failure) {
                                    is NativeTaskCardChanged -> R.string.native_task_card_updated
                                    is QuickTaskInboxFull -> R.string.quick_task_inbox_full
                                    else -> R.string.quick_task_operation_failed
                                }
                                MuseToast.show(resources.getString(message))
                            }
                    } finally {
                        saving = false
                    }
                }
            },
            onDismissRequest = {
                confirmation = null
                // 取消父项改动时列出不会保存的子项，避免默默丢掉修改。
                if (proposal.draft.items.isNotEmpty()) discardSummary = true
            },
        )
    }
    if (discardSummary && proposal.draft.items.isNotEmpty()) {
        MuseDialog(
            title = stringResource(R.string.audit03_task_discard_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    Text(
                        stringResource(R.string.audit03_task_discard_keep, proposal.draft.items.size),
                        style = MaterialTheme.typography.bodySmall,
                    )
                    proposal.draft.items.forEach { Text("• $it") }
                }
            },
            dismissText = stringResource(R.string.common_close),
            onDismissRequest = { discardSummary = false },
            onDismiss = { discardSummary = false },
        )
    }
}

@Composable
private fun NativeTaskProposalChanges(proposal: NativeTaskProposal) {
    val draft = proposal.draft
    val fields = buildList {
        add(R.string.audit03_field_title to proposal.title)
        if (proposal.body.isNotBlank()) add(R.string.audit03_field_body to proposal.body)
        if (draft.whenText.isNotBlank()) add(R.string.audit03_field_when to draft.whenText.replace('T', ' '))
        if (draft.endText.isNotBlank()) add(R.string.audit03_field_when to draft.endText.replace('T', ' '))
        if (draft.location.isNotBlank()) add(R.string.audit03_field_location to draft.location)
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        fields.forEach { (label, value) ->
            Text(stringResource(label), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value)
        }
        if (draft.items.isNotEmpty()) {
            Text(
                stringResource(R.string.audit03_field_items),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(stringResource(R.string.audit03_task_card_impact, draft.items.size))
            draft.items.forEach { Text("• $it") }
        }
    }
}

@Composable
private fun NativeTaskPreview(proposal: NativeTaskProposal, compact: Boolean) {
    if (proposal.body.isNotBlank()) {
        Text(proposal.body, maxLines = if (compact) 4 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
    }
    val draft = proposal.draft
    if (draft.whenText.isNotBlank()) {
        val start = draft.whenText.replace('T', ' ')
        val end = draft.endText.replace('T', ' ')
        Text(if (end.isBlank()) start else stringResource(R.string.native_task_card_time_range, start, end))
    }
    if (draft.location.isNotBlank()) Text(draft.location)
    val items = if (compact) draft.items.take(4) else draft.items
    items.forEach { Text("• $it") }
    val remaining = draft.items.size - items.size
    if (remaining > 0) Text(stringResource(R.string.native_task_card_more_items, remaining), style = MaterialTheme.typography.bodySmall)
}
