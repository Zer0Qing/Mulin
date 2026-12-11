package io.zer0.muse.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import io.zer0.muse.R
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import java.util.Date

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun FolderDetailScreen(
    folderName: String?,
    parentPath: String?,
    childFolders: List<FolderEntity>,
    sessions: List<SessionEntity>,
    ungroupedSessions: List<SessionEntity>,
    creatingSession: Boolean,
    onBack: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenSession: suspend (String) -> Boolean,
    onSessionOpened: () -> Unit,
    onCreateInFolder: () -> Unit,
    onAddSession: suspend (String) -> Boolean,
    onRemoveSession: suspend (String) -> Boolean,
) {
    var showAddPicker by rememberSaveable { mutableStateOf(false) }
    var removeSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    val folderListState = rememberLazyListState()
    val open = rememberListAction()

    if (showAddPicker && folderName != null) {
        AddExistingChatsScreen(
            candidates = ungroupedSessions,
            onPick = onAddSession,
            onAdded = { showAddPicker = false },
            onBack = { showAddPicker = false },
        )
        return
    }

    val missingFolder = stringResource(R.string.folder_detail_missing)
    MusePageScaffold(
        topBar = { MuseTopBar(title = folderName ?: missingFolder, onBack = onBack) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            state = folderListState,
            contentPadding = PaddingValues(MusePaddings.screen),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            if (folderName != null) {
                item {
                    if (parentPath != null) {
                        Text(
                            text = parentPath,
                            modifier = Modifier.padding(bottom = MusePaddings.contentGap),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    ) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.folder_detail_new_here),
                            onClick = onCreateInFolder,
                            leadingIcon = MuseIcons.plus,
                            loading = creatingSession,
                            enabled = !open.pending,
                            fillWidth = false,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.folder_detail_add_existing),
                            onClick = { showAddPicker = true },
                            enabled = !open.pending && !creatingSession,
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                        )
                    }
                    ListActionFeedback(open, R.string.chat_open_session_failed)
                }

                items(childFolders, key = { "folder:${it.id}" }) { folder ->
                    MuseActionSheetRow(
                        text = folder.name,
                        icon = MuseIcons.folder,
                        enabled = !open.pending && !creatingSession,
                        onClick = { onOpenFolder(folder.id) },
                    )
                }
                items(sessions, key = { "session:${it.id}" }) { session ->
                    FolderSessionRow(
                        session = session,
                        onOpen = { open.submit(onSessionOpened) { onOpenSession(session.id) } },
                        enabled = !open.pending && !creatingSession,
                        onRemove = { removeSessionId = session.id },
                    )
                }
                if (childFolders.isEmpty() && sessions.isEmpty()) {
                    item {
                        MuseEmptyState(icon = MuseIcons.folder, title = stringResource(R.string.folder_detail_empty_title))
                    }
                }
            } else {
                item {
                    Text(stringResource(R.string.folder_detail_missing_hint), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }

    val sessionToRemove = sessions.firstOrNull { it.id == removeSessionId }
    if (folderName != null && sessionToRemove != null) {
        val remove = rememberListAction()
        val close = { if (!remove.pending) removeSessionId = null }
        MuseDialog(
            onDismissRequest = close,
            title = stringResource(R.string.folder_detail_remove),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    Text(stringResource(R.string.folder_detail_remove_confirm, folderSessionTitle(sessionToRemove)))
                    ListActionFeedback(remove, R.string.folder_detail_remove_failed)
                }
            },
            confirmText = stringResource(R.string.folder_detail_remove_action),
            confirmEnabled = !remove.pending,
            onConfirm = { remove.submit({ removeSessionId = null }) { onRemoveSession(sessionToRemove.id) } },
            onDismiss = close,
        )
    }
}

@Composable
private fun FolderSessionRow(
    session: SessionEntity,
    onOpen: () -> Unit,
    enabled: Boolean = true,
    onRemove: (() -> Unit)? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surface,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(
                modifier = Modifier.weight(1f)
                    .clickable(role = Role.Button, enabled = enabled, onClick = onOpen)
                    .padding(MusePaddings.itemGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Text(
                    text = folderSessionTitle(session),
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = remember(session.updatedAt) { MuseDateFormats.dateTimeShort().format(Date(session.updatedAt)) },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onRemove != null) {
                MuseTextAction(text = stringResource(R.string.folder_detail_remove_action), onClick = onRemove, enabled = enabled)
            }
        }
    }
}

@Composable
private fun AddExistingChatsScreen(
    candidates: List<SessionEntity>,
    onPick: suspend (String) -> Boolean,
    onAdded: () -> Unit,
    onBack: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val add = rememberListAction()
    val back = { if (!add.pending) onBack() }
    val untitled = stringResource(R.string.session_repo_default_title)
    val matches = remember(candidates, query, untitled) {
        val keyword = query.trim()
        candidates.filter { session ->
            session.title.ifBlank { untitled }.contains(keyword, ignoreCase = true) ||
                session.lastMessagePreview.contains(keyword, ignoreCase = true)
        }
    }
    BackHandler(onBack = back)
    MusePageScaffold(
        topBar = { MuseTopBar(title = stringResource(R.string.folder_detail_add_existing), onBack = back) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (candidates.isNotEmpty()) {
                MuseTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.padding(horizontal = MusePaddings.screen),
                    label = { Text(stringResource(R.string.folder_detail_search_ungrouped)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    singleLine = true,
                    enabled = !add.pending,
                )
            }
            Column(modifier = Modifier.padding(horizontal = MusePaddings.screen)) {
                ListActionFeedback(add, R.string.folder_detail_add_failed)
            }
            if (matches.isEmpty()) {
                val empty = if (candidates.isEmpty()) R.string.folder_detail_add_empty else R.string.command_palette_no_results
                MuseEmptyState(icon = MuseIcons.folder, title = stringResource(empty))
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(MusePaddings.screen),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    items(matches, key = { it.id }) { session ->
                        FolderSessionRow(
                            session = session,
                            onOpen = { add.submit(onAdded) { onPick(session.id) } },
                            enabled = !add.pending,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun folderSessionTitle(session: SessionEntity): String =
    session.title.ifBlank { stringResource(R.string.session_repo_default_title) }
