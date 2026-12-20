package io.zer0.muse.ui.media

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import io.zer0.muse.R
import io.zer0.muse.data.media.GeneratedMediaKind
import io.zer0.muse.data.media.MediaArtifactDescriptor
import io.zer0.muse.data.media.MediaArtifactKind
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationParams
import io.zer0.muse.data.media.MediaStorageRoot
import io.zer0.muse.data.media.PreviewMediaFile
import io.zer0.muse.data.media.describeMediaArtifact
import io.zer0.muse.data.media.previewRemoteUrl
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseIconContainer
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.FullScreenMediaViewer
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

private data class CreationSource(val id: String, val localPath: String, val remoteUrl: String?, val mimeType: String)

private fun MediaGenAssetEntity.creationSource() = CreationSource(id, localPath, remoteUrl, mimeType)

/** H69：把作品行折成可展示的媒体落位（成品原件），按图片/视频种类给出参数与存储位置。 */
internal fun MediaGenAssetEntity.mediaArtifactDescriptor(): MediaArtifactDescriptor {
    val mediaKind = if (kind == MediaGenTaskEntity.KIND_VIDEO) GeneratedMediaKind.VIDEO else GeneratedMediaKind.IMAGE
    val stored = localPath.takeIf(String::isNotBlank)
    return MediaArtifactDescriptor(
        artifactId = id,
        kind = MediaArtifactKind.ORIGINAL,
        mediaKind = mediaKind,
        storageRoot = MediaStorageRoot.ORIGINALS,
        storagePath = stored,
        sizeBytes = stored?.let { File(it).takeIf(File::isFile)?.length() } ?: 0L,
        generationParams = MediaGenerationParams(
            providerId = providerId,
            modelId = modelId,
            mediaKind = mediaKind,
            prompt = prompt,
            aspectRatio = if (width > 0 && height > 0) "$width×$height" else null,
            durationSec = durationMs.takeIf { it > 0L }?.let { (it / 1000L).toInt() },
        ),
        generatedAtMs = createdAt,
    )
}

private sealed interface CreationPreview {
    data object Loading : CreationPreview
    data object Missing : CreationPreview
    data object Failed : CreationPreview
    data class Ready(val media: PreviewMediaFile) : CreationPreview
}

private suspend fun MediaAssetStorage.openCreation(asset: MediaGenAssetEntity): CreationPreview {
    val file = prepareCreationPreview(asset)
    return when {
        file != null -> CreationPreview.Ready(file)
        asset.previewRemoteUrl() != null -> CreationPreview.Failed
        else -> CreationPreview.Missing
    }
}

private fun CreationPreview.fileOrNull(): PreviewMediaFile? = (this as? CreationPreview.Ready)?.media

@Composable
internal fun CreationImageViewer(
    assets: List<MediaGenAssetEntity>,
    initialIndex: Int,
    storage: MediaAssetStorage,
    scope: CoroutineScope,
    onDismiss: () -> Unit,
    headerExtra: @Composable (MediaGenAssetEntity, Boolean) -> Unit,
    bottomContent: @Composable (MediaGenAssetEntity, File?, Boolean) -> Unit,
) {
    val initial = assets.getOrNull(initialIndex) ?: return
    val pager = rememberPagerState(initialPage = initialIndex) { assets.size }
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val publicWrite = rememberPublicMediaWrite()
    val results = remember { mutableStateMapOf<CreationSource, CreationPreview>() }
    var selectedId by remember(initial.id) { mutableStateOf(initial.id) }
    var retry by remember { mutableIntStateOf(0) }
    val selected = assets.firstOrNull { it.id == selectedId }
    val source = selected?.creationSource()
    LaunchedEffect(source, retry) {
        // The pager composes adjacent pages before they are visible. Only a settled page may fetch.
        if (selected != null && source != null && source !in results) {
            results[source] = storage.openCreation(selected)
        }
    }
    val files = assets.map { results[it.creationSource()]?.fileOrNull() }
    FullScreenMediaViewer(
        images = files.map { it?.file?.let { file -> Uri.fromFile(file).toString() } },
        initialIndex = initialIndex,
        onDismiss = onDismiss,
        pager = pager,
        pageKey = { assets[it].id },
        onPageSettled = { selectedId = assets[it].id },
        emptyPage = { index ->
            val key = assets[index].creationSource()
            val preview = results[key] ?: CreationPreview.Loading
            Box(Modifier.fillMaxSize().padding(MuseSpacing.lg), contentAlignment = Alignment.Center) {
                Surface(shape = MuseShapes.large) {
                    Box(Modifier.padding(MuseSpacing.lg)) {
                        CreationPreviewStatus(
                            preview,
                            onRetry = if (source != key || pager.isScrollInProgress || pager.settledPage != index) null else {
                                {
                                    if (!pager.isScrollInProgress && pager.settledPage == index &&
                                        selectedId == key.id && results[key] == CreationPreview.Failed
                                    ) {
                                        results.remove(key)
                                        retry++
                                    }
                                }
                            },
                        )
                    }
                }
            }
        },
        onSaveImage = { index, _ ->
            val file = files.getOrNull(index) ?: return@FullScreenMediaViewer
            publicWrite {
                scope.launch {
                    val saved = storage.saveToSystemGallery(file.file, isVideo = false)
                    val message = if (saved.isSuccess) R.string.media_studio_saved_to_gallery else R.string.media_studio_preview_save_failed
                    MuseToast.show(localizedResources.getString(message))
                }
            }
        },
        onShareImage = { index, _ ->
            val file = files.getOrNull(index) ?: return@FullScreenMediaViewer
            if (!storage.shareLocalFile(context, file.file, file.mimeType)) {
                MuseToast.show(localizedResources.getString(R.string.chat_share_failed_no_uri))
            }
        },
        headerExtra = { index, enabled -> assets.getOrNull(index)?.let { headerExtra(it, enabled) } },
        bottomContent = { index, enabled ->
            assets.getOrNull(index)?.let { bottomContent(it, files.getOrNull(index)?.file, enabled) }
        },
    )
}

