package io.zer0.muse.ui.artifact

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import io.zer0.muse.ui.common.form.MuseTextAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.AttachmentRef
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.WorkspaceDeliveryReview
import io.zer0.muse.data.artifact.WorkspaceFileArtifact
import io.zer0.muse.data.artifact.reviewWorkspaceDelivery
import io.zer0.muse.ui.chat.WorkspaceAttachmentPreview
import io.zer0.muse.ui.chat.WorkspaceQuickPickDialog
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.screen.WorkspaceFileHistorySheet
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.workspace.WorkspaceManager
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun WorkspaceArtifactOpenHost(artifact: ArtifactEntity, onDismiss: () -> Unit) = key(artifact.id) {
    val repository: ArtifactRepository = koinInject()
    val workspace: WorkspaceManager = koinInject()
    val records = remember(repository) { repository.observeById(artifact.id) }
    val live by records.collectAsStateWithLifecycle(initialValue = artifact)
    val reference = remember(live?.content, live?.type) {
        live?.takeIf { it.type == WORKSPACE_FILE_ARTIFACT_TYPE }?.content?.let { WorkspaceFileArtifact.decode(it) }
    }
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<RelinkSelection?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<WorkspaceManager.RelinkArtifactResult?>(null) }
    var locationChecks by remember { mutableStateOf(0) }
    var historyOpen by remember { mutableStateOf(false) }
    val savePdf = rememberWorkspaceArtifactPdfExport(workspace)
    val preview = key(reference, live?.content, live?.sessionId, live?.messageId, live?.createdAt, locationChecks) {
        produceState<WorkspaceArtifactPreview?>(null) {
            val current = live
            val file = reference
            if (file?.pendingMove != null) workspace.recoverFileReferences()
            value = if (current == null || file == null) {
                WorkspaceArtifactPreview.Unavailable(null)
            } else {
                reviewedWorkspacePreview(workspace, current, file)
            }
        }.value
    }
    val current = live
    val selected = selection
    val historyPath = reference?.path
    val unavailable = preview as? WorkspaceArtifactPreview.Unavailable
    val review = unavailable?.review
    val canRelink = reference != null && current != null && preview is WorkspaceArtifactPreview.Unavailable &&
        (review == null || workspaceDeliveryAllowsRelink(review))
    when {
        historyOpen && historyPath != null -> WorkspaceFileHistorySheet(
            manager = workspace,
            path = historyPath,
            onDismiss = { historyOpen = false },
            onSaved = {
                historyOpen = false
                locationChecks++
            },
        )
        preview is WorkspaceArtifactPreview.Pdf -> key(reference?.contentSha256, reference?.path) {
            DocPreviewDialog(
                fileName = preview.snapshot.file.fileName,
                loadBytes = { preview.snapshot.bytes },
                onDismiss = onDismiss,
                onSaveCopy = { savePdf(preview.snapshot) },
                canSendCopy = { workspace.canSendArtifactPdf(preview.snapshot) },
            )
        }
        preview == WorkspaceArtifactPreview.File && reference != null && current != null -> key(reference.path) {
            WorkspaceAttachmentPreview(
                AttachmentRef(
                    id = artifact.id,
                    name = reference.fileName,
                    mimeType = reference.mimeType,
                    size = reference.sizeBytes,
                    workspacePath = reference.path,
                ),
                onDismiss = onDismiss,
                sessionId = current.sessionId,
            )
        }
        choosing && current != null && reference != null -> WorkspaceQuickPickDialog(
            sessionId = current.sessionId,
            onDismiss = { choosing = false },
            onSelectFile = { path ->
                choosing = false
                selection = RelinkSelection(path, current.content, reference.recoverySha256 == null)
                failure = null
            },
        )
        selected != null && current != null -> RelinkArtifactDialog(
            selected,
            saving,
            failure,
            onBack = {
                if (!saving) {
                    selection = null
                    choosing = true
                }
            },
            onSave = {
                if (!saving) {
                    saving = true
                    scope.launch {
                        try {
                            when (val result = workspace.relinkArtifactFile(current.id, selected.expectedContent, selected.path)) {
                                WorkspaceManager.RelinkArtifactResult.SAVED -> {
                                    selection = null
                                    locationChecks++
                                }
                                else -> failure = result
                            }
                        } finally {
                            saving = false
                        }
                    }
                }
            },
        )
        else -> MuseDialog(
            title = current?.title ?: artifact.title,
            onDismissRequest = onDismiss,
            dismissText = stringResource(R.string.common_close),
            onDismiss = onDismiss,
            confirmText = stringResource(R.string.chat_artifact_relink),
            onConfirm = if (canRelink) {
                { choosing = true }
            } else {
                null
            },
            content = {
                when {
                    preview == null && reference != null -> MuseSpinner()
                    review != null -> WorkspaceDeliveryIssue(
                        review = review,
                        onRecheck = { locationChecks++ },
                        onOpenHistory = { historyOpen = true },
                    )
                    reference != null -> Text(stringResource(R.string.chat_artifact_file_location_unconfirmed))
                    else -> Text(stringResource(R.string.chat_attachment_preview_failed))
                }
            },
        )
    }
}

