package io.zer0.muse.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaAssetDeleteResult
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import kotlinx.coroutines.launch

@Composable
internal fun MediaAssetDeleteDialog(
    asset: MediaGenAssetEntity,
    manager: MediaGenerationManager,
    onDismiss: () -> Unit,
    onRemoved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val localizedResources = LocalResources.current
    var deleting by remember(asset.id) { mutableStateOf(false) }
    var failed by remember(asset.id) { mutableStateOf(false) }
    ConfirmDeleteDialog(
        title = stringResource(R.string.media_studio_delete_asset_cd),
        itemName = asset.prompt.take(36).ifBlank { asset.modelId },
        consequence = stringResource(R.string.media_studio_delete_confirm_message),
        deleting = deleting,
        errorMessage = if (failed) stringResource(R.string.media_studio_delete_failed) else null,
        onDismiss = onDismiss,
        onConfirm = {
            if (deleting) return@ConfirmDeleteDialog
            deleting = true
            failed = false
            scope.launch {
                try {
                    val result = resultOf { manager.deleteAsset(asset.id) }.onError { _, error ->
                        Logger.w("MediaAssetDeleteDialog", "无法删除作品", error)
                    }.getOrNull() ?: MediaAssetDeleteResult.FAILED
                    val feedback = when (result) {
                        MediaAssetDeleteResult.DELETED -> R.string.artifact_deleted
                        MediaAssetDeleteResult.ALREADY_REMOVED -> R.string.media_studio_asset_removed
                        MediaAssetDeleteResult.CLEANUP_PENDING -> R.string.media_studio_delete_cleanup_pending
                        MediaAssetDeleteResult.FAILED -> null
                    }
                    if (feedback == null) {
                        failed = true
                    } else {
                        onRemoved()
                        MuseToast.show(localizedResources.getString(feedback))
                        onDismiss()
                    }
                } finally {
                    deleting = false
                }
            }
        },
    )
}
