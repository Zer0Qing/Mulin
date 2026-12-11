package io.zer0.muse.ui.screen

import io.zer0.muse.ui.chat.CommandEntry
import io.zer0.muse.ui.settings.SettingsSearchRecord
import io.zer0.muse.ui.settings.rememberMatchingSettings
import io.zer0.muse.ui.settings.settingsSearchItems
import io.zer0.muse.ui.theme.MuseInlineTextStyles
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.session.folderDisplayPath
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.isSameDay
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyMediumStrong
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * v0.45: 独立全局搜索页。
 *
 * 从首页右上角搜索按钮进入,右滑入场。功能:
 *  - 顶部搜索框(自动聚焦)
 *  - 无输入:大面积空白空状态 + 热门搜索建议 chip
 *  - 有输入时按会话、消息和本地资料工具切换:
 *      - Tab=会话:展示会话标题/最后预览匹配结果
 *      - Tab=消息内容:展示消息内容匹配结果(FTS4/LIKE + 关键词黄色高亮),
 *        点击跳转对应会话并传 messageId 用于滚动定位 + 短暂高亮
 *
 * 数据源:
 *  - Tab=会话:对 state.sessions 做内存 contains 过滤
 *  - Tab=消息内容:走 [ChatViewModel.searchMessageContent](SessionRepository.searchMessageContentFlow,
 *    FTS4 snippet + LIKE 兜底)
 *
 * v2.x: 新增 [onOpenMessage] 回调,Tab=消息内容 点击消息项时触发,
 * MainActivity 据此 switchSession + setTargetMessage 后回到 HOME,
 * ChatScreen 监听 targetMessageId 滚动定位 + 短暂高亮。
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun SearchScreen(
    onBack: () -> Unit,
    onOpenSession: suspend (String) -> Boolean,
    /**
     * v2.x: Tab=消息内容 点击消息项跳转回调。
     * @param sessionId 目标会话 id
     * @param messageId 目标消息 id(用于 ChatScreen 滚动定位)
     * @param query 搜索关键词(用于 MessageBubble 内文本高亮)
     */
    onOpenMessage: suspend (sessionId: String, messageId: String, query: String) -> Boolean,
    onConversationOpened: () -> Unit,
    onOpenKnowledge: (String, String) -> Unit,
    onOpenPlugin: (io.zer0.muse.ui.navigation.InstalledPluginRoute) -> Unit,
    onOpenTask: (String) -> Unit,
    viewModel: ChatViewModel = koinInject(),
    onOpenMcp: ((String) -> Unit)? = null,
    onOpenSetting: ((SettingsSearchRecord) -> Unit)? = null,
    shortcuts: List<CommandEntry> = emptyList(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val query = state.searchQuery
    val commandMode = shortcuts.isNotEmpty() && isExplicitSearchCommand(query)
    val commandState = if (commandMode) {
        rememberSearchCommands(query, viewModel, shortcuts, allowChatCommands = !state.isAgentMode && state.currentSessionId != null)
    } else {
        null
    }
    // v2.x: 当前搜索 Tab(0=会话, 1=消息内容)
    val searchTab = state.searchTab
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val libraryScroll = key(query) { rememberLazyListState() }
    val scope = rememberCoroutineScope()
    var openingResult by remember { mutableStateOf(false) }
    var openFailed by remember(query, searchTab) { mutableStateOf(false) }
    var openJob by remember { mutableStateOf<Job?>(null) }
    val leaveSearch = {
        focusManager.clearFocus()
        keyboard?.hide()
        openJob?.cancel()
        onBack()
    }
    BackHandler(enabled = openingResult, onBack = leaveSearch)

    fun openConversation(open: suspend () -> Boolean) {
        if (openingResult) return
        openingResult = true
        openFailed = false
        focusManager.clearFocus()
        keyboard?.hide()
        openJob = scope.launch {
            try {
                if (open()) onConversationOpened() else openFailed = true
            } finally {
                openingResult = false
            }
        }
    }
    val openMessage: (String, String, String) -> Unit = { sessionId, messageId, keyword ->
        openConversation { onOpenMessage(sessionId, messageId, keyword) }
    }

    val submit: () -> Unit = {
        focusManager.clearFocus()
        keyboard?.hide()
        commandState?.execute?.invoke()
    }

    // 输入变化时(去抖 300ms)触发搜索
    // v2.x: 根据 searchTab 切换走 search() 或 searchMessageContent()
    LaunchedEffect(query, searchTab, commandMode) {
        if (query.isBlank()) {
            viewModel.clearSearch()
        } else if (!commandMode && searchTab != 2) {
            delay(300)
            if (searchTab == 1) {
                viewModel.searchMessageContent()
            } else {
                viewModel.search()
            }
        }
    }

    SearchPageScaffold(
        query = query,
        placeholder = stringResource(R.string.search_placeholder),
        onQueryChange = viewModel::updateSearchQuery,
        onClear = { viewModel.clearSearch() },
        onSubmit = submit,
        onBack = leaveSearch,
        inputEnabled = !openingResult && commandState?.running != true,
        clearEnabled = !openingResult,
        imeAction = if (commandMode) ImeAction.Go else ImeAction.Search,
    ) {
        if (query.isNotBlank() && !commandMode) {
            MusePageTabs(
                tabs = listOf(
                    stringResource(if (onOpenSetting == null) R.string.search_tab_sessions else R.string.search_tab_all),
                    stringResource(R.string.search_tab_message_content),
                    stringResource(R.string.search_tab_library),
                ),
                selectedIndex = searchTab,
                onSelect = viewModel::switchSearchTab,
                modifier = Modifier.padding(horizontal = MuseSpacing.sm),
                enabled = !openingResult,
            )
        }

        if (openingResult) {
            MuseSpinner(modifier = Modifier.align(Alignment.CenterHorizontally).padding(MuseSpacing.xs))
        }
        if (openFailed) {
            Text(
                text = stringResource(R.string.chat_open_session_failed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(MusePaddings.screen).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        if (commandState != null) {
            SearchCommandResults(
                state = commandState,
                onPick = { command -> viewModel.updateSearchQuery(command) },
                onExecute = submit,
            )
        } else if (query.isBlank()) {
            SearchEmptyHint(
                stringResource(if (shortcuts.isEmpty()) R.string.search_empty_hint else R.string.search_entry_hint),
            )
        } else if (searchTab == 2) {
            LibrarySearchResults(
                query = query,
                listState = libraryScroll,
                onOpenMessage = openMessage,
                onOpenKnowledge = { documentId ->
                    if (!openingResult) {
                        focusManager.clearFocus()
                        keyboard?.hide()
                        onOpenKnowledge(documentId, query)
                    }
                },
                onOpenPlugin = { if (!openingResult) onOpenPlugin(it) },
                onOpenTask = { if (!openingResult) onOpenTask(it) },
                onOpenMcp = onOpenMcp?.let { open -> { if (!openingResult) open(it) } },
            )
        } else {
            PullToRefreshBox(
                isRefreshing = if (searchTab == 0) state.isSearching else state.isSearchingMessages,
                onRefresh = {
                    if (searchTab == 1) viewModel.searchMessageContent() else viewModel.search()
                },
                modifier = Modifier.fillMaxSize(),
            ) {
                if (searchTab == 0) {
                    // Tab=会话:会话标题/预览匹配 + 消息内容匹配
                    SearchResults(
                        query = query,
                        sessions = state.sessions,
                        folders = state.folders,
                        messageResults = state.searchResults,
                        isSearching = state.isSearching,
                        searchError = state.searchError,
                        onRetry = { viewModel.search() },
                        onOpenSetting = onOpenSetting?.let { open ->
                            { record ->
                                if (!openingResult) {
                                    focusManager.clearFocus()
                                    keyboard?.hide()
                                    open(record)
                                }
                            }
                        },
                        onOpenSession = { id -> openConversation { onOpenSession(id) } },
                        onOpenMessage = openMessage,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    // Tab=消息内容:展示 FTS4 snippet 结果,点击跳转传 messageId
                    MessageSearchResults(
                        query = query,
                        messageResults = state.messageResults,
                        isSearching = state.isSearchingMessages,
                        searchError = state.searchError,
                        onRetry = { viewModel.searchMessageContent() },
                        onOpenMessage = openMessage,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/** Tab=会话 搜索结果:会话标题/预览匹配 + 消息内容匹配(参考图样式)。 */
@Composable
private fun SearchResults(
    query: String,
    sessions: List<io.zer0.muse.data.session.SessionEntity>,
    folders: List<io.zer0.muse.data.session.FolderEntity>,
    messageResults: List<io.zer0.muse.data.session.SearchResult>,
    isSearching: Boolean,
    searchError: String? = null,
    onRetry: () -> Unit = {},
    onOpenSetting: ((SettingsSearchRecord) -> Unit)?,
    onOpenSession: (String) -> Unit,
    onOpenMessage: (sessionId: String, messageId: String, query: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val settingsResults = if (onOpenSetting == null) emptyList() else rememberMatchingSettings(query)
    // M-SS1: 用 remember 缓存过滤结果,避免每次 recomposition 重复计算(原实现每次都重新 filter)
    val matchedSessions = remember(sessions, query) {
        filterSearchSessions(sessions, query)
    }
    val uniqueMessageResults = remember(messageResults) { uniqueSearchResults(messageResults) }
    val foldersById = remember(folders) { folders.associateBy { it.id } }

    val hasAny = matchedSessions.isNotEmpty() || uniqueMessageResults.isNotEmpty() || settingsResults.isNotEmpty()
    if (!hasAny && searchError != null) {
        MuseErrorStateBox(message = searchError, onRetry = onRetry, modifier = modifier)
        return
    }

    // 搜索中且无结果:居中 loading
    if (!hasAny && isSearching) {
        Box(
            modifier = modifier,
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MuseLoadingState()
                Text(
                    text = stringResource(R.string.search_searching),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    // 无匹配结果
    if (!hasAny && !isSearching) {
        SearchNoResults(modifier)
        return
    }

    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = MusePaddings.screen,
            vertical = 8.dp,
        ),
    ) {
        // 会话结果 section
        if (matchedSessions.isNotEmpty()) {
            item(key = "section_sessions") { SectionTitle(stringResource(R.string.search_section_sessions)) }
            itemsIndexed(
                matchedSessions,
                key = { index, session -> "session_${session.id}_$index" },
            ) { _, session ->
                Box(modifier = museAnimateItem()) {
                    // 标题不能只用 ifBlank 兜底：像「...」这类无意义内容不算空，
                    // 会原样渲染成一个省略号，用户看不出是哪条会话。
                    // 这里要求至少两个非标点字符，否则回退到预览首句。
                    val rawTitle = session.title.trim()
                    val meaningfulTitle = rawTitle.takeIf { candidate ->
                        candidate.count { it.isLetterOrDigit() } >= 2
                    }
                    val fallbackPreview = session.lastMessagePreview
                        .trim()
                        .lineSequence()
                        .firstOrNull()
                        ?.take(20)
                        ?.takeIf { it.isNotBlank() }
                    SessionResultRow(
                        title = meaningfulTitle
                            ?: fallbackPreview
                            ?: stringResource(R.string.chat_new_session),
                        preview = session.lastMessagePreview,
                        location = remember(session.folderId, foldersById) { folderDisplayPath(session.folderId, foldersById) },
                        updatedAt = session.updatedAt,
                        onClick = { onOpenSession(session.id) },
                    )
                }
            }
        }
        if (onOpenSetting != null && settingsResults.isNotEmpty()) {
            item(key = "section_settings") { SectionTitle(stringResource(R.string.settings_screen_title)) }
            settingsSearchItems(settingsResults, onOpenSetting)
        }
        if (searchError != null) {
            item(key = "conversation_search_error") {
                MuseErrorStateBox(message = searchError, onRetry = onRetry)
            }
        }
        // 消息内容 section(FTS 结果)
        if (uniqueMessageResults.isNotEmpty()) {
            item(key = "section_messages") { SectionTitle(stringResource(R.string.search_section_messages)) }
            itemsIndexed(
                uniqueMessageResults,
                key = { index, result -> "msg_${result.messageId}_$index" },
            ) { _, result ->
                Box(modifier = museAnimateItem()) {
                    MessageSearchResultRow(
                        sessionTitle = result.sessionTitle,
                        content = result.content,
                        fallbackSnippet = result.contentSnippet,
                        query = query,
                        timestamp = result.createdAt,
                        onClick = { onOpenMessage(result.sessionId, result.messageId, query) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelSmallStrong,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}

/** 会话结果项:左侧聊天气泡图标 + 标题 + 副标题(预览/来源 · 相对时间)。 */
@Composable
private fun SessionResultRow(title: String, preview: String, location: String?, updatedAt: Long, onClick: () -> Unit) {
    val context = LocalContext.current
    val timeText = remember(updatedAt, context) { formatSearchRelativeTime(updatedAt, context) }
    val subtitle = listOfNotNull(location, timeText, preview.takeIf(String::isNotBlank)).joinToString(" · ")
    Surface(
        onClick = onClick,
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            io.zer0.muse.ui.theme.MuseBorderWidth.hairline,
            MaterialTheme.colorScheme.outlineVariant,
        ),
        shadowElevation = MuseElevation.none,
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = MuseIcons.chat,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMediumStrong,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
}

// ── v2.x: Tab=消息内容 搜索结果展示 ──────────────────────────────────

/**
 * v2.x: Tab=消息内容 搜索结果列表。
 *
 * 展示 [SearchResult] 列表(会话标题 + 内容片段(高亮)+ 时间),
 * 点击调用 [onOpenMessage] 跳转对应会话并传 messageId 用于滚动定位 + 短暂高亮。
 *
 * 片段高亮:[SearchResult.contentSnippet] 由 FTS4 snippet() 生成,匹配 token 以 [ ] 包裹,
 * [buildHighlightedSnippet] 解析后给匹配部分加半透明黄色背景。
 *
 * 空结果 + 搜索中:居中 loading;空结果 + 非搜索中:无匹配提示。
 */
@Composable
private fun MessageSearchResults(
    query: String,
    messageResults: List<io.zer0.muse.data.session.SearchResult>,
    isSearching: Boolean,
    searchError: String? = null,
    onRetry: () -> Unit = {},
    onOpenMessage: (sessionId: String, messageId: String, query: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    // v1.0.62: 统一错误态优先于 loading/空态展示
    if (searchError != null) {
        MuseErrorStateBox(
            message = searchError,
            onRetry = onRetry,
            modifier = modifier,
        )
        return
    }
    // 无结果 + 搜索中:居中大号 loading + 文案
    if (messageResults.isEmpty() && isSearching) {
        Box(
            modifier = modifier,
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MuseLoadingState()
                Text(
                    text = stringResource(R.string.search_searching),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    // 无结果 + 非搜索中:无匹配提示
    if (messageResults.isEmpty() && !isSearching) {
        Box(
            modifier = modifier,
            contentAlignment = Alignment.Center,
        ) {
            io.zer0.muse.ui.common.state.MuseEmptyState(
                icon = MuseIcons.search,
                title = stringResource(R.string.search_no_result),
            )
        }
        return
    }

    val uniqueMessageResults = remember(messageResults) { uniqueSearchResults(messageResults) }
    LazyColumn(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(
            horizontal = MusePaddings.screen,
            vertical = 8.dp,
        ),
    ) {
        // 搜索中时顶部显示小号 loading + 文案(结果已有但仍在追加)
        if (isSearching) {
            item(key = "loading") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseSpinner(
                        size = 20.dp,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.search_searching),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item(key = "section_messages_content") { SectionTitle(stringResource(R.string.search_section_message_content)) }
        itemsIndexed(
            uniqueMessageResults,
            key = { index, result -> "msg_content_${result.messageId}_$index" },
        ) { _, result ->
            // 任务 2:Tab=消息内容结果项 — 优先用原文提取前后 2 句上下文 + 关键词高亮
            MessageSearchResultRow(
                sessionTitle = result.sessionTitle,
                content = result.content,
                fallbackSnippet = result.contentSnippet,
                query = query,
                timestamp = result.createdAt,
                onClick = { onOpenMessage(result.sessionId, result.messageId, query) },
            )
        }
    }
}

internal fun filterSearchSessions(
    sessions: List<io.zer0.muse.data.session.SessionEntity>,
    query: String,
): List<io.zer0.muse.data.session.SessionEntity> = sessions
    .filter {
        !it.externalA2aSession && !it.isMiniPhone && it.deletedAt == null &&
            (it.title.contains(query, ignoreCase = true) || it.lastMessagePreview.contains(query, ignoreCase = true))
    }
    .distinctBy { it.id }
    .take(20)

internal fun uniqueSearchResults(results: List<io.zer0.muse.data.session.SearchResult>): List<io.zer0.muse.data.session.SearchResult> =
    results.distinctBy { it.messageId }

/**
 * 任务 2:统一的消息搜索结果行(Tab=会话/消息内容 共用)。
 *
 * 展示:
 *  - 顶部行:会话名(左侧,权重 1f + 省略号)+ 时间(右侧,labelSmall)
 *  - 底部:前后 2 句上下文,匹配关键词半透明黄色背景 + 加粗高亮
 *
 * 上下文来源优先级:
 *  1. [content](原文)非空 → 用 [extractContext] 提取前后 2 句,用 [buildHighlightedText] 高亮 query
 *  2. 否则(FTS4 snippet 路径)→ 用 [fallbackSnippet],用 [buildHighlightedSnippet] 解析 [xxx] 标记
 *
 * @param sessionTitle 会话标题
 * @param content 消息原文(可能为空 — FTS4 snippet 路径不返回原文时)
 * @param fallbackSnippet FTS4 snippet 含 [xxx] 标记的片段(content 为空时用)
 * @param query 搜索关键词(用于高亮)
 * @param timestamp 消息创建时间戳
 * @param onClick 点击回调(跳转对应会话 + 滚动到 messageId)
 */
@Composable
private fun MessageSearchResultRow(
    sessionTitle: String,
    content: String,
    fallbackSnippet: String,
    query: String,
    timestamp: Long,
    onClick: () -> Unit,
) {
    // 任务 2:优先用原文提取前后 2 句上下文,无原文时用 FTS4 snippet([xxx] 标记)
    val displayText = remember(content, fallbackSnippet, query) {
        if (content.isNotBlank()) {
            extractContext(content, query, sentencesAround = 2)
        } else {
            fallbackSnippet
        }
    }
    // 任务 2:高亮 — 原文可用时直接用 query 高亮;否则解析 FTS4 snippet 的 [xxx] 标记
    // v1.0.52: 高亮色从主题状态色读取,不再硬编码裸色
    val highlightColor = MaterialTheme.statusColors.highlight
    val annotatedText = remember(displayText, content, query, highlightColor) {
        if (content.isNotBlank()) {
            buildHighlightedText(displayText, query, highlightColor)
        } else {
            buildHighlightedSnippet(displayText, highlightColor)
        }
    }
    Surface(
        onClick = onClick,
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            io.zer0.muse.ui.theme.MuseBorderWidth.hairline,
            MaterialTheme.colorScheme.outlineVariant,
        ),
        shadowElevation = MuseElevation.none,
        tonalElevation = 0.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
        ) {
            // 顶部行:会话名 + 时间(右侧)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = io.zer0.muse.data.session.displaySessionTitle(
                        sessionTitle,
                        stringResource(R.string.chat_new_session),
                    ),
                    style = MaterialTheme.typography.bodyMediumStrong,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.size(8.dp))
                val context = LocalContext.current
                Text(
                    text = remember(timestamp, context) { formatSearchTimestamp(timestamp, context) },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // 任务 2:前后 2 句上下文 + 关键词高亮(maxLines=3 容纳更长上下文)
            if (annotatedText.isNotEmpty()) {
                Text(
                    text = annotatedText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
        }
    }
}

/**
 * 任务 2:从 [content] 原文提取匹配 [query] 所在句的前后 [sentencesAround] 句上下文。
 *
 * 按 [。！？.!?\n] 切句(保留分隔符),找到匹配所在句后取前后各 [sentencesAround] 句拼接。
 * 匹配位置找不到时回退取前 (2*sentencesAround+1) 句。
 *
 * 用于搜索结果项展示上下文,让用户在点击前判断是否为目标消息。
 */
/** 句末标点切句正则(中文 。！？ + ASCII .!? + 换行),零宽断言保留分隔符在句尾。 */
private val SENTENCE_SPLIT_REGEX = "(?<=[。！？.!?\n])".toRegex()

private fun extractContext(content: String, query: String, sentencesAround: Int = 2): String {
    if (content.isBlank()) return ""
    // 按句末标点切句,保留分隔符在句尾
    val sentences = content.split(SENTENCE_SPLIT_REGEX).filter { it.isNotBlank() }
    if (sentences.isEmpty()) return content.take(200)

    val matchIdx = content.indexOf(query, ignoreCase = true)
    // 找到匹配所在句的索引(逐句累加长度,直到覆盖 matchIdx)
    var matchSentenceIdx = 0
    if (matchIdx >= 0) {
        var pos = 0
        for ((i, s) in sentences.withIndex()) {
            if (matchIdx < pos + s.length) {
                matchSentenceIdx = i
                break
            }
            pos += s.length
            matchSentenceIdx = i
        }
    }
    val startIdx = (matchSentenceIdx - sentencesAround).coerceAtLeast(0)
    val endIdx = (matchSentenceIdx + sentencesAround + 1).coerceAtMost(sentences.size)
    val context = sentences.subList(startIdx, endIdx).joinToString("").trim()
    return context.ifBlank { content.take(200) }
}

/**
 * 任务 2:把 [text] 中所有匹配 [query] 的子串(大小写不敏感)用半透明黄色背景 + 加粗高亮。
 *
 * 用于搜索结果项展示原文上下文时高亮关键词。
 */
private fun buildHighlightedText(text: String, query: String, highlightColor: Color): AnnotatedString {
    if (query.isBlank()) return buildAnnotatedString { append(text) }
    return buildAnnotatedString {
        var idx = 0
        while (idx < text.length) {
            val found = text.indexOf(query, idx, ignoreCase = true)
            if (found < 0) {
                append(text.substring(idx))
                break
            }
            if (found > idx) {
                append(text.substring(idx, found))
            }
            withStyle(MuseInlineTextStyles.emphasis.copy(background = highlightColor)) {
                append(text.substring(found, found + query.length))
            }
            idx = found + query.length
        }
    }
}

/**
 * v2.x: 把 FTS4 snippet 的 [xxx] 标记转换为 AnnotatedString,
 * 匹配部分加半透明黄色背景(Color(0x66FFEB3B))。
 *
 * snippet() 生成片段格式:"前缀[匹配]后缀",可能含多个 [xxx] 段。
 * 解析时把 [ ] 标记剥离,在原匹配文本上应用 SpanStyle。
 */
private fun buildHighlightedSnippet(snippet: String, highlightColor: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < snippet.length) {
        val start = snippet.indexOf('[', i)
        if (start < 0) {
            // 剩余全部为普通文本
            append(snippet.substring(i))
            break
        }
        if (start > i) {
            append(snippet.substring(i, start))
        }
        val end = snippet.indexOf(']', start)
        if (end < 0) {
            // 未闭合的 '[' 原样输出,避免吞字符
            append(snippet.substring(start))
            break
        }
        val matched = snippet.substring(start + 1, end)
        withStyle(SpanStyle(background = highlightColor)) {
            append(matched)
        }
        i = end + 1
    }
}

/** v2.x: 格式化时间戳为相对时间(刚刚 / N分钟前 / 今天 HH:mm / 昨天 / MM-dd)。 */
private fun formatSearchTimestamp(timestamp: Long, context: Context): String = formatSearchRelativeTime(timestamp, context)

/** 搜索列表相对时间格式化(今天 HH:mm / 昨天 / MM-dd)。 */
private fun formatSearchRelativeTime(timestamp: Long, context: Context): String {
    if (timestamp <= 0) return ""
    val now = System.currentTimeMillis()
    val diff = now - timestamp
    val dayMillis = TimeUnit.DAYS.toMillis(1)
    val timeSdf = SimpleDateFormat(MuseDateFormats.TIME_SHORT, Locale.getDefault())
    val dateSdf = MuseDateFormats.dateShort()
    val calNow = java.util.Calendar.getInstance().apply { timeInMillis = now }
    val calTarget = java.util.Calendar.getInstance().apply { timeInMillis = timestamp }
    val isSameDay = calNow.get(java.util.Calendar.YEAR) == calTarget.get(java.util.Calendar.YEAR) &&
        calNow.get(java.util.Calendar.DAY_OF_YEAR) == calTarget.get(java.util.Calendar.DAY_OF_YEAR)
    val isYesterday = calNow.get(java.util.Calendar.YEAR) == calTarget.get(java.util.Calendar.YEAR) &&
        calNow.get(java.util.Calendar.DAY_OF_YEAR) - calTarget.get(java.util.Calendar.DAY_OF_YEAR) == 1
    return when {
        diff < TimeUnit.MINUTES.toMillis(1) -> context.getString(R.string.chat_list_time_just_now)
        diff < TimeUnit.HOURS.toMillis(1) -> context.getString(R.string.chat_list_time_minutes_ago, diff / TimeUnit.MINUTES.toMillis(1))
        isSameDay -> context.getString(R.string.search_time_today, timeSdf.format(Date(timestamp)))
        isYesterday -> context.getString(R.string.search_time_yesterday, timeSdf.format(Date(timestamp)))
        diff < dayMillis * 7 -> context.getString(R.string.chat_list_time_days_ago, diff / dayMillis)
        else -> dateSdf.format(Date(timestamp))
    }
}
