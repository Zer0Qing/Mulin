package io.zer0.muse.ui.chat

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.largeCard
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.semantics.stateDescription
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.flattenFolderTree
import io.zer0.muse.data.session.folderDisplayPath
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.HomeSummaryCard
import io.zer0.muse.ui.common.RegionErrorBoundary
import io.zer0.muse.ui.common.animation.museSharedElement
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.SessionCardSkeletons
import io.zer0.muse.ui.theme.MuseActionColors
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseCornerRadius
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseHaptics
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.bodySmallStrong
import kotlinx.coroutines.CancellationException
import org.koin.compose.koinInject
import java.util.Date
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private val TaskPreviewArtifactTag = Regex("""\[artifact:[0-9a-fA-F-]{36}\]""")
private val TaskPreviewWhitespace = Regex("\\s+")

/** v1.x: 问候语个性化提醒通知 ID(与其它通知 ID 错开)。 */

/**
 * 任务中心页 —— 按设计稿重构为任务首页。
 *
 * 视觉结构:
 *  - 顶部大标题问候语 + 记忆数量副标题
 *  - 列表工具行:已归档(N) / 新建文件夹 / 多选编辑
 *  - 已置顶:白色圆角卡片,状态圆点 + 标题 + 副标题 + 时间 + 箭头
 *  - 文件夹:文件夹图标 + 名称 + 数量
 *  - 最近:非置顶会话或空状态提示
 *  - 知识库:入口卡片,显示文档数量
 *
 * 所有原有功能保留:
 *  - 置顶、归档、文件夹、重命名、删除(归档/文件夹/多选均由工具行入口进入)
 *  - 滑动删除(左滑) / 归档(右滑)
 *  - 长按菜单
 */
