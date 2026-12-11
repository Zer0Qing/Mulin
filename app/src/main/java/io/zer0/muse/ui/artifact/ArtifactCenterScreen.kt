package io.zer0.muse.ui.artifact

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.artifact.ArtifactRepository
import io.zer0.muse.data.artifact.WORKSPACE_FILE_ARTIFACT_TYPE
import io.zer0.muse.data.artifact.artifactLibrarySearchPattern
import io.zer0.muse.data.media.MediaAssetStorage
import io.zer0.muse.data.media.MediaGenAssetEntity
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationManager
import io.zer0.muse.data.media.previewRemoteUrl
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseFormDialog
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.WindowWidthClass
import io.zer0.muse.ui.common.media.rememberWindowWidthClass
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.media.CreationImageViewer
import io.zer0.muse.ui.media.CreationImageHeaderActions
import io.zer0.muse.ui.media.CreationVideoPreview
import io.zer0.muse.ui.media.MediaAssetDeleteDialog
import io.zer0.muse.ui.media.MediaImagePreview
import io.zer0.muse.ui.media.localMediaAvailable
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import org.koin.compose.koinInject
import java.io.File

/** 产物库顶部筛选枚举。 */
enum class LibraryFilter {
    ALL,
    WEB,
    CHART,
    CODE,
    DOC,
    MEDIA,
}

/** 产物库统一条目（融合 `artifacts` 表产物与只读桥接的创作工坊媒体作品）。 */
sealed interface LibraryItem {
    val key: String
    val createdAt: Long

    data class Artifact(
        val entity: ArtifactEntity,
        val sessionTitle: String?,
    ) : LibraryItem {
        override val key: String get() = "art:${entity.id}"
        override val createdAt: Long get() = entity.createdAt
    }

    data class Media(
        val asset: MediaGenAssetEntity,
    ) : LibraryItem {
        override val key: String get() = "media:${asset.id}"
        override val createdAt: Long get() = asset.createdAt
    }
}

/** 纯函数过滤与时间倒序归并（供 UI 与单测共用）。 */
internal fun filterAndMergeLibraryItems(
    artifacts: List<ArtifactEntity>,
    mediaAssets: List<MediaGenAssetEntity>,
    sessionTitlesById: Map<String, String>,
    filter: LibraryFilter,
    query: String,
): List<LibraryItem> {
    val q = query.trim()

    val artifactItems = artifacts
        .asSequence()
        .filter { matchesArtifactFilter(it, filter) }
        .map { entity ->
            val sessionTitle = sessionTitlesById[entity.sessionId]?.takeIf { it.isNotBlank() }
            LibraryItem.Artifact(entity = entity, sessionTitle = sessionTitle)
        }
        .filter { item ->
            q.isBlank() ||
                item.entity.title.contains(q, ignoreCase = true) ||
                item.entity.content.contains(q, ignoreCase = true) ||
                item.entity.type.contains(q, ignoreCase = true) ||
                item.entity.language?.contains(q, ignoreCase = true) == true ||
                item.sessionTitle?.contains(q, ignoreCase = true) == true
        }

    val mediaItems = if (filter == LibraryFilter.ALL || filter == LibraryFilter.MEDIA) {
        mediaAssets
            .asSequence()
            .filter { asset ->
                q.isBlank() ||
                    asset.prompt.contains(q, ignoreCase = true) ||
                    asset.modelId.contains(q, ignoreCase = true)
            }
            .map { LibraryItem.Media(it) }
    } else {
        emptySequence()
    }

    return (artifactItems + mediaItems)
        .sortedByDescending { it.createdAt }
        .toList()
}

