package io.zer0.muse.ui.screen

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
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
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.groupchat.GroupChatListEntry
import io.zer0.muse.data.groupchat.GroupChatMessageDao
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.data.session.folderDisplayPath
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.CommandEntry
import io.zer0.muse.ui.chat.SelectionBranchAndLocatorContract
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.navigation.InstalledPluginRoute
import io.zer0.muse.ui.settings.SettingsActionId
import io.zer0.muse.ui.settings.SettingsEntryAction
import io.zer0.muse.ui.settings.SettingsSearchRecord
import io.zer0.muse.ui.settings.rememberMatchingSettings
import io.zer0.muse.ui.settings.settingsSearchItems
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseInlineTextStyles
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun SearchScreen(
    onBack: () -> Unit,
    onOpenSession: suspend (String) -> Boolean,
    onOpenMessage: suspend (sessionId: String, messageId: String, query: String) -> Boolean,
    onConversationOpened: () -> Unit,
    onOpenKnowledge: (String, String) -> Unit,
    onOpenPlugin: (io.zer0.muse.ui.navigation.InstalledPluginRoute) -> Unit,
    onOpenTask: (String) -> Unit,
    viewModel: ChatViewModel = koinInject(),
    onOpenMcp: ((String) -> Unit)? = null,
    onOpenSetting: ((SettingsSearchRecord) -> Unit)? = null,
    settingsBusyAction: SettingsActionId? = null,
    shortcuts: List<CommandEntry> = emptyList(),
    includeLibraryInAll: Boolean = false,
    onOpenGroupChat: ((String) -> Unit)? = null,
    onOpenGroupMessage: ((groupId: String, messageId: String, query: String?) -> Unit)? = null,
    onOpenFavorite: ((String) -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val query = state.searchQuery
    val commandMode = shortcuts.isNotEmpty() && isExplicitSearchCommand(query)
    val commandState = if (commandMode) {
        rememberSearchCommands(query, viewModel, shortcuts, allowChatCommands = !state.isAgentMode && state.currentSessionId != null)
    } else {
        null
    }
    val searchTab = state.searchTab
    val submitSignal = remember(viewModel, query, searchTab, commandMode) { CompletableDeferred<Unit>() }
    var localFilter by rememberSaveable { mutableStateOf(0) }
    val sessionOnly = searchTab == 0 && localFilter == 3
    val groupsOnly = searchTab == 0 && localFilter == 4
    val showGroups = onOpenGroupChat != null || onOpenGroupMessage != null || includeLibraryInAll
    var groupRetry by remember { mutableStateOf(0) }
    var groupPreviewId by rememberSaveable(query) { mutableStateOf<String?>(null) }
    val searchGroups = showGroups && searchTab == 0 && !sessionOnly && query.isNotBlank() && !commandMode
    val groupHits = if (searchGroups) {
        key(groupRetry) { rememberUi106FindGroupHits(query, groupRetry) }
    } else {
        Ui106FindGroupHits()
    }
    val groupMessagesDao = if (onOpenGroupMessage != null) koinInject<GroupChatMessageDao>() else null
    val favoriteSource = onOpenFavorite?.let { open ->
        FavoriteSearchSource(
            messages = state.favoriteMessages,
            loading = state.isFavoritesLoading,
            failed = state.favoritesError != null,
            open = open,
            retry = viewModel::retryLoadFavorites,
        )
    }
    val groupHistory = if (searchGroups && groupMessagesDao != null) {
        val result = rememberPublicGroupSearch(groupMessagesDao, query, groupRetry, submitSignal)
        GroupHistorySearch(
            hits = result?.getOrNull().orEmpty(),
            loading = result == null,
            failed = result?.isFailure == true,
        )
    } else {
        GroupHistorySearch()
    }
    val sessionId = if (state.isAgentMode) state.agentSessionId else state.currentSessionId
    val libraryContext = ScopedSearchContext(
        assistantId = state.currentAssistant?.id ?: "default",
        sessionId = sessionId.takeUnless { state.isSwitchingSession },
        agentSession = state.isAgentMode,
        ready = !state.isAssistantsLoading && !state.isSwitchingSession,
    )
    val groupScroll = key(query, "groups") { rememberLazyListState() }
    val allScroll = key(query, "all") { rememberLazyListState() }
    val sessionScroll = key(query, "sessions") { rememberLazyListState() }
    val messageScroll = key(query, "messages") { rememberLazyListState() }
    val sessionsById = remember(state.sessions) { state.sessions.associateBy { it.id } }
    val foldersById = remember(state.folders) { state.folders.associateBy { it.id } }
    val sourcePaths = remember(sessionsById, foldersById) {
        sessionsById.mapValues { (_, session) -> folderDisplayPath(session.folderId, foldersById) }
    }
    var waitingForFirstLookup by remember(submitSignal) { mutableStateOf(true) }
    var lookupStarted by remember(submitSignal) { mutableStateOf(false) }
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

    fun leaveSearchFocus() {
        focusManager.clearFocus()
        keyboard?.hide()
    }

    fun openConversation(open: suspend () -> Boolean) {
        if (openingResult) return
        openingResult = true
        openFailed = false
        openJob = scope.launch {
            try {
                val opened = open()
                ensureActive()
                if (opened) {
                    leaveSearchFocus()
                    onConversationOpened()
                } else {
                    openFailed = true
                }
            } finally {
                openingResult = false
            }
        }
    }
    val openMessage: (String, String, String) -> Unit = { sessionId, messageId, keyword ->
        openConversation { onOpenMessage(sessionId, messageId, keyword) }
    }

    val openGroupHistory: (PublicGroupSearchHit) -> Unit = { hit ->
        if (!openingResult && groupMessagesDao != null && onOpenGroupMessage != null) {
            openingResult = true
            openFailed = false
            openJob = scope.launch {
                try {
                    val current = groupMessagesDao.isPublicSearchResult(hit.groupId, hit.messageId)
                    ensureActive()
                    if (current) {
                        leaveSearchFocus()
                        onOpenGroupMessage(hit.groupId, hit.messageId, query)
                    } else {
                        openFailed = true
                        groupRetry++
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w("GlobalSearch", "Could not verify group message", error)
                    openFailed = true
                } finally {
                    openingResult = false
                }
            }
        }
    }

    fun startLookup(): Job? {
        val current = viewModel.state.value
        if (current.searchQuery != query || current.searchTab != searchTab) return null
        return if (searchTab == 1) viewModel.searchMessageContent() else viewModel.search()
    }

    var libraryRefresh by remember { mutableStateOf(0) }
    val refresh: () -> Unit = {
        groupRetry++
        libraryRefresh++
        if (lookupStarted) startLookup() else submitSignal.complete(Unit)
    }
    val submit: () -> Unit = {
        if (!openingResult) {
            leaveSearchFocus()
            if (commandState != null) commandState.execute() else submitSignal.complete(Unit)
        }
    }

    LaunchedEffect(submitSignal, sessionOnly, groupsOnly) {
        if (query.isBlank()) {
            if (viewModel.state.value.searchQuery == query) viewModel.clearSearch()
        } else if (!commandMode && searchTab != 2 && !sessionOnly && !groupsOnly) {
            awaitSearchSubmission(submitSignal)
            lookupStarted = true
            startLookup()?.join()
            waitingForFirstLookup = false
        }
    }

    // 网络恢复只重查当前词的失败来源，不连带重查资料、插件或群聊。
    val retryScope = !commandMode && !sessionOnly && !groupsOnly && query.isNotBlank() && lookupStarted
    val retryStillActive by rememberUpdatedState(retryScope)
    key(query, searchTab, retryScope) {
        OnNetworkRestored(enabled = retryScope && retryCurrentSearch(
            searchTab, state.searchError, state.isSearching, state.messageSearchError, state.isSearchingMessages,
        )) {
            scope.launch {
                val current = viewModel.state.value
                val stillFailed = retryCurrentSearch(
                    searchTab, current.searchError, current.isSearching, current.messageSearchError, current.isSearchingMessages,
                )
                if (retryStillActive && stillFailed) startLookup()
            }
        }
    }

    SearchPageScaffold(
        query = query,
        placeholder = stringResource(
            when {
                includeLibraryInAll -> R.string.global_search_scope
                onOpenSetting != null || showGroups -> R.string.search_placeholder
                else -> R.string.command_palette_placeholder
            },
        ),
        onQueryChange = { updated ->
            if (updated != query) openJob?.cancel()
            viewModel.updateSearchQuery(updated)
        },
        onClear = {
            localFilter = 0
            viewModel.clearSearch()
        },
        onSubmit = submit,
        onBack = leaveSearch,
        inputEnabled = commandState?.running != true,
        clearEnabled = !openingResult,
        imeAction = if (commandMode) ImeAction.Go else ImeAction.Search,
    ) {
        if (query.isNotBlank() && !commandMode) {
            Ui106SearchFilters(
                selection = if (searchTab == 0) localFilter else searchTab,
                showAll = onOpenSetting != null || includeLibraryInAll || showGroups,
                showGroups = showGroups,
                enabled = !openingResult,
                onSelect = { selection ->
                    localFilter = if (selection >= 3) selection else 0
                    viewModel.switchSearchTab(if (selection >= 3) 0 else selection)
                },
            )
        }

        if (openingResult) {
            MuseSpinner(
                modifier = Modifier.align(Alignment.CenterHorizontally)
                    .zIndex(1f)
                    .layout { measurable, constraints ->
                        val indicator = measurable.measure(constraints)
                        layout(indicator.width, 0) { indicator.placeRelative(0, 0) }
                    }
                    .padding(MuseSpacing.xs),
            )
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
            if (shortcuts.isNotEmpty()) SearchEmptyHint(stringResource(R.string.global_search_commands_hint))
        } else if (groupsOnly) {
            val hasGroups = groupHits.entries.isNotEmpty() || groupHistory.hits.isNotEmpty()
            when {
                !hasGroups && (groupHits.failed || groupHistory.failed) -> MuseErrorStateBox(
                    message = stringResource(R.string.groupchat_list_load_failed),
                    onRetry = { groupRetry++ },
                    modifier = Modifier.fillMaxSize(),
                )
                !hasGroups && (groupHits.loading || groupHistory.loading) -> SearchLoadingState(Modifier.fillMaxSize())
                !hasGroups -> SearchNoResults(Modifier.fillMaxSize(), showSearchTip = false)
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    state = groupScroll,
                    contentPadding = PaddingValues(horizontal = MusePaddings.screen),
                ) {
                    ui106FindGroupItems(groupHits.entries, query) {
                        if (!openingResult) {
                            focusManager.clearFocus()
                            keyboard?.hide()
                            groupPreviewId = it
                        }
                    }
                    publicGroupSearchRows(groupHistory.hits, query, openGroupHistory)
                    groupSearchStatusRows(groupHits, groupHistory) { groupRetry++ }
                }
            }
        } else if (searchTab == 2) {
            LibrarySearchResults(
                query = query,
                submitSignal = submitSignal,
                listState = libraryScroll,
                scopedContext = libraryContext,
                favoriteSource = favoriteSource,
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
            val results: @Composable () -> Unit = {
                if (searchTab == 0) {
                    SearchResults(
                        query = query,
                        sessions = state.sessions,
                        sourcePaths = sourcePaths,
                        messageResults = if (sessionOnly) emptyList() else state.searchResults,
                        listState = if (sessionOnly) sessionScroll else allScroll,
                        groupHits = groupHits,
                        groupHistory = groupHistory,
                        onOpenGroupHistory = openGroupHistory,
                        onRetryGroups = { groupRetry++ },
                        onSelectGroup = {
                            if (!openingResult) {
                                focusManager.clearFocus()
                                keyboard?.hide()
                                groupPreviewId = it
                            }
                        },
                        isSearching = !sessionOnly && (waitingForFirstLookup || state.isSearching),
                        searchError = state.searchError.takeUnless { sessionOnly },
                        onRetry = refresh,
                        submitSignal = submitSignal,
                        settingsBusyAction = settingsBusyAction,
                        onOpenSetting = onOpenSetting.takeUnless { sessionOnly }?.let { open ->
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
                        includeLibrary = includeLibraryInAll && !sessionOnly,
                        scopedContext = libraryContext,
                        libraryRefresh = libraryRefresh,
                        favoriteSource = favoriteSource,
                        onOpenKnowledge = { id ->
                            if (!openingResult) {
                                focusManager.clearFocus()
                                keyboard?.hide()
                                onOpenKnowledge(id, query)
                            }
                        },
                        onOpenPlugin = { if (!openingResult) onOpenPlugin(it) },
                        onOpenTask = { if (!openingResult) onOpenTask(it) },
                        onOpenMcp = onOpenMcp?.let { open -> { if (!openingResult) open(it) } },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    MessageSearchResults(
                        query = query,
                        messageResults = state.messageResults,
                        sourcePaths = sourcePaths,
                        listState = messageScroll,
                        isSearching = waitingForFirstLookup || state.isSearchingMessages,
                        searchError = state.messageSearchError,
                        onRetry = refresh,
                        onOpenMessage = openMessage,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            if (sessionOnly) {
                results()
            } else {
                PullToRefreshBox(
                    isRefreshing = if (searchTab == 0) state.isSearching else state.isSearchingMessages,
                    onRefresh = refresh,
                    modifier = Modifier.fillMaxSize(),
                ) { results() }
            }
        }
    }

    groupHits.entries.firstOrNull { it.id == groupPreviewId }?.let { group ->
        val preview = ui106FindGroupPreview(group.preview)
        MuseDialog(
            title = group.name,
            onDismissRequest = { groupPreviewId = null },
            dismissText = stringResource(R.string.common_close),
            confirmText = stringResource(R.string.ui106_find_open_group),
            onConfirm = onOpenGroupChat?.let { open ->
                {
                    groupPreviewId = null
                    focusManager.clearFocus()
                    keyboard?.hide()
                    open(group.id)
                }
            },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    if (preview.isNotBlank()) Text(preview, style = MaterialTheme.typography.bodyLarge)
                    Text(sessionHistoryTime(group.activityAt), style = MaterialTheme.typography.bodySmall)
                }
            },
        )
    }
}

@Composable
private fun SearchResults(
    query: String,
    sessions: List<io.zer0.muse.data.session.SessionEntity>,
    sourcePaths: Map<String, String?>,
    messageResults: List<io.zer0.muse.data.session.SearchResult>,
    listState: LazyListState,
    groupHits: Ui106FindGroupHits,
    groupHistory: GroupHistorySearch,
    onOpenGroupHistory: (PublicGroupSearchHit) -> Unit,
    onRetryGroups: () -> Unit,
    onSelectGroup: (String) -> Unit,
    isSearching: Boolean,
    searchError: String? = null,
    submitSignal: Deferred<Unit>,
    onRetry: () -> Unit = {},
    onOpenSetting: ((SettingsSearchRecord) -> Unit)?,
    settingsBusyAction: SettingsActionId?,
    onOpenSession: (String) -> Unit,
    onOpenMessage: (sessionId: String, messageId: String, query: String) -> Unit,
    modifier: Modifier = Modifier,
    includeLibrary: Boolean,
    scopedContext: ScopedSearchContext,
    libraryRefresh: Int,
    favoriteSource: FavoriteSearchSource?,
    onOpenKnowledge: (String) -> Unit,
    onOpenPlugin: (io.zer0.muse.ui.navigation.InstalledPluginRoute) -> Unit,
    onOpenTask: (String) -> Unit,
    onOpenMcp: ((String) -> Unit)?,
) {
    val settingsResults = if (onOpenSetting == null) emptyList() else rememberMatchingSettings(query, includePlugins = includeLibrary)
    val matchedSessions = remember(sessions, query, sourcePaths) { filterSearchSessions(sessions, query, sourcePaths) }
    val uniqueMessageResults = remember(messageResults) { uniqueSearchResults(messageResults) }
    // H33：把实际搜过的来源分开计数；正文没搜完时不报成“没有记录”。
    val titleSourceLabel = stringResource(R.string.search_section_sessions)
    val bodySourceLabel = stringResource(R.string.search_section_messages)
    val interruptedText = stringResource(R.string.msg_interrupted_note)
    val truncatedText = stringResource(R.string.err_reply_truncated)
    val missingReplyText = stringResource(R.string.chat_reply_missing)
    val scopeSummary = remember(query, matchedSessions.size, uniqueMessageResults.size, searchError, titleSourceLabel, bodySourceLabel, interruptedText, truncatedText, missingReplyText) {
        SelectionBranchAndLocatorContract.summarizeGlobalSearch(
            query,
            listOf(
                io.zer0.muse.ui.chat.SearchSourceOutcome.Succeeded(
                    sourceId = "local-title",
                    sourceKind = io.zer0.muse.ui.chat.SearchSourceKind.CONVERSATION_TITLE,
                    label = titleSourceLabel,
                    hits = matchedSessions.map { session ->
                        io.zer0.muse.ui.chat.SearchHit(
                            sourceId = "local-title",
                            sourceKind = io.zer0.muse.ui.chat.SearchSourceKind.CONVERSATION_TITLE,
                            itemId = session.id,
                            title = session.title,
                            snippet = io.zer0.muse.ui.chat.sessionPreviewText(
                                session.lastMessagePreview, interruptedText, truncatedText, missingReplyText,
                            ),
                            matchedField = io.zer0.muse.ui.chat.SearchMatchedField.TITLE,
                        )
                    },
                ),
                if (searchError != null) {
                    io.zer0.muse.ui.chat.SearchSourceOutcome.Failed(
                        sourceId = "local-body",
                        sourceKind = io.zer0.muse.ui.chat.SearchSourceKind.CONVERSATION_BODY,
                        label = bodySourceLabel,
                        reason = io.zer0.muse.ui.chat.SearchSourceFailureReason.TIMEOUT,
                        message = searchError,
                    )
                } else {
                    io.zer0.muse.ui.chat.SearchSourceOutcome.Succeeded(
                        sourceId = "local-body",
                        sourceKind = io.zer0.muse.ui.chat.SearchSourceKind.CONVERSATION_BODY,
                        label = bodySourceLabel,
                        hits = uniqueMessageResults.map { result ->
                            io.zer0.muse.ui.chat.SearchHit(
                                sourceId = "local-body",
                                sourceKind = io.zer0.muse.ui.chat.SearchSourceKind.CONVERSATION_BODY,
                                itemId = result.messageId,
                                title = result.sessionTitle,
                                snippet = result.contentSnippet,
                                matchedField = io.zer0.muse.ui.chat.SearchMatchedField.BODY,
                            )
                        },
                    )
                },
            ),
        )
    }
    val titleHitCount = scopeSummary.succeededSources.firstOrNull {
        it.sourceKind == io.zer0.muse.ui.chat.SearchSourceKind.CONVERSATION_TITLE
    }?.hitCount ?: 0
    val bodyHitCount = scopeSummary.succeededSources.firstOrNull {
        it.sourceKind == io.zer0.muse.ui.chat.SearchSourceKind.CONVERSATION_BODY
    }?.hitCount ?: 0
    val scopeLine = stringResource(R.string.audit05_search_scope_summary, titleHitCount, bodyHitCount) +
        if (scopeSummary.failedSources.isNotEmpty()) {
            " · " + stringResource(R.string.audit05_search_scope_body_incomplete)
        } else {
            ""
        }

    val hasAny = matchedSessions.isNotEmpty() || uniqueMessageResults.isNotEmpty() ||
        settingsResults.isNotEmpty() || groupHits.entries.isNotEmpty() || groupHistory.hits.isNotEmpty() ||
        groupHits.failed || groupHistory.failed
    if (!includeLibrary && !hasAny && searchError != null) {
        MuseErrorStateBox(message = searchError, onRetry = onRetry, modifier = modifier)
        return
    }

    if (!includeLibrary && !hasAny && (isSearching || groupHits.loading || groupHistory.loading)) {
        SearchLoadingState(modifier)
        return
    }

    if (!includeLibrary && !hasAny && !isSearching) {
        // 零命中时也告诉用户搜过哪几部分；正文检索失败不能写成“没有记录”。
        Column(modifier = modifier) {
            Text(
                text = scopeLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.xs),
            )
            SearchNoResults(Modifier.fillMaxSize(), showSearchTip = false)
        }
        return
    }

    val conversationResults: LazyListScope.() -> Unit = {
        item(key = "search_scope") {
            Text(
                text = scopeLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = MuseSpacing.xs),
            )
        }
        if (matchedSessions.isNotEmpty()) {
            item(key = "section_sessions") { Ui106FindHeading(stringResource(R.string.search_section_sessions), matchedSessions.size) }
            itemsIndexed(
                matchedSessions,
                key = { index, session -> "session_${session.id}_$index" },
            ) { _, session ->
                Box(modifier = museAnimateItem()) {
                    SessionResultRow(
                        title = displaySessionTitle(
                            session.title,
                            io.zer0.muse.ui.chat.sessionPreviewText(
                                session.lastMessagePreview, interruptedText, truncatedText, missingReplyText,
                            ).take(20).takeIf(String::isNotBlank) ?: stringResource(R.string.chat_new_session),
                        ),
                        preview = io.zer0.muse.ui.chat.sessionPreviewText(
                            session.lastMessagePreview, interruptedText, truncatedText, missingReplyText,
                        ),
                        query = query,
                        location = sourcePaths[session.id],
                        updatedAt = session.updatedAt,
                        onClick = { onOpenSession(session.id) },
                    )
                }
            }
        }
        if (onOpenSetting != null && settingsResults.isNotEmpty()) {
            item(key = "section_settings") { Ui106FindHeading(stringResource(R.string.settings_screen_title), settingsResults.size) }
            settingsSearchItems(settingsResults, settingsBusyAction, onOpenSetting)
        }
        if (uniqueMessageResults.isNotEmpty()) {
            item(key = "section_messages") { Ui106FindHeading(stringResource(R.string.search_section_messages), uniqueMessageResults.size) }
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
                        location = sourcePaths[result.sessionId],
                        onClick = { onOpenMessage(result.sessionId, result.messageId, query) },
                    )
                }
            }
        }
        ui106FindGroupItems(groupHits.entries, query, onSelectGroup)
        publicGroupSearchRows(groupHistory.hits, query, onOpenGroupHistory)
        groupSearchStatusRows(groupHits, groupHistory, onRetryGroups)
        if (searchError != null) {
            item("conversation_search_error") {
                MuseErrorStateBox(message = searchError, onRetry = onRetry)
            }
        }
    }
    if (includeLibrary) {
        LibrarySearchResults(
            query = query,
            submitSignal = submitSignal,
            listState = listState,
            modifier = modifier,
            scopedContext = scopedContext,
            refresh = libraryRefresh,
            favoriteSource = favoriteSource,
            onOpenMessage = onOpenMessage,
            onOpenKnowledge = onOpenKnowledge,
            onOpenPlugin = onOpenPlugin,
            onOpenTask = onOpenTask,
            onOpenMcp = onOpenMcp,
            beforeResults = conversationResults.takeIf { hasAny || searchError != null },
            shownPlugins = remember(settingsResults) {
                settingsResults.mapNotNull { record ->
                    (record.action as? SettingsEntryAction.Navigate)?.route as? InstalledPluginRoute
                }.toSet()
            },
            waitingForOtherResults = (isSearching && searchError == null) || groupHits.loading || groupHistory.loading,
        )
    } else {
        LazyColumn(
            modifier = modifier,
            state = listState,
            contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
            content = conversationResults,
        )
    }
}