// 屏幕级组合函数:问候/输入条/搜索/置顶/文件夹/最近/知识库多分区分支,
// 各分区已抽成 LazyListScope 扩展(recentSectionItems/searchResultSection 等),
// 剩余分支为分区固有结构,按 GenerationHandler 先例豁免复杂度检测。
@Suppress("CyclomaticComplexMethod")
@Composable
internal fun ChatListScreen(
    sessions: List<SessionEntity>,
    folders: List<FolderEntity>,
    currentSessionId: String?,
    onSelect: (String) -> Unit,
    onCreate: () -> Unit,
    actions: ConversationListActions,
    onCreateFolder: suspend (String) -> Boolean,
    onRenameFolder: suspend (String, String) -> Boolean,
    onDeleteFolder: suspend (String) -> Boolean,
    onToggleFolderExpanded: (String, Boolean) -> Unit,
    onMoveFolder: (suspend (String, String?) -> Boolean)? = null,
    /** 文件夹独立详情页：点文件夹进该页看其中对话（默认空=沿用就地展开，未接导航处不至于变哑）。 */
    onOpenFolder: (String) -> Unit = { id -> onToggleFolderExpanded(id, false) },
    assistants: List<AssistantEntity> = emptyList(),
    currentAssistant: AssistantEntity? = null,
    /** 已归档会话列表 — 工具行「已归档」入口的计数数据源。 */
    archivedSessions: List<SessionEntity> = emptyList(),
    onOpenArchivedChats: () -> Unit = {},
    /** 01①: 首页把归档/新建文件夹/编辑收进右上角更多菜单，故传 false；无该菜单的布局保持 true。 */
    showListToolbar: Boolean = true,
    /** 01①: 更多菜单下发的列表动作（"edit" / "create_folder"），消费后回执清空。 */
    listAction: String? = null,
    onListActionConsumed: () -> Unit = {},
    onEditTaskSessions: (ChatListEditOperation, Set<String>, (Set<String>) -> Unit) -> Unit,
    onEditModeChanged: (Boolean) -> Unit = {},
    onOpenScheduledTasks: () -> Unit = {},
    onOpenQuickNotes: () -> Unit = {},
    /** v1.0.27: 打开快速翻译页。 */
    onOpenQuickTranslate: () -> Unit = {},
    /** v1.0.27: 打开知识库页。 */
    onOpenKnowledgeBase: () -> Unit = {},
    /** v2.0: 打开最近删除页。 */
    onOpenRecentlyDeleted: () -> Unit = {},
    // 归档只有 ArchivedChatsScreen 一处实现，首页入口直接跳它。
    /** Phase 1 WS5: 打开助手/角色管理页面(情感空状态 CTA 用)。 */
    onOpenAssistants: () -> Unit = {},
    /** v2.x: 伙伴横排 — 以指定助手开新聊天(assistantId)。 */
    onOpenAssistantChat: (String) -> Unit = {},
    homeAssistantEntries: io.zer0.muse.ui.common.HomeAssistantEntries? = null,
    /** v1.72: 会话列表首次加载标志(避免闪空状态) */
    isSessionsLoading: Boolean = false,
    /** v1.0.62: 会话列表加载失败信息(null=正常)。 */
    sessionsError: String? = null,
    /** v1.0.62: 会话列表加载失败重试回调。 */
    onRetryLoadSessions: () -> Unit = {},
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    classic: Boolean = false,
    floatingDockClearance: Dp = Dp.Hairline,
    onOpenBriefing: (() -> Unit)? = null,
    latestBriefingDate: String? = null,
    briefingUnread: Boolean = false,
    updateHeader: (@Composable () -> Unit)? = null,
    museClassicGreeting: Boolean = false,
    hasVisibleCreateAction: Boolean = false,
    /** The conversation list shows the total of user-visible knowledge documents. */
    knowledgeDocDao: KnowledgeDocDao = koinInject(),
) {
    val listState = rememberLazyListState()
    // I3: 列表区独立错误边界,会话列表渲染数据构建失败只降级该区域
    RegionErrorBoundary(
        regionName = "list",
        data = remember(sessions, folders) {
            {
                val displayed = sessions.distinctBy { it.id }
                val expanded = folders.filter { it.expanded }.mapTo(mutableSetOf()) { it.id }
                val recent = displayed.filter { !it.pinned && (it.folderId == null || it.folderId !in expanded) }
                Triple(displayed, displayed.filter { it.pinned }, recent)
            }
        },
    ) { (displayedSessions, pinned, recent) ->
        // v1.69: 文件夹分组 UI — 新建文件夹对话框状态
        var showCreateFolderDialog by rememberSaveable { mutableStateOf(false) }
        val localizedResources = LocalResources.current

        // 首页数据:知识库文档数量
        var docCount by remember { mutableStateOf(0) }
        LaunchedEffect(knowledgeDocDao) {
            try {
                knowledgeDocDao.observeUserVisibleCount().collect { docCount = it }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("ChatListScreen", "读取知识库数量失败", error)
            }
        }

        val reorder = rememberListAction()
        val sourceIds = remember(pinned) { pinned.map { it.id } }
        val pins = remember(listState) {
            PinnedPlacement {
                listState.requestScrollToItem(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
            }
        }
        val order = pins.preview?.takeIf { sourceIds == pins.original } ?: sourceIds
        val orderedPins = remember(order, pinned) {
            if (order == sourceIds) pinned else {
                val byId = pinned.associateBy { it.id }
                order.map(byId::getValue)
            }
        }
        LaunchedEffect(sourceIds) { pins.observe(sourceIds) }
        val landing = pins.landing
        val settleSpec = MuseMotion.tween<Float>(MuseAnimation.FAST_NORMAL_MS)
        LaunchedEffect(landing, settleSpec) {
            if (landing != null) {
                landing.animateTo(0f, settleSpec)
                if (pins.landing === landing) pins.landing = null
            }
        }
        // U-7: 已归档视图开关(U-7 归档入口切换到此视图展示已归档会话)
        // U-22: 多选编辑模式开关 + 已选会话 id 集合
        var editMode by remember { mutableStateOf(false) }
        LaunchedEffect(listAction) {
            when (listAction) {
                "edit" -> editMode = true
                "create_folder" -> showCreateFolderDialog = true
                else -> return@LaunchedEffect
            }
            onListActionConsumed()
        }
        var selectedIds by remember { mutableStateOf(setOf<String>()) }
        var isApplyingEdit by remember { mutableStateOf(false) }
        var failedEditCount by remember { mutableStateOf(0) }
        val visibleIds = remember(displayedSessions) { displayedSessions.mapTo(mutableSetOf()) { it.id } }
        val visibleSelection = selectedIds.intersect(visibleIds)
        val updateParentEditMode by rememberUpdatedState(onEditModeChanged)
        DisposableEffect(editMode) {
            updateParentEditMode(editMode)
            onDispose { if (editMode) updateParentEditMode(false) }
        }
        LaunchedEffect(visibleIds, isApplyingEdit) {
            if (!isApplyingEdit) selectedIds = selectedIds.intersect(visibleIds)
        }
        val exitEditMode: () -> Unit = {
            editMode = false
            selectedIds = emptySet()
            failedEditCount = 0
        }
        BackHandler(enabled = editMode && isActive, onBack = exitEditMode)
        val applyEdit: (ChatListEditOperation) -> Unit = { operation ->
            val requested = visibleSelection
            if (requested.isNotEmpty() && !isApplyingEdit) {
                isApplyingEdit = true
                failedEditCount = 0
                selectedIds = requested
                onEditTaskSessions(operation, requested) { completed ->
                    val failed = requested - completed
                    isApplyingEdit = false
                    val sameSelection = editMode && selectedIds == requested
                    if (sameSelection) {
                        if (failed.isEmpty()) {
                            exitEditMode()
                        } else {
                            selectedIds = failed
                            failedEditCount = failed.size
                        }
                    }
                    if (failed.isEmpty()) {
                        val message = when (operation) {
                            ChatListEditOperation.Archive -> localizedResources.getString(R.string.chat_list_archived_toast)
                            ChatListEditOperation.Delete -> localizedResources.getQuantityString(
                                R.plurals.chat_list_edit_done,
                                completed.size,
                                completed.size,
                            )
                        }
                        MuseToast.show(message)
                    } else if (!sameSelection) {
                        MuseToast.show(localizedResources.getString(R.string.chat_list_edit_unfinished, failed.size))
                    }
                }
            }
        }

        MusePageScaffold(
            modifier = modifier,
            containerColor = MaterialTheme.colorScheme.background,
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .padding(horizontal = MusePaddings.screen),
            ) {
                if (!editMode && onOpenBriefing != null && (isSessionsLoading || sessionsError != null)) {
                    HomeSummaryCard(
                        latestBriefingDate = latestBriefingDate,
                        briefingUnread = briefingUnread,
                        museClassicGreeting = museClassicGreeting,
                        onOpenBriefing = onOpenBriefing,
                    )
                }
                // v1.72: 首次加载时显示 loading,避免 DB emit 前闪"还没有任务"空状态
                if (isSessionsLoading) {
                    SessionCardSkeletons(count = 5, modifier = Modifier.weight(1f))
                } else if (sessionsError != null) {
                    MuseErrorStateBox(
                        message = sessionsError,
                        onRetry = onRetryLoadSessions,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                } else if (editMode) {
                    ChatListEditMode(
                        sessions = displayedSessions,
                        selectedIds = visibleSelection,
                        isApplying = isApplyingEdit,
                        failedCount = failedEditCount,
                        onToggleSelect = { id ->
                            selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
                            failedEditCount = 0
                        },
                        onChangeSelectAll = { selectAll ->
                            selectedIds = if (selectAll) visibleIds else emptySet()
                            failedEditCount = 0
                        },
                        onExit = exitEditMode,
                        onApply = applyEdit,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.weight(1f),
                        // 前端修复 (性能-1): 移除全局 spacedBy,section 间距改为各区域
                        // 首个 item 手动 padding(见 TaskSectionTitle / knowledge 入口),
                        // 这样消息行可在 LazyColumn 顶层平铺且行间保持 0 间距,
                        // 维持原"整组一张卡片"的外观(首末项圆角由 SectionGroupRow 提供)。
                        contentPadding = PaddingValues(
                            bottom = if (museClassicGreeting) {
                                maxOf(floatingDockClearance + MuseSpacing.xs, MusePaddings.listBottomClearance)
                            } else {
                                floatingDockClearance + (if (classic) MuseSpacing.lg else MusePaddings.listBottomClearance)
                            },
                        ),
                    ) {
                        if (onOpenBriefing != null) {
                            item(key = "home_daily_summary") {
                                HomeSummaryCard(
                                    latestBriefingDate = latestBriefingDate,
                                    briefingUnread = briefingUnread,
                                    museClassicGreeting = museClassicGreeting,
                                    onOpenBriefing = onOpenBriefing,
                                )
                            }
                        }
                        if (updateHeader != null) {
                            item(key = "home_app_update") {
                                updateHeader()
                            }
                        }
                        val homeAssistants = homeAssistantEntries?.assistants ?: if (classic) emptyList() else assistants.filter { it.enabled }
                        if (homeAssistants.isNotEmpty() || !classic && assistants.any { it.enabled }) {
                            item(key = "partners_row") {
                                PartnerRow(
                                    assistants = homeAssistants.sortedBy { it.sortIndex },
                                    unreadIds = homeAssistantEntries?.unreadIds.orEmpty(),
                                    onOpenAssistantChat = onOpenAssistantChat,
                                    onOpenAssistants = onOpenAssistants,
                                    modifier = Modifier.padding(top = MuseSpacing.sm),
                                )
                            }
                        }

                        // 回顾条已移除。它指的是「最近一条有预览的会话」，与下面「最近」列表的
                        // 第一行是同一条信息；即使不在首位，用户往下滑一行也能看到，
                        // 单独占一条只是把首屏又往上顶了一格。

                        // 列表工具行 — 归档恢复 / 新建文件夹 / 多选编辑三个入口。
                        // 这三簇功能的视图与回调早已接好,只缺入口;缺入口时归档 toast
                        // 承诺的"可到「已归档」中恢复"对用户并不成立。
                        if (showListToolbar) {
                            item(key = "list_toolbar") {
                                ListToolbarRow(
                                    archivedCount = archivedSessions.size,
                                    onOpenArchived = onOpenArchivedChats,
                                    onOpenRecentlyDeleted = onOpenRecentlyDeleted,
                                    onCreateFolder = { showCreateFolderDialog = true },
                                    onEdit = { editMode = true },
                                )
                            }
                        }

                        // 已置顶(标题 + 每条会话独立 item,平铺懒加载)
                        if (pinned.isNotEmpty()) {
                            pinnedSectionItems(
                                pinned = orderedPins,
                                pins = pins,
                                listState = listState,
                                sourceIds = sourceIds,
                                folders = folders,
                                onSelect = onSelect,
                                actions = actions,
                                reorder = reorder,
                                classic = classic,
                                onReorderPinned = { ids ->
                                    reorder.submit({}) {
                                        actions.reorder(ids).also { if (!it) pins.reject(ids) }
                                    }
                                },
                            )
                        }

                        // 文件夹(标题 + 每个文件夹独立 item,平铺懒加载)
                        if (folders.isNotEmpty()) {
                            foldersSectionItems(
                                folders = folders,
                                sessions = displayedSessions,
                                onSelect = onSelect,
                                actions = actions,
                                onSelectFolder = { folder -> onOpenFolder(folder.id) },
                                onMoveFolder = onMoveFolder,
                                onRenameFolder = onRenameFolder,
                                onDeleteFolder = onDeleteFolder,
                                classic = classic,
                            )
                        }

                        // 最近(标题 + 每条会话独立 item,平铺懒加载)
                        if (!classic || recent.isNotEmpty() || (pinned.isEmpty() && folders.isEmpty())) {
                            recentSectionItems(
                                recent = recent,
                                folders = folders,
                                onSelect = onSelect,
                                actions = actions,
                                onCreate = onCreate.takeUnless { hasVisibleCreateAction },
                                classic = classic,
                            )
                        }

                        // 知识库
                        if (!classic) {
                            item(key = "section_knowledge") {
                                KnowledgeEntryCard(
                                    docCount = docCount,
                                    onClick = onOpenKnowledgeBase,
                                    modifier = Modifier.padding(top = MusePaddings.sectionGap),
                                )
                            }
                        }
                    }
                }
            }
        }

        // v1.69: 新建文件夹对话框
        if (showCreateFolderDialog) {
            ListNameDialog(
                title = stringResource(R.string.chat_list_new_folder),
                initialName = "",
                actionLabel = stringResource(R.string.chat_list_create),
                onDismiss = { showCreateFolderDialog = false },
                onSave = onCreateFolder,
            )
        }
    } // I3: 列表区错误边界收尾
}

@Composable
private fun PartnerRow(
    assistants: List<AssistantEntity>,
    unreadIds: Set<String>,
    onOpenAssistantChat: (String) -> Unit,
    onOpenAssistants: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val avatarSize = io.zer0.muse.ui.theme.MuseAvatarSize.detail + MuseSpacing.xs
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xxs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
    ) {
        assistants.forEach { assistant ->
            val unread = io.zer0.muse.ui.common.assistantHomeUnreadDescription(assistant.id in unreadIds)
            Column(
                modifier = Modifier
                    .clip(MuseShapes.medium)
                    .clickable(role = Role.Button) { onOpenAssistantChat(assistant.id) }
                    .semantics { if (unread != null) stateDescription = unread }
                    .padding(MuseSpacing.xxs),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box {
                    io.zer0.muse.ui.common.media.AssistantAvatar(
                        assistant = assistant,
                        avatarSize = avatarSize,
                        modifier = Modifier.museSharedElement(key = "assistant-avatar-${assistant.id}"),
                    )
                    if (unread != null) io.zer0.muse.ui.common.HomeUnreadDot(Modifier.align(Alignment.TopEnd))
                }
                Spacer(Modifier.height(MuseSpacing.smTight))
                Text(
                    text = assistant.name,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 60.dp),
                )
            }
        }
        // 末尾"+" — 加伙伴(打开助手管理)
        Column(
            modifier = Modifier
                .clip(MuseShapes.medium)
                .clickable { onOpenAssistants() }
                .padding(MuseSpacing.xxs),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(avatarSize)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MuseIcons.plus,
                    contentDescription = stringResource(R.string.chat_list_add_partner),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp),
                )
            }
            Spacer(Modifier.height(MuseSpacing.smTight))
            Text(
                text = " ",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/**
 * 会话预览列的显示口径：剥内部标记与产物占位、收敛空白，最后把与语言无关的记号
 * 换成当前界面语言的那句话。库里存的是记号，话只能在这里说（走查 §十六）。
 */
internal fun sessionPreviewText(stored: String, interruptedText: String, truncatedText: String, missingReplyText: String = ""): String =
    io.zer0.muse.data.session.MessageMarkers.localize(
        InternalMarkupSanitizer.plainTextPreview(
            stored.replace(TaskPreviewArtifactTag, ""),
        ),
        interruptedText,
        truncatedText,
        missingReplyText,
    )

/**
 * 前端修复 (性能-1): section 标题 — 原 TaskSectionCard 的标题部分拆为独立
 * LazyColumn item。顶部自带 sectionGap 间距(原由 LazyColumn spacedBy 提供),
 * 使各区域首个 item 间距与改造前保持一致。
 */
@Composable
private fun TaskSectionTitle(title: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
    ) {
        ProvideTextStyle(MaterialTheme.typography.labelLarge) {
            Box(
                modifier = Modifier
                    .padding(
                        // 与 CardGroup 的分组标题保持同一基准：对齐卡片边线，
                        // 避免同屏出现「资料」与「最近」两条不同左边缘。
                        start = MusePaddings.screen,
                        top = MusePaddings.sectionGap,
                        bottom = MusePaddings.labelVerticalGap,
                    )
                    .fillMaxWidth(),
            ) {
                title()
            }
        }
    }
}

