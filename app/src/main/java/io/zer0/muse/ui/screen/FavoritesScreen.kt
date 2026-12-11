@file:Suppress("FunctionNaming", "CyclomaticComplexMethod")

package io.zer0.muse.ui.screen

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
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
import io.zer0.muse.ui.chat.messageCopyText
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseFormDialog
import io.zer0.muse.ui.common.form.MuseIconContainer
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.markdown.MarkdownPreviewTruncation
import io.zer0.muse.ui.markdown.MarkdownText
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.ShareIntentHelper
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
fun FavoritesScreen(onBack: () -> Unit, viewModel: ChatViewModel = koinInject(), onSourceOpened: (() -> Unit)? = null) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val dateFormat = remember { SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, Locale.getDefault()) }

    var tagEditTarget by remember { mutableStateOf<UIMessage?>(null) }
    var fullTextTarget by remember { mutableStateOf<UIMessage?>(null) }
    var searchQuery by rememberSaveable { mutableStateOf("") }

    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(setOf<kotlin.uuid.Uuid>()) }
    var batchGroupTarget by remember { mutableStateOf<Set<kotlin.uuid.Uuid>?>(null) }
    var batchRemoveTarget by remember { mutableStateOf<Set<kotlin.uuid.Uuid>?>(null) }
    val exitSelection = {
        selectionMode = false
        selectedIds = emptySet()
    }
    BackHandler(enabled = selectionMode) { exitSelection() }

    val visibleTagNames = state.favoriteTags.associateWith { favoriteTagLabel(it) }
    val visibleFavorites = remember(state.favoriteMessages, state.favoriteTagFilter, searchQuery, visibleTagNames) {
        val byTag = state.favoriteMessages.filter { state.favoriteTagFilter.matches(it.favoriteTag) }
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
    val selectedVisibleIds = selectedIds intersect visibleIds
    LaunchedEffect(visibleIds) { selectedIds = selectedIds intersect visibleIds }

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.favorites_title, state.favoriteMessages.size),
                onBack = if (selectionMode) exitSelection else onBack,
                actions = {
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
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding).imePadding()) {
            // U-20: 只保留自定义 tag 行分级筛选。
            // §11-1: 预设分组对话框已移除 —— 它写的就是 `__group_*__` 内部 token,
            // 而预设 chip 行不存在,导致 token 直接裸在自定义 tag 行里。现在分组只有一条入口:
            // 卡片上的"设置分组"按钮 → 用户自己输入的分组名。
            if (state.favoriteMessages.isNotEmpty()) {
                MuseSearchField(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    placeholder = stringResource(R.string.favorites_search_placeholder),
                    modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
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
                FavoritesListArea(
                    state = state,
                    viewModel = viewModel,
                    visibleFavorites = visibleFavorites,
                    searching = searchQuery.isNotBlank(),
                    dateFormat = dateFormat,
                    staleFavoriteIds = state.staleFavoriteIds,
                    selectionMode = selectionMode,
                    selectedIds = selectedVisibleIds,
                    onToggleSelect = { id -> selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id },
                    onOpenFullText = { fullTextTarget = it },
                    onEditTag = { tagEditTarget = it },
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

    fullTextTarget?.let { msg ->
        FavoriteReader(
            message = msg,
            dateFormat = dateFormat,
            viewModel = viewModel,
            onDismiss = { fullTextTarget = null },
            onSourceOpened = onSourceOpened,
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
                if (applied) {
                    batchRemoveTarget = null
                    selectedIds = selectedIds - ids
                }
                applied
            },
            onDismiss = { batchRemoveTarget = null },
        )
    }
}

/**
 * 收藏星标的选中态视觉（§11-8）。
 *
 * MuseIcons 里收藏只有一枚实心 `star`，没有 `starOutline`，而本项目不允许为了这个
 * 状态新增图标资源。所以选中/未选中靠三档既有能力区分，不靠换图标：
 *  1. 图标 tint：已收藏 = primary（主题强调色），未收藏 = outline（中性色）
 *  2. 按钮容器：有底色按钮用 [MuseIconContainer.Tonal] 表达"开着"（实心圆底）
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
private fun favoriteTagLabel(tag: String): String = when (tag) {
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
    searching: Boolean,
    dateFormat: SimpleDateFormat,
    staleFavoriteIds: Set<kotlin.uuid.Uuid>,
    selectionMode: Boolean,
    selectedIds: Set<kotlin.uuid.Uuid>,
    onToggleSelect: (kotlin.uuid.Uuid) -> Unit,
    onOpenFullText: (UIMessage) -> Unit,
    onEditTag: (UIMessage) -> Unit,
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
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            items(visibleFavorites, key = { it.id }) { msg ->
                Box(modifier = museAnimateItem()) {
                    FavoriteCard(
                        message = msg,
                        dateFormat = dateFormat,
                        isStaleVariant = msg.id in staleFavoriteIds,
                        onUnfavorite = { viewModel.setMessageFavorite(msg.id, false) },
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
            MuseCapsuleButton(
                text = stringResource(if (allVisibleSelected) R.string.favorites_clear_selection else R.string.favorites_select_all),
                onClick = onSelectAll,
                enabled = hasVisibleItems,
                variant = IosCapsuleButtonVariant.Secondary,
                size = MuseButtonSize.Compact,
                fillWidth = false,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.favorites_batch_group),
                onClick = onBatchGroup,
                enabled = selectedCount > 0,
                variant = IosCapsuleButtonVariant.Secondary,
                size = MuseButtonSize.Compact,
                fillWidth = false,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.favorites_batch_unfavorite),
                onClick = onBatchUnfavorite,
                enabled = selectedCount > 0,
                destructive = true,
                size = MuseButtonSize.Compact,
                fillWidth = false,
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
        contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
    ) {
        item(key = "all") {
            MuseChip(
                selected = currentFilter == FavoriteTagFilter.All,
                onClick = { onFilterChange(FavoriteTagFilter.All) },
                label = stringResource(R.string.favorites_filter_all, allCount),
            )
        }
        if (ungroupedCount > 0) {
            item(key = "ungrouped") {
                MuseChip(
                    selected = currentFilter == FavoriteTagFilter.Ungrouped,
                    onClick = { onFilterChange(FavoriteTagFilter.Ungrouped) },
                    label = stringResource(R.string.favorites_filter_ungrouped, ungroupedCount),
                )
            }
        }
        items(tags, key = { "tag:$it" }) { tag ->
            val filter = FavoriteTagFilter.Named(tag)
            MuseChip(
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
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    items(groups.entries.toList(), key = { it.key }) { (id, label) ->
                        MuseChip(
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
    val roleColor = when (message.role) {
        MessageRole.USER -> MaterialTheme.colorScheme.primary
        MessageRole.ASSISTANT -> MaterialTheme.colorScheme.secondary
        else -> MaterialTheme.colorScheme.outline
    }
    MuseSurface(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                if (selected) Modifier.border(MuseBorderWidth.thick, MaterialTheme.colorScheme.primary, MuseShapes.medium) else Modifier,
            )
            .then(
                if (selectionMode) Modifier.toggleable(value = selected, role = Role.Checkbox) { onClick() }
                else Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
            ),
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(modifier = Modifier.padding(MusePaddings.cardInner)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = roleLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = roleColor,
                        modifier = Modifier
                            .border(
                                width = MuseBorderWidth.thin,
                                color = roleColor,
                                shape = MuseShapes.extraSmall,
                            )
                            .padding(horizontal = MuseSpacing.smTight, vertical = MuseSpacing.xxs),
                    )
                    message.modelId?.takeIf { it.isNotBlank() }?.let { model ->
                        Text(
                            text = model,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // §11-4: 该收藏是变体组里已被新版本取代的旧行 —— 如实告知,
                    // 不擅自换成最新版(换行会让取消收藏落到一条未收藏的行上)。
                    if (isStaleVariant) {
                        Text(
                            text = stringResource(R.string.favorites_stale_variant_badge),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    // LAYOUT-01: 尾部元信息槽（时间 + 收藏按钮）按内容宽度排布，只限行不取宽，
                    // 否则内层 Row 会吃掉外层行宽、把左侧角色/模型标签挤成竖排。
                    Text(
                        text = dateFormat.format(Date(message.createdAt)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (selectionMode) {
                        MuseCheckbox(checked = selected, onCheckedChange = null)
                    } else {
                        MuseTactileButton(
                            icon = MuseIcons.star,
                            onClick = onUnfavorite,
                            contentDescription = stringResource(R.string.favorites_unfavorite_cd),
                            tint = favoriteStarTint(selected = true),
                            container = MuseIconContainer.Tonal,
                            size = MuseIconSizes.touchTarget,
                        )
                        MuseTactileButton(
                            icon = MuseIcons.bookmark,
                            onClick = onGroupClick,
                            contentDescription = stringResource(R.string.favorites_group_action_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            size = MuseIconSizes.touchTarget,
                        )
                    }
                }
            }
            Spacer(Modifier.height(MuseSpacing.sm))
            val body = io.zer0.muse.transformer.InternalMarkupSanitizer.displayContent(message.content)
            val preview = remember(body) { MarkdownPreviewTruncation.preview(body) }
            MarkdownText(
                text = preview,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                citationUrls = message.citationUrls,
            )
            message.favoriteTag?.takeIf { it.isNotBlank() }?.let { tag ->
                Spacer(Modifier.height(MuseSpacing.sm))
                Text(
                    text = stringResource(R.string.favorites_tag_label, favoriteTagLabel(tag)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                )
            }
        }
    }
}

/**
 * 收藏原文全屏阅读器 —— 替代原有限高弹窗，支持富卡片全屏预览、复制、分享与跳回原对话。
 */
@Composable
private fun FavoriteReader(
    message: UIMessage,
    dateFormat: SimpleDateFormat,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    onSourceOpened: (() -> Unit)?,
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var previewHtml by remember(message.id) { mutableStateOf<String?>(null) }
    var source by remember(message.id) { mutableStateOf<FavoriteSourceLookup?>(null) }
    var opening by remember(message.id) { mutableStateOf(false) }
    var removing by remember(message.id) { mutableStateOf(false) }
    var readerError by remember(message.id) { mutableStateOf<Int?>(null) }
    LaunchedEffect(message.id, onSourceOpened != null) {
        if (onSourceOpened != null) source = viewModel.inspectFavoriteSource(message.id.toString())
    }
    val busy = opening || removing
    val note = when {
        opening -> R.string.favorites_source_opening
        removing -> null
        readerError != null -> readerError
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
    val copyBody = remember(message) { messageCopyText(message).ifBlank { displayBody } }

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
        return
    }

    FullScreenDocumentReader(
        title = roleLabel,
        subtitle = subtitle,
        content = displayBody,
        mode = ArtifactRenderMode.Markdown,
        citationUrls = message.citationUrls,
        onDismiss = { if (!busy) onDismiss() },
        bannerNote = note?.let { stringResource(it) },
        onCopy = { scope.launch { copyChatText(context, copyBody) } },
        onShare = {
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
        },
        onHtmlPreview = { previewHtml = it },
        extraActions = listOfNotNull(
            onSourceOpened?.let { navigate ->
                ReaderExtraAction(
                    label = stringResource(R.string.quote_open_source),
                    icon = MuseIcons.messages,
                    enabled = !busy && (source is FavoriteSourceLookup.Available || source == FavoriteSourceLookup.ReadFailed),
                    onClick = {
                        if (!opening && !removing) {
                            opening = true
                            readerError = null
                            scope.launch {
                                try {
                                    when (viewModel.openFavoriteSource(message.id.toString())) {
                                        FavoriteSourceOpenResult.OPENED -> {
                                            onDismiss()
                                            navigate()
                                        }
                                        FavoriteSourceOpenResult.UNAVAILABLE -> source = FavoriteSourceLookup.Missing
                                        FavoriteSourceOpenResult.FAILED -> readerError = R.string.favorites_source_open_failed
                                    }
                                } finally {
                                    opening = false
                                }
                            }
                        }
                    },
                )
            },
            ReaderExtraAction(
                label = stringResource(R.string.favorites_unfavorite_action),
                icon = MuseIcons.star,
                enabled = !busy,
                onClick = {
                    if (!opening && !removing) {
                        removing = true
                        readerError = null
                        scope.launch {
                            try {
                                if (viewModel.updateFavorites(setOf(message.id), MessageFavoriteChange.SetFavorite(false))) {
                                    onDismiss()
                                } else {
                                    readerError = R.string.common_save_failed
                                }
                            } finally {
                                removing = false
                            }
                        }
                    }
                },
            ),
        ),
    )
}