private fun matchesArtifactFilter(entity: ArtifactEntity, filter: LibraryFilter): Boolean {
    if (filter == LibraryFilter.ALL) return true
    val mode = artifactRenderMode(entity.type, entity.language)
    val richLang = richPreviewLanguage(entity.type, entity.language)
    return when (filter) {
        LibraryFilter.ALL -> true
        LibraryFilter.WEB -> mode == ArtifactRenderMode.RichWeb && (richLang == "html" || richLang == "svg")
        LibraryFilter.CHART -> mode == ArtifactRenderMode.RichWeb && (richLang == "chart" || richLang == "mermaid")
        LibraryFilter.CODE -> mode == ArtifactRenderMode.Code
        LibraryFilter.DOC -> mode == ArtifactRenderMode.Markdown || mode == ArtifactRenderMode.PlainText
        LibraryFilter.MEDIA -> mode == ArtifactRenderMode.Image
    }
}

/**
 * 产物库（原产物中心）—— 方案 A 全站 AI 产出聚合入口：
 *  - 融合对话产物（网页/图表/代码/文档/图片）与创作工坊媒体作品；
 *  - 支持关键词搜索、六类筛选条、来源会话署名与一键跳回原对话、重命名与确认删除；
 *  - 手机单列全宽信息卡 / 平板双列自适应网格。
 */
@Suppress("LongMethod", "CyclomaticComplexMethod")
internal sealed interface ArtifactLibraryState {
    data object Loading : ArtifactLibraryState
    data object Empty : ArtifactLibraryState
    data object NoMatch : ArtifactLibraryState
    data class Content(val items: List<LibraryItem>, val hasMore: Boolean) : ArtifactLibraryState
    data object Error : ArtifactLibraryState
}

internal fun artifactLibraryState(items: List<LibraryItem>, hasMore: Boolean, libraryExists: Boolean): ArtifactLibraryState = when {
    items.isNotEmpty() -> ArtifactLibraryState.Content(items, hasMore)
    libraryExists -> ArtifactLibraryState.NoMatch
    else -> ArtifactLibraryState.Empty
}

internal sealed interface OpenArtifactState {
    data object Loading : OpenArtifactState
    data object Closed : OpenArtifactState
    data class Ready(val artifact: ArtifactEntity) : OpenArtifactState
    data object Missing : OpenArtifactState
    data object Failed : OpenArtifactState
}

internal fun restoreOpenedArtifact(
    id: String?,
    loadById: suspend (String) -> ArtifactEntity?,
): Flow<OpenArtifactState> = flow {
    emit(
        if (id == null) OpenArtifactState.Closed
        else loadById(id)?.let { OpenArtifactState.Ready(it) } ?: OpenArtifactState.Missing,
    )
}