@Composable
private fun ConversationSectionTitle(label: Int, classic: Boolean) {
    if (classic) {
        ClassicConversationSectionTitle(label, icon = MuseIcons.pin.takeIf { label == R.string.chat_list_section_pinned })
    } else {
        TaskSectionTitle { Text(stringResource(label)) }
    }
}

/**
 * 前端修复 (性能-1): 分组卡片行容器 — 首项上圆角、末项下圆角、中间直角,
 * 背景 + 细边框模拟原"整组一张圆角卡片"外观。行间 0 间距由调用方保证。
 */
@Composable
/** 组内单项的圆角：首项圆上角、末项圆下角、中间直角、单项全圆。分组容器与行内按压高亮共用。 */
private fun sectionItemShape(index: Int, total: Int): androidx.compose.ui.graphics.Shape = when {
    total == 1 -> MuseShapes.largeCard
    index == 0 -> RoundedCornerShape(
        topStart = MuseCornerRadius.LARGE_CARD.dp,
        topEnd = MuseCornerRadius.LARGE_CARD.dp,
    )
    index == total - 1 -> RoundedCornerShape(
        bottomStart = MuseCornerRadius.LARGE_CARD.dp,
        bottomEnd = MuseCornerRadius.LARGE_CARD.dp,
    )
    else -> RoundedCornerShape(0.dp)
}

