package io.zer0.muse.ui.screen

import io.zer0.muse.ui.theme.bodyMediumStrong
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.koin.compose.koinInject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Serializable
private data class DeletedSessionTarget(val id: String, val title: String, val deletedAt: Long)

private val deletedSessionTargetSaver = Saver<DeletedSessionTarget?, String>(
    save = { target -> target?.let { AppJson.encodeToString(DeletedSessionTarget.serializer(), it) } },
    restore = { AppJson.decodeFromString(DeletedSessionTarget.serializer(), it) },
)

@Composable
fun RecentlyDeletedScreen(onBack: () -> Unit, sessionRepository: SessionRepository = koinInject()) {
    val scope = rememberCoroutineScope()
    val localizedResources = LocalResources.current
    var deletedSessions by remember(sessionRepository) { mutableStateOf<List<SessionEntity>?>(null) }
    var loadError by remember(sessionRepository) { mutableStateOf(false) }
    var retryKey by remember(sessionRepository) { mutableStateOf(0) }
    var pendingPermanentDelete by rememberSaveable(stateSaver = deletedSessionTargetSaver) {
        mutableStateOf<DeletedSessionTarget?>(null)
    }
    var deleteError by rememberSaveable { mutableStateOf<Int?>(null) }
    var pendingIds by remember { mutableStateOf(setOf<String>()) }
    val dateFormat = remember { SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL, Locale.getDefault()) }

    LaunchedEffect(sessionRepository) {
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
        scope.launch {
            try {
                val message = resultOf { change() }
                    .onError { _, error -> Logger.w("RecentlyDeleted", "未能处理会话", error) }
                    .getOrNull() ?: R.string.recently_deleted_restore_failed
                MuseToast.show(localizedResources.getString(message))
            } finally {
                pendingIds -= id
            }
        }
    }

    io.zer0.muse.ui.common.surface.MusePageScaffold(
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
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(MusePaddings.screen),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                item(key = "trash_retention") {
                    Text(
                        stringResource(R.string.recently_deleted_auto_clear),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                items(sessions, key = { it.id }) { session ->
                    Box(modifier = museAnimateItem()) {
                        DeletedSessionCard(
                            session = session,
                            dateFormat = dateFormat,
                            enabled = session.id !in pendingIds,
                            onRestore = {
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
                            onPermanentDelete = {
                                session.deletedAt?.let { deletedAt ->
                                    deleteError = null
                                    pendingPermanentDelete = DeletedSessionTarget(session.id, session.title, deletedAt)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    pendingPermanentDelete?.let { session ->
        val deleting = session.id in pendingIds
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
                    Text(stringResource(R.string.recently_deleted_permanent_delete_confirm))
                    if (deleting) MuseSpinner()
                    deleteError?.let { message ->
                        Text(
                            stringResource(message),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            },
            confirmText = stringResource(R.string.common_delete),
            confirmEnabled = !deleting && deleteError != R.string.recently_deleted_entry_changed,
            onConfirm = {
                if (session.id !in pendingIds) {
                    pendingIds += session.id
                    deleteError = null
                    scope.launch {
                        try {
                            val removed = resultOf {
                                sessionRepository.deleteRecentlyDeletedSession(session.id, session.deletedAt)
                            }.onError { _, cause ->
                                Logger.w("RecentlyDeleted", "Could not permanently delete the conversation", cause)
                            }.getOrNull()
                            when (removed) {
                                true -> {
                                    pendingPermanentDelete = null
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeletedSessionCard(
    session: SessionEntity,
    dateFormat: SimpleDateFormat,
    enabled: Boolean,
    onRestore: () -> Unit,
    onPermanentDelete: () -> Unit,
) {
    MuseSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap)) {
                Text(
                    text = displaySessionTitle(
                        session.title,
                        stringResource(R.string.chat_new_session),
                    ),
                    style = MaterialTheme.typography.bodyMediumStrong,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (session.lastMessagePreview.isNotBlank()) {
                    Text(
                        text = session.lastMessagePreview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    text = stringResource(R.string.chat_list_deleted_toast) + " · " +
                        (session.deletedAt?.let { dateFormat.format(Date(it)) } ?: ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                MuseTextAction(
                    text = stringResource(R.string.recently_deleted_restore),
                    onClick = onRestore,
                    enabled = enabled,
                )
                MuseTextAction(
                    text = stringResource(R.string.recently_deleted_permanent_delete),
                    onClick = onPermanentDelete,
                    enabled = enabled,
                )
            }
        }
    }
}
