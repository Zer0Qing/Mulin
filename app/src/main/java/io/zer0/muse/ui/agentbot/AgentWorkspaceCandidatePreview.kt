package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import io.zer0.muse.ui.common.form.MuseTextAction
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.WorkspaceCandidateAction
import io.zer0.muse.data.agentbot.WorkspaceCandidateSaveState
import io.zer0.muse.ui.artifact.ArtifactRenderMode
import io.zer0.muse.ui.artifact.FullScreenDocumentReader
import io.zer0.muse.ui.artifact.inferRenderModeFromFileName
import io.zer0.muse.ui.theme.MuseSpacing

@Composable
internal fun AgentWorkspaceCandidatePreview(
    preview: AgentBotUiState.CandidatePreview,
    onAction: (WorkspaceCandidateAction) -> Unit,
    onCloseComparison: () -> Unit,
    onCancel: () -> Unit,
) {
    val receipt = preview.workspaceReceipt ?: return
    val state = receipt.state
    val diff = preview.comparisonDiff
    val close = if (diff != null) onCloseComparison else onCancel
    val (mode, language) = inferRenderModeFromFileName(preview.targetRef)
    val status = when (state) {
        is WorkspaceCandidateSaveState.Conflict -> stringResource(R.string.workspace_candidate_changed)
        is WorkspaceCandidateSaveState.Verified -> stringResource(
            if (state.copy) R.string.workspace_candidate_copy_saved else R.string.workspace_candidate_saved,
            state.target.path,
        )
        is WorkspaceCandidateSaveState.Located -> stringResource(R.string.workspace_candidate_located, state.target.path)
        WorkspaceCandidateSaveState.CheckedNotSaved -> stringResource(R.string.workspace_candidate_not_saved)
        WorkspaceCandidateSaveState.Refused -> stringResource(R.string.common_save_failed)
        is WorkspaceCandidateSaveState.CopyOnly, is WorkspaceCandidateSaveState.CheckRequired -> null
    }
    val location = receipt.actualDevice?.let { stringResource(R.string.hana_location_actual, receiptDeviceName(it)) }
    FullScreenDocumentReader(
        title = preview.targetRef.substringAfterLast('/'),
        content = diff ?: preview.content,
        mode = when {
            diff != null -> ArtifactRenderMode.Code
            mode == ArtifactRenderMode.RichWeb -> ArtifactRenderMode.PlainText
            else -> mode
        },
        language = if (diff != null) "diff" else language,
        subtitle = listOfNotNull(status, location).joinToString(" · ").takeIf(String::isNotBlank),
        showDocumentMetrics = false,
        bannerNote = if (preview.saveActionRejected) stringResource(R.string.workspace_candidate_action_failed) else null,
        onDismiss = close,
        headerActions = { WorkspaceCandidateActions(state, preview.saveActionBusy, diff != null, onAction, close) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkspaceCandidateActions(
    state: WorkspaceCandidateSaveState,
    busy: Boolean,
    comparing: Boolean,
    onAction: (WorkspaceCandidateAction) -> Unit,
    onCancel: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        if (!comparing) {
            when (state) {
                is WorkspaceCandidateSaveState.Conflict -> {
                    MuseTextAction(
                        text = stringResource(R.string.workspace_candidate_compare),
                        onClick = { onAction(WorkspaceCandidateAction.COMPARE) },
                        enabled = !busy,
                        labelMaxLines = 2,
                    )
                    SaveWorkspaceCandidateCopy(busy, onAction)
                }
                is WorkspaceCandidateSaveState.CopyOnly -> SaveWorkspaceCandidateCopy(busy, onAction)
                is WorkspaceCandidateSaveState.CheckRequired -> {
                    MuseTextAction(
                        text = stringResource(R.string.workspace_candidate_check),
                        onClick = { onAction(WorkspaceCandidateAction.CHECK) },
                        enabled = !busy,
                        labelMaxLines = 2,
                    )
                }
                is WorkspaceCandidateSaveState.Verified, is WorkspaceCandidateSaveState.Located,
                WorkspaceCandidateSaveState.CheckedNotSaved, WorkspaceCandidateSaveState.Refused -> Unit
            }
        }
        MuseTextAction(
            text = stringResource(R.string.common_cancel),
            onClick = onCancel,
            labelMaxLines = 2,
        )
    }
}

@Composable
private fun SaveWorkspaceCandidateCopy(busy: Boolean, onAction: (WorkspaceCandidateAction) -> Unit) {
    MuseTextAction(
        text = stringResource(R.string.chat_annotation_save_copy),
        onClick = { onAction(WorkspaceCandidateAction.SAVE_COPY) },
        enabled = !busy,
        labelMaxLines = 2,
    )
}
