@file:Suppress("FunctionNaming", "CyclomaticComplexMethod")

package io.zer0.muse.ui.screen

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotGoalPlanDraft
import io.zer0.muse.data.session.FavoriteSourceLookup
import io.zer0.muse.data.session.FavoriteSourceOpenResult
import io.zer0.muse.data.session.MessageFavoriteChange
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.artifact.ArtifactRenderMode
import io.zer0.muse.ui.artifact.FullScreenDocumentReader
import io.zer0.muse.ui.artifact.ReaderExtraAction
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.FavoriteTagFilter
import io.zer0.muse.ui.chat.copyChatText
import io.zer0.muse.ui.chat.sentUserBubbles
import io.zer0.muse.ui.chat.messageCopyText
import io.zer0.muse.ui.chat.rememberChatMessageLocationCue
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseFormDialog
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.media.FullScreenMediaViewer
import io.zer0.muse.ui.common.media.chatImageModels
import io.zer0.muse.ui.common.media.localChatImageSupplements
import io.zer0.muse.ui.common.media.mergedChatImageModels
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.markdown.MarkdownPreviewTruncation
import io.zer0.muse.ui.agentbot.localizedSnapshotText
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Phase 8.3: 跨会话收藏夹页。
 *
 * - 数据源: [ChatViewModel.state.favoriteMessages](observeAllFavorites 聚合的全部收藏消息)
 * - 列表项: 角色 + 模型 + 时间戳 + 内容预览(结构感知截断)+ 取消收藏按钮
 * - 内容渲染: 直接用 [MarkdownText](支持代码块/链接点击/列表等),保证与聊天页一致
 * - 列表读取数据库确认后的收藏状态。
 *
 * 设计: warm-paper 卡片样式(圆角 12dp,surfaceVariant 背景),与 SettingsScreen 卡片一致。
 *
 * §11 收敛后只有**一套**分组:用户自定义 tag(favoriteTag 列)。
 * 预设分类对话框已移除(预设 chip 行在 U-20 被砍后,预设值只剩内部 token 裸奔在 UI)。
 * 存量 `__group_*__` 值读取时映射成本地化文案(见 [favoriteTagLabel]),不单独建迁移。
 */
