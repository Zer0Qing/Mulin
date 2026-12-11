package io.zer0.muse.ui.media

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.data.media.canResumeWorkflowMedia
import io.zer0.muse.data.media.MediaTaskRecovery
import io.zer0.muse.data.media.StudioImageRequest
import io.zer0.muse.data.media.StudioVideoRequest
import io.zer0.muse.data.media.mediaTaskRecovery
import io.zer0.muse.data.media.mediaRemoteVideoId
import io.zer0.muse.data.media.previewRemoteUrl
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.Date

private enum class GalleryFilter { ALL, IMAGES, VIDEOS, FAVORITES, HIDDEN_TASKS }

private enum class FailedTaskAction { RETRY, REFRESH_LINK, HIDE }

private sealed interface MediaTaskLookup {
    data object Loading : MediaTaskLookup
    data object NotFound : MediaTaskLookup
    data class Choices(val tasks: List<MediaGenTaskEntity>) : MediaTaskLookup
    data class Selected(
        val task: MediaGenTaskEntity,
        val assets: List<MediaGenAssetEntity>?,
        val hasAlternatives: Boolean,
    ) : MediaTaskLookup
}

private fun isActiveTask(task: MediaGenTaskEntity): Boolean =
    task.status == MediaGenTaskEntity.STATUS_RUNNING || task.status == MediaGenTaskEntity.STATUS_QUEUED

private fun isRecoverableHistoryTask(task: MediaGenTaskEntity): Boolean =
    !task.hiddenFromRecent && (task.status == MediaGenTaskEntity.STATUS_FAILED ||
        task.status == MediaGenTaskEntity.STATUS_CANCELLED)

