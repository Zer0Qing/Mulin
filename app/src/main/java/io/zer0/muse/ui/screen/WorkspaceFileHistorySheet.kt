package io.zer0.muse.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import io.zer0.muse.ui.common.form.MuseTextAction
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.ui.artifact.ArtifactRenderMode
import io.zer0.muse.ui.artifact.FullScreenDocumentReader
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.workspace.PostUnknownCheckResult
import io.zer0.muse.workspace.SaveCommitOutcome
import io.zer0.muse.workspace.WorkspaceHistoryPoint
import io.zer0.muse.workspace.WorkspaceHistoryPreview
import io.zer0.muse.workspace.WorkspaceHistoryState
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceTextRevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkspaceFileHistorySheet(
    manager: WorkspaceManager,
    path: String,
    onDismiss: () -> Unit,
    onSaved: (restored: Boolean) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val active = remember { AtomicBoolean(true) }
    DisposableEffect(active) { onDispose { active.set(false) } }

    var revisions by remember { mutableStateOf<List<WorkspaceTextRevision>?>(null) }
    var selected by remember { mutableStateOf<WorkspaceTextRevision?>(null) }
    var preview by remember { mutableStateOf<WorkspaceHistoryPreview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var clearConfirmation by remember { mutableStateOf(false) }
    var restoreConfirmation by remember { mutableStateOf(false) }
    var checkCopy by remember { mutableStateOf<Boolean?>(null) }
    var feedback by remember { mutableStateOf<String?>(null) }
    val dates = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    LaunchedEffect(manager, path) { revisions = manager.workspaceTextHistory(path) }

    fun runAction(operation: suspend () -> Unit) {
        if (busy || !active.get()) return
        busy = true
        scope.launch {
            try {
                operation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("WorkspaceHistory", "无法完成版本操作", error)
                feedback = resources.getString(R.string.workspace_history_unavailable)
            } finally {
                busy = false
            }
        }
    }

    fun prepare(revision: WorkspaceTextRevision, point: WorkspaceHistoryPoint) = runAction {
        checkCopy = null
        feedback = null
        preview = manager.previewTextHistory(path, revision.id, point)
        if (preview == null) feedback = resources.getString(R.string.workspace_history_unavailable)
    }

    fun writePreview(expected: WorkspaceHistoryPreview, copy: Boolean) = runAction {
        feedback = null
        val result = if (copy) manager.saveTextHistoryCopy(expected, active::get)
        else manager.restoreTextHistory(expected, active::get)
        when (result) {
            is SaveCommitOutcome.Saved -> {
                val message = if (copy) resources.getString(R.string.workspace_candidate_copy_saved, result.resultingSnapshot.path)
                else resources.getString(R.string.workspace_history_restored)
                onSaved(!copy)
                revisions = manager.workspaceTextHistory(path)
                preview = null
                selected = null
                MuseToast.show(message)
            }
            is SaveCommitOutcome.UnknownStatus -> {
                feedback = resources.getString(R.string.workspace_history_verify_needed)
                checkCopy = copy
            }
            is SaveCommitOutcome.Conflict, is SaveCommitOutcome.Refused -> {
                preview = null
                feedback = resources.getString(R.string.workspace_candidate_changed)
            }
            is SaveCommitOutcome.PermissionRevoked, is SaveCommitOutcome.Cancelled -> {
                preview = null
                feedback = resources.getString(R.string.workspace_history_unavailable)
            }
        }
    }

    val revision = selected
    val comparison = preview
    if (revision == null) {
        MuseSelectionSheet(
            title = stringResource(R.string.workspace_file_history),
            onDismissRequest = { if (!busy) onDismiss() },
            canDismiss = { !busy },
        ) {
            val listed = revisions
            when {
                listed == null -> MuseSpinner()
                listed.isEmpty() -> Text(stringResource(R.string.workspace_history_empty))
                else -> {
                    listed.forEach { item ->
                        MuseListItem(
                            headlineContent = { Text(dates.format(Date(item.atEpochMs))) },
                            onClick = {
                                if (!busy) {
                                    selected = item
                                    feedback = null
                                }
                            },
                        )
                    }
                    MuseTextAction(
                        text = stringResource(R.string.workspace_history_clear),
                        onClick = { clearConfirmation = true },
                        enabled = !busy,
                        labelMaxLines = 2,
                    )
                }
            }
            feedback?.let { Text(it) }
        }
    } else {
        val diff = comparison?.diff ?: revision.editDiff()
        val status = if (comparison == null) null else when (comparison.state) {
            WorkspaceHistoryState.CURRENT -> if (comparison.writable) null else stringResource(R.string.workspace_mount_read_only)
            WorkspaceHistoryState.CHANGED -> stringResource(R.string.workspace_history_changed)
            WorkspaceHistoryState.MISSING -> stringResource(R.string.workspace_history_original_deleted)
            WorkspaceHistoryState.UNAVAILABLE -> stringResource(R.string.workspace_history_original_unavailable)
        }
        FullScreenDocumentReader(
            title = if (comparison == null) path.substringAfterLast('/') else stringResource(R.string.workspace_history_restore_preview),
            content = diff.unifiedText.ifBlank {
                val differentBytes = comparison?.hasChange ?: (revision.beforeDigest != revision.written.contentSha256)
                stringResource(
                    if (differentBytes) R.string.workspace_history_format_difference else R.string.workspace_history_no_difference,
                )
            },
            mode = ArtifactRenderMode.Code,
            language = "diff",
            subtitle = status ?: dates.format(Date(revision.atEpochMs)),
            bannerNote = feedback,
            showDocumentMetrics = false,
            onDismiss = {
                if (!busy) {
                    if (comparison == null) selected = null else preview = null
                    feedback = null
                    checkCopy = null
                }
            },
            headerActions = {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    val pendingCheck = checkCopy
                    when {
                        comparison == null -> {
                            if (revision.before != null) {
                                MuseTextAction(
                                    text = stringResource(R.string.workspace_history_preview_before),
                                    onClick = { prepare(revision, WorkspaceHistoryPoint.BEFORE) },
                                    enabled = !busy,
                                    labelMaxLines = 2,
                                )
                            }
                            MuseTextAction(
                                text = stringResource(R.string.workspace_history_preview_after),
                                onClick = { prepare(revision, WorkspaceHistoryPoint.AFTER) },
                                enabled = !busy,
                                labelMaxLines = 2,
                            )
                        }
                        pendingCheck != null -> {
                            MuseTextAction(text = stringResource(R.string.workspace_candidate_check), labelMaxLines = 2, enabled = !busy, onClick = {
                                runAction {
                                    val statusId = when (manager.checkTextHistoryResult(comparison, pendingCheck)) {
                                        is PostUnknownCheckResult.ConfirmedApplied -> R.string.workspace_history_result_located
                                        is PostUnknownCheckResult.ConfirmedUnchanged, is PostUnknownCheckResult.Missing ->
                                            R.string.workspace_candidate_not_saved
                                        is PostUnknownCheckResult.Diverged -> R.string.workspace_candidate_changed
                                        is PostUnknownCheckResult.PermissionRevoked, is PostUnknownCheckResult.StillUnknown ->
                                            R.string.workspace_history_verify_needed
                                    }
                                    feedback = resources.getString(statusId)
                                }
                            })
                        }
                        comparison.canRestore -> {
                            MuseTextAction(
                                text = stringResource(R.string.workspace_history_restore),
                                onClick = { restoreConfirmation = true },
                                enabled = !busy,
                                labelMaxLines = 2,
                            )
                        }
                        comparison.canSaveCopy -> {
                            MuseTextAction(
                                text = stringResource(R.string.chat_annotation_save_copy),
                                onClick = { writePreview(comparison, copy = true) },
                                enabled = !busy,
                                labelMaxLines = 2,
                            )
                        }
                        comparison.state == WorkspaceHistoryState.UNAVAILABLE -> {
                            MuseTextAction(
                                text = stringResource(R.string.workspace_history_check_original),
                                onClick = { prepare(revision, comparison.point) },
                                enabled = !busy,
                                labelMaxLines = 2,
                            )
                        }
                    }
                }
            },
        )
    }

    if (clearConfirmation) {
        MuseDialog(
            title = stringResource(R.string.workspace_history_clear_title),
            content = { Text(stringResource(R.string.workspace_history_clear_effect)) },
            confirmText = stringResource(R.string.workspace_history_clear),
            destructive = true,
            onDismissRequest = { clearConfirmation = false },
            onConfirm = {
                clearConfirmation = false
                runAction {
                    if (manager.clearTextHistory(path)) revisions = emptyList()
                    else feedback = resources.getString(R.string.workspace_history_unavailable)
                }
            },
        )
    }
    if (restoreConfirmation && comparison?.canRestore == true) {
        MuseDialog(
            title = stringResource(R.string.workspace_history_restore_title),
            content = { Text(stringResource(R.string.workspace_history_restore_effect, path.substringAfterLast('/'))) },
            confirmText = stringResource(R.string.workspace_history_restore),
            onDismissRequest = { restoreConfirmation = false },
            onConfirm = {
                restoreConfirmation = false
                writePreview(comparison, copy = false)
            },
        )
    }
}
