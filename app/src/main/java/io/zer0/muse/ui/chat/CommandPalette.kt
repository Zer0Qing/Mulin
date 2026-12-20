package io.zer0.muse.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.data.session.SearchResult
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.museModalScrim
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.labelMediumStrong
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 首页快捷命令和 Ctrl+K 共用此面板。
 *
 * 两种模式自动识别:
 *  - 未输入或以 `/` 开头时列出可执行动作，Enter 执行。
 *  - 其他:即时搜索模式,复用 [ChatViewModel.search]/[searchMessageContent]
 *    (FTS4 + LIKE 回退),同时展示会话结果与消息结果;点击复用既有
 *    [ChatViewModel.switchSession]/[openMessageFromSearch] 跳转链路。
 *
 * 与独立搜索页并存(深度三域搜索保留,面板内提供 /search 入口跳转)。
 * 键盘:↑/↓ 选择、Enter 执行、Esc 关闭。
 */
// 屏幕级 Dialog:键盘分发 + 命令/搜索双模式分派为固有分支结构,复杂度仅超阈值 1。
@Suppress("CyclomaticComplexMethod")
@Composable
internal fun CommandPalette(
    onDismiss: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenChat: () -> Unit,
    viewModel: ChatViewModel = koinInject(),
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedIndex by remember { mutableStateOf(0) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    var openFailed by remember(query) { mutableStateOf(false) }
    val isCommandMode = query.isBlank() || query.startsWith("/")

    // 防抖搜索(复用 ChatViewModel 的 search/searchMessageContent,与 SearchScreen 同链路)
    LaunchedEffect(query) {
        if (!isCommandMode) {
            delay(300)
            viewModel.updateSearchQuery(query)
            viewModel.search()
            viewModel.searchMessageContent()
        } else {
            viewModel.clearSearch()
        }
    }

    val commands = homeShortcutCommands(onNewChat, onOpenSettings, onOpenSearch)
    // 命令模式过滤
    val visibleCommands = if (isCommandMode) {
        commands.filter { query.isBlank() || it.command.startsWith(query, ignoreCase = true) }
    } else {
        emptyList()
    }
    // 搜索结果可能按消息命中返回同一会话多次,命令面板只展示一次会话入口。
    val matchesQuery = !isCommandMode && query == state.searchQuery
    val searchError = state.searchError.takeIf { matchesQuery }
    val messageError = state.messageSearchError.takeIf { matchesQuery }
    val showSearchResults = matchesQuery
    val sessionResults = remember(showSearchResults, state.searchResults) {
        if (showSearchResults) state.searchResults.distinctBy { it.sessionId } else emptyList()
    }
    val messageResults = remember(showSearchResults, state.messageResults) {
        if (showSearchResults) state.messageResults.distinctBy { it.messageId } else emptyList()
    }
    val totalItems = visibleCommands.size + sessionResults.size + messageResults.size

    // 执行选中条目:统一解析目标后执行(命令 / 会话跳转 / 消息跳转)。
    @Suppress("CyclomaticComplexMethod")
    fun execute() {
        if (opening) return
        val command = visibleCommands.getOrNull(selectedIndex)
        if (command != null) {
            onDismiss()
            command.action()
            return
        }
        val index = selectedIndex - visibleCommands.size
        val session = sessionResults.getOrNull(index)
        val message = messageResults.getOrNull(index - sessionResults.size)
        val sessionId = (session ?: message)?.sessionId ?: return
        opening = true
        openFailed = false
        scope.launch {
            try {
                if (viewModel.openSearchResult(sessionId, message?.messageId, query)) {
                    onDismiss()
                    onOpenChat()
                } else {
                    openFailed = true
                }
            } finally {
                opening = false
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        Box(Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .museModalScrim()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
            Column(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.largeGap)
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionUp -> {
                                if (totalItems > 0) selectedIndex = (selectedIndex - 1 + totalItems) % totalItems
                                true
                            }
                            Key.DirectionDown -> {
                                if (totalItems > 0) selectedIndex = (selectedIndex + 1) % totalItems
                                true
                            }
                            Key.Enter -> {
                                if (totalItems > 0) execute() else Unit
                                true
                            }
                            Key.Escape -> {
                                onDismiss()
                                true
                            }
                            else -> false
                        }
                    },
            ) {
                // v2.0.1: 椭圆（胶囊）搜索栏 — 半透明玻璃感（比设置页吸顶玻璃更实，透出更少）。
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.pill,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.86f),
                    tonalElevation = 0.dp,
                ) {
                    PaletteSearchField(
                        query = query,
                        isCommandMode = isCommandMode,
                        enabled = !opening,
                        onQueryChange = { newValue ->
                            query = newValue
                            selectedIndex = 0
                        },
                        onClear = {
                            query = ""
                            selectedIndex = 0
                        },
                        onExecute = { execute() },
                    )
                }
                if (opening) MuseSpinner(modifier = Modifier.align(Alignment.CenterHorizontally).padding(MusePaddings.tightGap))
                if (openFailed) {
                    Text(
                        text = stringResource(R.string.chat_open_session_failed),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(MusePaddings.tightGap),
                    )
                }
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = MusePaddings.contentGap),
                    shape = MuseShapes.semiLarge,
                    color = MaterialTheme.colorScheme.surface,
                    tonalElevation = 6.dp,
                ) {
                    PaletteResultList(
                        query = query,
                        isCommandMode = isCommandMode,
                        visibleCommands = visibleCommands,
                        sessionResults = sessionResults,
                        messageResults = messageResults,
                        selectedIndex = selectedIndex,
                        isSearching = !isCommandMode && (!matchesQuery || state.isSearching || state.isSearchingMessages),
                        searchError = searchError,
                        messageError = messageError,
                        onRetrySearch = viewModel::search,
                        onRetryMessages = viewModel::searchMessageContent,
                        onSelect = { index ->
                            selectedIndex = index
                            execute()
                        },
                    )
                }
            }
        }
    }
}

