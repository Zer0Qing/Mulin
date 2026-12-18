package io.zer0.muse.ui.media

import android.content.Context
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.GeneratedMediaKind
import io.zer0.muse.data.media.MediaArtifactDescriptor
import io.zer0.muse.data.media.MediaArtifactKind
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.data.media.MediaStorageRoot
import io.zer0.muse.data.media.MediaTaskRecovery
import io.zer0.muse.data.media.StudioImageRequest
import io.zer0.muse.data.media.StudioVideoRequest
import io.zer0.muse.data.media.canDeleteMediaCacheFile
import io.zer0.muse.data.media.canResumeWorkflowMedia
import io.zer0.muse.data.media.canonicalMediaPath
import io.zer0.muse.data.media.describeMediaArtifact
import io.zer0.muse.data.media.mediaRemoteVideoId
import io.zer0.muse.data.media.mediaTaskRecovery
import io.zer0.muse.data.media.planMediaCacheClear
import io.zer0.muse.data.media.previewRemoteUrl
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MusePropertyOptions
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.semiLarge
import java.io.File
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

private fun isRecoverableHistoryTask(task: MediaGenTaskEntity): Boolean = !task.hiddenFromRecent && (
    task.status == MediaGenTaskEntity.STATUS_FAILED ||
        task.status == MediaGenTaskEntity.STATUS_CANCELLED
    )