/** 每次打开或重新核对都按交付摘要复核；只有核对一致才进入预览。 */
private suspend fun reviewedWorkspacePreview(
    workspace: WorkspaceManager,
    card: ArtifactEntity,
    file: WorkspaceFileArtifact,
): WorkspaceArtifactPreview = when (val review = reviewWorkspaceDelivery(workspace, card, file)) {
    is WorkspaceDeliveryReview.Verified ->
        if (file.mimeType == "application/pdf" && file.sizeBytes in 1L..MAX_DOC_BYTES.toLong()) {
            workspace.readArtifactPdf(card, file, MAX_DOC_BYTES)?.let { WorkspaceArtifactPreview.Pdf(it) }
                ?: WorkspaceArtifactPreview.Unavailable(review)
        } else {
            WorkspaceArtifactPreview.File
        }
    is WorkspaceDeliveryReview.Changed,
    is WorkspaceDeliveryReview.Missing,
    is WorkspaceDeliveryReview.PermissionRevoked,
    is WorkspaceDeliveryReview.Unverified,
    -> WorkspaceArtifactPreview.Unavailable(review)
}

private sealed interface WorkspaceArtifactPreview {
    data class Pdf(val snapshot: WorkspaceManager.ArtifactPdfSnapshot) : WorkspaceArtifactPreview
    data object File : WorkspaceArtifactPreview
    data class Unavailable(val review: WorkspaceDeliveryReview?) : WorkspaceArtifactPreview
}

@Composable
private fun WorkspaceDeliveryIssue(
    review: WorkspaceDeliveryReview,
    onRecheck: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    val message = workspaceDeliveryMessageRes(review)
    val history = workspaceDeliveryHistoryAvailable(review)
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        if (message != null) Text(stringResource(message))
        if (history) {
            Text(
                text = stringResource(R.string.artifact_delivery_history_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
            MuseTextAction(
                text = stringResource(R.string.artifact_delivery_recheck),
                onClick = onRecheck,
                labelMaxLines = 2,
            )
            if (history) {
                MuseTextAction(
                    text = stringResource(R.string.artifact_delivery_history),
                    onClick = onOpenHistory,
                    labelMaxLines = 2,
                )
            }
        }
    }
}

private data class RelinkSelection(val path: String, val expectedContent: String, val needsManualCheck: Boolean)

@Composable
private fun RelinkArtifactDialog(
    selection: RelinkSelection,
    saving: Boolean,
    failure: WorkspaceManager.RelinkArtifactResult?,
    onBack: () -> Unit,
    onSave: () -> Unit,
) {
    MuseDialog(
        title = stringResource(R.string.chat_artifact_relink),
        onDismissRequest = onBack,
        dismissText = if (saving) null else stringResource(R.string.chat_artifact_choose_file),
        onDismiss = if (saving) null else onBack,
        confirmText = stringResource(R.string.common_confirm),
        confirmEnabled = !saving && failure != WorkspaceManager.RelinkArtifactResult.RECORD_CHANGED,
        onConfirm = onSave,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(selection.path)
                if (selection.needsManualCheck) Text(stringResource(R.string.chat_artifact_relink_legacy))
                if (saving) MuseSpinner()
                val message = when (failure) {
                    WorkspaceManager.RelinkArtifactResult.FILE_UNAVAILABLE -> R.string.chat_artifact_relink_unavailable
                    WorkspaceManager.RelinkArtifactResult.DIFFERENT_FILE -> R.string.chat_artifact_relink_mismatch
                    WorkspaceManager.RelinkArtifactResult.RECORD_CHANGED -> R.string.chat_artifact_relink_changed
                    WorkspaceManager.RelinkArtifactResult.FAILED -> R.string.chat_artifact_relink_failed
                    WorkspaceManager.RelinkArtifactResult.SAVED, null -> null
                }
                if (message != null) Text(stringResource(message), color = MaterialTheme.colorScheme.error)
            }
        },
    )
}