@Composable
fun FavoritesScreen(
    onBack: () -> Unit,
    viewModel: ChatViewModel = koinInject(),
    onSourceOpened: (() -> Unit)? = null,
    initialFavoriteId: String? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val dateFormat = remember { SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, Locale.getDefault()) }
    val focusManager = LocalFocusManager.current
    val restoreRevision by io.zer0.common.ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()

    var tagEditTarget by remember(restoreRevision) { mutableStateOf<UIMessage?>(null) }
    var fullTextTargetId by rememberSaveable(initialFavoriteId, restoreRevision) { mutableStateOf(initialFavoriteId) }
    val favoritesList = rememberLazyListState()
    var favoriteReaderOrigin by remember { mutableStateOf<kotlin.uuid.Uuid?>(null) }
    var returnedFavorite by remember { mutableStateOf<kotlin.uuid.Uuid?>(null) }
    var originIndex by remember(restoreRevision) { mutableStateOf<Int?>(null) }
    var adjacentFocus by remember(restoreRevision) { mutableStateOf<kotlin.uuid.Uuid?>(null) }
    var focusPending by remember(restoreRevision) { mutableStateOf(false) }
    var skipFocusId by remember(restoreRevision) { mutableStateOf<kotlin.uuid.Uuid?>(null) }
    fun focusNeighbour(excluding: kotlin.uuid.Uuid? = null) {
        skipFocusId = excluding
        focusPending = true
    }
    val returnCueDuration = MuseMotion.duration(MuseAnimation.NORMAL_MS) +
        MuseMotion.duration(MuseAnimation.FAST_MS) + MuseAnimation.FAST_NORMAL_MS
    LaunchedEffect(returnedFavorite, returnCueDuration) {
        if (returnedFavorite != null) {
            delay(returnCueDuration.toLong())
            returnedFavorite = null
        }
    }
    var unavailableTarget by rememberSaveable(initialFavoriteId) { mutableStateOf(false) }
    val currentFavorite = remember(state.favoriteMessages, state.favoriteStorageIds, fullTextTargetId) {
        fullTextTargetId?.let { targetId ->
            state.favoriteMessages.firstOrNull {
                val id = it.id.toString()
                id == targetId || state.favoriteStorageIds[id]?.messageId == targetId
            }
        }
    }
    // 回源重查期间收藏观察流可能先移除这一行。只保留本次打开的正文，不跨关闭或恢复复用。
    var attemptedSource by remember(fullTextTargetId, restoreRevision) { mutableStateOf<UIMessage?>(null) }
    val readerMessage = currentFavorite ?: attemptedSource
    LaunchedEffect(fullTextTargetId, readerMessage, state.isFavoritesLoading, state.favoritesError) {
        if (fullTextTargetId != null && readerMessage == null && !state.isFavoritesLoading && state.favoritesError == null) {
            fullTextTargetId = null
            favoriteReaderOrigin = null
            unavailableTarget = true
        }
    }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var sourceFilter by rememberSaveable { mutableStateOf(0) }
    var sourceRetry by remember { mutableStateOf(0) }
    val storageIds = state.favoriteStorageIds
    val sourceIds = remember(state.favoriteMessages, storageIds) {
        state.favoriteMessages.map { storageIds[it.id.toString()]?.messageId ?: it.id.toString() }
    }
    val sources = if (sourceFilter != 0 && sourceIds.isNotEmpty()) {
        key(sourceIds, sourceRetry) { rememberUi106FindFavoriteSources(sourceIds, sourceRetry) }
    } else {
        Ui106FindFavoriteSources(loading = false)
    }

    var selectionMode by remember(restoreRevision) { mutableStateOf(false) }
    var selectedIds by remember(restoreRevision) { mutableStateOf(setOf<kotlin.uuid.Uuid>()) }
    var batchGroupTarget by remember(restoreRevision) { mutableStateOf<Set<kotlin.uuid.Uuid>?>(null) }
    var batchRemoveTarget by remember(restoreRevision) { mutableStateOf<Set<kotlin.uuid.Uuid>?>(null) }
    val exitSelection = {
        selectionMode = false
        selectedIds = emptySet()
    }
    BackHandler(enabled = selectionMode) { exitSelection() }

    val visibleTagNames = state.favoriteTags.associateWith { favoriteTagLabel(it) }
    val visibleFavorites = remember(state.favoriteMessages, state.favoriteTagFilter, searchQuery, visibleTagNames, sourceFilter, sources, storageIds) {
        val byTag = state.favoriteMessages.filter { message ->
            val rawId = storageIds[message.id.toString()]?.messageId ?: message.id.toString()
            val matchesSource = sourceFilter == 0 || sources.byId[rawId] == (sourceFilter == 2)
            matchesSource && state.favoriteTagFilter.matches(message.favoriteTag)
        }
        val q = searchQuery.trim()
        if (q.isBlank()) {
            byTag
        } else {
            byTag.filter { msg ->
                InternalMarkupSanitizer.displayContent(msg.content).contains(q, ignoreCase = true) ||
                    visibleTagNames[msg.favoriteTag]?.contains(q, ignoreCase = true) == true ||
                    msg.modelId?.contains(q, ignoreCase = true) == true
            }
        }
    }

    val visibleIds = remember(visibleFavorites) { visibleFavorites.mapTo(HashSet()) { it.id } }
    LaunchedEffect(focusPending, visibleIds, fullTextTargetId, unavailableTarget) {
        if (focusPending && fullTextTargetId == null && !unavailableTarget) {
            withFrameNanos { }
            val index = originIndex
            if (index != null) {
                adjacentFocus = favoritesList.layoutInfo.visibleItemsInfo
                    .filter { row ->
                        val key = row.key as? kotlin.uuid.Uuid
                        key != null && key != skipFocusId && key in visibleIds
                    }
                    .minByOrNull { kotlin.math.abs(it.index - index) }?.key as? kotlin.uuid.Uuid
            }
            focusPending = false
            originIndex = null
        }
    }
    val selectedVisibleIds = selectedIds intersect visibleIds
    LaunchedEffect(visibleIds) { selectedIds = selectedIds intersect visibleIds }

    var recentCardsOpen by remember { mutableStateOf(false) }
    var trashOpen by remember { mutableStateOf(false) }
    val cardLibrary = remember {
        org.koin.core.context.GlobalContext.getOrNull()?.getOrNull<io.zer0.muse.ui.markdown.CardLibrary>()
    }
    io.zer0.muse.ui.common.surface.MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.favorites_title, state.favoriteMessages.size),
                onBack = if (selectionMode) exitSelection else onBack,
                actions = {
                    if (!selectionMode && cardLibrary != null) {
                        MuseTactileButton(
                            icon = MuseIcons.history,
                            onClick = { recentCardsOpen = true },
                            contentDescription = stringResource(R.string.ui106_workspace_recent_tools),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MuseTactileButton(
                            icon = MuseIcons.trash,
                            onClick = { trashOpen = true },
                            contentDescription = stringResource(R.string.quick_notes_trash),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (!selectionMode) RetainedFavoritesAction(viewModel, dateFormat)
                    if (state.favoriteMessages.isNotEmpty()) {
                        MuseTactileButton(
                            icon = if (selectionMode) MuseIcons.x else MuseIcons.check,
                            onClick = {
                                selectionMode = !selectionMode
                                selectedIds = emptySet()
                            },
                            contentDescription = stringResource(
                                if (selectionMode) R.string.favorites_exit_select else R.string.favorites_select_mode,
                            ),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding).navigationBarsPadding().imePadding()) {
            if (state.favoriteMessages.isNotEmpty()) {
                MuseSearchField(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = stringResource(R.string.favorites_search_placeholder),
                    modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
                )
                MuseDropdown(
                    label = stringResource(R.string.ui106_find_favorite_source),
                    value = sourceFilter.toString(),
                    options = listOf(
                        "0" to stringResource(R.string.common_all),
                        "1" to stringResource(R.string.search_section_messages),
                        "2" to stringResource(R.string.ui106_find_favorite_copies),
                    ),
                    onValueChange = { sourceFilter = it.toInt() },
                    modifier = Modifier.padding(horizontal = MusePaddings.screen),
                )
                val tagCounts = remember(state.favoriteMessages) {
                    state.favoriteMessages.groupBy { it.favoriteTag }.mapValues { it.value.size }
                }
                FavoriteTagFilterRow(
                    allCount = state.favoriteMessages.size,
                    ungroupedCount = tagCounts[null] ?: 0,
                    tags = state.favoriteTags,
                    tagCounts = tagCounts,
                    currentFilter = state.favoriteTagFilter,
                    onFilterChange = { viewModel.setFavoriteTagFilter(it) },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (sources.loading) {
                    MuseSpinner(modifier = Modifier.align(Alignment.Center))
                } else if (sources.failed) {
                    MuseErrorStateBox(
                        message = stringResource(R.string.common_load_failed),
                        onRetry = { sourceRetry++ },
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else FavoritesListArea(
                    state = state,
                    viewModel = viewModel,
                    visibleFavorites = visibleFavorites,
                    listState = favoritesList,
                    returnedFavorite = returnedFavorite,
                    adjacentFocus = adjacentFocus,
                    onFocusHandled = { adjacentFocus = null },
                    searching = searchQuery.isNotBlank() || sourceFilter != 0,
                    dateFormat = dateFormat,
                    staleFavoriteIds = state.staleFavoriteIds,
                    selectionMode = selectionMode,
                    selectedIds = selectedVisibleIds,
                    onToggleSelect = { id -> selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id },
                    onOpenFullText = {
                        focusManager.clearFocus()
                        returnedFavorite = null
                        focusPending = false
                        adjacentFocus = null
                        favoriteReaderOrigin = it.id
                        originIndex = favoritesList.layoutInfo.visibleItemsInfo.firstOrNull { row -> row.key == it.id }?.index
                        fullTextTargetId = it.id.toString()
                    },
                    onEditTag = {
                        focusManager.clearFocus()
                        tagEditTarget = it
                    },
                    onUnfavorite = { id ->
                        focusManager.clearFocus()
                        batchRemoveTarget = setOf(id)
                    },
                )
            }
            if (selectionMode) {
                FavoriteBatchBar(
                    selectedCount = selectedVisibleIds.size,
                    hasVisibleItems = visibleIds.isNotEmpty(),
                    allVisibleSelected = visibleIds.isNotEmpty() && visibleIds == selectedVisibleIds,
                    onSelectAll = { selectedIds = if (selectedVisibleIds == visibleIds) emptySet() else visibleIds },
                    onBatchGroup = { batchGroupTarget = selectedVisibleIds },
                    onBatchUnfavorite = { batchRemoveTarget = selectedVisibleIds },
                )
            }
        }
    }

    // v1.104 U7: 设置分组对话框（§11-1 收敛后唯一的写入口：用户自定义 tag）
    tagEditTarget?.let { msg ->
        FavoriteTagEditDialog(
            currentTag = msg.favoriteTag,
            groups = visibleTagNames,
            onConfirm = { newTag ->
                val applied = viewModel.updateFavorites(setOf(msg.id), MessageFavoriteChange.SetTag(newTag))
                if (applied) tagEditTarget = null
                applied
            },
            onDismiss = { tagEditTarget = null },
        )
    }

    if (!state.isFavoritesLoading && state.favoritesError == null) {
        readerMessage?.let { msg ->
            val removed = currentFavorite == null
            key(msg.id, restoreRevision, state.favoriteStorageIds[msg.id.toString()], removed) {
                FavoriteReader(
                    message = msg,
                    removed = removed,
                    onSourceAttempt = { attemptedSource = msg },
                    dateFormat = dateFormat,
                    viewModel = viewModel,
                    onDismiss = { justRemoved ->
                        fullTextTargetId = null
                        val missing = removed || justRemoved || msg.id !in visibleIds
                        returnedFavorite = favoriteReaderOrigin?.takeIf { origin ->
                            !missing && favoritesList.layoutInfo.visibleItemsInfo.any { it.key == origin }
                        }
                        if (missing || returnedFavorite == null) focusNeighbour(msg.id) else originIndex = null
                        favoriteReaderOrigin = null
                    },
                    onSourceOpened = onSourceOpened,
                )
            }
        }
    }
    if (unavailableTarget) {
        val closeUnavailable = {
            unavailableTarget = false
            focusNeighbour()
        }
        MuseDialog(
            title = stringResource(R.string.ui107_search_favorites),
            onDismissRequest = closeUnavailable,
            dismissText = stringResource(R.string.common_close),
            onDismiss = closeUnavailable,
            content = { Text(stringResource(R.string.ui107_search_source_unavailable)) },
        )
    }

    // 12: 批量分组 —— 对选中的整批写同一个 tag（空输入=移到未分组），复用单条分组对话框。
    batchGroupTarget?.let { ids ->
        FavoriteTagEditDialog(
            currentTag = null,
            groups = visibleTagNames,
            allowClear = true,
            onConfirm = { newTag ->
                val applied = viewModel.updateFavorites(ids, MessageFavoriteChange.SetTag(newTag))
                if (applied) {
                    batchGroupTarget = null
                    selectedIds = selectedIds - ids
                    selectionMode = selectedIds.isNotEmpty()
                }
                applied
            },
            onDismiss = { batchGroupTarget = null },
        )
    }
    batchRemoveTarget?.let { ids ->
        FavoriteBatchRemovalDialog(
            count = ids.size,
            onConfirm = {
                val applied = viewModel.updateFavorites(ids, MessageFavoriteChange.SetFavorite(false))
                if (applied && cardLibrary != null) {
                    state.favoriteMessages.filter { it.id in ids }.forEach { msg ->
                        val card = io.zer0.muse.ui.markdown.favoriteCardContent(msg.content) ?: return@forEach
                        cardLibrary.moveToTrash(
                            cardId = msg.id.toString(),
                            sourceId = msg.id.toString(),
                            language = card.language,
                            content = card.content,
                            title = "",
                        )
                    }
                }
                if (applied) {
                    batchRemoveTarget = null
                    selectedIds = selectedIds - ids
                }
                applied
            },
            onDismiss = { batchRemoveTarget = null },
        )
    }
    if (recentCardsOpen && cardLibrary != null) {
        RecentCardsDialog(cardLibrary, onDismiss = { recentCardsOpen = false })
    }
    if (trashOpen && cardLibrary != null) {
        CardTrashDialog(cardLibrary, onDismiss = { trashOpen = false })
    }
}

/**
 * 收藏星标的选中态视觉（§11-8）。
 *
 * MuseIcons 里收藏只有一枚实心 `star`，没有 `starOutline`，而本项目不允许为了这个
 * 状态新增图标资源。所以选中/未选中靠三档既有能力区分，不靠换图标：
 *  1. 图标 tint：已收藏 = primary（主题强调色），未收藏 = outline（中性色）
 *  2. 带底色的按钮可用实心圆底表达选中。
 *  3. 直接画 Icon 的地方（朋友圈筛选）额外降 alpha 到 [FAVORITE_STAR_IDLE_ALPHA]
 * 三档叠加后深浅主题下都能一眼看出开/关，且不用新画一枚描边星。
 *
 * 原先四处写的是 `if (x) MuseIcons.star else MuseIcons.star`，两个分支取同一枚图标，
 * 等于状态位没参与渲染，只靠文案和容器色碰巧区分。
 */
internal const val FAVORITE_STAR_IDLE_ALPHA = 0.45f

/** 收藏星标颜色：选中 = 主题强调色，未选中 = 中性 outline。 */
@Composable
internal fun favoriteStarTint(selected: Boolean): Color = if (selected) {
    MaterialTheme.colorScheme.primary
} else {
    MaterialTheme.colorScheme.outline
}

/** 收藏星标透明度：只给直接画 Icon 的场景用（MuseTactileButton 不透传图标 alpha）。 */

/**
 * 收藏分组的展示文案。
 *
 * §11-1: 历史数据里存过 `__group_inspiration__` 这类内部 token(v2.0 预设分类落库的)。
 * 预设 chip 行在 U-20 被移除后这些串就直接显示在筛选行与卡片上。这里在**读取时**
 * 映射成字符串资源,不做数据迁移:
 *  - 存量值仍能作为筛选键命中(筛选用的是原始值,不是展示文案)
 *  - 用户重新命名一次,新的就是普通自定义 tag
 *  - 不在 migrate 里写中文(迁移跑在非 UI 层,拿不到 locale)
 */
@Composable
internal fun favoriteTagLabel(tag: String): String = when (tag) {
    ChatViewModel.FAVORITE_GROUP_INSPIRATION -> stringResource(R.string.favorites_group_inspiration)
    ChatViewModel.FAVORITE_GROUP_CODE -> stringResource(R.string.favorites_group_code)
    ChatViewModel.FAVORITE_GROUP_LEARNING -> stringResource(R.string.favorites_group_learning)
    ChatViewModel.FAVORITE_GROUP_CUSTOM -> stringResource(R.string.favorites_group_custom)
    else -> tag
}

/** 12: 收藏列表区（loading/error/empty/列表），从主函数抽出控制长度；多选态下点击改勾选。 */
@Suppress("LongParameterList")
@Composable
private fun FavoritesListArea(
    state: ChatUiState,
    viewModel: ChatViewModel,
    visibleFavorites: List<UIMessage>,
    listState: LazyListState,
    returnedFavorite: kotlin.uuid.Uuid?,
    adjacentFocus: kotlin.uuid.Uuid?,
    onFocusHandled: () -> Unit,
    searching: Boolean,
    dateFormat: SimpleDateFormat,
    staleFavoriteIds: Set<kotlin.uuid.Uuid>,
    selectionMode: Boolean,
    selectedIds: Set<kotlin.uuid.Uuid>,
    onToggleSelect: (kotlin.uuid.Uuid) -> Unit,
    onOpenFullText: (UIMessage) -> Unit,
    onEditTag: (UIMessage) -> Unit,
    onUnfavorite: (kotlin.uuid.Uuid) -> Unit,
) {
    if (state.isFavoritesLoading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { MuseSpinner() }
    } else if (state.favoritesError != null) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            MuseErrorStateBox(
                message = state.favoritesError.orEmpty(),
                onRetry = { viewModel.retryLoadFavorites() },
            )
        }
    } else if (state.favoriteMessages.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            MuseEmptyState(
                icon = MuseIcons.star,
                title = stringResource(R.string.favorites_empty_title),
            )
        }
    } else if (visibleFavorites.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            MuseEmptyState(
                icon = MuseIcons.star,
                title = stringResource(if (searching) R.string.search_no_result else R.string.favorites_empty_in_filter),
                subtitle = null,
            )
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("favorites-message-list"),
            state = listState,
            contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.md),
        ) {
            items(visibleFavorites, key = { it.id }) { msg ->
                val returning = msg.id == returnedFavorite
                val focus = remember { FocusRequester() }
                val keyboardNavigation = LocalInputModeManager.current.inputMode == InputMode.Keyboard
                val adjacent = msg.id == adjacentFocus
                LaunchedEffect(returning, adjacent) {
                    if ((returning || adjacent) && keyboardNavigation) {
                        withFrameNanos { }
                        focus.requestFocus()
                    }
                    if (adjacent) onFocusHandled()
                }
                val returnCue = if (returning) rememberChatMessageLocationCue(msg.id.toString()) else Modifier
                Box(modifier = museAnimateItem().then(returnCue)) {
                    FavoriteCard(
                        message = msg,
                        dateFormat = dateFormat,
                        focusModifier = Modifier.focusRequester(focus),
                        isStaleVariant = msg.id in staleFavoriteIds,
                        onUnfavorite = { onUnfavorite(msg.id) },
                        onLongClick = { onEditTag(msg) },
                        onClick = { if (selectionMode) onToggleSelect(msg.id) else onOpenFullText(msg) },
                        onGroupClick = { onEditTag(msg) },
                        selectionMode = selectionMode,
                        selected = msg.id in selectedIds,
                    )
                }
            }
        }
    }
}