@Composable
internal fun MediaStudioGalleryTab(
    tasks: List<MediaGenTaskEntity>,
    assets: List<MediaGenAssetEntity>? = null,
    storage: MediaAssetStorage,
    manager: MediaGenerationManager,
    scope: CoroutineScope,
    onGoCreateImage: () -> Unit,
    onGoCreateVideo: () -> Unit,
    onReuseImageParams: (StudioImageRequest) -> Unit,
    onUseImageForVideo: (localPath: String) -> Unit,
    providerNames: Map<String, String> = emptyMap(),
    onReuseVideoParams: ((StudioVideoRequest) -> Unit)? = null,
    taskQueue: Boolean? = null,
    onOpenTaskQueue: () -> Unit = {},
    newQueueEntry: Int = 0,
    /** H69：创建页当前持有的草稿/在用参考图（URI 或绝对路径），清缓存不得删除。 */
    retainedDraftUris: Set<String> = emptySet(),
) {
    val focus = LocalFocusManager.current
    var worksFilter by rememberSaveable { mutableStateOf(GalleryFilter.ALL) }
    var queueFilter by rememberSaveable { mutableStateOf(GalleryFilter.ALL) }
    val filter = if (taskQueue == true) queueFilter else worksFilter
    var taskQuery by rememberSaveable { mutableStateOf("") }
    var selectedTaskId by rememberSaveable { mutableStateOf<String?>(null) }
    var imagePreview by remember { mutableStateOf<MediaImagePreview?>(null) }
    var playingVideoAsset by remember { mutableStateOf<MediaGenAssetEntity?>(null) }
    var deleteConfirmAsset by remember { mutableStateOf<MediaGenAssetEntity?>(null) }

    var lastQueueEntry by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(newQueueEntry) {
        if (newQueueEntry != lastQueueEntry) {
            lastQueueEntry = newQueueEntry
            queueFilter = GalleryFilter.ALL
            taskQuery = ""
            selectedTaskId = null
        }
    }
    LaunchedEffect(taskQueue) {
        if (taskQueue == false) {
            taskQuery = ""
            selectedTaskId = null
        }
    }
    val lookupId = if (taskQueue == false) "" else taskQuery.trim()
    val lookup = if (lookupId.isBlank()) {
        null
    } else {
        key(lookupId) {
            val flow = remember(manager, lookupId) { manager.observeTasksByNumber(lookupId) }
            val matches = flow.collectAsStateWithLifecycle(initialValue = null).value
            when {
                matches == null -> MediaTaskLookup.Loading
                matches.isEmpty() -> MediaTaskLookup.NotFound
                else -> {
                    val selected = if (selectedTaskId == null) {
                        matches.singleOrNull()
                    } else {
                        matches.firstOrNull { it.id == selectedTaskId }
                    }
                    if (selected == null) {
                        MediaTaskLookup.Choices(matches)
                    } else {
                        key(selected.id) {
                            val taskFlow = remember(manager, selected.id) { manager.observeTaskWithAssets(selected.id) }
                            val assetsForTask = taskFlow.collectAsStateWithLifecycle(initialValue = null).value?.assets
                            MediaTaskLookup.Selected(selected, assetsForTask, matches.size > 1)
                        }
                    }
                }
            }
        }
    }
    val match = lookup as? MediaTaskLookup.Selected
    val showingHidden = lookup == null && filter == GalleryFilter.HIDDEN_TASKS
    val hiddenTasks = if (showingHidden) {
        val flow = remember(manager) { manager.observeHiddenTasks() }
        flow.collectAsStateWithLifecycle(initialValue = null).value
    } else {
        null
    }
    val displayTasks = remember(lookup != null, match?.task, filter, tasks) {
        if (lookup != null) {
            listOfNotNull(match?.task)
        } else {
            when (filter) {
                GalleryFilter.ALL -> tasks
                GalleryFilter.IMAGES -> tasks.filter { it.kind == MediaGenTaskEntity.KIND_IMAGE }
                GalleryFilter.VIDEOS -> tasks.filter { it.kind == MediaGenTaskEntity.KIND_VIDEO }
                GalleryFilter.FAVORITES, GalleryFilter.HIDDEN_TASKS -> emptyList()
            }
        }
    }
    val activeTasks = remember(displayTasks) { displayTasks.filter(::isActiveTask) }
    val resources = LocalResources.current
    val previewScope = androidx.compose.runtime.rememberCoroutineScope()
    val kind = when (filter) {
        GalleryFilter.IMAGES -> MediaGenTaskEntity.KIND_IMAGE
        GalleryFilter.VIDEOS -> MediaGenTaskEntity.KIND_VIDEO
        GalleryFilter.ALL, GalleryFilter.FAVORITES, GalleryFilter.HIDDEN_TASKS -> ""
    }
    var worksLimit by rememberSaveable(worksFilter) { mutableStateOf(200) }
    var queueWorksLimit by rememberSaveable(queueFilter) { mutableStateOf(6) }
    val assetLimit = if (taskQueue == true) queueWorksLimit else worksLimit
    var taskLimit by rememberSaveable(filter) { mutableStateOf(5) }
    val failures = if (taskQueue == false || lookup != null || showingHidden || filter == GalleryFilter.FAVORITES) {
        emptyList()
    } else if (assets != null) {
        displayTasks.filter(::isRecoverableHistoryTask)
    } else {
        key(filter) {
            remember(manager, kind, taskLimit) { manager.observeRecoverableTasks(kind, taskLimit + 1) }
                .collectAsStateWithLifecycle(initialValue = emptyList()).value
        }
    }
    val failedTasks = if (lookup == null) failures.take(taskLimit) else displayTasks.filter(::isRecoverableHistoryTask)
    var historyLimit by rememberSaveable(queueFilter) { mutableStateOf(10) }
    val completed = if (taskQueue == true && lookup == null && !showingHidden && filter != GalleryFilter.FAVORITES) {
        remember(manager, kind, historyLimit) { manager.observeStudioHistory(kind, historyLimit + 1) }
            .collectAsStateWithLifecycle(initialValue = emptyList()).value
    } else {
        emptyList()
    }
    val page = if (lookup != null || showingHidden) {
        emptyList()
    } else if (assets != null) {
        assets.filter { (kind.isEmpty() || it.kind == kind) && (filter != GalleryFilter.FAVORITES || it.favorite) }
    } else {
        key(filter) {
            remember(manager, filter, assetLimit) { manager.observeGallery(kind, filter == GalleryFilter.FAVORITES, assetLimit + 1) }
                .collectAsStateWithLifecycle(initialValue = null).value
        }
    }
    val sourceAssets = if (lookup == null) page.orEmpty().take(assetLimit) else match?.assets.orEmpty()
    val visibleAssets = sourceAssets

    MediaGalleryGrid(
        state = MediaGalleryGridState(
            filter = filter,
            taskQueue = taskQueue,
            activeTasks = if (taskQueue == false) emptyList() else activeTasks,
            failedTasks = failedTasks,
            completedTasks = completed.take(historyLimit),
            moreHistory = completed.size > historyLimit,
            hiddenTasks = hiddenTasks,
            filteredAssets = visibleAssets,
            loading = page == null,
            moreWorks = page.orEmpty().size > assetLimit,
            moreTasks = failures.size > taskLimit,
            taskQuery = taskQuery,
            lookup = lookup,
            providerNames = providerNames,
            manager = manager,
            scope = scope,
        ),
        actions = MediaGalleryGridActions(
            onFilter = { if (taskQueue == true) queueFilter = it else worksFilter = it },
            moreWorks = { if (taskQueue == true) queueWorksLimit += 12 else worksLimit += 200 },
            moreTasks = { taskLimit += 10 },
            moreHistory = { historyLimit += 10 },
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
                selectedTaskId = id
                taskQuery = id
                if (taskQueue == false) onOpenTaskQueue()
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
            onReuseParams = { asset, request ->
                previewScope.launch {
                    resultOf { manager.reuseReference(asset.taskId, request.requiresOriginalReference) }
                        .onSuccess { reference ->
                            if (imagePreview === preview) {
                                imagePreview = null
                                onReuseImageParams(request.copy(referenceImageUri = reference))
                            }
                        }
                        .onError { _, _ -> MuseToast.show(resources.getString(R.string.media_studio_references_required)) }
                }
            },
            onSendToVideo = { path ->
                imagePreview = null
                onUseImageForVideo(path)
            },
            retainedTempUris = retainedDraftUris,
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
                    val original = io.zer0.common.resultOf {
                        io.zer0.common.AppJson.decodeFromString(StudioVideoRequest.serializer(), liveAsset.paramsJson)
                    }.getOrNull()
                    previewScope.launch {
                        resultOf { manager.reuseReference(liveAsset.taskId, original?.requiresOriginalReferences == true) }
                            .onSuccess { reference ->
                                if (playingVideoAsset?.id == liveAsset.id) {
                                    playingVideoAsset = null
                                    reuse(
                                        StudioVideoRequest(
                                            prompt = liveAsset.prompt,
                                            providerId = liveAsset.providerId,
                                            modelId = liveAsset.modelId,
                                            duration = original?.duration ?: (liveAsset.durationMs / 1_000).toInt().takeIf { it > 0 } ?: 5,
                                            resolution = original?.resolution.orEmpty(),
                                            aspectRatio = original?.aspectRatio ?: "16:9",
                                            referenceImageUri = reference,
                                        ),
                                    )
                                }
                            }
                            .onError { _, _ -> MuseToast.show(resources.getString(R.string.media_studio_references_required)) }
                    }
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
private fun GalleryAssetTile(asset: MediaGenAssetEntity, onClick: () -> Unit, onToggleFavorite: () -> Unit, onViewTask: (() -> Unit)?) {
    val isVideo = asset.kind == MediaGenTaskEntity.KIND_VIDEO
    val thumbPath = if (isVideo) asset.thumbnailPath else asset.localPath
    val localAvailable = localMediaAvailable(asset.localPath)
    val thumbnailAvailable = if (isVideo) localMediaAvailable(thumbPath.orEmpty()) else localAvailable
    val canDownload = remember(asset.remoteUrl) { asset.previewRemoteUrl() != null }
    val canOpen = localAvailable == true || canDownload
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.clickable(enabled = canOpen, onClick = onClick)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1.17f)
                    .background(MaterialTheme.colorScheme.surfaceContainer),
            ) {
                Ui106MediaThumbnail(
                    path = thumbPath?.takeIf { thumbnailAvailable == true },
                    isVideo = isVideo,
                    durationMs = asset.durationMs,
                    enabled = canOpen,
                )
                onViewTask?.let {
                    MuseTactileButton(
                        icon = MuseIcons.info,
                        onClick = it,
                        contentDescription = stringResource(R.string.media_studio_view_task),
                        size = MuseIconSizes.touchTarget,
                        iconSize = MuseIconSizes.iconSmall,
                        modifier = Modifier.align(Alignment.TopStart).padding(MuseSpacing.xs)
                            .background(MaterialTheme.colorScheme.surface, CircleShape),
                    )
                }
                MuseTactileButton(
                    icon = MuseIcons.star,
                    onClick = onToggleFavorite,
                    contentDescription = stringResource(R.string.media_studio_favorite_cd),
                    tint = if (asset.favorite) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    size = MuseIconSizes.touchTarget,
                    iconSize = MuseIconSizes.iconSmall,
                    modifier = Modifier.align(Alignment.TopEnd).padding(MuseSpacing.xs)
                        .background(
                            if (asset.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                            CircleShape,
                        )
                        .semantics { selected = asset.favorite },
                )
            }
            Column(
                modifier = Modifier.fillMaxWidth()
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xs),
            ) {
                Text(
                    text = asset.prompt.ifBlank { asset.modelId },
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(if (isVideo) R.string.media_studio_filter_videos else R.string.media_studio_type_image),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (localAvailable == false) {
                    Text(
                        text = stringResource(
                            if (canDownload) R.string.media_studio_preview_remote_available else R.string.media_local_file_unavailable,
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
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
    confirmStop: Boolean = false,
    providerNames: Map<String, String> = emptyMap(),
) {
    val localizedResources = LocalResources.current
    val stopping = remember { mutableStateMapOf<String, Unit>() }
    var pendingStop by rememberSaveable { mutableStateOf<String?>(null) }
    fun stop(id: String) {
        if (id in stopping) return
        stopping[id] = Unit
        scope.launch {
            try {
                val stopped = resultOf { onStop(id) }.onError { _, error ->
                    Logger.w("StudioActiveTaskRows", "无法停止媒体任务", error)
                }.getOrNull() == true
                val feedback = if (stopped) R.string.media_studio_task_stopped else R.string.media_studio_task_stop_failed
                MuseToast.show(localizedResources.getString(feedback))
            } finally {
                stopping.remove(id)
            }
        }
    }
    pendingStop?.takeIf { id -> tasks.any { it.id == id } }?.let { id ->
        MuseDialog(
            title = stringResource(R.string.media_studio_task_cancel),
            content = { Text(stringResource(R.string.ui106_media_stop_waiting_note)) },
            onDismissRequest = { pendingStop = null },
            confirmText = stringResource(R.string.media_studio_task_cancel),
            onConfirm = {
                pendingStop = null
                stop(id)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { pendingStop = null },
            destructive = true,
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        tasks.forEach { task ->
            Surface(
                shape = MuseShapes.semiLarge,
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    MediaTaskIdentity(task, providerNames)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        key(task.id) { StudioActiveTaskStatus(task) }
                    }
                    if (showTaskNumber) MediaTaskNumberSummary(task)
                    MuseCapsuleButton(
                        text = stringResource(R.string.media_studio_task_cancel),
                        onClick = { if (confirmStop) pendingStop = task.id else stop(task.id) },
                        enabled = task.id !in stopping,
                        loading = task.id in stopping,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = 2,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudioActiveTaskStatus(task: MediaGenTaskEntity) {
    val running = task.status == MediaGenTaskEntity.STATUS_RUNNING
    val targetColor = if (running) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val color = if (MuseMotion.isReducedMotion()) targetColor else {
        animateColorAsState(targetColor, MuseMotion.tween(MuseAnimation.FAST_MS), label = "studioTaskStage").value
    }
    if (running) MuseSpinner(size = MuseIconSizes.iconSmall)
    Text(
        text = if (running) stringResource(R.string.media_studio_task_elapsed, task.elapsedSeconds)
        else stringResource(R.string.ui106_media_queued),
        style = MaterialTheme.typography.bodySmall,
        color = color,
    )
}

@Composable
private fun MediaGalleryFailedTasks(
    tasks: List<MediaGenTaskEntity>,
    manager: MediaGenerationManager,
    scope: CoroutineScope,
    showTaskNumber: Boolean,
    providerNames: Map<String, String>,
    onViewTask: (String) -> Unit,
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val actions = remember { mutableStateMapOf<String, FailedTaskAction>() }
    val downloads by manager.imageDownloadTasks.collectAsStateWithLifecycle()
    var retryConfirmation by remember { mutableStateOf<MediaGenTaskEntity?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
        tasks.forEach { task ->
            val canDownloadImages = task.id in downloads
            val recovery = remember(task.id, task.updatedAt, task.paramsJson, canDownloadImages) {
                mediaTaskRecovery(task, canDownloadImages)
            }
            val stopped = task.status == MediaGenTaskEntity.STATUS_CANCELLED
            val mayRetry = task.source != MediaGenTaskEntity.SOURCE_WORKFLOW || canResumeWorkflowMedia(task)
            val presentation = mediaFailedTaskPresentation(recovery, stopped, mayRetry)
            val retryLabel = presentation.recoveryActionRes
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
                                }.onError { _, error ->
                                    Logger.w("MediaStudio", "Media task recovery failed (${error?.javaClass?.simpleName})")
                                    MuseToast.show(localizedResources.getString(R.string.media_studio_task_retry_failed))
                                }
                            }
                        } finally {
                            actions.remove(task.id)
                        }
                    }
                }
            }
            val confirmedTask = retryConfirmation
            if (confirmedTask?.id == task.id && confirmedTask.updatedAt == task.updatedAt && recovery == MediaTaskRecovery.RETRY) {
                MuseDialog(
                    title = stringResource(R.string.media_studio_task_retry),
                    content = {
                        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                            MediaTaskIdentity(task, providerNames)
                            val resources = LocalResources.current
                            val parameters = remember(resources, task.kind, task.paramsJson) {
                                resultOf {
                                    if (task.kind == MediaGenTaskEntity.KIND_VIDEO) {
                                        val video = AppJson.decodeFromString(StudioVideoRequest.serializer(), task.paramsJson)
                                        resources.getString(R.string.media_studio_repeat_video_params, video.duration, video.resolution, video.aspectRatio)
                                    } else {
                                        val image = AppJson.decodeFromString(StudioImageRequest.serializer(), task.paramsJson)
                                        listOf(
                                            resources.getString(R.string.media_studio_repeat_image_params, image.n, image.size, image.quality),
                                            image.style,
                                        ).filter(String::isNotBlank).joinToString(" · ")
                                    }
                                }.getOrNull()
                            }
                            Text(parameters ?: stringResource(R.string.media_legacy_image))
                            Text(stringResource(if (task.referenceImagePath != null) {
                                R.string.ui107_media_generation_upload_reference
                            } else {
                                R.string.ui107_media_generation_upload_prompt
                            }))
                        }
                    },
                    confirmText = stringResource(R.string.ui107_media_submit_generation),
                    onConfirm = {
                        if (retryConfirmation == confirmedTask) {
                            retryConfirmation = null
                            runAction(FailedTaskAction.RETRY)
                        }
                    },
                    onDismissRequest = { retryConfirmation = null },
                    onDismiss = { retryConfirmation = null },
                )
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
                            text = stringResource(presentation.summaryRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (stopped) colors.onSurfaceVariant else colors.error,
                        )
                        MediaTaskIdentity(task, providerNames)
                        if (retryLabel != null && recovery == MediaTaskRecovery.RETRY && task.kind == MediaGenTaskEntity.KIND_IMAGE) {
                            val incomplete = remember(task.paramsJson) {
                                resultOf { AppJson.decodeFromString(StudioImageRequest.serializer(), task.paramsJson) }.isError
                            }
                            if (incomplete) Text(stringResource(R.string.media_legacy_image), style = MaterialTheme.typography.bodySmall)
                        }
                        if (stopped && recovery in setOf(MediaTaskRecovery.DOWNLOAD_VIDEO, MediaTaskRecovery.DOWNLOAD_VIDEO_WITH_REFRESH)) {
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
                                    onClick = {
                                        if (recovery == MediaTaskRecovery.RETRY) retryConfirmation = task
                                        else runAction(FailedTaskAction.RETRY)
                                    },
                                    enabled = pending == null,
                                    loading = pending == FailedTaskAction.RETRY,
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                    size = MuseButtonSize.Compact,
                                )
                            }
                            if (presentation.canRefreshLink) {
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
                            if (showTaskNumber) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.media_studio_view_task),
                                    onClick = { onViewTask(task.id) },
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                    size = MuseButtonSize.Compact,
                                )
                            }
                        }
                        if (showTaskNumber) MediaTaskNumberSummary(task)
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
    if (remoteId != null) {
        MediaTaskNumber(remoteId, remote = true)
    } else {
        MediaTaskNumber(task.id, remote = false)
    }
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
    onClose: () -> Unit,
) {
    val downloads by manager.imageDownloadTasks.collectAsStateWithLifecycle()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(MusePaddings.cardInner)) {
            MediaTaskIdentity(match.task, providerNames)
            if (match.task.status == MediaGenTaskEntity.STATUS_FAILED || match.task.status == MediaGenTaskEntity.STATUS_CANCELLED) {
                val recovery = remember(match.task, downloads) {
                    mediaTaskRecovery(match.task, match.task.id in downloads)
                }
                val stopped = match.task.status == MediaGenTaskEntity.STATUS_CANCELLED
                val summary = mediaFailedTaskPresentation(recovery, stopped, mayRetry = false).summaryRes
                Text(
                    text = stringResource(summary),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                val statusCode = remember(match.task.errorMessage) { mediaFailureHttpStatus(match.task.errorMessage) }
                if (statusCode != null && !stopped) {
                    Text(
                        text = stringResource(R.string.media_studio_task_http_status, statusCode),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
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
            MuseTextAction(text = stringResource(R.string.common_close), onClick = onClose)
        }
    }
}

private suspend fun updateTaskVisibility(context: Context, manager: MediaGenerationManager, task: MediaGenTaskEntity, hidden: Boolean) {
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
    onReuseParams: (MediaGenAssetEntity, StudioImageRequest) -> Unit,
    onSendToVideo: (localPath: String) -> Unit,
    retainedTempUris: Set<String> = emptySet(),
) {
    val localizedResources = LocalResources.current
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var confirmingCacheClear by remember { mutableStateOf(false) }
    var clearingCache by remember { mutableStateOf(false) }
    val cacheClearedText = stringResource(R.string.data_management_clear_cache_done)
    val cacheFailedText = stringResource(R.string.storage_cleanup_partial)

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
                    val dimensions = if (asset.width > 0 && asset.height > 0) "${asset.width} × ${asset.height}" else ""
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                        listOf(asset.modelId, dimensions).filter(String::isNotBlank).forEach { value ->
                            Text(
                                text = value,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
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
                    // H69：详情按媒体种类给出参数、源文件、生成时间与存储位置（成品原件）。
                    val artifactDetail = remember(asset, file?.absolutePath) {
                        describeMediaArtifact(asset.mediaArtifactDescriptor())
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                        Text(
                            text = artifactDetail.parameterSummary,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = artifactDetail.sourceDescription,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = artifactDetail.storageLocation,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (artifactDetail.generatedAtMs > 0L) {
                            val generatedAt = remember(artifactDetail.generatedAtMs) {
                                MuseDateFormats.dateTimeShort().format(Date(artifactDetail.generatedAtMs))
                            }
                            Text(
                                text = generatedAt,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        MuseChip(
                            chipRole = MuseChipRole.Button,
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
                            chipRole = MuseChipRole.Button,
                            selected = false,
                            enabled = enabled,
                            onClick = {
                                val req = runCatching {
                                    AppJson.decodeFromString(StudioImageRequest.serializer(), asset.paramsJson)
                                }.getOrElse {
                                    MuseToast.show(localizedResources.getString(R.string.media_legacy_image))
                                    StudioImageRequest(
                                        prompt = asset.prompt,
                                        providerId = asset.providerId,
                                        modelId = asset.modelId,
                                    )
                                }
                                onReuseParams(asset, req)
                            },
                            label = stringResource(R.string.media_studio_reuse_image_params),
                            leadingIcon = {
                                Icon(MuseIcons.refresh, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                            },
                        )
                        MuseChip(
                            chipRole = MuseChipRole.Button,
                            selected = false,
                            onClick = { file?.let { onSendToVideo(it.absolutePath) } },
                            enabled = enabled && file != null,
                            label = stringResource(R.string.media_studio_to_video),
                            leadingIcon = {
                                Icon(MuseIcons.video, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconSmall))
                            },
                        )
                        MuseChip(
                            chipRole = MuseChipRole.Button,
                            selected = false,
                            enabled = enabled && !clearingCache,
                            onClick = { confirmingCacheClear = true },
                            label = stringResource(R.string.data_management_clear_cache),
                        )
                    }
                }
            }
        },
    )

    if (confirmingCacheClear) {
        MuseDialog(
            title = stringResource(R.string.data_management_clear_cache),
            content = { Text(stringResource(R.string.storage_cache_confirm)) },
            confirmText = stringResource(R.string.data_management_clear_cache),
            onConfirm = {
                confirmingCacheClear = false
                if (!clearingCache) {
                    clearingCache = true
                    scope.launch {
                        val complete = runCatching { clearMediaTempCache(context, retainedTempUris) }
                            .onFailure { Logger.w("MediaStudio", "Temp media cache cleanup failed: ${it.javaClass.simpleName}") }
                            .getOrDefault(false)
                        clearingCache = false
                        MuseToast.show(if (complete) cacheClearedText else cacheFailedText)
                    }
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismissRequest = { confirmingCacheClear = false },
            onDismiss = { confirmingCacheClear = false },
        )
    }
}

/**
 * H69：清缓存只回收缓存目录里的可重建副本（创建预览与参考图草稿），成品原件在文件目录里不受影响。
 * 用户草稿与在用参考图（[retained]）按 [planMediaCacheClear] 的名单保留；逐个删除，避免删到原件。
 */
private suspend fun clearMediaTempCache(context: Context, retained: Set<String>): Boolean = withContext(Dispatchers.IO) {
    val retainedPaths = retained.mapNotNullTo(mutableSetOf<String>()) { canonicalMediaPath(it) }
    val cacheRoot = runCatching { context.cacheDir.canonicalFile }.getOrNull() ?: return@withContext false
    val roots = listOf("creation-previews", "media-reference-drafts").mapNotNull { name ->
        File(cacheRoot, name).canonicalFile.takeIf { it.parentFile == cacheRoot && it.isDirectory }
    }
    val files = roots.flatMap { root -> root.listFiles().orEmpty().filter { it.isFile } }
    val candidates = files.mapNotNull { file ->
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return@mapNotNull null
        val protected = !canDeleteMediaCacheFile(roots, canonical, retainedPaths)
        MediaArtifactDescriptor(
            artifactId = canonical.absolutePath,
            kind = MediaArtifactKind.TEMP_CACHE,
            mediaKind = GeneratedMediaKind.IMAGE,
            storageRoot = MediaStorageRoot.CACHE,
            storagePath = canonical.absolutePath,
            sizeBytes = canonical.length(),
            isCurrentSelection = protected,
        )
    }
    val removable = planMediaCacheClear(candidates).removableArtifactIds.toSet()
    var complete = true
    candidates.forEach { descriptor ->
        if (descriptor.artifactId in removable) {
            val file = File(descriptor.artifactId)
            if (canDeleteMediaCacheFile(roots, file, retainedPaths) && file.exists() && !file.delete()) complete = false
        }
    }
    complete
}

private data class MediaGalleryGridState(
    val filter: GalleryFilter,
    val taskQueue: Boolean?,
    val activeTasks: List<MediaGenTaskEntity>,
    val failedTasks: List<MediaGenTaskEntity>,
    val completedTasks: List<MediaGenTaskEntity>,
    val moreHistory: Boolean,
    val hiddenTasks: List<MediaGenTaskEntity>?,
    val filteredAssets: List<MediaGenAssetEntity>,
    val loading: Boolean,
    val moreWorks: Boolean,
    val moreTasks: Boolean,
    val taskQuery: String,
    val lookup: MediaTaskLookup?,
    val providerNames: Map<String, String>,
    val manager: MediaGenerationManager,
    val scope: CoroutineScope,
)

private data class MediaGalleryGridActions(
    val onFilter: (GalleryFilter) -> Unit,
    val moreWorks: () -> Unit,
    val moreTasks: () -> Unit,
    val moreHistory: () -> Unit,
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
private fun MediaGalleryGrid(state: MediaGalleryGridState, actions: MediaGalleryGridActions) {
    val filter = state.filter
    val activeTasks = state.activeTasks
    val failedTasks = state.failedTasks
    val filteredAssets = state.filteredAssets
    val manager = state.manager
    val scope = state.scope
    val galleryScroll = rememberLazyGridState()
    val searchScroll = rememberLazyGridState()
    val hiddenScroll = rememberLazyGridState()
    val queueScroll = rememberLazyGridState()
    val scroll = when {
        state.lookup != null -> searchScroll
        filter == GalleryFilter.HIDDEN_TASKS -> hiddenScroll
        state.taskQueue == true -> queueScroll
        else -> galleryScroll
    }
    val assetsByDate = remember(filteredAssets, state.taskQueue) {
        if (state.taskQueue == false) filteredAssets.groupBy { MuseDateFormats.dayKey(it.createdAt) }
        else mapOf("" to filteredAssets)
    }
    val selectedId = (state.lookup as? MediaTaskLookup.Selected)?.task?.id
    LaunchedEffect(state.taskQuery.trim(), selectedId) {
        if (state.taskQuery.isNotBlank()) searchScroll.requestScrollToItem(0)
    }
    BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
        val largeText = LocalDensity.current.fontScale >= 1.3f
        val columns = if (largeText || maxWidth < MusePaddings.compactSelectorMaxWidth + MuseIconSizes.touchTarget) 1 else 2
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = scroll,
            modifier = Modifier
                .fillMaxSize()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(bottom = MuseSpacing.lg),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            if (state.taskQueue != false) item(key = "gallery_task_search", span = { GridItemSpan(maxLineSpan) }) {
                MuseSearchField(
                    query = state.taskQuery,
                    onQueryChange = actions.onTaskQueryChange,
                    placeholder = stringResource(R.string.media_studio_task_lookup),
                )
            }
            if (state.lookup == null) {
                item(key = "gallery_filters", span = { GridItemSpan(maxLineSpan) }) {
                    val filters = buildList {
                        add(GalleryFilter.ALL to R.string.media_studio_filter_all)
                        add(GalleryFilter.IMAGES to R.string.media_studio_filter_images)
                        add(GalleryFilter.VIDEOS to R.string.media_studio_filter_videos)
                        if (state.taskQueue != true) add(GalleryFilter.FAVORITES to R.string.media_studio_filter_favorites)
                        if (state.taskQueue != false) add(GalleryFilter.HIDDEN_TASKS to R.string.media_studio_filter_hidden_tasks)
                    }
                    if (state.taskQueue == null) {
                        FlowRow(
                            modifier = Modifier.selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            filters.forEach { (option, label) ->
                                MuseChip(
                                    chipRole = MuseChipRole.RadioButton,
                                    selected = filter == option,
                                    onClick = { actions.onFilter(option) },
                                    label = stringResource(label),
                                )
                            }
                        }
                    } else {
                        MusePropertyOptions(
                            title = stringResource(R.string.ui106_media_filter),
                            options = filters.map { (_, label) -> stringResource(label) },
                            selectedIndex = filters.indexOfFirst { (option, _) -> filter == option },
                            onSelect = { actions.onFilter(filters[it].first) },
                        )
                    }
                }
            }

            if (state.lookup == null && filter == GalleryFilter.HIDDEN_TASKS) {
                val hidden = state.hiddenTasks
                if (hidden.isNullOrEmpty()) {
                    item(key = "gallery_hidden_empty", span = { GridItemSpan(maxLineSpan) }) {
                        if (hidden == null) {
                            MuseSpinner()
                        } else {
                            MuseEmptyState(
                                icon = MuseIcons.eyeOff,
                                title = stringResource(R.string.media_studio_hidden_tasks_empty),
                            )
                        }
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
                        MediaTaskDetails(
                            match = lookup,
                            providerNames = state.providerNames,
                            manager = manager,
                            scope = scope,
                            showChoices = { actions.onSelectTask(null) },
                            onClose = { actions.onTaskQueryChange("") },
                        )
                    }
                }
                MediaTaskLookup.Loading, MediaTaskLookup.NotFound, null -> Unit
            }

            if (activeTasks.isNotEmpty()) {
                item(key = "gallery_active", span = { GridItemSpan(maxLineSpan) }) {
                    if (state.taskQueue == true && state.lookup == null) {
                        Ui106MediaSectionHeading(stringResource(R.string.media_studio_active_tasks_title))
                    }
                    StudioActiveTaskRows(
                        activeTasks,
                        manager::cancelTask,
                        scope,
                        showTaskNumber = state.lookup == null,
                        confirmStop = state.taskQueue == true,
                        providerNames = state.providerNames,
                    )
                }
            }

            if (failedTasks.isNotEmpty()) {
                item(key = "gallery_failed", span = { GridItemSpan(maxLineSpan) }) {
                    if (state.taskQueue == true && state.lookup == null) {
                        Ui106MediaSectionHeading(stringResource(R.string.ui106_media_needs_attention))
                    }
                    MediaGalleryFailedTasks(
                        failedTasks,
                        manager,
                        scope,
                        showTaskNumber = state.lookup == null,
                        providerNames = state.providerNames,
                        onViewTask = actions.onViewTask,
                    )
                }
            }

            if (state.moreTasks) {
                item(key = "more_tasks", span = { GridItemSpan(maxLineSpan) }) {
                    MuseTextAction(text = stringResource(R.string.media_more_tasks), onClick = actions.moreTasks)
                }
            }
            if (state.completedTasks.isNotEmpty()) {
                item(key = "history_heading", span = { GridItemSpan(maxLineSpan) }) {
                    Ui106MediaSectionHeading(stringResource(R.string.ui107_media_generation_history))
                }
                items(state.completedTasks, key = { "history:${it.id}" }, span = { GridItemSpan(maxLineSpan) }) { task ->
                    Surface(
                        onClick = { actions.onViewTask(task.id) },
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MuseShapes.semiLarge,
                    ) {
                        Column(
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            MediaTaskIdentity(task, state.providerNames)
                        }
                    }
                }
                if (state.moreHistory) {
                    item(key = "more_history", span = { GridItemSpan(maxLineSpan) }) {
                        MuseTextAction(text = stringResource(R.string.media_more_tasks), onClick = actions.moreHistory)
                    }
                }
            }
            if (state.loading) {
                item(key = "loading", span = { GridItemSpan(maxLineSpan) }) { MuseSpinner() }
            } else if (filteredAssets.isEmpty()) {
                if (state.lookup == null && activeTasks.isEmpty() && failedTasks.isEmpty() && state.completedTasks.isEmpty()) {
                    item(key = "gallery_empty", span = { GridItemSpan(maxLineSpan) }) {
                        if (state.taskQueue == true) {
                            MuseEmptyState(icon = MuseIcons.history, title = stringResource(R.string.ui106_media_queue_empty))
                        } else when (filter) {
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
                if (state.taskQueue != false || state.lookup != null) item(key = "gallery_completed", span = { GridItemSpan(maxLineSpan) }) {
                    Ui106MediaSectionHeading(stringResource(R.string.media_studio_completed_works))
                }
                assetsByDate.forEach { (day, assets) ->
                    val newest = assets.firstOrNull()
                    if (day.isNotBlank() && newest != null) {
                        item(key = "works-day:$day", span = { GridItemSpan(maxLineSpan) }) {
                            val formatter = android.text.format.DateFormat.getDateFormat(LocalContext.current)
                            Ui106MediaSectionHeading(formatter.format(Date(newest.createdAt)))
                        }
                    }
                    items(assets, key = { it.id }) { asset ->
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
                if (state.moreWorks) {
                    item(key = "more_works", span = { GridItemSpan(maxLineSpan) }) {
                        MuseTextAction(text = stringResource(R.string.media_more_works), onClick = actions.moreWorks)
                    }
                }
            }
        }
    }
}