/** 输入行:图标 + 输入框 + 清空按钮。 */
@Composable
private fun PaletteSearchField(
    query: String,
    isCommandMode: Boolean,
    enabled: Boolean,
    onQueryChange: (String) -> Unit,
    onClear: () -> Unit,
    onExecute: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        Icon(
            imageVector = if (isCommandMode) MuseIcons.sliders else MuseIcons.search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            enabled = enabled,
            textStyle = MaterialTheme.typography.bodyLarge.copy(
                color = MaterialTheme.colorScheme.onSurface,
            ),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { onExecute() }),
            decorationBox = { innerTextField ->
                Box {
                    if (query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.command_palette_placeholder),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    innerTextField()
                }
            },
            modifier = Modifier
                .weight(1f)
                .padding(vertical = MusePaddings.tightGap),
        )
        if (query.isNotEmpty()) {
            MuseTactileButton(
                icon = MuseIcons.x,
                onClick = onClear,
                contentDescription = stringResource(R.string.common_clear),
                enabled = enabled,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                iconSize = MuseIconSizes.iconSmall,
            )
        }
    }
}

/** 结果列表:命令 / 会话 / 消息三段渲染。 */
@Composable
private fun PaletteResultList(
    query: String,
    isCommandMode: Boolean,
    visibleCommands: List<CommandEntry>,
    sessionResults: List<SearchResult>,
    messageResults: List<SearchResult>,
    selectedIndex: Int,
    // CHAT-15: 搜索中 / 失败态
    isSearching: Boolean,
    searchError: String?,
    messageError: String?,
    onRetrySearch: () -> Unit,
    onRetryMessages: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    // 空标题的历史数据不该露出一串 UUID —— 与任务列表同一兜底口径。
    val untitledSessionTitle = stringResource(R.string.chat_new_session)
    val listState = rememberLazyListState()
    // CHAT-15: 键盘上下选中时滚动跟随 — 按 LazyColumn 实际条目顺序(含 section 标题)换算索引。
    LaunchedEffect(
        selectedIndex,
        searchError,
        messageError,
        isCommandMode,
        query,
        visibleCommands.size,
        sessionResults.size,
        messageResults.size,
    ) {
        val target = when {
            isCommandMode && selectedIndex in visibleCommands.indices -> selectedIndex + 1
            selectedIndex in sessionResults.indices -> selectedIndex + 1
            selectedIndex - sessionResults.size in messageResults.indices ->
                selectedIndex + 1 + if (sessionResults.isEmpty()) 0 else 1
            else -> null
        }
        if (target != null) {
            listState.animateScrollToItem(target + listOfNotNull(searchError, messageError).size)
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 420.dp),
    ) {
        if (isCommandMode) {
            item(key = "commands_header") {
                PaletteSectionHeader(stringResource(R.string.command_palette_commands))
            }
            itemsIndexed(
                visibleCommands,
                key = { index, entry -> "command_${entry.command}_$index" },
                contentType = { _, _ -> "command_entry" },
            ) { index, entry ->
                // v2.x: 动效补齐 — 结果行入场(令牌 animateItem)
                Box(museAnimateItem()) {
                    CommandRow(
                        icon = entry.icon,
                        label = stringResource(entry.labelRes),
                        detail = entry.command,
                        selected = selectedIndex == index,
                        onClick = { onSelect(index) },
                    )
                }
            }
            if (visibleCommands.isEmpty()) {
                item(key = "commands_empty") {
                    PaletteEmpty(stringResource(R.string.command_palette_no_results))
                }
            }
        } else {
            // 一路失败时保留另一路命中，重试也只重启失败的查询。
            if (searchError != null) {
                item(key = "search_error") {
                    PaletteError(message = stringResource(R.string.command_palette_sessions) + " · " + searchError, onRetry = onRetrySearch)
                }
            }
            if (messageError != null) {
                item(key = "message_error") {
                    PaletteError(
                        message = stringResource(R.string.command_palette_messages) + " · " + messageError,
                        onRetry = onRetryMessages,
                    )
                }
            }
            if (isSearching && sessionResults.isEmpty() && messageResults.isEmpty()) {
                item(key = "search_loading") {
                    PaletteLoading()
                }
            } else {
                if (sessionResults.isNotEmpty()) {
                    item(key = "sessions_header") {
                        PaletteSectionHeader(stringResource(R.string.command_palette_sessions))
                    }
                    itemsIndexed(
                        sessionResults,
                        key = { index, session -> "s_${session.sessionId}_$index" },
                    ) { index, session ->
                        // v2.x: 动效补齐 — 结果行入场(令牌 animateItem)
                        Box(museAnimateItem()) {
                            CommandRow(
                                icon = MuseIcons.search,
                                label = displaySessionTitle(session.sessionTitle, untitledSessionTitle),
                                detail = stringResource(R.string.command_palette_open_session),
                                selected = selectedIndex == visibleCommands.size + index,
                                onClick = { onSelect(visibleCommands.size + index) },
                            )
                        }
                    }
                }
                if (messageResults.isNotEmpty()) {
                    item(key = "messages_header") {
                        PaletteSectionHeader(stringResource(R.string.command_palette_messages))
                    }
                    itemsIndexed(
                        messageResults,
                        key = { index, message -> "m_${message.messageId}_$index" },
                    ) { index, message ->
                        // v2.x: 动效补齐 — 结果行入场(令牌 animateItem)
                        Box(museAnimateItem()) {
                            CommandRow(
                                icon = MuseIcons.search,
                                label = displaySessionTitle(message.sessionTitle, untitledSessionTitle),
                                detail = io.zer0.muse.transformer.InternalMarkupSanitizer.plainTextPreview(message.contentSnippet),
                                selected = selectedIndex == visibleCommands.size + sessionResults.size + index,
                                onClick = { onSelect(visibleCommands.size + sessionResults.size + index) },
                            )
                        }
                    }
                }
                if (searchError == null && messageError == null && sessionResults.isEmpty() && messageResults.isEmpty()) {
                    item(key = "search_empty") {
                        PaletteEmpty(stringResource(R.string.command_palette_no_results))
                    }
                }
            }
        }
    }
}