/** 12: 多选态批量操作栏。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FavoriteBatchBar(
    selectedCount: Int,
    hasVisibleItems: Boolean,
    allVisibleSelected: Boolean,
    onSelectAll: () -> Unit,
    onBatchGroup: () -> Unit,
    onBatchUnfavorite: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MuseSpacing.lg, vertical = MuseSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        Text(
            text = stringResource(R.string.favorites_selected_count, selectedCount),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            MuseTextAction(
                text = stringResource(if (allVisibleSelected) R.string.favorites_clear_selection else R.string.favorites_select_all),
                onClick = onSelectAll,
                enabled = hasVisibleItems,
            )
            MuseTextAction(
                text = stringResource(R.string.favorites_batch_group),
                onClick = onBatchGroup,
                enabled = selectedCount > 0,
            )
            MuseTextAction(
                text = stringResource(R.string.favorites_batch_unfavorite),
                onClick = onBatchUnfavorite,
                enabled = selectedCount > 0,
                destructive = true,
            )
        }
    }
}

/**
 * v1.104 U7: 顶部 FilterChip 行 — 横向滚动,显示"全部 / 未分组 / 各 tag"。
 *
 * Only named groups use their stored text as a filter key.
 */
@Composable
private fun FavoriteTagFilterRow(
    allCount: Int,
    ungroupedCount: Int,
    tags: List<String>,
    tagCounts: Map<String?, Int>,
    currentFilter: FavoriteTagFilter,
    onFilterChange: (FavoriteTagFilter) -> Unit,
) {
    LazyRow(
        modifier = Modifier.selectableGroup(),
        contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        item(key = "all") {
            MuseChip(
                chipRole = MuseChipRole.RadioButton,
                selected = currentFilter == FavoriteTagFilter.All,
                onClick = { onFilterChange(FavoriteTagFilter.All) },
                label = stringResource(R.string.favorites_filter_all, allCount),
            )
        }
        if (ungroupedCount > 0) {
            item(key = "ungrouped") {
                MuseChip(
                    chipRole = MuseChipRole.RadioButton,
                    selected = currentFilter == FavoriteTagFilter.Ungrouped,
                    onClick = { onFilterChange(FavoriteTagFilter.Ungrouped) },
                    label = stringResource(R.string.favorites_filter_ungrouped, ungroupedCount),
                )
            }
        }
        items(tags, key = { "tag:$it" }) { tag ->
            val filter = FavoriteTagFilter.Named(tag)
            MuseChip(
                chipRole = MuseChipRole.RadioButton,
                selected = currentFilter == filter,
                onClick = { onFilterChange(filter) },
                label = stringResource(R.string.favorites_tag_chip, favoriteTagLabel(tag), tagCounts[tag] ?: 0),
            )
        }
    }
}