@Composable
internal fun CreationImageHeaderActions(favorite: Boolean, enabled: Boolean, onToggleFavorite: () -> Unit, onDelete: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        MuseTactileButton(
            icon = MuseIcons.star,
            onClick = onToggleFavorite,
            contentDescription = stringResource(if (favorite) R.string.chat_favorite_remove else R.string.chat_favorite_add),
            container = if (favorite) MuseIconContainer.Tonal else MuseIconContainer.None,
            modifier = Modifier.semantics { selected = favorite },
            enabled = enabled,
        )
        MuseTactileButton(
            icon = MuseIcons.trash,
            onClick = onDelete,
            contentDescription = stringResource(R.string.media_studio_delete_asset_cd),
            tint = MaterialTheme.colorScheme.error,
            enabled = enabled,
        )
    }
}

@Composable
internal fun CreationVideoPreview(
    asset: MediaGenAssetEntity,
    storage: MediaAssetStorage,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    onDelete: () -> Unit,
    onReuse: (() -> Unit)? = null,
) {
    val source = asset.creationSource()
    var preview by remember(source) { mutableStateOf<CreationPreview>(CreationPreview.Loading) }
    var retry by remember(source) { mutableIntStateOf(0) }
    LaunchedEffect(source, retry) {
        preview = CreationPreview.Loading
        preview = storage.openCreation(asset)
    }
    val file = preview.fileOrNull()
    if (file != null) {
        val artifactDetail = remember(asset, file) {
            describeMediaArtifact(asset.mediaArtifactDescriptor())
        }
        MuseVideoPlayerDialog(
            videoUri = Uri.fromFile(file.file).toString(),
            promptSummary = asset.prompt,
            artifactDetail = artifactDetail,
            onDismiss = onDismiss,
            storage = storage,
            isFavorite = asset.favorite,
            onToggleFavorite = onToggleFavorite,
            onDelete = onDelete,
            onReuse = onReuse,
        )
    } else {
        MuseDialog(
            onDismissRequest = onDismiss,
            dismissText = stringResource(R.string.common_close),
            onDismiss = onDismiss,
            confirmText = stringResource(R.string.common_retry),
            onConfirm = if (preview == CreationPreview.Failed) ({ retry++ }) else null,
            content = { CreationPreviewStatus(preview) },
        )
    }
}

@Composable
private fun CreationPreviewStatus(preview: CreationPreview, onRetry: (() -> Unit)? = null) {
    val message = when (preview) {
        CreationPreview.Loading -> R.string.media_studio_preview_loading
        CreationPreview.Missing -> R.string.media_local_file_unavailable
        CreationPreview.Failed -> R.string.media_studio_preview_failed
        is CreationPreview.Ready -> return
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        if (preview == CreationPreview.Loading) MuseSpinner()
        Text(stringResource(message), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        if (preview == CreationPreview.Failed && onRetry != null) {
            MuseTextAction(text = stringResource(R.string.common_retry), onClick = onRetry)
        }
    }
}