private data class GroupHistorySearch(
    val hits: List<PublicGroupSearchHit> = emptyList(),
    val loading: Boolean = false,
    val failed: Boolean = false,
)

private fun LazyListScope.groupSearchStatusRows(
    groups: Ui106FindGroupHits,
    history: GroupHistorySearch,
    onRetry: () -> Unit,
) {
    if (groups.failed || history.failed) {
        item("group_search_error") {
            MuseErrorStateBox(message = stringResource(R.string.groupchat_list_load_failed), onRetry = onRetry)
        }
    } else if (history.loading) {
        item("group_history_loading") {
            MuseLoadingState(message = stringResource(R.string.search_searching))
        }
    }
}

private fun LazyListScope.ui106FindGroupItems(groups: List<GroupChatListEntry>, query: String, onSelect: (String) -> Unit) {
    if (groups.isEmpty()) return
    item("section_groups") { Ui106FindHeading(stringResource(R.string.groupchat_list_title), groups.size) }
    items(groups, key = { "search_group:${it.id}" }) { group ->
        val highlight = MaterialTheme.statusColors.highlight
        Ui106FindRow(
            title = buildHighlightedText(group.name, query, highlight),
            icon = MuseIcons.users,
            preview = buildHighlightedText(ui106FindGroupPreview(group.preview), query, highlight),
            metadata = ui106FindMetadata(group.preview?.senderName, sessionHistoryTime(group.activityAt)),
            onClick = { onSelect(group.id) },
        )
    }
}