/**
 * v1.104 U7: 设置分组对话框。
 *
 * - 输入框初始值 = currentTag(可空)
 * - 确定按钮:把输入框值传给 onConfirm(trim 后空字符串视为 null = 移到未分组)
 * - 清除分组按钮(仅当 currentTag 非空时显示):直接传 null 给 onConfirm
 * - 取消按钮:关闭对话框,不改任何东西
 */
@Composable
private fun FavoriteTagEditDialog(
    currentTag: String?,
    groups: Map<String, String>,
    onConfirm: suspend (String?) -> Boolean,
    onDismiss: () -> Unit,
    allowClear: Boolean = currentTag != null,
) {
    val currentLabel = currentTag?.let { groups[it] ?: it }.orEmpty()
    var text by rememberSaveable(currentTag) { mutableStateOf(currentLabel) }
    var chosenTag by rememberSaveable(currentTag) { mutableStateOf(currentTag) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val name = text.trim()
    val target = chosenTag ?: groups.entries.singleOrNull { it.value == name }?.key ?: name
    fun save(tag: String?) {
        if (saving) return
        saving = true
        failed = false
        scope.launch {
            try {
                failed = !onConfirm(tag)
            } finally {
                saving = false
            }
        }
    }
    MuseFormDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = stringResource(R.string.favorites_tag_edit_title),
        confirmText = stringResource(R.string.favorites_tag_edit_confirm),
        confirmEnabled = !saving && name.isNotBlank() && target != currentTag,
        onConfirm = { save(target) },
        dismissText = stringResource(R.string.common_cancel).takeUnless { saving },
        content = {
            MuseTextField(
                value = text,
                onValueChange = {
                    text = it
                    chosenTag = null
                    failed = false
                },
                enabled = !saving,
                label = { Text(stringResource(R.string.favorites_tag_edit_hint)) },
                singleLine = true,
            )
            if (groups.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier.selectableGroup().fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    items(groups.entries.toList(), key = { it.key }) { (id, label) ->
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            label = label,
                            selected = target == id,
                            enabled = !saving,
                            onClick = {
                                if (!saving) {
                                    text = label
                                    chosenTag = id
                                    failed = false
                                }
                            },
                        )
                    }
                }
            }
            if (allowClear) {
                MuseCapsuleButton(
                    text = stringResource(R.string.favorites_tag_edit_clear),
                    onClick = { save(null) },
                    enabled = !saving,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                )
            }
            if (failed) Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
        },
    )
}