/** CHAT-15: 命令面板搜索中状态 — 防抖/查询期间不再误显示「无匹配结果」。 */
@Composable
private fun PaletteLoading() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MusePaddings.largeGap),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseSpinner(
            size = MuseIconSizes.iconSmall,
        )
    }
}

/** CHAT-15: 命令面板搜索失败态 — 展示错误并可重试。 */
@Composable
private fun PaletteError(message: String, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(MusePaddings.largeGap),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        MuseCapsuleButton(
            text = stringResource(R.string.common_retry),
            onClick = onRetry,
            variant = IosCapsuleButtonVariant.Text,
            fillWidth = false,
        )
    }
}

/** 命令面板条目(斜杠命令)。 */
internal fun homeShortcutCommands(onNewChat: () -> Unit, onOpenSettings: () -> Unit, onOpenSearch: () -> Unit): List<CommandEntry> = listOf(
    CommandEntry("/new", R.string.command_palette_new_chat, MuseIcons.plus, onNewChat),
    CommandEntry("/settings", R.string.command_palette_settings, MuseIcons.sliders, onOpenSettings),
    CommandEntry("/search", R.string.home_drawer_global_search, MuseIcons.search, onOpenSearch),
)

internal data class CommandEntry(
    val command: String,
    val labelRes: Int,
    val icon: ImageVector,
    val action: () -> Unit,
)

/** 结果区小节标题。 */
@Composable
private fun PaletteSectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelMediumStrong,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.tightGap),
    )
}

/** 单行结果项(选中态高亮)。 */
@Composable
private fun CommandRow(icon: ImageVector, label: String, detail: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(
                if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                } else {
                    Color.Transparent
                },
            )
            .padding(horizontal = MusePaddings.contentGap, vertical = MusePaddings.itemGap),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(MusePaddings.tightGap))
    }
}

/** 空结果提示。 */
@Composable
private fun PaletteEmpty(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(MusePaddings.contentGap),
    )
}