@Composable
private fun SearchLoadingState(modifier: Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        MuseLoadingState(message = stringResource(R.string.search_searching))
    }
}

@Composable
private fun SessionResultRow(title: String, preview: String, query: String, location: String?, updatedAt: Long, onClick: () -> Unit) {
    val context = LocalContext.current
    val timeText = remember(updatedAt, context) { formatSearchRelativeTime(updatedAt, context) }
    val highlight = MaterialTheme.statusColors.highlight
    val annotatedTitle = remember(title, query, highlight) { buildHighlightedText(title, query, highlight) }
    val annotatedPreview = remember(preview, query, highlight) { buildHighlightedText(preview, query, highlight) }
    Ui106FindRow(
        title = annotatedTitle,
        icon = MuseIcons.chat,
        preview = annotatedPreview,
        metadata = ui106FindMetadata(location, timeText),
        onClick = onClick,
    )
}

@Composable
private fun MessageSearchResults(
    query: String,
    messageResults: List<io.zer0.muse.data.session.SearchResult>,
    sourcePaths: Map<String, String?>,
    listState: LazyListState,
    isSearching: Boolean,
    searchError: String? = null,
    onRetry: () -> Unit = {},
    onOpenMessage: (sessionId: String, messageId: String, query: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (searchError != null) {
        MuseErrorStateBox(
            message = searchError,
            onRetry = onRetry,
            modifier = modifier,
        )
        return
    }
    if (messageResults.isEmpty() && isSearching) {
        SearchLoadingState(modifier)
        return
    }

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
        state = listState,
        contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
    ) {
        if (isSearching) {
            item(key = "loading") {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(MuseSpacing.sm),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseSpinner(
                        size = MuseIconSizes.iconMedium,
                    )
                    Spacer(modifier = Modifier.width(MuseSpacing.sm))
                    Text(
                        text = stringResource(R.string.search_searching),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item(key = "section_messages_content") { Ui106FindHeading(stringResource(R.string.search_section_message_content), uniqueMessageResults.size) }
        itemsIndexed(
            uniqueMessageResults,
            key = { index, result -> "msg_content_${result.messageId}_$index" },
        ) { _, result ->
            MessageSearchResultRow(
                sessionTitle = result.sessionTitle,
                content = result.content,
                fallbackSnippet = result.contentSnippet,
                query = query,
                timestamp = result.createdAt,
                location = sourcePaths[result.sessionId],
                onClick = { onOpenMessage(result.sessionId, result.messageId, query) },
            )
        }
    }
}

internal fun filterSearchSessions(
    sessions: List<io.zer0.muse.data.session.SessionEntity>,
    query: String,
    sourcePaths: Map<String, String?> = emptyMap(),
): List<io.zer0.muse.data.session.SessionEntity> = sessions
    .filter {
        !it.externalA2aSession && !it.isMiniPhone && it.deletedAt == null &&
            ui106FindMatches(query, it.title, it.lastMessagePreview, sourcePaths[it.id])
    }
    .distinctBy { it.id }
    .take(20)

internal fun uniqueSearchResults(results: List<io.zer0.muse.data.session.SearchResult>): List<io.zer0.muse.data.session.SearchResult> =
    results.distinctBy { it.messageId }

@Composable
private fun MessageSearchResultRow(
    sessionTitle: String,
    content: String,
    fallbackSnippet: String,
    query: String,
    timestamp: Long,
    location: String?,
    onClick: () -> Unit,
) {
    val displayText = remember(content, fallbackSnippet, query) {
        if (content.isNotBlank()) {
            val cleaned = io.zer0.muse.transformer.InternalMarkupSanitizer.plainTextPreview(content)
            extractContext(cleaned, query, sentencesAround = 2)
        } else {
            io.zer0.muse.transformer.InternalMarkupSanitizer.stripForDisplay(fallbackSnippet)
        }
    }
    val highlightColor = MaterialTheme.statusColors.highlight
    val annotatedText = remember(displayText, content, query, highlightColor) {
        if (content.isNotBlank()) {
            buildHighlightedText(displayText, query, highlightColor)
        } else {
            buildHighlightedSnippet(displayText, highlightColor)
        }
    }
    val context = LocalContext.current
    val timeText = remember(timestamp, context) { formatSearchTimestamp(timestamp, context) }
    Ui106FindRow(
        title = AnnotatedString(displaySessionTitle(sessionTitle, stringResource(R.string.chat_new_session))),
        icon = MuseIcons.messages,
        preview = annotatedText,
        metadata = ui106FindMetadata(location, timeText),
        onClick = onClick,
    )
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
internal fun buildHighlightedText(text: String, query: String, highlightColor: Color): AnnotatedString {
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
