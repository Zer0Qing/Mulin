package io.zer0.muse.ui.screen

import io.zer0.muse.ui.theme.bodyLargeStrong
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import kotlinx.coroutines.launch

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
) {
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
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
                if (opened) onSessionOpened() else openFailed = true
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
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(
                horizontal = MusePaddings.screen,
                vertical = MusePaddings.screen,
            ),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            if (openFailed) {
                item(key = "archive_open_failed") {
                    Text(
                        stringResource(R.string.archived_open_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
            items(sessions, key = { it.id }) { session ->
                ArchivedChatRow(
                    session = session,
                    enabled = openingId == null && session.id !in pendingIds,
                    opening = openingId == session.id,
                    onOpen = { openSession(session.id) },
                    onUnarchive = { changeArchived(session.id, archived = false) },
                )
            }
        }
    }
}

@Composable
private fun ArchivedChatRow(
    session: SessionEntity,
    enabled: Boolean,
    opening: Boolean,
    onOpen: () -> Unit,
    onUnarchive: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = io.zer0.muse.ui.theme.MuseElevation.low,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .clickable(enabled = enabled, onClick = onOpen)
                    .padding(MusePaddings.cardInner),
            ) {
                Text(
                    text = displaySessionTitle(session.title, stringResource(R.string.chat_new_session)),
                    style = MaterialTheme.typography.bodyLargeStrong,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (session.lastMessagePreview.isNotBlank()) {
                    Text(
                        text = session.lastMessagePreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = if (opening) stringResource(R.string.archived_opening) else formatTime(session.updatedAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box(modifier = Modifier.align(Alignment.End).padding(end = MusePaddings.contentGap)) {
                MuseTextAction(
                    text = stringResource(R.string.chat_list_unarchive),
                    enabled = enabled,
                    onClick = onUnarchive,
                )
            }
        }
    }
}

private fun formatTime(timestamp: Long): String = io.zer0.muse.ui.theme.MuseDateFormats.dateTimeShort().format(java.util.Date(timestamp))