@Composable
private fun SectionGroupRow(index: Int, total: Int, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = sectionItemShape(index, total)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant, shape),
    ) {
        content()
    }
}

private fun LazyListState.pinHeights(id: String, ids: List<String>): Map<Int, Int> {
    val source = ids.indexOf(id)
    val visible = layoutInfo.visibleItemsInfo
    val row = visible.firstOrNull { it.key == "pinned_$id" } ?: return emptyMap()
    return visible.mapNotNull { item ->
        val index = source + item.index - row.index
        if (index in ids.indices && item.key == "pinned_${ids[index]}") index to item.size else null
    }.toMap()
}

private fun LazyListScope.pinnedSectionItems(
    listState: LazyListState,
    pins: PinnedPlacement,
    sourceIds: List<String>,
    pinned: List<SessionEntity>,
    folders: List<FolderEntity>,
    onSelect: (String) -> Unit,
    actions: ConversationListActions,
    reorder: ListActionState,
    classic: Boolean,
    onReorderPinned: (List<String>) -> Unit,
) {
    item(key = "section_pinned_title", contentType = "section_title") {
        Column {
            Box(Modifier.fillMaxWidth()) {
                ConversationSectionTitle(R.string.chat_list_section_pinned, classic)
                if (reorder.pending) MuseSpinner(modifier = Modifier.align(Alignment.CenterEnd))
            }
            if (reorder.failed) ListActionFeedback(reorder, R.string.chat_list_session_action_failed)
        }
    }
    val pinnedIds = pinned.map { it.id }
    itemsIndexed(
        items = pinned,
        key = { _, session -> "pinned_${session.id}" },
        contentType = { _, _ -> "pinned_session" },
    ) { index, session ->
        val raised = pins.raised(session.id)
        val placement = MuseMotion.tween<IntOffset>(MuseAnimation.FAST_NORMAL_MS)
        SectionGroupRow(
            index = index,
            total = pinned.size,
            modifier = Modifier
                .animateItem(
                    fadeInSpec = null,
                    placementSpec = if (pins.dragged == session.id) null else placement,
                    fadeOutSpec = null,
                )
                .onSizeChanged { pins.resize(session.id, it.height) }
                .zIndex(if (raised) 1f else 0f)
                .offset { IntOffset(0, pins.offset(session.id).roundToInt()) },
        ) {
            PinnedTaskRow(
                session = session,
                index = index,
                pinnedIds = pinnedIds,
                folders = folders,
                onSelect = onSelect,
                actions = actions,
                pins = pins,
                listState = listState,
                sourceIds = sourceIds,
                canReorder = !reorder.pending && pinned.size > 1 && (pins.preview == null || pins.dragged != null),
                onReorderPinned = onReorderPinned,
                classic = classic,
            )
        }
    }
}

@Composable
private fun PinnedTaskRow(
    listState: LazyListState,
    pins: PinnedPlacement,
    sourceIds: List<String>,
    session: SessionEntity,
    index: Int,
    pinnedIds: List<String>,
    folders: List<FolderEntity>,
    onSelect: (String) -> Unit,
    actions: ConversationListActions,
    canReorder: Boolean,
    onReorderPinned: (List<String>) -> Unit,
    classic: Boolean,
) {
    val dragging = pins.dragged == session.id
    var focused by remember(session.id) { mutableStateOf(false) }
    val reorderLabel = stringResource(R.string.chat_list_reorder)
    val moveUp = stringResource(R.string.assistant_move_up)
    val moveDown = stringResource(R.string.assistant_move_down)
    val saveOrder by rememberUpdatedState(onReorderPinned)
    fun moveTo(target: Int): Boolean {
        if (!canReorder || pins.dragged != null || index == target || target !in pinnedIds.indices) return false
        return pins.move(pinnedIds, index, target, saveOrder)
    }
    TaskItem(
        shape = sectionItemShape(index, pinnedIds.size),
        session = session,
        folders = folders,
        onSelect = onSelect,
        actions = actions,
        pinnedIds = pinnedIds,
        classic = classic,
        modifier = Modifier.fillMaxWidth(),
        reorderControl = if (pinnedIds.size > 1) {
            {
                Box(
                    modifier = Modifier
                        .size(MuseIconSizes.touchTarget)
                        .clip(CircleShape)
                        .background(if (dragging || focused) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                        .onFocusChanged { focused = it.isFocused }
                        .onKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) false
                            else if (!canReorder) event.key == Key.DirectionUp || event.key == Key.DirectionDown
                            else when (event.key) {
                                Key.DirectionUp -> moveTo(index - 1)
                                Key.DirectionDown -> moveTo(index + 1)
                                else -> false
                            }
                        }
                        .focusable()
                        .semantics {
                            stateDescription = "${index + 1} / ${pinnedIds.size}"
                            contentDescription = reorderLabel
                            customActions = buildList {
                                if (canReorder && pins.dragged == null && index > 0) add(CustomAccessibilityAction(moveUp) { moveTo(index - 1) })
                                if (canReorder && pins.dragged == null && index < pinnedIds.lastIndex) add(CustomAccessibilityAction(moveDown) { moveTo(index + 1) })
                            }
                        }
                        .pointerInput(session.id, sourceIds, canReorder) {
                            if (!canReorder) return@pointerInput
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    pins.begin(session.id, sourceIds, listState.pinHeights(session.id, sourceIds))
                                },
                                onDrag = { change, delta ->
                                    change.consume()
                                    pins.drag(session.id, delta.y)
                                },
                                onDragEnd = { pins.finish(session.id, false, saveOrder) },
                                onDragCancel = { pins.finish(session.id, true, saveOrder) },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MuseIcons.gripVertical,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                }
            }
        } else {
            null
        },
    )
}

