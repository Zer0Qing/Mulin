package io.zer0.muse.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.AnnotatedString
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.feedback.MuseDialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.data.session.folderDisplayPath
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 归档聊天列表页。
 *
 * 数据来自 ChatViewModel.archivedSessions；支持打开会话与取消归档。
 */
@Composable
fun ArchivedChatsScreen(
    sessions: List<SessionEntity>,
    onBack: () -> Unit,
    onChangeArchived: (String, Boolean, (Boolean) -> Unit) -> Unit,
    onOpenSession: suspend (String) -> Boolean,
    onSessionOpened: () -> Unit,
    loading: Boolean = false,
    // ST-01: 归档会话加载错误态(由调用方透传 ChatViewModel 状态)
    error: String? = null,
    onRetry: () -> Unit = {},
    assistantRepository: AssistantRepository = koinInject(),
) {
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val assistantNames by rememberSessionHistoryAssistantNames(assistantRepository)
    val foldersById by rememberUi106FindFolders()
    var query by rememberSaveable { mutableStateOf("") }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    val matches = remember(sessions, query, assistantNames, foldersById) {
        sessions.filter { session ->
            ui106FindMatches(
                query, session.title, session.lastMessagePreview, assistantNames[session.assistantId],
                folderDisplayPath(session.folderId, foldersById),
            )
        }
    }
    var pendingIds by remember { mutableStateOf(setOf<String>()) }
    var openingId by remember { mutableStateOf<String?>(null) }
    var openFailed by remember { mutableStateOf(false) }

    fun openSession(id: String) {
        if (openingId != null || id in pendingIds) return
        openingId = id
        openFailed = false
        scope.launch {
            try {
                val opened = resultOf { onOpenSession(id) }
                    .onError { _, cause -> Logger.w("ArchivedChats", "Could not open the archived conversation", cause) }
                    .getOrNull() == true
                if (opened) {
                    detailId = null
                    onSessionOpened()
                } else {
                    openFailed = true
                }
            } finally {
                openingId = null
            }
        }
    }

    fun changeArchived(id: String, archived: Boolean) {
        if (id in pendingIds) return
        pendingIds += id
        onChangeArchived(id, archived) { applied ->
            pendingIds -= id
            if (applied && !archived && detailId == id) detailId = null
            scope.launch {
                val message = when {
                    !applied -> R.string.chat_list_session_action_failed
                    archived -> R.string.chat_list_archived_toast
                    else -> R.string.chat_unarchived
                }
                val canUndo = applied && !archived
                val result = snackbarHostState.showSnackbar(
                    message = localizedResources.getString(message),
                    actionLabel = if (canUndo) localizedResources.getString(R.string.action_undo) else null,
                )
                if (canUndo && result == SnackbarResult.ActionPerformed) changeArchived(id, archived = true)
            }
        }
    }
    io.zer0.muse.ui.common.surface.MusePageScaffold(
        modifier = Modifier.navigationBarsPadding().imePadding(),
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.chat_list_filter_archived),
                onBack = onBack,
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        if (error != null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                MuseErrorStateBox(
                    message = error,
                    onRetry = onRetry,
                )
            }
            return@MusePageScaffold
        }
        if (loading) {
            MuseLoadingState(modifier = Modifier.fillMaxSize().padding(innerPadding))
            return@MusePageScaffold
        }
        if (sessions.isEmpty() && !openFailed) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center,
            ) {
                MuseEmptyState(
                    icon = MuseIcons.archive,
                    title = stringResource(R.string.chat_list_empty_archived),
                )
            }
            return@MusePageScaffold
        }
        Column(Modifier.fillMaxSize().padding(innerPadding)) {
            if (sessions.isNotEmpty()) {
                MuseSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.search_placeholder),
                    modifier = Modifier.padding(horizontal = MusePaddings.screen),
                )
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(MusePaddings.screen),
            ) {
                if (openFailed && detailId == null) {
                    item("archive_open_failed") { ArchivedOpenError() }
                }
                if (matches.isEmpty() && sessions.isNotEmpty()) {
                    item("archive_no_matches") { SearchNoResults(Modifier.fillMaxWidth().padding(MusePaddings.screen)) }
                }
                items(matches, key = { it.id }) { session ->
                    val title = displaySessionTitle(session.title, stringResource(R.string.chat_new_session))
                    val location = folderDisplayPath(session.folderId, foldersById)
                    val enabled = openingId == null && session.id !in pendingIds
                    Ui106FindRow(
                        title = AnnotatedString(title),
                        icon = MuseIcons.chat,
                        preview = AnnotatedString(session.lastMessagePreview),
                        metadata = ui106FindMetadata(assistantNames[session.assistantId], location, sessionHistoryTime(session.updatedAt)),
                        enabled = enabled,
                        onClick = {
                            openFailed = false
                            detailId = session.id
                        },
                        actions = {
                            Ui106FindMenu(
                                title = title,
                                enabled = enabled,
                                actions = listOf(
                                    Ui106FindAction(stringResource(R.string.command_palette_open_session), { openSession(session.id) }),
                                    Ui106FindAction(stringResource(R.string.chat_list_unarchive), { changeArchived(session.id, archived = false) }),
                                ),
                            )
                        },
                    )
                }
            }
        }
    }
    sessions.firstOrNull { it.id == detailId }?.let { session ->
        val busy = openingId != null || session.id in pendingIds
        val close = { if (!busy) detailId = null }
        MuseDialog(
            title = displaySessionTitle(session.title, stringResource(R.string.chat_new_session)),
            onDismissRequest = close,
            dismissText = stringResource(R.string.common_close).takeUnless { busy },
            confirmText = stringResource(R.string.command_palette_open_session),
            confirmEnabled = !busy,
            onConfirm = { openSession(session.id) },
            content = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    val location = folderDisplayPath(session.folderId, foldersById)
                    Text(ui106FindMetadata(
                        sessionHistoryAssistantLabel(assistantNames[session.assistantId]),
                        location,
                        stringResource(R.string.ux91_identity_updated_at, sessionHistoryTime(session.updatedAt)),
                    ), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (session.lastMessagePreview.isNotBlank()) {
                        Text(session.lastMessagePreview, style = MaterialTheme.typography.bodyLarge)
                    }
                    if (busy) {
                        MuseLoadingState(message = stringResource(
                            if (openingId == session.id) R.string.archived_opening else R.string.ui106_find_updating,
                        ))
                    }
                    if (openFailed) ArchivedOpenError()
                    MuseTextAction(
                        text = stringResource(R.string.chat_list_unarchive),
                        enabled = !busy,
                        onClick = { changeArchived(session.id, archived = false) },
                    )
                }
            },
        )
    }
}

@Composable
private fun ArchivedOpenError() {
    Text(
        stringResource(R.string.archived_open_failed),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
