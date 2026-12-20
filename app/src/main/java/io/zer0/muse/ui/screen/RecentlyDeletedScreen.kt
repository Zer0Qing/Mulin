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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.AnnotatedString
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.data.session.folderDisplayPath
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject

@Serializable
private data class DeletedSessionTarget(
    val id: String,
    val title: String,
    val deletedAt: Long,
    val assistantId: String? = null,
)

private val deletedSessionTargetSaver = Saver<DeletedSessionTarget?, String>(
    save = { target -> target?.let { AppJson.encodeToString(DeletedSessionTarget.serializer(), it) } },
    restore = { AppJson.decodeFromString(DeletedSessionTarget.serializer(), it) },
)

@Composable
fun RecentlyDeletedScreen(
    onBack: () -> Unit,
    sessionRepository: SessionRepository = koinInject(),
    assistantRepository: AssistantRepository = koinInject(),
) {
    val scope = rememberCoroutineScope()
    val localizedResources = LocalResources.current
    val assistantNames by rememberSessionHistoryAssistantNames(assistantRepository)
    var deletedSessions by remember(sessionRepository) { mutableStateOf<List<SessionEntity>?>(null) }
    var loadError by remember(sessionRepository) { mutableStateOf(false) }
    var retryKey by remember(sessionRepository) { mutableStateOf(0) }
    var pendingPermanentDelete by rememberSaveable(stateSaver = deletedSessionTargetSaver) {
        mutableStateOf<DeletedSessionTarget?>(null)
    }
    var deleteError by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingIds by remember { mutableStateOf(setOf<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var detailId by rememberSaveable { mutableStateOf<String?>(null) }
    var restoreError by remember { mutableStateOf<Int?>(null) }
    val foldersById by rememberUi106FindFolders()
    val cutoff by produceState(sessionRepository.trashRetentionCutoff(), sessionRepository) {
        while (true) {
            value = sessionRepository.trashRetentionCutoff()
            delay(TimeUnit.MINUTES.toMillis(1))
        }
    }

    LaunchedEffect(sessionRepository, retryKey) {
        resultOf { sessionRepository.purgeOldDeletedSessions() }
            .onError { _, error -> Logger.w("RecentlyDeleted", "未能清理过期会话", error) }
    }
    LaunchedEffect(sessionRepository, retryKey) {
        deletedSessions = null
        loadError = false
        try {
            sessionRepository.observeDeletedSessions().collect { deletedSessions = it }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Logger.w("RecentlyDeleted", "未能读取最近删除的会话", error)
            loadError = true
        }
    }

    fun changeSession(id: String, change: suspend () -> Int) {
        if (id in pendingIds) return
        pendingIds += id
        restoreError = null
        scope.launch {
            try {
                val message = resultOf { change() }
                    .onError { _, error -> Logger.w("RecentlyDeleted", "未能处理会话", error) }
                    .getOrNull() ?: R.string.recently_deleted_restore_failed
                if (message == R.string.recently_deleted_restore_failed || message == R.string.recently_deleted_entry_changed) {
                    restoreError = message
                } else {
                    if (detailId == id) detailId = null
                    MuseToast.show(localizedResources.getString(message))
                }
            } finally {
                pendingIds -= id
            }
        }
    }

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        modifier = Modifier.navigationBarsPadding().imePadding(),
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.recently_deleted_title),
                onBack = onBack,
            )
        },
    ) { padding ->
        val sessions = deletedSessions
        if (loadError || sessions == null) {
            Box(modifier = Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                if (loadError) {
                    MuseErrorStateBox(
                        message = stringResource(R.string.common_load_failed),
                        onRetry = { retryKey++ },
                    )
                } else {
                    MuseSpinner()
                }
            }
        } else if (sessions.isEmpty()) {
            Column(
                modifier = Modifier.fillMaxSize().padding(padding),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MuseEmptyState(
                    icon = MuseIcons.trash,
                    title = stringResource(R.string.recently_deleted_empty),
                    subtitle = stringResource(R.string.recently_deleted_auto_clear),
                )
            }
        } else {
            val matches = remember(sessions, query, assistantNames, foldersById) {
                sessions.asSequence()
                    .filter { session ->
                        ui106FindMatches(
                            query, session.title, session.lastMessagePreview, assistantNames[session.assistantId],
                            folderDisplayPath(session.folderId, foldersById),
                        )
                    }
                    .sortedBy { it.deletedAt }
                    .toList()
            }
            Column(Modifier.fillMaxSize().padding(padding)) {
                MuseSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.search_placeholder),
                    modifier = Modifier.padding(horizontal = MusePaddings.screen),
                )
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(MusePaddings.screen),
                ) {
                    item("trash_retention") {
                        Text(
                            stringResource(R.string.recently_deleted_auto_clear),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (matches.isEmpty()) {
                        item("trash_no_matches") { SearchNoResults(Modifier.fillMaxWidth().padding(MusePaddings.screen)) }
                    }
                    items(matches, key = { it.id }) { session ->
                        val title = displaySessionTitle(session.title, stringResource(R.string.chat_new_session))
                        val remaining = session.deletedAt?.let { ui106FindRemaining(it, cutoff) }
                        val preview = io.zer0.muse.ui.chat.sessionPreviewText(
                            session.lastMessagePreview,
                            stringResource(R.string.msg_interrupted_note),
                            stringResource(R.string.err_reply_truncated),
                            stringResource(R.string.chat_reply_missing),
                        )
                        Ui106FindRow(
                            title = AnnotatedString(title),
                            icon = MuseIcons.trash,
                            preview = AnnotatedString(preview),
                            metadata = ui106FindMetadata(assistantNames[session.assistantId], remaining),
                            enabled = session.id !in pendingIds,
                            onClick = {
                                restoreError = null
                                detailId = session.id
                            },
                        )
                    }
                }
            }
        }
    }

    // Resolve the current entry before exposing a restore or delete operation.
    deletedSessions?.firstOrNull { it.id == detailId }?.let { session ->
        if (pendingPermanentDelete == null) {
            val busy = session.id in pendingIds
            val close = { if (!busy) detailId = null }
            val location = folderDisplayPath(session.folderId, foldersById)
            MuseDialog(
                title = displaySessionTitle(session.title, stringResource(R.string.chat_new_session)),
                onDismissRequest = close,
                dismissText = stringResource(R.string.common_close).takeUnless { busy },
                confirmText = stringResource(R.string.recently_deleted_restore),
                confirmEnabled = !busy && session.deletedAt != null && restoreError != R.string.recently_deleted_entry_changed,
                onConfirm = {
                    changeSession(session.id) {
                        when (sessionRepository.restoreSession(session.id, expectedDeletedAt = session.deletedAt)) {
                            SessionRepository.RestoreDestination.Chats -> R.string.recently_deleted_restored_to_chats
                            SessionRepository.RestoreDestination.Archive -> R.string.recently_deleted_restored_to_archive
                            SessionRepository.RestoreDestination.AgentHistory -> R.string.recently_deleted_restored_to_agent
                            SessionRepository.RestoreDestination.OtherHistory -> R.string.recently_deleted_restore_done
                            null -> R.string.recently_deleted_entry_changed
                        }
                    }
                },
                content = {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                        val detailPreview = io.zer0.muse.ui.chat.sessionPreviewText(
                            session.lastMessagePreview,
                            stringResource(R.string.msg_interrupted_note),
                            stringResource(R.string.err_reply_truncated),
                            stringResource(R.string.chat_reply_missing),
                        )
                        if (detailPreview.isNotBlank()) {
                            Text(detailPreview, style = MaterialTheme.typography.bodyLarge)
                        }
                        DeletedSessionIdentity(assistantNames[session.assistantId], session.deletedAt)
                        val remaining = session.deletedAt?.let { ui106FindRemaining(it, cutoff) }
                        if (remaining != null) Text(remaining, style = MaterialTheme.typography.bodySmall)
                        val destination = when {
                            session.externalA2aSession || session.isMiniPhone -> null
                            session.archived -> stringResource(R.string.chat_list_filter_archived)
                            session.isAgentSession -> null
                            else -> location
                        }
                        if (destination != null) {
                            Text(stringResource(R.string.ui106_find_restore_destination, destination), style = MaterialTheme.typography.bodySmall)
                        }
                        if (busy) MuseSpinner()
                        restoreError?.let { error ->
                            Text(
                                stringResource(error),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                        MuseTextAction(
                            text = stringResource(R.string.recently_deleted_permanent_delete),
                            enabled = !busy && session.deletedAt != null,
                            destructive = true,
                            onClick = {
                                session.deletedAt?.let { deletedAt ->
                                    deleteError = null
                                    pendingPermanentDelete = DeletedSessionTarget(
                                        session.id, session.title, deletedAt, session.assistantId,
                                    )
                                }
                            },
                        )
                    }
                },
            )
        }
    }

    pendingPermanentDelete?.let { session ->
        val deleting = session.id in pendingIds
        // Older saved confirmations can recover the owner only from the original trash entry.
        val assistantId = session.assistantId ?: deletedSessions?.firstOrNull {
            it.id == session.id && it.deletedAt == session.deletedAt
        }?.assistantId
        val message = deleteError ?: R.string.recently_deleted_entry_changed.takeIf {
            assistantId == null && deletedSessions != null
        }
        val dismiss = {
            if (!deleting) {
                pendingPermanentDelete = null
                deleteError = null
            }
        }
        MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.recently_deleted_permanent_delete),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    Text(
                        displaySessionTitle(session.title, stringResource(R.string.chat_new_session)),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    DeletedSessionIdentity(assistantId?.let(assistantNames::get), session.deletedAt)
                    Text(stringResource(R.string.recently_deleted_permanent_delete_confirm))
                    if (deleting) MuseSpinner()
                    message?.let { errorMessage ->
                        Text(
                            stringResource(errorMessage),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !deleting && assistantId != null && message != R.string.recently_deleted_entry_changed,
            onConfirm = {
                if (assistantId != null && session.id !in pendingIds) {
                    pendingIds += session.id
                    deleteError = null
                    scope.launch {
                        try {
                            val removed = resultOf {
                                sessionRepository.deleteRecentlyDeletedSession(
                                    session.id,
                                    expectedDeletedAt = session.deletedAt,
                                    expectedAssistantId = assistantId,
                                )
                            }.onError { _, cause ->
                                Logger.w("RecentlyDeleted", "Could not permanently delete the conversation", cause)
                            }.getOrNull()
                            when (removed) {
                                true -> {
                                    pendingPermanentDelete = null
                                    detailId = null
                                    MuseToast.show(localizedResources.getString(R.string.recently_deleted_permanent_delete_done))
                                }
                                false -> deleteError = R.string.recently_deleted_entry_changed
                                null -> deleteError = R.string.recently_deleted_delete_failed
                            }
                        } finally {
                            pendingIds -= session.id
                        }
                    }
                }
            },
            dismissText = stringResource(R.string.common_cancel).takeUnless { deleting },
            onDismiss = dismiss,
            destructive = true,
        )
    }
}

@Composable
private fun ui106FindRemaining(deletedAt: Long, cutoff: Long): String {
    val remaining = (deletedAt - cutoff).coerceAtLeast(0L)
    val days = TimeUnit.MILLISECONDS.toDays(remaining).toInt()
    val hours = TimeUnit.MILLISECONDS.toHours(remaining).toInt()
    return when {
        days > 0 -> androidx.compose.ui.res.pluralStringResource(R.plurals.ui106_find_days_left, days, days)
        hours > 0 -> androidx.compose.ui.res.pluralStringResource(R.plurals.ui106_find_hours_left, hours, hours)
        else -> stringResource(R.string.ui106_find_under_hour)
    }
}

@Composable
private fun DeletedSessionIdentity(assistantName: String?, deletedAt: Long?) {
    Text(
        text = sessionHistoryAssistantLabel(assistantName),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (deletedAt != null) {
        Text(
            text = stringResource(R.string.ux91_identity_deleted_at, sessionHistoryTime(deletedAt)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