private fun LazyListScope.recentSectionItems(
    recent: List<SessionEntity>,
    folders: List<FolderEntity>,
    onSelect: (String) -> Unit,
    actions: ConversationListActions,
    onCreate: (() -> Unit)?,
    classic: Boolean,
) {
    item(key = "section_recent_title") {
        ConversationSectionTitle(
            if (classic) R.string.widget_recent_sessions else R.string.chat_list_section_recent,
            classic,
        )
    }
    if (recent.isEmpty()) {
        item(key = "section_recent_empty") {
            SectionGroupRow(index = 0, total = 1) {
                if (onCreate == null) {
                    Text(
                        text = stringResource(R.string.chat_list_no_recent_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(MusePaddings.screen),
                    )
                } else {
                    MuseCapsuleButton(
                        text = stringResource(R.string.home_drawer_mode_new_task),
                        onClick = onCreate,
                        variant = IosCapsuleButtonVariant.Text,
                        labelMaxLines = 2,
                    )
                }
            }
        }
    } else {
        itemsIndexed(recent, key = { _, session -> "recent_${session.id}" }) { index, session ->
            // E5 (H4): 最近会话区列表项入场/位移动画
            Box(museAnimateItem()) {
                SectionGroupRow(index = index, total = recent.size) {
                    TaskItem(
                        shape = sectionItemShape(index, recent.size),
                        session = session,
                        folders = folders,
                        onSelect = onSelect,
                        actions = actions,
                        classic = classic,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TaskItem(
    session: SessionEntity,
    folders: List<FolderEntity>,
    onSelect: (String) -> Unit,
    actions: ConversationListActions,
    shape: androidx.compose.ui.graphics.Shape = MuseShapes.extraLarge,
    modifier: Modifier = Modifier,
    pinnedIds: List<String> = emptyList(),
    reorderControl: (@Composable () -> Unit)? = null,
    classic: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    val title = sessionTitleText(session)
    val moreActions = stringResource(R.string.chat_list_item_more_actions, title)
    val interruptedText = stringResource(R.string.msg_interrupted_note)
    val truncatedText = stringResource(R.string.err_reply_truncated)
    val missingReplyText = stringResource(R.string.chat_reply_missing)
    ConversationRowActions(session, title, folders, actions, pinnedIds) { openMenu ->
        if (classic) {
            val preview = sessionPreviewText(session.lastMessagePreview, interruptedText, truncatedText, missingReplyText)
            ClassicConversationRow(
                title = title,
                preview = preview.ifBlank { formatTaskStatus(session) },
                updatedAt = session.updatedAt,
                leadingIcon = if (session.pinned) MuseIcons.pin else MuseIcons.chat,
                titleModifier = Modifier.museSharedElement(key = "session-title-${session.id}"),
                moreActions = moreActions,
                onClick = { onSelect(session.id) },
                onLongClick = {
                    MuseHaptics.heavy(haptic)
                    openMenu()
                },
                reorderControl = reorderControl,
                modifier = modifier,
            )
        } else {
            Row(
                modifier = modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clip(shape)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(end = MuseSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f)
                        .heightIn(min = MuseIconSizes.touchTarget)
                        .combinedClickable(
                            onClick = { onSelect(session.id) },
                            role = Role.Button,
                            onLongClickLabel = moreActions,
                            onLongClick = {
                                MuseHaptics.heavy(haptic)
                                openMenu()
                            },
                        )
                        .padding(start = MusePaddings.screen, end = MusePaddings.contentGap, top = MuseSpacing.xs, bottom = MuseSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    TaskStatusDot(session = session)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodyLargeStrong,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.museSharedElement(key = "session-title-${session.id}"),
                        )
                        val preview = sessionPreviewText(session.lastMessagePreview, interruptedText, truncatedText, missingReplyText)
                        val isRecentlyUpdated = System.currentTimeMillis() - session.updatedAt < TimeUnit.HOURS.toMillis(24)
                        Text(
                            text = if (preview.isNotBlank()) preview else formatTaskStatus(session),
                            style = if (isRecentlyUpdated) MaterialTheme.typography.bodySmallStrong else MaterialTheme.typography.bodySmall,
                            color = if (isRecentlyUpdated) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (reorderControl == null) {
                        Text(
                            text = formatTime(session.updatedAt),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                MuseTactileButton(icon = MuseIcons.moreHorizontal, contentDescription = moreActions, onClick = openMenu)
                reorderControl?.invoke()
            }
        }
    }
}

@Composable
internal fun FolderDestinationSheet(
    title: String,
    folders: List<FolderEntity>,
    destinations: List<FolderEntity>,
    rootAction: String?,
    failure: Int,
    onDismiss: () -> Unit,
    onSelect: suspend (String?) -> Boolean,
) {
    val foldersById = remember(folders) { folders.associateBy { it.id } }
    val action = rememberListAction()
    fun select(id: String?) = action.submit(onDismiss) { onSelect(id) }
    MuseBottomSheet(
        onDismissRequest = { if (!action.pending) onDismiss() },
        canDismiss = { !action.pending },
        headerContent = {
            Text(title, style = MaterialTheme.typography.titleMedium)
            ListActionFeedback(action, failure)
        },
    ) {
        if (rootAction == null && destinations.isEmpty()) {
            Text(stringResource(R.string.command_palette_no_results), style = MaterialTheme.typography.bodyMedium)
        }
        if (rootAction != null) {
            MuseActionSheetRow(text = rootAction, icon = MuseIcons.arrowRight, enabled = !action.pending, onClick = { select(null) })
        }
        destinations.forEach { folder ->
            val path = remember(folder.id, foldersById) { folderDisplayPath(folder.id, foldersById) }
            MuseActionSheetRow(
                text = path ?: folder.name,
                icon = MuseIcons.folder,
                maxLines = Int.MAX_VALUE,
                enabled = !action.pending,
                onClick = { select(folder.id) },
            )
        }
    }
}

@Composable
internal fun ListNameDialog(
    title: String,
    initialName: String,
    actionLabel: String,
    fieldLabel: String = stringResource(R.string.chat_list_folder_name_placeholder),
    onDismiss: () -> Unit,
    onSave: suspend (String) -> Boolean,
) {
    var name by rememberSaveable { mutableStateOf(initialName) }
    val action = rememberListAction()
    val close = { if (!action.pending) onDismiss() }
    MuseDialog(
        onDismissRequest = close,
        title = title,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                MuseTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(fieldLabel) },
                    singleLine = true,
                    enabled = !action.pending,
                )
                ListActionFeedback(action, R.string.common_save_failed)
            }
        },
        confirmText = actionLabel,
        confirmEnabled = name.isNotBlank() && !action.pending,
        onConfirm = { action.submit(onDismiss) { onSave(name.trim()) } },
        onDismiss = close,
    )
}

/**
 * 前端修复 (性能-1): 文件夹区 — LazyColumn 顶层平铺。
 * 标题单独 item;每个文件夹独立 items(key=id) item,懒加载渲染。
 */
private fun LazyListScope.foldersSectionItems(
    folders: List<FolderEntity>,
    sessions: List<SessionEntity>,
    onSelect: (String) -> Unit,
    actions: ConversationListActions,
    onSelectFolder: (FolderEntity) -> Unit,
    onRenameFolder: suspend (String, String) -> Boolean,
    onMoveFolder: (suspend (String, String?) -> Boolean)?,
    onDeleteFolder: suspend (String) -> Boolean,
    classic: Boolean,
) {
    item(key = "section_folders_title") {
        ConversationSectionTitle(R.string.chat_list_section_folders, classic)
    }
    val sessionsByFolder = sessions.filterNot { it.externalA2aSession || it.isMiniPhone }.groupBy { it.folderId }
    flattenFolderTree(folders).forEach { treeItem ->
        val folder = treeItem.folder
        val folderSessions = sessionsByFolder[folder.id].orEmpty()
        item(key = "folder_${folder.id}", contentType = "folder") {
            Box(museAnimateItem()) {
                SectionGroupRow(index = 0, total = 1) {
                    ChatFolderRow(
                        folder = folder,
                        folders = folders,
                        sessionCount = folderSessions.size,
                        onMoveFolder = onMoveFolder,
                        depth = treeItem.depth,
                        onSelectFolder = onSelectFolder,
                        onRenameFolder = onRenameFolder,
                        onDeleteFolder = onDeleteFolder,
                    )
                }
            }
        }
        if (folder.expanded) {
            itemsIndexed(
                folderSessions,
                key = { _, session -> "folder_${folder.id}_session_${session.id}" },
                contentType = { _, _ -> "session" },
            ) { index, session ->
                SectionGroupRow(
                    index = index,
                    total = folderSessions.size,
                    modifier = Modifier.animateItem(
                        fadeInSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
                        placementSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
                        fadeOutSpec = null,
                    ),
                ) {
                    TaskItem(
                        shape = sectionItemShape(index, folderSessions.size),
                        session = session,
                        folders = folders,
                        onSelect = onSelect,
                        actions = actions,
                        classic = classic,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ChatFolderRow(
    folder: FolderEntity,
    folders: List<FolderEntity>,
    sessionCount: Int,
    onMoveFolder: (suspend (String, String?) -> Boolean)?,
    depth: Int = 0,
    onSelectFolder: (FolderEntity) -> Unit,
    onRenameFolder: suspend (String, String) -> Boolean,
    onDeleteFolder: suspend (String) -> Boolean,
) {
    var showMoveFolder by rememberSaveable { mutableStateOf(false) }
    var showFolderSheet by remember { mutableStateOf(false) }
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var showDeleteDialog by rememberSaveable { mutableStateOf(false) }

    val moveTargets = if ((showFolderSheet || showMoveFolder) && onMoveFolder != null) {
        remember(folders, folder.id, folder.parentId) {
            val byParent = folders.groupBy(FolderEntity::parentId)
            val excluded = buildSet {
                val remaining = ArrayDeque(listOf(folder.id))
                while (remaining.isNotEmpty()) {
                    val id = remaining.removeFirst()
                    if (add(id)) remaining.addAll(byParent[id].orEmpty().map(FolderEntity::id))
                }
            }
            flattenFolderTree(folders).map { it.folder }.filter { it.id !in excluded && it.id != folder.parentId }
        }
    } else {
        emptyList()
    }

    if (showMoveFolder && onMoveFolder != null) {
        FolderDestinationSheet(
            title = stringResource(R.string.chat_list_move_folder),
            folders = folders,
            destinations = moveTargets,
            rootAction = stringResource(R.string.chat_list_move_folder_root).takeIf { folder.parentId != null },
            failure = R.string.chat_list_move_folder_failed,
            onDismiss = { showMoveFolder = false },
            onSelect = { parentId -> onMoveFolder(folder.id, parentId) },
        )
    }

    if (showRenameDialog) {
        ListNameDialog(
            title = stringResource(R.string.chat_list_rename_folder_title),
            initialName = folder.name,
            actionLabel = stringResource(R.string.common_save),
            onDismiss = { showRenameDialog = false },
            onSave = { onRenameFolder(folder.id, it) },
        )
    }

    if (showDeleteDialog) {
        val action = rememberListAction()
        val close = { if (!action.pending) showDeleteDialog = false }
        MuseDialog(
            onDismissRequest = close,
            title = stringResource(R.string.chat_list_delete_folder_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    Text(stringResource(R.string.chat_list_delete_folder_confirm, folder.name))
                    ListActionFeedback(action, R.string.chat_message_delete_failed)
                }
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !action.pending,
            onConfirm = { action.submit({ showDeleteDialog = false }) { onDeleteFolder(folder.id) } },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = close,
            destructive = true,
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .combinedClickable(
                onClick = { onSelectFolder(folder) },
                onLongClick = { showFolderSheet = true },
            )
            .padding(
                start = MusePaddings.contentGap + MuseSpacing.sm * depth.coerceAtMost(4),
                end = MusePaddings.contentGap,
                top = MuseSpacing.xs,
                bottom = MuseSpacing.xs,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(MuseCornerRadius.SMALL.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = MuseIcons.folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
        }
        Spacer(Modifier.width(MusePaddings.screen))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = folder.name,
                style = MaterialTheme.typography.bodyLargeStrong,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(MusePaddings.contentGap))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // LAYOUT-01: 会话计数徽标只限行、不取宽（外层 Row 的标题列已 weight(1f)，
            // 这里的尾部槽位再取宽会反过来把它挤没）
            Text(
                text = sessionCount.toString(),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Box {
                MuseTactileButton(
                    icon = MuseIcons.moreHorizontal,
                    contentDescription = stringResource(R.string.chat_list_item_more_actions, folder.name),
                    onClick = { showFolderSheet = true },
                )
                if (showFolderSheet) {
                    FolderActionMenu(
                        onDismiss = { showFolderSheet = false },
                        onRename = { showRenameDialog = true },
                        onMove = if (onMoveFolder != null && (folder.parentId != null || moveTargets.isNotEmpty())) {
                            { showMoveFolder = true }
                        } else {
                            null
                        },
                        onDelete = { showDeleteDialog = true },
                    )
                }
            }
        }
    }
}

/** 文件夹长按菜单。 */
@Composable
private fun FolderActionMenu(onDismiss: () -> Unit, onRename: () -> Unit, onMove: (() -> Unit)?, onDelete: () -> Unit) {
    MuseAnchoredMenu(expanded = true, onDismissRequest = onDismiss, alignEnd = true) {
        MuseActionSheetRow(
            icon = MuseIcons.edit,
            text = stringResource(R.string.chat_list_rename),
            onClick = {
                onRename()
                onDismiss()
            },
        )
        if (onMove != null) {
            MuseActionSheetRow(
                icon = MuseIcons.folder,
                text = stringResource(R.string.chat_list_move_folder),
                onClick = {
                    onMove()
                    onDismiss()
                },
            )
        }
        MuseActionSheetRow(
            icon = MuseIcons.trash,
            text = stringResource(R.string.common_delete),
            contentColor = MaterialTheme.colorScheme.error,
            onClick = {
                onDelete()
                onDismiss()
            },
        )
    }
}

/** 知识库入口卡片。空状态显示添加提示，有文档时显示知识库名称。 */
@Composable
private fun KnowledgeEntryCard(docCount: Int, onClick: () -> Unit, modifier: Modifier = Modifier) {
    CardGroup(
        title = { Text(stringResource(R.string.chat_list_section_knowledge)) },
        modifier = modifier.fillMaxWidth(),
    ) {
        item(
            onClick = onClick,
            leadingContent = {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(MuseCornerRadius.SMALL.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        // CHAT-16: 统一"+"样式 — 图标区固定 Book,仅在尾部保留一个操作箭头/加号
                        imageVector = MuseIcons.book,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            },
            headlineContent = {
                Text(
                    text = stringResource(R.string.chat_list_knowledge_title),
                    style = MaterialTheme.typography.bodyLargeStrong,
                )
            },
            supportingContent = {
                Text(
                    text = if (docCount == 0) {
                        stringResource(R.string.chat_list_knowledge_empty)
                    } else {
                        stringResource(R.string.chat_list_knowledge_count, docCount)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            trailingContent = {
                Icon(
                    // 统一用箭头：空状态下卡片文案已经写着「点击添加文档」，
                    // 尾部再挂一个 `+` 等于同一个动作说了两遂。
                    imageVector = MuseIcons.chevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp),
                )
            },
        )
    }
}

/**
 * CHAT-16: 会话标题兜底 — 空标题或占位省略号("…")一律回退为「新会话」。
 * 历史导入数据可能把标题存成 "…",直接显示像坏数据。
 */
@Composable
private fun sessionTitleText(session: SessionEntity): String {
    val fallback = stringResource(R.string.chat_new_session)
    return io.zer0.muse.data.session.displaySessionTitle(session.title, fallback)
}

/** 任务状态推断(后端暂无状态字段,由前端按活动度推断)。 */
private enum class TaskStatus { IN_PROGRESS, PENDING, COMPLETED }

private fun inferTaskStatus(session: SessionEntity, now: Long): TaskStatus {
    // 只建了会话、一条消息都没有 -> 还没开始
    if (session.lastMessagePreview.isBlank() || session.messageCount <= 0) return TaskStatus.PENDING
    val dayMillis = TimeUnit.DAYS.toMillis(1)
    val threeDays = dayMillis * 3
    val age = (now - session.updatedAt).coerceAtLeast(0L)
    // 超过 3 天未更新 -> 已完成
    if (age >= threeDays) return TaskStatus.COMPLETED
    // 有消息又还在三天窗口内 -> 进行中（原来这里还分"消息数 >=2"，
    // 只发过一句的会话被塞回"待确认"，用户看到的是一个没有来由的状态词）
    return TaskStatus.IN_PROGRESS
}

@Composable
private fun TaskStatusDot(session: SessionEntity) {
    // 状态点只表达会话生命周期，不再把“未读”粗暴染成红色。
    // 未读数量已经由进入会话后的跳转提示表达，列表红点会让普通新消息看起来像错误。
    val status = remember(session.id, session.updatedAt, session.messageCount) {
        inferTaskStatus(session, System.currentTimeMillis())
    }
    TaskStatusDot(status = status)
}

@Composable
private fun TaskStatusDot(status: TaskStatus) {
    val (color, description) = when (status) {
        TaskStatus.IN_PROGRESS -> MaterialTheme.colorScheme.primary to stringResource(R.string.chat_list_status_in_progress)
        TaskStatus.PENDING -> MaterialTheme.colorScheme.tertiary to stringResource(R.string.chat_list_status_pending)
        TaskStatus.COMPLETED -> MaterialTheme.colorScheme.outline to stringResource(R.string.common_done)
    }
    Box(
        modifier = Modifier
            .size(10.dp)
            .clip(CircleShape)
            .background(color)
            .semantics { contentDescription = description },
    )
}

@Composable
private fun formatTaskStatus(session: SessionEntity): String {
    val status = inferTaskStatus(session, System.currentTimeMillis())
    return when (status) {
        TaskStatus.IN_PROGRESS -> stringResource(R.string.chat_list_status_in_progress)
        TaskStatus.PENDING -> stringResource(R.string.chat_list_status_pending)
        TaskStatus.COMPLETED -> stringResource(R.string.common_done)
    }
}

// H-CL1: SimpleDateFormat 提为文件级 lazy val 复用
private val chatListSdf by lazy {
    MuseDateFormats.dateTimeShort()
}

@Composable
private fun formatTime(timestamp: Long): String {
    if (timestamp <= 0) return ""
    val now = System.currentTimeMillis()
    val diff = now - timestamp
    val dayMillis = TimeUnit.DAYS.toMillis(1)
    return when {
        diff < TimeUnit.MINUTES.toMillis(1) -> stringResource(R.string.chat_list_time_just_now)
        diff < TimeUnit.HOURS.toMillis(1) -> stringResource(R.string.chat_list_time_minutes_ago, diff / TimeUnit.MINUTES.toMillis(1))
        diff < dayMillis -> stringResource(R.string.chat_list_time_hours_ago, diff / TimeUnit.HOURS.toMillis(1))
        diff < dayMillis * 2 -> stringResource(R.string.chat_list_time_yesterday)
        diff < dayMillis * 7 -> stringResource(R.string.chat_list_time_days_ago, diff / dayMillis)
        else -> chatListSdf.format(Date(timestamp))
    }
}

/**
 * 列表工具行 — 提供"已归档""新建文件夹""多选编辑"三个入口。
 * 归档入口让右滑归档后的恢复承诺有落点;文件夹与多选入口分别接通分组能力与批量操作。
 * 归档入口常驻(含 0):它是恢复路径的唯一入口,出现/消失会让人记不住位置。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ListToolbarRow(
    archivedCount: Int,
    onOpenArchived: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    onCreateFolder: () -> Unit,
    onEdit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth().padding(top = MusePaddings.sectionGap),
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        // 入口常驻,不在归档数为 0 时藏起来:右滑归档的 toast 承诺"可到「已归档」中恢复",
        // 而第一次归档之前那个入口根本不存在,承诺对用户不成立;出现/消失的入口也让人记不住位置。
        ChatListToolbarAction(
            icon = MuseIcons.archive,
            label = stringResource(R.string.chat_list_archived_entry, archivedCount),
            onClick = onOpenArchived,
        )
        ChatListToolbarAction(
            icon = MuseIcons.trash,
            label = stringResource(R.string.recently_deleted_title),
            onClick = onOpenRecentlyDeleted,
        )
        ChatListToolbarAction(
            icon = MuseIcons.folderPlus,
            label = stringResource(R.string.chat_list_new_folder),
            onClick = onCreateFolder,
        )
        ChatListToolbarAction(
            icon = MuseIcons.edit,
            label = stringResource(R.string.common_edit),
            onClick = onEdit,
        )
    }
}

/** U-7/U-22: 工具行动作按钮(图标 + 文案)。 */
@Composable
private fun ChatListToolbarAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MuseShapes.medium,
        // v2.0: 工具行属于次级操作 — 从主色实心降为 tonal(低饱和容器),
        // 避免与发送键/选中态抢视觉权重(原先两个实心胶囊过重)。
        color = MuseActionColors.tonalContainer,
        contentColor = MuseActionColors.tonalContent,
        modifier = Modifier.heightIn(min = 36.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MuseActionColors.tonalContent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MuseActionColors.tonalContent,
            )
        }
    }
}

internal enum class ChatListEditOperation { Archive, Delete }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChatListEditMode(
    sessions: List<SessionEntity>,
    selectedIds: Set<String>,
    isApplying: Boolean,
    failedCount: Int,
    onToggleSelect: (String) -> Unit,
    onChangeSelectAll: (Boolean) -> Unit,
    onExit: () -> Unit,
    onApply: (ChatListEditOperation) -> Unit,
    modifier: Modifier = Modifier,
) {
    val allSelected = sessions.isNotEmpty() && selectedIds.size == sessions.size
    val canApply = selectedIds.isNotEmpty() && !isApplying
    var showDeleteConfirm by remember { mutableStateOf(false) }
    val selectedCount = selectedIds.size
    if (showDeleteConfirm) {
        MuseDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = stringResource(R.string.chat_list_delete_session_title),
            content = {
                Text(
                    text = pluralStringResource(
                        R.plurals.chat_list_edit_delete_confirm,
                        selectedCount,
                        selectedCount,
                    ),
                )
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = canApply,
            onConfirm = {
                showDeleteConfirm = false
                onApply(ChatListEditOperation.Delete)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showDeleteConfirm = false },
        )
    }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(vertical = MusePaddings.tightGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Text(
                text = stringResource(R.string.chat_list_edit_selected, selectedCount),
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            MuseTextAction(
                text = stringResource(R.string.chat_list_edit_exit),
                onClick = onExit,
            )
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth().padding(bottom = MusePaddings.tightGap),
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            MuseTextAction(
                text = stringResource(if (allSelected) R.string.chat_list_edit_clear_selection else R.string.chat_list_edit_select_all),
                enabled = sessions.isNotEmpty() && !isApplying,
                onClick = { onChangeSelectAll(!allSelected) },
            )
            MuseTextAction(
                text = stringResource(R.string.chat_list_edit_archive),
                enabled = canApply,
                onClick = { onApply(ChatListEditOperation.Archive) },
            )
            MuseTextAction(
                text = stringResource(R.string.common_delete),
                enabled = canApply,
                destructive = true,
                onClick = { showDeleteConfirm = true },
            )
        }
        if (isApplying) {
            Box(
                modifier = Modifier.fillMaxWidth().padding(vertical = MusePaddings.tightGap),
                contentAlignment = Alignment.Center,
            ) {
                io.zer0.muse.ui.common.state.MuseSpinner(size = MuseIconSizes.iconSmall)
            }
        } else if (failedCount > 0) {
            Text(
                text = stringResource(R.string.chat_list_edit_unfinished, failedCount),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(bottom = MusePaddings.contentGap).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        MuseDivider()
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(bottom = MusePaddings.contentGap),
        ) {
            itemsIndexed(sessions, key = { _, s -> "edit_${s.id}" }) { _, session ->
                EditModeRow(
                    session = session,
                    selected = session.id in selectedIds,
                    enabled = !isApplying,
                    onClick = { onToggleSelect(session.id) },
                )
            }
        }
    }
}

@Composable
private fun EditModeRow(session: SessionEntity, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .background(
                if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f) else Color.Transparent,
            )
            .toggleable(value = selected, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() })
            .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.itemGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseCheckbox(checked = selected, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(MusePaddings.screen))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = sessionTitleText(session),
                style = MaterialTheme.typography.bodyLargeStrong,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = formatTime(session.updatedAt),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