@Composable
fun ArtifactCenterScreen(
    onBack: () -> Unit,
    onOpenSession: (String) -> Unit = {},
    onOpenMediaStudio: () -> Unit = {},
    repository: ArtifactRepository = koinInject(),
    mediaManager: MediaGenerationManager = koinInject(),
    mediaStorage: MediaAssetStorage = koinInject(),
    onOpenArtifactSource: ((String, String) -> Unit)? = null,
    onUseChecklistDraft: (suspend (String) -> Boolean)? = null,
) {
    val localizedResources = LocalResources.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val widthClass = rememberWindowWidthClass()

    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedFilter by rememberSaveable { mutableStateOf(LibraryFilter.ALL) }
    var openedArtifactId by rememberSaveable { mutableStateOf<String?>(null) }
    var openRetry by remember { mutableIntStateOf(0) }
    val openState = key(openedArtifactId, openRetry) {
        val opening = remember(repository, openedArtifactId) {
            restoreOpenedArtifact(openedArtifactId, repository::getById).catch { failure ->
                Logger.w("ArtifactCenter", "Could not open the selected artifact", failure)
                emit(OpenArtifactState.Failed)
            }
        }
        opening.collectAsStateWithLifecycle(initialValue = OpenArtifactState.Loading).value
    }
    val openedArtifact = (openState as? OpenArtifactState.Ready)?.artifact
    var renameTarget by remember { mutableStateOf<ArtifactEntity?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var deleteArtifactTarget by remember { mutableStateOf<ArtifactEntity?>(null) }
    var deleteMediaTarget by remember { mutableStateOf<MediaGenAssetEntity?>(null) }
    var previewMediaImage by remember { mutableStateOf<MediaImagePreview?>(null) }
    var playingMediaVideo by remember { mutableStateOf<MediaGenAssetEntity?>(null) }
    var pageSize by rememberSaveable { mutableIntStateOf(60) }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()

    var committedQuery by remember { mutableStateOf(searchQuery.trim()) }
    LaunchedEffect(searchQuery) {
        kotlinx.coroutines.delay(180)
        committedQuery = searchQuery.trim()
    }
    val normalizedQuery = remember(committedQuery) { artifactLibrarySearchPattern(committedQuery) }
    var libraryRetry by remember { mutableIntStateOf(0) }
    val libraryState = key(normalizedQuery, selectedFilter, libraryRetry) {
        val libraryFlow = remember(repository, mediaManager, pageSize) {
            val artifacts = repository.observeLibraryPage(normalizedQuery, selectedFilter.name, pageSize + 1)
            val media = if (selectedFilter == LibraryFilter.ALL || selectedFilter == LibraryFilter.MEDIA) {
                mediaManager.observeAssetsPage(normalizedQuery, pageSize + 1)
            } else {
                flowOf(emptyList())
            }
            val libraryExists = combine(repository.observeLibraryHasItems(), mediaManager.observeAssetsPage("", 1)) { exists, mediaPage ->
                exists || mediaPage.isNotEmpty()
            }
            combine(artifacts, media, libraryExists) { artifactPage, mediaPage, exists ->
                val merged = artifactPage.map { row ->
                    LibraryItem.Artifact(row.artifact, row.sourceSessionTitle?.takeIf(String::isNotBlank))
                } + mediaPage.map { LibraryItem.Media(it) }
                artifactLibraryState(merged.sortedByDescending { it.createdAt }.take(pageSize), merged.size > pageSize, exists)
            }.flowOn(kotlinx.coroutines.Dispatchers.Default).catch { failure ->
                Logger.w("ArtifactCenter", "Could not load the artifact library", failure)
                emit(ArtifactLibraryState.Error)
            }
        }
        libraryFlow.collectAsStateWithLifecycle(initialValue = ArtifactLibraryState.Loading).value
    }
    val page = libraryState as? ArtifactLibraryState.Content
    val items = page?.items.orEmpty()
    val hasMore = page?.hasMore == true
    val libraryMedia = remember(items) { items.filterIsInstance<LibraryItem.Media>().map { it.asset } }
    val showFilters = page != null || libraryState == ArtifactLibraryState.NoMatch ||
        selectedFilter != LibraryFilter.ALL || searchQuery.isNotBlank()

    LaunchedEffect(committedQuery, selectedFilter) {
        pageSize = 60
        listState.requestScrollToItem(0)
        gridState.requestScrollToItem(0)
    }
    LaunchedEffect(widthClass, items.lastOrNull()?.key, hasMore) {
        if (!hasMore) return@LaunchedEffect
        snapshotFlow {
            if (widthClass == WindowWidthClass.Expanded) {
                gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
            } else {
                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
            }
        }.distinctUntilChanged().first { index -> index != null && index >= items.lastIndex - 4 }
        pageSize += 60
    }

    MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.artifact_center_title),
                onBack = onBack,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .navigationBarsPadding(),
        ) {
            if (showFilters) {
                MuseSearchField(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = stringResource(R.string.artifact_center_search_placeholder),
                    modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                )
                LibraryFilterRow(
                    selected = selectedFilter,
                    onSelect = { selectedFilter = it },
                )
            }

            if (page == null) {
                Box(
                    modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = MusePaddings.screen),
                    contentAlignment = Alignment.Center,
                ) {
                    when (libraryState) {
                        ArtifactLibraryState.Loading -> MuseLoadingState()
                        ArtifactLibraryState.Empty -> MuseEmptyState(
                            icon = MuseIcons.fileText,
                            title = stringResource(R.string.artifact_center_empty),
                            subtitle = stringResource(R.string.artifact_center_empty_hint),
                        )
                        ArtifactLibraryState.NoMatch -> MuseEmptyState(
                            icon = MuseIcons.search,
                            title = stringResource(R.string.artifact_center_filter_empty),
                        )
                        ArtifactLibraryState.Error -> MuseErrorStateBox(
                            message = stringResource(R.string.artifact_center_load_failed),
                            onRetry = { libraryRetry += 1 },
                        )
                        is ArtifactLibraryState.Content -> Unit
                    }
                }
            } else if (widthClass == WindowWidthClass.Expanded) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    state = gridState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = MusePaddings.screen,
                        end = MusePaddings.screen,
                        top = MuseSpacing.sm,
                        bottom = MuseSpacing.xxl,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    items(items, key = { it.key }) { item ->
                        LibraryItemRow(
                            item = item,
                            onOpenArtifact = { openedArtifactId = it.id },
                            onOpenSession = onOpenSession,
                            onRequestRename = { target ->
                                renameDraft = target.title
                                renameTarget = target
                            },
                            onRequestDeleteArtifact = { deleteArtifactTarget = it },
                            onOpenMediaImage = { previewMediaImage = MediaImagePreview(it, libraryMedia) },
                            onOpenMediaVideo = { playingMediaVideo = it },
                            onToggleMediaFavorite = { asset -> scope.launch { mediaManager.toggleFavorite(asset.id) } },
                            onRequestDeleteMedia = { deleteMediaTarget = it },
                        )
                    }
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = MusePaddings.screen,
                        end = MusePaddings.screen,
                        top = MuseSpacing.sm,
                        bottom = MuseSpacing.xxl,
                    ),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    items(items, key = { it.key }) { item ->
                        LibraryItemRow(
                            item = item,
                            onOpenArtifact = { openedArtifactId = it.id },
                            onOpenSession = onOpenSession,
                            onRequestRename = { target ->
                                renameDraft = target.title
                                renameTarget = target
                            },
                            onRequestDeleteArtifact = { deleteArtifactTarget = it },
                            onOpenMediaImage = { previewMediaImage = MediaImagePreview(it, libraryMedia) },
                            onOpenMediaVideo = { playingMediaVideo = it },
                            onToggleMediaFavorite = { asset -> scope.launch { mediaManager.toggleFavorite(asset.id) } },
                            onRequestDeleteMedia = { deleteMediaTarget = it },
                        )
                    }
                }
            }
        }
    }

    if (openedArtifactId != null && (openState == OpenArtifactState.Missing || openState == OpenArtifactState.Failed)) {
        val canRetry = openState == OpenArtifactState.Failed
        MuseDialog(
            title = stringResource(R.string.artifact_center_open_failed),
            onDismissRequest = { openedArtifactId = null },
            content = { Text(stringResource(if (canRetry) R.string.common_load_failed else R.string.artifact_center_missing)) },
            confirmText = stringResource(if (canRetry) R.string.common_retry else R.string.common_close),
            onConfirm = { if (canRetry) openRetry += 1 else openedArtifactId = null },
        )
    }

    ArtifactOpenHost(
        artifact = openedArtifact,
        onDismiss = { openedArtifactId = null },
        onOpenArtifactSource = onOpenArtifactSource,
        onUseChecklistDraft = onUseChecklistDraft,
        checklistDraftLabel = R.string.artifact_checklist_use_in_new_chat,
        onOpenSession = onOpenSession,
        onDelete = openedArtifact?.let { target ->
            {
                openedArtifactId = null
                deleteArtifactTarget = target
            }
        },
        onRename = openedArtifact?.let { target ->
            {
                openedArtifactId = null
                renameDraft = target.title
                renameTarget = target
            }
        },
    )

    previewMediaImage?.let { preview ->
        val imagesList = remember(preview, libraryMedia) { preview.currentImages(libraryMedia) }
        val startIndex = imagesList.indexOfFirst { it.id == preview.initialId }
        if (startIndex < 0) {
            LaunchedEffect(preview) { previewMediaImage = null }
            return@let
        }
        CreationImageViewer(
            assets = imagesList,
            initialIndex = startIndex,
            storage = mediaStorage,
            scope = scope,
            onDismiss = { previewMediaImage = null },
            headerExtra = { current, enabled ->
                CreationImageHeaderActions(
                    favorite = current.favorite,
                    enabled = enabled,
                    onToggleFavorite = { scope.launch { mediaManager.toggleFavorite(current.id) } },
                    onDelete = { deleteMediaTarget = current },
                )
            },
            bottomContent = { asset, _, enabled ->
                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                    shape = MuseShapes.largeCard,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(MuseSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Text(
                            text = asset.prompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                            MuseChip(
                                selected = false,
                                enabled = enabled,
                                onClick = {
                                    clipboard.setText(AnnotatedString(asset.prompt))
                                    MuseToast.show(localizedResources.getString(R.string.media_studio_prompt_copied))
                                },
                                label = stringResource(R.string.media_studio_copy_prompt),
                            )
                            MuseChip(
                                selected = false,
                                enabled = enabled,
                                onClick = {
                                    previewMediaImage = null
                                    onOpenMediaStudio()
                                },
                                label = stringResource(R.string.artifact_open_media_studio),
                            )
                        }
                    }
                }
            },
        )
    }

    playingMediaVideo?.let { asset ->
        val assetFlow = remember(asset.id) { mediaManager.observeAsset(asset.id) }
        val updatedAsset by assetFlow.collectAsStateWithLifecycle(initialValue = asset)
        val live = updatedAsset ?: asset
        CreationVideoPreview(
            asset = live,
            onDismiss = { playingMediaVideo = null },
            storage = mediaStorage,
            onToggleFavorite = { scope.launch { mediaManager.toggleFavorite(live.id) } },
            onDelete = { deleteMediaTarget = live },
        )
    }

    renameTarget?.let { target ->
        var saving by remember(target.id) { mutableStateOf(false) }
        var failure by remember(target.id) { mutableStateOf<Int?>(null) }
        val dismiss = { if (!saving) renameTarget = null }
        val name = renameDraft.trim()
        MuseFormDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.artifact_rename),
            confirmText = stringResource(R.string.common_save),
            confirmEnabled = !saving && name.isNotEmpty() && name != target.title,
            onConfirm = {
                if (saving || name.isEmpty() || name == target.title) return@MuseFormDialog
                saving = true
                failure = null
                scope.launch {
                    try {
                        resultOf { repository.rename(target.id, name) }.onSuccess { changed ->
                            if (changed) {
                                renameTarget = null
                                MuseToast.show(localizedResources.getString(R.string.artifact_renamed))
                            } else {
                                failure = R.string.artifact_entry_missing
                            }
                        }.onError { _, error ->
                            Logger.w("ArtifactCenter", "无法保存产物名称", error)
                            failure = R.string.common_save_failed
                        }
                    } finally {
                        saving = false
                    }
                }
            },
            dismissText = if (saving) null else stringResource(R.string.common_cancel),
            onDismiss = dismiss,
        ) {
            MuseTextField(
                value = renameDraft,
                onValueChange = {
                    renameDraft = it
                    failure = null
                },
                enabled = !saving,
                placeholder = { Text(stringResource(R.string.artifact_rename_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (saving) MuseSpinner()
            failure?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        }
    }

    deleteArtifactTarget?.let { target ->
        var deleting by remember(target.id) { mutableStateOf(false) }
        var failure by remember(target.id) { mutableStateOf<Int?>(null) }
        ConfirmDeleteDialog(
            title = stringResource(R.string.common_delete),
            itemName = target.title.ifBlank { stringResource(R.string.artifact_untitled) },
            consequence = if (target.type == WORKSPACE_FILE_ARTIFACT_TYPE) {
                stringResource(R.string.artifact_remove_file_reference)
            } else {
                null
            },
            deleting = deleting,
            errorMessage = failure?.let { stringResource(it) },
            onConfirm = {
                if (deleting) return@ConfirmDeleteDialog
                deleting = true
                failure = null
                scope.launch {
                    try {
                        resultOf { repository.delete(target.id) }.onSuccess { deleted ->
                            if (deleted) {
                                deleteArtifactTarget = null
                                MuseToast.show(localizedResources.getString(R.string.artifact_deleted))
                            } else {
                                failure = R.string.artifact_entry_missing
                            }
                        }.onError { _, error ->
                            Logger.w("ArtifactCenter", "无法删除产物", error)
                            failure = R.string.artifact_delete_failed
                        }
                    } finally {
                        deleting = false
                    }
                }
            },
            onDismiss = { deleteArtifactTarget = null },
        )
    }

    deleteMediaTarget?.let { target ->
        MediaAssetDeleteDialog(
            asset = target,
            manager = mediaManager,
            onRemoved = {
                previewMediaImage = null
                playingMediaVideo = null
            },
            onDismiss = { deleteMediaTarget = null },
        )
    }
}

@Composable
private fun LibraryFilterRow(selected: LibraryFilter, onSelect: (LibraryFilter) -> Unit) {
    val filters = listOf(
        LibraryFilter.ALL to R.string.artifact_filter_all,
        LibraryFilter.WEB to R.string.artifact_filter_web,
        LibraryFilter.CHART to R.string.artifact_filter_chart,
        LibraryFilter.CODE to R.string.artifact_filter_code,
        LibraryFilter.DOC to R.string.artifact_filter_doc,
        LibraryFilter.MEDIA to R.string.artifact_filter_media,
    )
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        items(filters, key = { it.first.name }) { (filter, labelRes) ->
            MuseChip(
                selected = selected == filter,
                onClick = { onSelect(filter) },
                label = stringResource(labelRes),
            )
        }
    }
}

@Composable
private fun LibraryItemRow(
    item: LibraryItem,
    onOpenArtifact: (ArtifactEntity) -> Unit,
    onOpenSession: (String) -> Unit,
    onRequestRename: (ArtifactEntity) -> Unit,
    onRequestDeleteArtifact: (ArtifactEntity) -> Unit,
    onOpenMediaImage: (MediaGenAssetEntity) -> Unit,
    onOpenMediaVideo: (MediaGenAssetEntity) -> Unit,
    onToggleMediaFavorite: (MediaGenAssetEntity) -> Unit,
    onRequestDeleteMedia: (MediaGenAssetEntity) -> Unit,
) {
    when (item) {
        is LibraryItem.Artifact -> {
            var menuExpanded by remember { mutableStateOf(false) }
            val entity = item.entity
            val timeStr = remember(entity.createdAt) {
                android.text.format.DateUtils.getRelativeTimeSpanString(entity.createdAt).toString()
            }
            val metaExtra = listOfNotNull(item.sessionTitle, timeStr).joinToString(" · ")
            ArtifactCard(
                artifact = entity,
                onClick = { onOpenArtifact(entity) },
                metaExtra = metaExtra,
                trailingAction = {
                    Box {
                        MuseTactileButton(
                            icon = MuseIcons.moreVertical,
                            onClick = { menuExpanded = true },
                            contentDescription = stringResource(R.string.settings_mcp_more),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            compact = true,
                        )
                        MuseAnchoredMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            alignEnd = true,
                        ) {
                            if (entity.sessionId.isNotBlank()) {
                                MuseListItem(
                                    onClick = {
                                        menuExpanded = false
                                        onOpenSession(entity.sessionId)
                                    },
                                    leadingContent = {
                                        Icon(
                                            imageVector = MuseIcons.messages,
                                            contentDescription = null,
                                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                                        )
                                    },
                                    headlineContent = { Text(stringResource(R.string.artifact_jump_to_chat)) },
                                )
                            }
                            MuseListItem(
                                onClick = {
                                    menuExpanded = false
                                    onRequestRename(entity)
                                },
                                leadingContent = {
                                    Icon(
                                        imageVector = MuseIcons.edit,
                                        contentDescription = null,
                                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                                    )
                                },
                                headlineContent = { Text(stringResource(R.string.artifact_rename)) },
                            )
                            MuseListItem(
                                onClick = {
                                    menuExpanded = false
                                    onRequestDeleteArtifact(entity)
                                },
                                leadingContent = {
                                    Icon(
                                        imageVector = MuseIcons.trash,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                                    )
                                },
                                headlineContent = {
                                    Text(
                                        text = stringResource(R.string.common_delete),
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                },
                            )
                        }
                    }
                },
            )
        }

        is LibraryItem.Media -> {
            val asset = item.asset
            val isVideo = asset.kind == MediaGenTaskEntity.KIND_VIDEO
            val thumbPath = if (isVideo) asset.thumbnailPath else asset.localPath
            val localAvailable = localMediaAvailable(asset.localPath)
            val thumbnailAvailable = if (isVideo) localMediaAvailable(thumbPath.orEmpty()) else localAvailable
            val canDownload = remember(asset.remoteUrl) { asset.previewRemoteUrl() != null }
            val canOpen = localAvailable == true || canDownload
            val timeStr = remember(asset.createdAt) {
                android.text.format.DateUtils.getRelativeTimeSpanString(asset.createdAt).toString()
            }
            MuseSurface(
                onClick = if (canOpen) {
                    { if (isVideo) onOpenMediaVideo(asset) else onOpenMediaImage(asset) }
                } else null,
                shape = MuseShapes.largeCard,
                color = MaterialTheme.colorScheme.surface,
                border = androidx.compose.foundation.BorderStroke(
                    MuseBorderWidth.hairline,
                    MaterialTheme.colorScheme.outlineVariant,
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        Icon(
                            imageVector = if (isVideo) MuseIcons.video else MuseIcons.image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                        Text(
                            text = asset.prompt.ifBlank { asset.modelId },
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = stringResource(if (isVideo) R.string.artifact_type_video else R.string.artifact_type_image),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MuseTactileButton(
                            icon = MuseIcons.star,
                            onClick = { onToggleMediaFavorite(asset) },
                            contentDescription = stringResource(R.string.media_studio_favorite_cd),
                            tint = if (asset.favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                            compact = true,
                        )
                        MuseTactileButton(
                            icon = MuseIcons.trash,
                            onClick = { onRequestDeleteMedia(asset) },
                            contentDescription = stringResource(R.string.media_studio_delete_asset_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            compact = true,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(MuseShapes.small)
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!thumbPath.isNullOrBlank() && thumbnailAvailable == true) {
                            AsyncImage(
                                model = File(thumbPath),
                                contentDescription = asset.prompt,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            Icon(
                                imageVector = if (isVideo) MuseIcons.video else MuseIcons.image,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconLarge),
                            )
                        }
                        if (isVideo && canOpen) {
                            Box(
                                modifier = Modifier
                                    .size(MuseIconSizes.touchTarget)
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
                    }
                    if (localAvailable == false) {
                        Text(
                            text = stringResource(
                                if (canDownload) R.string.media_studio_preview_remote_available else R.string.media_local_file_unavailable,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (canDownload) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.artifact_from_media_studio) + " · " + asset.modelId,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = timeStr,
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
}
