package io.zer0.muse.ui.workspace

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import io.zer0.muse.R
import io.zer0.muse.ui.artifact.DocPreviewDialog
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspacePreviewTooLarge

@Composable
internal fun WorkspacePdfPreview(
    manager: WorkspaceManager,
    entry: WorkspaceManager.WorkspaceEntry,
    onDismiss: () -> Unit,
    onSaveCopy: () -> Unit,
) {
    key(entry.listKey) {
        val preview by produceState<Result<ByteArray>?>(null) {
            value = manager.readPdfPreview(entry)
        }
        val result = preview
        val bytes = result?.getOrNull()
        if (bytes != null) {
            DocPreviewDialog(
                fileName = entry.name,
                loadBytes = { bytes },
                onDismiss = onDismiss,
            )
        } else {
            MuseDialog(
                onDismissRequest = onDismiss,
                title = entry.name,
                content = {
                    if (result == null) {
                        MuseSpinner(size = MuseIconSizes.iconMedium)
                    } else {
                        Text(
                            text = result.exceptionOrNull()?.message ?: stringResource(R.string.common_load_failed),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                confirmText = stringResource(R.string.workspace_export),
                onConfirm = onSaveCopy.takeIf { result?.exceptionOrNull() is WorkspacePreviewTooLarge },
                dismissText = stringResource(R.string.common_close),
                onDismiss = onDismiss,
            )
        }
    }
}