@Composable
private fun FavoriteBatchRemovalDialog(count: Int, onConfirm: suspend () -> Boolean, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    MuseDialog(
        title = stringResource(R.string.favorites_batch_remove_title, count),
        content = {
            if (saving) MuseSpinner()
            if (failed) Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error)
        },
        onDismissRequest = { if (!saving) onDismiss() },
        confirmText = stringResource(R.string.favorites_batch_unfavorite),
        confirmEnabled = !saving,
        dismissText = stringResource(R.string.common_cancel).takeUnless { saving },
        destructive = true,
        onConfirm = {
            if (saving) return@MuseDialog
            saving = true
            failed = false
            scope.launch {
                try {
                    failed = !onConfirm()
                } finally {
                    saving = false
                }
            }
        },
    )
}

/**
 * 单条收藏消息卡片。
 *
 * v1.104 U7: 加 onLongClick 回调,长按弹"设置分组"对话框;
 * 若 message.favoriteTag 非空,卡片底部显示分组标签。
 */
@OptIn(ExperimentalFoundationApi::class)
@Suppress("LongMethod", "LongParameterList")
@Composable
private fun FavoriteCard(
    message: UIMessage,
    dateFormat: SimpleDateFormat,
    onUnfavorite: () -> Unit,
    onLongClick: () -> Unit,
    focusModifier: Modifier,
    /** §11-4: 该收藏属于变体组里已被新版本取代的旧行。 */
    isStaleVariant: Boolean = false,
    onClick: () -> Unit = {},
    /** v2.6.2: 分组入口（移到卡片内按钮，把点击让给”看原文”）。 */
    onGroupClick: () -> Unit = {},
    selectionMode: Boolean = false,
    /** 12: 是否选中 —— 选中态用主色描边区分；点击行为由父级按多选态决定。 */
    selected: Boolean = false,
) {
    val roleLabel = when (message.role) {
        MessageRole.USER -> stringResource(R.string.favorites_role_user)
        MessageRole.ASSISTANT -> "AI"
        MessageRole.SYSTEM -> stringResource(R.string.favorites_role_system)
        MessageRole.TOOL -> stringResource(R.string.favorites_role_tool)
    }
    val body = InternalMarkupSanitizer.displayContent(message.content)
    val plan = remember(message.id, message.content, message.role) {
        if (message.role == MessageRole.ASSISTANT) BotGoalPlanDraft.readSnapshot(message.id.toString(), message.content) else null
    }
    val time = remember(message.createdAt, dateFormat) { dateFormat.format(Date(message.createdAt)) }
    val group = message.favoriteTag?.takeIf(String::isNotBlank)?.let { favoriteTagLabel(it) }
    val metadata = ui106FindMetadata(roleLabel, group, message.modelId, time)
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f)
                    .then(focusModifier)
                    .then(
                        if (selectionMode) Modifier.toggleable(value = selected, role = Role.Checkbox) { onClick() }
                        else Modifier.combinedClickable(
                            role = Role.Button,
                            onLongClickLabel = stringResource(R.string.favorites_group_action_cd),
                            onLongClick = onLongClick,
                            onClick = onClick,
                        ),
                    )
                    .heightIn(min = MuseIconSizes.touchTarget)
                    .padding(vertical = MuseSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                if (plan != null) {
                    Text(plan.plan.title, style = MaterialTheme.typography.titleMedium)
                    Text(plan.objective, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                } else {
                    val preview = remember(body) { MarkdownPreviewTruncation.preview(body) }
                    MarkdownText(
                        text = preview,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.fillMaxWidth(),
                        citationUrls = message.citationUrls,
                        disableLinks = selectionMode,
                    )
                }
                Text(
                    text = metadata,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                if (isStaleVariant) {
                    Text(
                        stringResource(R.string.favorites_stale_variant_badge),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (selectionMode) {
                MuseCheckbox(checked = selected, onCheckedChange = null)
            } else {
                Ui106FindMenu(
                    title = plan?.plan?.title ?: metadata,
                    actions = listOf(
                        Ui106FindAction(stringResource(R.string.favorites_group_action_cd), onGroupClick),
                        Ui106FindAction(stringResource(R.string.favorites_unfavorite_action), onUnfavorite, destructive = true),
                    ),
                )
            }
        }
        Ui106FindDivider()
    }
}

/**
 * 收藏原文全屏阅读器 —— 替代原有限高弹窗，支持富卡片全屏预览、复制、分享与跳回原对话。
 */
@Composable
private fun FavoriteReader(
    message: UIMessage,
    removed: Boolean,
    onSourceAttempt: () -> Unit,
    dateFormat: SimpleDateFormat,
    viewModel: ChatViewModel,
    onDismiss: (justRemoved: Boolean) -> Unit,
    onSourceOpened: (() -> Unit)?,
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var previewHtml by remember(message.id) { mutableStateOf<String?>(null) }
    var source by remember(message.id) { mutableStateOf<FavoriteSourceLookup?>(null) }
    var opening by remember(message.id) { mutableStateOf(false) }
    var confirmingRemoval by remember(message.id) { mutableStateOf(false) }
    var readerError by remember(message.id) { mutableStateOf<Int?>(null) }
    val revision by io.zer0.common.ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    LaunchedEffect(message.id, onSourceOpened != null, revision) {
        source = null
        if (removed) source = FavoriteSourceLookup.Missing
        else if (!io.zer0.common.ProcessWriteGate.restoring) source = viewModel.inspectFavoriteSource(message.id.toString())
    }
    val readerGeneration = remember(message.id, revision) { io.zer0.common.ProcessWriteGate.generation }
    val busy = opening || confirmingRemoval
    val note = when {
        opening -> R.string.favorites_source_opening
        readerError != null -> readerError
        source == FavoriteSourceLookup.LegacySnapshot -> R.string.favorite_legacy_copy
        source == FavoriteSourceLookup.CardSnapshot -> R.string.favorites_source_snapshot
        source == FavoriteSourceLookup.OtherConversation -> R.string.favorites_source_other_conversation
        source == FavoriteSourceLookup.Missing -> R.string.quote_source_unavailable
        source == FavoriteSourceLookup.ReadFailed -> R.string.favorites_source_check_failed
        else -> null
    }

    val roleLabel = when (message.role) {
        MessageRole.USER -> stringResource(R.string.favorites_role_user)
        MessageRole.ASSISTANT -> "AI"
        MessageRole.SYSTEM -> stringResource(R.string.favorites_role_system)
        MessageRole.TOOL -> stringResource(R.string.favorites_role_tool)
    }
    val timeText = remember(message.createdAt) { dateFormat.format(Date(message.createdAt)) }
    val subtitle = remember(message.modelId, timeText) {
        listOfNotNull(message.modelId?.takeIf { it.isNotBlank() }, timeText).joinToString(" · ")
    }
    val displayBody = remember(message.content) {
        InternalMarkupSanitizer.displayContent(message.content)
    }
    val plan = remember(message.id, message.content, message.role) {
        if (message.role == MessageRole.ASSISTANT) BotGoalPlanDraft.readSnapshot(message.id.toString(), message.content) else null
    }
    val planText = plan?.localizedSnapshotText()
    val copyBody = if (plan != null && planText != null) "${plan.plan.title}\n\n$planText" else
        remember(message) { messageCopyText(message).ifBlank { displayBody } }

    val photos = remember(message, context) {
        val links = message.imageUrls
        val encoded = localChatImageSupplements(message.imageBase64List, context.filesDir, context.cacheDir)
        val segments = if (message.role == MessageRole.USER) message.sentUserBubbles(imageLinks = links) else emptyList()
        if (segments.isEmpty()) mergedChatImageModels(encoded, links)
        else chatImageModels(segments.flatMap { it.images }.filter { it in links || it in encoded })
    }
    var viewingPhotos by remember(message.id) { mutableStateOf(false) }
    var shareConfirm by remember(message.id) { mutableStateOf(false) }
    val sharePreview = remember(copyBody) { io.zer0.muse.ui.markdown.CardSharePolicy.previewShare(copyBody) }
    fun shareNow() {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, roleLabel)
            putExtra(Intent.EXTRA_TEXT, copyBody)
        }
        ShareIntentHelper.startChooserSafely(
            context = context,
            shareIntent = shareIntent,
            chooserTitle = localizedResources.getString(R.string.common_share),
        )
    }
    FullScreenDocumentReader(
        title = plan?.plan?.title ?: roleLabel,
        subtitle = subtitle,
        content = planText ?: displayBody,
        mode = if (planText == null) ArtifactRenderMode.Markdown else ArtifactRenderMode.PlainText,
        citationUrls = message.citationUrls,
        onDismiss = { if (!busy) onDismiss(false) },
        bannerNote = note?.let { stringResource(it) },
        onCopy = { scope.launch { copyChatText(context, copyBody) } },
        copyEnabled = copyBody.isNotBlank(),
        onShare = if (copyBody.isBlank()) null else {
            {
                if (sharePreview.requiresReview) {
                    shareConfirm = true
                } else {
                    shareNow()
                }
            }
        },
        onHtmlPreview = { previewHtml = it },
        onOpenSource = onSourceOpened?.let { navigate ->
            {
                // 在下一帧重组前也要看到首次点击写入的状态。
                if (!opening && !confirmingRemoval && !io.zer0.common.ProcessWriteGate.restoring &&
                    readerGeneration == io.zer0.common.ProcessWriteGate.generation &&
                    (source is FavoriteSourceLookup.Available || source == FavoriteSourceLookup.ReadFailed)
                ) {
                    onSourceAttempt()
                    opening = true
                    readerError = null
                    scope.launch {
                        var opened = false
                        try {
                            when (viewModel.openFavoriteSource(message.id.toString())) {
                                FavoriteSourceOpenResult.OPENED -> {
                                    opened = true
                                    onDismiss(false)
                                    navigate()
                                }
                                FavoriteSourceOpenResult.UNAVAILABLE -> source = FavoriteSourceLookup.Missing
                                FavoriteSourceOpenResult.FAILED -> readerError = R.string.favorites_source_open_failed
                            }
                        } finally {
                            if (!opened) opening = false
                        }
                    }
                }
            }
        },
        openSourceEnabled = !busy && (source is FavoriteSourceLookup.Available || source == FavoriteSourceLookup.ReadFailed),
        extraActions = listOfNotNull(
            if (photos.isEmpty()) null else ReaderExtraAction(
                label = stringResource(R.string.ux91_daily_view_image),
                icon = MuseIcons.image,
                enabled = !busy,
                onClick = { viewingPhotos = true },
            ),
            if (removed) null else ReaderExtraAction(
                label = stringResource(R.string.favorites_unfavorite_action),
                icon = MuseIcons.star,
                enabled = !busy,
                onClick = { if (!opening && !confirmingRemoval) confirmingRemoval = true },
            ),
        ),
    )
    // Keep the reader, both scroll states and its selection mounted behind the child window.
    if (viewingPhotos && photos.isNotEmpty()) {
        FullScreenMediaViewer(photos, initialIndex = 0, onDismiss = { viewingPhotos = false })
    }
    previewHtml?.let { html ->
        Dialog(
            onDismissRequest = { previewHtml = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            MuseDialogWindowEffect(forceFullScreen = true)
            HtmlPreviewScreen(
                html = html,
                title = roleLabel,
                onBack = { previewHtml = null },
            )
        }
    }

    if (shareConfirm) {
        MuseDialog(
            onDismissRequest = { shareConfirm = false },
            title = stringResource(R.string.ui106_safety_share_preview),
            content = { Text(sharePreview.sensitiveFields.joinToString("、")) },
            confirmText = stringResource(R.string.common_share),
            onConfirm = {
                shareConfirm = false
                shareNow()
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { shareConfirm = false },
        )
    }
    if (confirmingRemoval) {
        FavoriteBatchRemovalDialog(
            count = 1,
            onConfirm = {
                val removed = viewModel.updateFavorites(setOf(message.id), MessageFavoriteChange.SetFavorite(false))
                if (removed) {
                    confirmingRemoval = false
                    onDismiss(true)
                }
                removed
            },
            onDismiss = { confirmingRemoval = false },
        )
    }
}


@Composable
private fun RecentCardsDialog(
    cardLibrary: io.zer0.muse.ui.markdown.CardLibrary,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var recent by remember { mutableStateOf<List<io.zer0.muse.ui.markdown.RecentCard>>(emptyList()) }
    var opened by remember { mutableStateOf<io.zer0.muse.ui.markdown.RecentOpenResult.Open?>(null) }
    LaunchedEffect(cardLibrary) { recent = cardLibrary.recentCards() }
    if (opened != null) {
        val card = opened!!
        Dialog(
            onDismissRequest = { opened = null; onDismiss() },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            MuseDialogWindowEffect(forceFullScreen = true)
            HtmlPreviewScreen(
                html = card.content,
                language = card.language,
                title = card.title.ifBlank { card.language },
                onBack = { opened = null; onDismiss() },
            )
        }
        return
    }
    MuseDialog(
        title = stringResource(R.string.ui106_workspace_recent_tools),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (recent.isEmpty()) Text(stringResource(R.string.favorites_empty_in_filter))
                recent.forEach { card ->
                    Text(card.title.ifBlank { card.language }, style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.bot_action_continue),
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                            onClick = {
                                scope.launch {
                                    when (val result = cardLibrary.openRecent(card, io.zer0.muse.ui.markdown.CardResumeMode.CONTINUE_USING)) {
                                        is io.zer0.muse.ui.markdown.RecentOpenResult.Open -> opened = result
                                        is io.zer0.muse.ui.markdown.RecentOpenResult.StateUnavailable -> {
                                            MuseToast.show(context.getString(result.explanationRes))
                                        }
                                    }
                                }
                            },
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.chat_annotation_save_copy),
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                            onClick = {
                                scope.launch {
                                    when (val result = cardLibrary.openRecent(card, io.zer0.muse.ui.markdown.CardResumeMode.SAVE_THIS_COPY)) {
                                        is io.zer0.muse.ui.markdown.RecentOpenResult.Open -> opened = result
                                        is io.zer0.muse.ui.markdown.RecentOpenResult.StateUnavailable -> {
                                            MuseToast.show(context.getString(result.explanationRes))
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun CardTrashDialog(
    cardLibrary: io.zer0.muse.ui.markdown.CardLibrary,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<io.zer0.muse.ui.markdown.TrashedCard>>(emptyList()) }
    LaunchedEffect(cardLibrary) { items = cardLibrary.trashPage() }
    MuseDialog(
        title = stringResource(R.string.quick_notes_trash),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                if (items.isEmpty()) Text(stringResource(R.string.quick_notes_trash_empty))
                items.forEach { card ->
                    Text(card.title.ifBlank { card.cardId }, style = MaterialTheme.typography.titleSmall)
                    MuseCapsuleButton(
                        text = stringResource(R.string.collaboration_room_resume),
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        onClick = {
                            scope.launch {
                                val store = withContext(Dispatchers.IO) {
                                    runCatching {
                                        io.zer0.muse.data.plugin.PluginPermissionStore.fromFile(
                                            java.io.File(context.filesDir, io.zer0.muse.data.plugin.PluginPermissionStore.FILE_NAME),
                                        )
                                    }.getOrNull()
                                }
                                val revoked = store?.let { io.zer0.muse.data.plugin.PluginPermissionRevocations.revokedSites(it) }.orEmpty()
                                when (val result = cardLibrary.restoreFromTrash(card.cardId, revoked)) {
                                    is io.zer0.muse.ui.markdown.CardRestoreResult.Restored -> {
                                        val sites = result.recheckSites
                                        val message = if (sites.isEmpty()) {
                                            R.string.card_favorite_done
                                        } else {
                                            R.string.favorites_source_other_conversation
                                        }
                                        MuseToast.show(context.getString(message))
                                    }
                                    io.zer0.muse.ui.markdown.CardRestoreResult.RestoreFailed -> {
                                        MuseToast.show(context.getString(R.string.common_save_failed))
                                    }
                                    else -> Unit
                                }
                                items = cardLibrary.trashPage()
                            }
                        },
                    )
                }
            }
        },
    )
}