@Composable
internal fun MediaStudioGalleryTab(
    tasks: List<MediaGenTaskEntity>,
    assets: List<MediaGenAssetEntity>,
    storage: MediaAssetStorage,
    manager: MediaGenerationManager,
    scope: CoroutineScope,
    onGoCreateImage: () -> Unit,
    onGoCreateVideo: () -> Unit,
    onReuseImageParams: (StudioImageRequest) -> Unit,
    onUseImageForVideo: (localPath: String) -> Unit,
    providerNames: Map<String, String> = emptyMap(),
    onReuseVideoParams: ((StudioVideoRequest) -> Unit)? = null,
) {
    val focus = LocalFocusManager.current
    var filter by rememberSaveable { mutableStateOf(GalleryFilter.ALL) }
    var taskQuery by rememberSaveable { mutableStateOf("") }
    var selectedTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var imagePreview by remember { mutableStateOf<MediaImagePreview?>(null) }
    var playingVideoAsset by remember { mutableStateOf<MediaGenAssetEntity?>(null) }
    var deleteConfirmAsset by remember { mutableStateOf<MediaGenAssetEntity?>(null) }

    val lookupId = taskQuery.trim()
    val lookup = if (lookupId.isBlank()) null else key(lookupId) {
        val flow = remember(manager, lookupId) { manager.observeTasksByNumber(lookupId) }
        val matches = flow.collectAsStateWithLifecycle(initialValue = null).value
        when {
            matches == null -> MediaTaskLookup.Loading
            matches.isEmpty() -> MediaTaskLookup.NotFound
            else -> {
                val selected = if (selectedTaskId == null) matches.singleOrNull()
                else matches.firstOrNull { it.id == selectedTaskId }
                if (selected == null) MediaTaskLookup.Choices(matches) else key(selected.id) {
                    val taskFlow = remember(manager, selected.id) { manager.observeTaskWithAssets(selected.id) }
                    val assetsForTask = taskFlow.collectAsStateWithLifecycle(initialValue = null).value?.assets
                    MediaTaskLookup.Selected(selected, assetsForTask, matches.size > 1)
                }
            }
        }
    }
    val match = lookup as? MediaTaskLookup.Selected
    val showingHidden = lookup == null && filter == GalleryFilter.HIDDEN_TASKS
    val hiddenTasks = if (showingHidden) {
        val flow = remember(manager) { manager.observeHiddenTasks() }
        flow.collectAsStateWithLifecycle(initialValue = null).value
    } else null
    val displayTasks = remember(lookup != null, match?.task, filter, tasks) {
        if (lookup != null) listOfNotNull(match?.task) else when (filter) {
            GalleryFilter.ALL -> tasks
            GalleryFilter.IMAGES -> tasks.filter { it.kind == MediaGenTaskEntity.KIND_IMAGE }
            GalleryFilter.VIDEOS -> tasks.filter { it.kind == MediaGenTaskEntity.KIND_VIDEO }
            GalleryFilter.FAVORITES, GalleryFilter.HIDDEN_TASKS -> emptyList()
        }
    }
    val activeTasks = remember(displayTasks) { displayTasks.filter(::isActiveTask) }
    val failedTasks = remember(displayTasks) { displayTasks.filter(::isRecoverableHistoryTask).take(5) }
    val filteredAssets = remember(assets, filter) {
        when (filter) {
            GalleryFilter.ALL -> assets
            GalleryFilter.IMAGES -> assets.filter { it.kind == MediaGenTaskEntity.KIND_IMAGE }
            GalleryFilter.VIDEOS -> assets.filter { it.kind == MediaGenTaskEntity.KIND_VIDEO }
            GalleryFilter.FAVORITES -> assets.filter { it.favorite }
            GalleryFilter.HIDDEN_TASKS -> emptyList()
        }
    }
    val sourceAssets = if (lookup == null) assets else match?.assets.orEmpty()
    val visibleAssets = if (lookup == null) filteredAssets else sourceAssets

    MediaGalleryGrid(
        state = MediaGalleryGridState(
            filter = filter,
            activeTasks = activeTasks,
            failedTasks = failedTasks,
            hiddenTasks = hiddenTasks,
            filteredAssets = visibleAssets,
            taskQuery = taskQuery,
            lookup = lookup,
            providerNames = providerNames,
            manager = manager,
            scope = scope,
        ),
        actions = MediaGalleryGridActions(
            onFilter = { filter = it },
            onTaskQueryChange = {
                if (it.trim() != lookupId) selectedTaskId = null
                taskQuery = it
            },
            onSelectTask = {
                focus.clearFocus()
                selectedTaskId = it
            },
            onViewTask = { id ->
                focus.clearFocus()
                selectedTaskId = null
                taskQuery = id
            },
            onGoCreateImage = onGoCreateImage,
            onGoCreateVideo = onGoCreateVideo,
            onOpenAsset = { asset ->
                if (asset.kind == MediaGenTaskEntity.KIND_VIDEO) {
                    playingVideoAsset = asset
                } else {
                    imagePreview = MediaImagePreview(asset, visibleAssets)
                }
            },
            onToggleFavorite = { asset -> scope.launch { manager.toggleFavorite(asset.id) } },
        ),
    )

    imagePreview?.let { preview ->
        val viewerImages = remember(preview, sourceAssets) { preview.currentImages(sourceAssets) }
        val startIndex = viewerImages.indexOfFirst { it.id == preview.initialId }
        if (startIndex < 0) {
            LaunchedEffect(preview) { imagePreview = null }
            return@let
        }
        MediaImageFullScreenViewer(
            assets = viewerImages,
            initialIndex = startIndex,
            storage = storage,
            scope = scope,
            onDismiss = { imagePreview = null },
            onToggleFavorite = { asset -> scope.launch { manager.toggleFavorite(asset.id) } },
            onRequestDelete = { asset -> deleteConfirmAsset = asset },
            onReuseParams = { req ->
                imagePreview = null
                onReuseImageParams(req)
            },
            onSendToVideo = { path ->
                imagePreview = null
                onUseImageForVideo(path)
            },
        )
    }

    playingVideoAsset?.let { asset ->
        val liveAsset = sourceAssets.firstOrNull { it.id == asset.id } ?: asset
        CreationVideoPreview(
            asset = liveAsset,
            onDismiss = { playingVideoAsset = null },
            storage = storage,
            onToggleFavorite = { scope.launch { manager.toggleFavorite(liveAsset.id) } },
            onDelete = { deleteConfirmAsset = liveAsset },
            onReuse = onReuseVideoParams?.takeIf { liveAsset.prompt.isNotBlank() }?.let { reuse ->
                {
                    playingVideoAsset = null
                    val original = io.zer0.common.resultOf {
                        io.zer0.common.AppJson.decodeFromString(StudioVideoRequest.serializer(), liveAsset.paramsJson)
                    }.getOrNull()
                    reuse(
                        StudioVideoRequest(
                            prompt = liveAsset.prompt,
                            providerId = liveAsset.providerId,
                            modelId = liveAsset.modelId,
                            duration = original?.duration ?: (liveAsset.durationMs / 1_000).toInt().takeIf { it > 0 } ?: 5,
                            resolution = original?.resolution.orEmpty(),
                            aspectRatio = original?.aspectRatio ?: "16:9",
                        ),
                    )
                }
            },
        )
    }

    deleteConfirmAsset?.let { target ->
        MediaAssetDeleteDialog(
            asset = target,
            manager = manager,
            onRemoved = {
                imagePreview = null
                playingVideoAsset = null
            },
            onDismiss = { deleteConfirmAsset = null },
        )
    }
}

@Composable
private fun GalleryAssetTile(
    asset: MediaGenAssetEntity,
    onClick: () -> Unit,
    onToggleFavorite: () -> Unit,
    onViewTask: (() -> Unit)?,
) {
    val isVideo = asset.kind == MediaGenTaskEntity.KIND_VIDEO
    val thumbPath = if (isVideo) asset.thumbnailPath else asset.localPath
    val localAvailable = localMediaAvailable(asset.localPath)
    val thumbnailAvailable = if (isVideo) localMediaAvailable(thumbPath.orEmpty()) else localAvailable
    val canDownload = remember(asset.remoteUrl) { asset.previewRemoteUrl() != null }
    val canOpen = localAvailable == true || canDownload
    Surface(
        shape = MuseShapes.largeCard,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(MuseShapes.largeCard)
            .clickable(enabled = canOpen, onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            if (!thumbPath.isNullOrBlank() && thumbnailAvailable == true) {
                AsyncImage(
                    model = File(thumbPath),
                    contentDescription = stringResource(R.string.media_studio_preview_cd),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = if (isVideo) MuseIcons.video else MuseIcons.image,
                    contentDescription = stringResource(R.string.media_studio_preview_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(MuseIconSizes.iconLarge)
                        .align(Alignment.Center),
                )
            }

            if (isVideo && canOpen) {
                Box(
                    modifier = Modifier
                        .size(MuseIconSizes.touchTarget)
                        .align(Alignment.Center)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MuseIcons.play,
                        contentDescription = stringResource(R.string.chat_video_play_cd),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                    )
                }
            }

            if (onViewTask != null) {
                MuseTactileButton(
                    icon = MuseIcons.info,
                    onClick = onViewTask,
                    contentDescription = stringResource(R.string.media_studio_view_task),
                    tint = MaterialTheme.colorScheme.onPrimary,
                    size = MuseIconSizes.touchTarget,
                    iconSize = MuseIconSizes.iconSmall,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(MuseSpacing.xs)
                        .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f), CircleShape),
                )
            }
            MuseTactileButton(
                icon = MuseIcons.star,
                onClick = onToggleFavorite,
                contentDescription = stringResource(R.string.media_studio_favorite_cd),
                tint = if (asset.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onPrimary,
                size = MuseIconSizes.touchTarget,
                iconSize = MuseIconSizes.iconSmall,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(MuseSpacing.xs)
                    .background(
                        MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f),
                        CircleShape,
                    ),
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.94f))
                    .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
            ) {
                Text(
                    text = asset.prompt.ifBlank { asset.modelId },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(if (isVideo) R.string.media_studio_filter_videos else R.string.media_studio_type_image),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (localAvailable == false) {
                    Text(
                        text = stringResource(
                            if (canDownload) R.string.media_studio_preview_remote_available else R.string.media_local_file_unavailable,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
@Composable
internal fun StudioActiveTaskRows(
    tasks: List<MediaGenTaskEntity>,
    onStop: suspend (String) -> Boolean,
    scope: CoroutineScope,
    showTaskNumber: Boolean = false,
) {
    val localizedResources = LocalResources.current
    val stopping = remember { mutableStateMapOf<String, Unit>() }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        tasks.forEach { task ->
            Surface(
                shape = MuseShapes.semiLarge,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    MuseSpinner(size = MuseIconSizes.iconMedium)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = task.prompt,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.media_studio_task_elapsed, task.elapsedSeconds),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (showTaskNumber) MediaTaskNumberSummary(task)
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.media_studio_task_cancel),
                        onClick = {
                            if (task.id !in stopping) {
                                stopping[task.id] = Unit
                                scope.launch {
                                    try {
                                        val stopped = resultOf { onStop(task.id) }.onError { _, error ->
                                            Logger.w("StudioActiveTaskRows", "无法停止媒体任务", error)
                                        }.getOrNull() == true
                                        val feedback = if (stopped) R.string.media_studio_task_stopped else R.string.media_studio_task_stop_failed
                                        MuseToast.show(localizedResources.getString(feedback))
                                    } finally {
                                        stopping.remove(task.id)
                                    }
                                }
                            }
                        },
                        enabled = task.id !in stopping,
                        loading = task.id in stopping,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaGalleryFailedTasks(
    tasks: List<MediaGenTaskEntity>,
    manager: MediaGenerationManager,
    scope: CoroutineScope,
    showTaskNumber: Boolean,
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val actions = remember { mutableStateMapOf<String, FailedTaskAction>() }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        tasks.forEach { task ->
            val recovery = remember(task.id, task.updatedAt, task.paramsJson) { mediaTaskRecovery(task) }
            val stopped = task.status == MediaGenTaskEntity.STATUS_CANCELLED
            val mayRetry = task.source != MediaGenTaskEntity.SOURCE_WORKFLOW || canResumeWorkflowMedia(task)
            val retryLabel = if (mayRetry) {
                when (recovery) {
                MediaTaskRecovery.RETRY -> R.string.media_studio_task_retry
                MediaTaskRecovery.QUERY_VIDEO -> R.string.media_studio_task_query_video
                MediaTaskRecovery.DOWNLOAD_VIDEO, MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH ->
                    R.string.media_studio_task_download_video
                MediaTaskRecovery.SUBMISSION_UNCERTAIN, MediaTaskRecovery.REFERENCES_REQUIRED -> null
                }
            } else null
            val runAction: (FailedTaskAction) -> Unit = { action ->
                if (task.id !in actions) {
                    actions[task.id] = action
                    scope.launch {
                        try {
                            if (action == FailedTaskAction.HIDE) {
                                updateTaskVisibility(context, manager, task, hidden = true)
                            } else {
                                resultOf {
                                    checkNotNull(
                                        manager.retryTask(
                                            task.id,
                                            refreshVideoLink = action == FailedTaskAction.REFRESH_LINK,
                                            expectedUpdatedAt = task.updatedAt,
                                        ),
                                    )
                                }.onError { _, _ ->
                                    MuseToast.show(localizedResources.getString(R.string.media_studio_task_retry_failed))
                                }
                            }
                        } finally {
                            actions.remove(task.id)
                        }
                    }
                }
            }
            val pending = actions[task.id]
            val colors = MaterialTheme.colorScheme
            Surface(
                shape = MuseShapes.semiLarge,
                color = if (stopped) colors.surfaceVariant.copy(alpha = 0.5f) else colors.errorContainer.copy(alpha = 0.35f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = task.prompt,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val errorMessage = when {
                            recovery == MediaTaskRecovery.SUBMISSION_UNCERTAIN -> stringResource(R.string.media_studio_submission_unknown)
                            recovery == MediaTaskRecovery.REFERENCES_REQUIRED -> stringResource(R.string.media_studio_references_required)
                            stopped -> stringResource(R.string.media_studio_task_stopped)
                            else -> task.errorMessage
                        }
                        errorMessage?.takeIf(String::isNotBlank)?.let {
                            Text(
                                text = it,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (stopped) colors.onSurfaceVariant else colors.error,
                            )
                        }
                        if (showTaskNumber) MediaTaskNumberSummary(task)
                        if (recovery == MediaTaskRecovery.DOWNLOAD_VIDEO || recovery == MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH) {
                            Text(
                                text = stringResource(R.string.media_video_waiting_for_download),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            if (retryLabel != null) {
                                MuseCapsuleButton(
                                    text = stringResource(retryLabel),
                                    onClick = { runAction(FailedTaskAction.RETRY) },
                                    enabled = pending == null,
                                    loading = pending == FailedTaskAction.RETRY,
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                    size = MuseButtonSize.Compact,
                                )
                            }
                            if (mayRetry && recovery == MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.media_studio_task_refresh_video_link),
                                    onClick = { runAction(FailedTaskAction.REFRESH_LINK) },
                                    enabled = pending == null,
                                    loading = pending == FailedTaskAction.REFRESH_LINK,
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                    size = MuseButtonSize.Compact,
                                )
                            }
                        }
                    }
                    MuseTactileButton(
                        icon = MuseIcons.eyeOff,
                        onClick = { runAction(FailedTaskAction.HIDE) },
                        enabled = pending == null,
                        contentDescription = stringResource(R.string.media_studio_task_hide),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        size = MuseIconSizes.touchTarget,
                    )
                }
            }
        }
    }
}

@Composable
private fun MediaTaskNumberSummary(task: MediaGenTaskEntity) {
    val remoteId = remember(task.kind, task.paramsJson) { mediaRemoteVideoId(task) }
    if (remoteId != null) MediaTaskNumber(remoteId, remote = true)
    else MediaTaskNumber(task.id, remote = false)
}

@Composable
private fun MediaTaskNumber(number: String, remote: Boolean) {
    val clipboard = LocalClipboardManager.current
    val localizedResources = LocalResources.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = stringResource(
                if (remote) R.string.media_video_remote_task else R.string.media_studio_local_task_number,
                number,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        MuseTactileButton(
            icon = MuseIcons.copy,
            onClick = {
                clipboard.setText(AnnotatedString(number))
                MuseToast.show(localizedResources.getString(R.string.media_studio_task_number_copied))
            },
            contentDescription = stringResource(
                if (remote) R.string.media_studio_copy_remote_number else R.string.media_studio_copy_local_number,
            ),
            size = MuseIconSizes.touchTarget,
            iconSize = MuseIconSizes.iconSmall,
        )
    }
}

@Composable
private fun MediaTaskIdentity(task: MediaGenTaskEntity, providerNames: Map<String, String>) {
    val date = remember(task.createdAt) { MuseDateFormats.dateTimeShort().format(Date(task.createdAt)) }
    val provider = providerNames[task.providerId]?.takeIf(String::isNotBlank) ?: task.providerId
    Text(
        text = task.prompt.ifBlank { task.modelId },
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    Text(
        text = listOf(provider, task.modelId, date).filter(String::isNotBlank).joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MediaTaskDetails(
    match: MediaTaskLookup.Selected,
    providerNames: Map<String, String>,
    manager: MediaGenerationManager,
    scope: CoroutineScope,
    showChoices: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(MusePaddings.cardInner)) {
            MediaTaskIdentity(match.task, providerNames)
            MediaTaskNumber(match.task.id, remote = false)
            remember(match.task.kind, match.task.paramsJson) { mediaRemoteVideoId(match.task) }?.let { number ->
                MediaTaskNumber(number, remote = true)
            }
            if (match.task.hiddenFromRecent) {
                Text(
                    text = stringResource(R.string.media_studio_task_hidden),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                RestoreMediaTaskButton(match.task, manager, scope)
            }
            if (match.hasAlternatives) {
                MuseCapsuleButton(
                    text = stringResource(R.string.media_studio_task_show_matches),
                    onClick = showChoices,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
        }
    }
}

private suspend fun updateTaskVisibility(
    context: Context,
    manager: MediaGenerationManager,
    task: MediaGenTaskEntity,
    hidden: Boolean,
) {
    resultOf { check(manager.setTaskHidden(task.id, task.updatedAt, hidden)) }.onSuccess {
        val message = if (hidden) R.string.media_studio_task_hidden else R.string.media_studio_task_restored
        MuseToast.show(context.getString(message))
    }.onError { _, _ ->
        MuseToast.show(context.getString(R.string.media_studio_task_visibility_failed))
    }
}

@Composable
private fun RestoreMediaTaskButton(task: MediaGenTaskEntity, manager: MediaGenerationManager, scope: CoroutineScope) {
    val context = LocalContext.current
    var restoring by remember(task.id) { mutableStateOf(false) }
    MuseCapsuleButton(
        text = stringResource(R.string.media_studio_task_restore),
        onClick = {
            if (!restoring) {
                restoring = true
                scope.launch {
                    try {
                        updateTaskVisibility(context, manager, task, hidden = false)
                    } finally {
                        restoring = false
                    }
                }
            }
        },
        variant = IosCapsuleButtonVariant.Text,
        fillWidth = false,
        loading = restoring,
        size = MuseButtonSize.Compact,
    )
}

@Composable
private fun MediaGalleryEmptyState(onCreateImage: () -> Unit, onCreateVideo: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        MuseEmptyState(
            icon = MuseIcons.image,
            title = stringResource(R.string.media_studio_gallery_empty_title),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            MuseCapsuleButton(
                text = stringResource(R.string.media_studio_go_create_image),
                onClick = onCreateImage,
                variant = IosCapsuleButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
            MuseCapsuleButton(
                text = stringResource(R.string.media_studio_go_create_video),
                onClick = onCreateVideo,
                variant = IosCapsuleButtonVariant.Secondary,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaImageFullScreenViewer(
    assets: List<MediaGenAssetEntity>,
    initialIndex: Int,
    storage: MediaAssetStorage,
    scope: CoroutineScope,
    onDismiss: () -> Unit,
    onToggleFavorite: (MediaGenAssetEntity) -> Unit,
    onRequestDelete: (MediaGenAssetEntity) -> Unit,
    onReuseParams: (StudioImageRequest) -> Unit,
    onSendToVideo: (localPath: String) -> Unit,
) {
    val localizedResources = LocalResources.current
    val clipboard = LocalClipboardManager.current

    CreationImageViewer(
        assets = assets,
        initialIndex = initialIndex,
        storage = storage,
        scope = scope,
        onDismiss = onDismiss,
        headerExtra = { current, enabled ->
            CreationImageHeaderActions(
                favorite = current.favorite,
                enabled = enabled,
                onToggleFavorite = { onToggleFavorite(current) },
                onDelete = { onRequestDelete(current) },
            )
        },
        bottomContent = { asset, file, enabled ->
            Surface(
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                shape = MuseShapes.largeCard,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MuseSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    if (asset.modelId.isNotBlank()) {
                        Text(
                            text = asset.modelId,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (asset.prompt.isNotBlank()) {
                        Text(
                            text = asset.prompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        MuseChip(
                            selected = false,
                            enabled = enabled,
                            onClick = {
                                clipboard.setText(AnnotatedString(asset.prompt))
                                MuseToast.show(localizedResources.getString(R.string.media_studio_prompt_copied))
                            },
                            label = stringResource(R.string.media_studio_copy_prompt),
                            leadingIcon = {
                                Icon(MuseIcons.copy, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                            },
                        )
                        MuseChip(
                            selected = false,
                            enabled = enabled,
                            onClick = {
                                val req = runCatching {
                                    AppJson.decodeFromString(StudioImageRequest.serializer(), asset.paramsJson)
                                }.getOrElse {
                                    StudioImageRequest(
                                        prompt = asset.prompt,
                                        providerId = asset.providerId,
                                        modelId = asset.modelId,
                                    )
                                }
                                onReuseParams(req)
                            },
                            label = stringResource(R.string.media_studio_reuse_image_params),
                            leadingIcon = {
                                Icon(MuseIcons.refresh, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                            },
                        )
                        MuseChip(
                            selected = false,
                            onClick = { file?.let { onSendToVideo(it.absolutePath) } },
                            enabled = enabled && file != null,
                            label = stringResource(R.string.media_studio_to_video),
                            leadingIcon = {
                                Icon(MuseIcons.video, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                            },
                        )
                    }
                }
            }
        },
    )
}

private data class MediaGalleryGridState(
    val filter: GalleryFilter,
    val activeTasks: List<MediaGenTaskEntity>,
    val failedTasks: List<MediaGenTaskEntity>,
    val hiddenTasks: List<MediaGenTaskEntity>?,
    val filteredAssets: List<MediaGenAssetEntity>,
    val taskQuery: String,
    val lookup: MediaTaskLookup?,
    val providerNames: Map<String, String>,
    val manager: MediaGenerationManager,
    val scope: CoroutineScope,
)

private data class MediaGalleryGridActions(
    val onFilter: (GalleryFilter) -> Unit,
    val onTaskQueryChange: (String) -> Unit,
    val onSelectTask: (String?) -> Unit,
    val onViewTask: (String) -> Unit,
    val onGoCreateImage: () -> Unit,
    val onGoCreateVideo: () -> Unit,
    val onOpenAsset: (MediaGenAssetEntity) -> Unit,
    val onToggleFavorite: (MediaGenAssetEntity) -> Unit,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaGalleryGrid(
    state: MediaGalleryGridState,
    actions: MediaGalleryGridActions,
) {
    val filter = state.filter
    val activeTasks = state.activeTasks
    val failedTasks = state.failedTasks
    val filteredAssets = state.filteredAssets
    val manager = state.manager
    val scope = state.scope
    val galleryScroll = rememberLazyGridState()
    val searchScroll = rememberLazyGridState()
    val hiddenScroll = rememberLazyGridState()
    val scroll = when {
        state.lookup != null -> searchScroll
        filter == GalleryFilter.HIDDEN_TASKS -> hiddenScroll
        else -> galleryScroll
    }
    val selectedId = (state.lookup as? MediaTaskLookup.Selected)?.task?.id
    LaunchedEffect(state.taskQuery.trim(), selectedId) {
        if (state.taskQuery.isNotBlank()) searchScroll.requestScrollToItem(0)
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = scroll,
        modifier = Modifier
            .fillMaxSize()
            .navigationBarsPadding(),
        contentPadding = PaddingValues(bottom = MuseSpacing.lg),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        item(key = "gallery_task_search", span = { GridItemSpan(maxLineSpan) }) {
            MuseSearchField(
                query = state.taskQuery,
                onQueryChange = actions.onTaskQueryChange,
                placeholder = stringResource(R.string.media_studio_task_lookup),
            )
        }
        if (state.lookup == null) item(key = "gallery_filters", span = { GridItemSpan(maxLineSpan) }) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                val chips = listOf(
                    GalleryFilter.ALL to R.string.media_studio_filter_all,
                    GalleryFilter.IMAGES to R.string.media_studio_filter_images,
                    GalleryFilter.VIDEOS to R.string.media_studio_filter_videos,
                    GalleryFilter.FAVORITES to R.string.media_studio_filter_favorites,
                    GalleryFilter.HIDDEN_TASKS to R.string.media_studio_filter_hidden_tasks,
                )
                chips.forEach { (kind, labelRes) ->
                    MuseChip(
                        selected = filter == kind,
                        onClick = { actions.onFilter(kind) },
                        label = stringResource(labelRes),
                    )
                }
            }
        }

        if (state.lookup == null && filter == GalleryFilter.HIDDEN_TASKS) {
            val hidden = state.hiddenTasks
            if (hidden.isNullOrEmpty()) {
                item(key = "gallery_hidden_empty", span = { GridItemSpan(maxLineSpan) }) {
                    if (hidden == null) MuseSpinner() else MuseEmptyState(
                        icon = MuseIcons.eyeOff,
                        title = stringResource(R.string.media_studio_hidden_tasks_empty),
                    )
                }
            } else {
                items(hidden, key = { "hidden-task:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { task ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().clickable { actions.onViewTask(task.id) },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MuseShapes.semiLarge,
                    ) {
                        Column(
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            MediaTaskIdentity(task, state.providerNames)
                            RestoreMediaTaskButton(task, manager, scope)
                        }
                    }
                }
            }
            return@LazyVerticalGrid
        }

        when (val lookup = state.lookup) {
            is MediaTaskLookup.Choices -> {
                item(key = "gallery_task_choices", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = stringResource(R.string.media_studio_task_choose_match),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                items(lookup.tasks, key = { "task-choice:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { task ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().clickable { actions.onSelectTask(task.id) },
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MuseShapes.semiLarge,
                    ) {
                        Column(
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            MediaTaskIdentity(task, state.providerNames)
                            Text(
                                text = stringResource(R.string.media_studio_local_task_number, task.id),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            is MediaTaskLookup.Selected -> {
                item(key = "gallery_task_details", span = { GridItemSpan(maxLineSpan) }) {
                    MediaTaskDetails(lookup, state.providerNames, manager, scope) { actions.onSelectTask(null) }
                }
            }
            MediaTaskLookup.Loading, MediaTaskLookup.NotFound, null -> Unit
        }

        if (activeTasks.isNotEmpty()) {
            item(key = "gallery_active", span = { GridItemSpan(maxLineSpan) }) {
                StudioActiveTaskRows(activeTasks, manager::cancelTask, scope, showTaskNumber = state.lookup == null)
            }
        }

        if (failedTasks.isNotEmpty()) {
            item(key = "gallery_failed", span = { GridItemSpan(maxLineSpan) }) {
                MediaGalleryFailedTasks(failedTasks, manager, scope, showTaskNumber = state.lookup == null)
            }
        }

        if (filteredAssets.isEmpty()) {
            if (state.lookup == null && activeTasks.isEmpty() && failedTasks.isEmpty()) {
                item(key = "gallery_empty", span = { GridItemSpan(maxLineSpan) }) {
                    when (filter) {
                        GalleryFilter.ALL -> MediaGalleryEmptyState(actions.onGoCreateImage, actions.onGoCreateVideo)
                        GalleryFilter.IMAGES -> MuseEmptyState(
                            icon = MuseIcons.image,
                            title = stringResource(R.string.media_studio_gallery_empty_images),
                            actionText = stringResource(R.string.media_studio_go_create_image),
                            onAction = actions.onGoCreateImage,
                        )
                        GalleryFilter.VIDEOS -> MuseEmptyState(
                            icon = MuseIcons.video,
                            title = stringResource(R.string.media_studio_gallery_empty_videos),
                            actionText = stringResource(R.string.media_studio_go_create_video),
                            onAction = actions.onGoCreateVideo,
                        )
                        GalleryFilter.FAVORITES -> MuseEmptyState(
                            icon = MuseIcons.star,
                            title = stringResource(R.string.media_studio_gallery_empty_favorites),
                        )
                        GalleryFilter.HIDDEN_TASKS -> Unit
                    }
                }
            } else if (state.lookup != null && activeTasks.isEmpty() && failedTasks.isEmpty()) {
                item(key = "gallery_task_result", span = { GridItemSpan(maxLineSpan) }) {
                    when (val lookup = state.lookup) {
                        MediaTaskLookup.Loading -> MuseSpinner()
                        MediaTaskLookup.NotFound -> MuseEmptyState(
                            icon = MuseIcons.video,
                            title = stringResource(R.string.media_studio_task_not_found),
                        )
                        is MediaTaskLookup.Selected -> when {
                            lookup.assets == null -> MuseSpinner()
                            !lookup.task.hiddenFromRecent -> MuseEmptyState(
                                icon = MuseIcons.video,
                                title = stringResource(R.string.media_studio_task_asset_missing),
                            )
                            else -> Unit
                        }
                        is MediaTaskLookup.Choices -> Unit
                    }
                }
            }
        } else {
            item(key = "gallery_completed", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    stringResource(R.string.media_studio_completed_works),
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(top = MuseSpacing.xs),
                )
            }
            items(filteredAssets, key = { it.id }) { asset ->
                GalleryAssetTile(
                    asset = asset,
                    onClick = { actions.onOpenAsset(asset) },
                    onToggleFavorite = { actions.onToggleFavorite(asset) },
                    onViewTask = asset.taskId.takeIf { state.lookup == null && it.isNotBlank() }?.let { id ->
                        { actions.onViewTask(id) }
                    },
                )
            }
        }

    }

}
