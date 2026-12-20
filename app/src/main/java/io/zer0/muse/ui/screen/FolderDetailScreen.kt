package io.zer0.muse.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import io.zer0.muse.R
import io.zer0.muse.data.session.FolderEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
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
        modifier = Modifier.navigationBarsPadding(),
        topBar = { MuseTopBar(title = folderName ?: missingFolder, onBack = onBack) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            state = folderListState,
            contentPadding = PaddingValues(MusePaddings.screen),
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
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        MuseTextAction(
                            text = stringResource(R.string.folder_detail_new_here),
                            onClick = onCreateInFolder,
                            enabled = !open.pending && !creatingSession,
                        )
                        MuseTextAction(
                            text = stringResource(R.string.folder_detail_add_existing),
                            onClick = { showAddPicker = true },
                            enabled = !open.pending && !creatingSession,
                        )
                    }
                    if (creatingSession) MuseSpinner()
                    ListActionFeedback(open, R.string.chat_open_session_failed)
                }

                if (childFolders.isNotEmpty()) {
                    item("folder_section") { Ui106FindHeading(stringResource(R.string.chat_list_section_folders), childFolders.size) }
                }
                items(childFolders, key = { "folder:${it.id}" }) { folder ->
                    Ui106FindRow(
                        title = AnnotatedString(folder.name),
                        icon = MuseIcons.folder,
                        enabled = !open.pending && !creatingSession,
                        onClick = { onOpenFolder(folder.id) },
                    )
                }
                if (sessions.isNotEmpty()) {
                    item("session_section") { Ui106FindHeading(stringResource(R.string.search_section_sessions), sessions.size) }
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
    selected: Boolean? = null,
    onRemove: (() -> Unit)? = null,
) {
    val title = folderSessionTitle(session)
    val preview = io.zer0.muse.ui.chat.sessionPreviewText(
        session.lastMessagePreview,
        stringResource(R.string.msg_interrupted_note),
        stringResource(R.string.err_reply_truncated),
        stringResource(R.string.chat_reply_missing),
    )
    Ui106FindRow(
        title = AnnotatedString(title),
        icon = MuseIcons.chat,
        preview = AnnotatedString(preview),
        metadata = remember(session.updatedAt) { MuseDateFormats.dateTimeShort().format(Date(session.updatedAt)) },
        enabled = enabled,
        selected = selected,
        onClick = onOpen,
        actions = onRemove?.let { remove ->
            {
                Ui106FindMenu(
                    title = title,
                    enabled = enabled,
                    actions = listOf(Ui106FindAction(stringResource(R.string.folder_detail_remove), remove)),
                )
            }
        },
    )
}

@Composable
private fun AddExistingChatsScreen(
    candidates: List<SessionEntity>,
    onPick: suspend (String) -> Boolean,
    onAdded: () -> Unit,
    onBack: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selectedIds by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val focusManager = LocalFocusManager.current
    val add = rememberListAction()
    val unfiltered = rememberLazyListState()
    val filtered = key(query.trim()) { rememberLazyListState() }
    val back = {
        if (!add.pending) {
            if (selecting) {
                selecting = false
                selectedIds = arrayListOf()
            } else {
                onBack()
            }
        }
    }
    val untitled = stringResource(R.string.session_repo_default_title)
    val matches = remember(candidates, query, untitled) {
        val keyword = query.trim()
        candidates.filter { session ->
            session.title.ifBlank { untitled }.contains(keyword, ignoreCase = true) ||
                session.lastMessagePreview.contains(keyword, ignoreCase = true)
        }
    }
    val availableIds = remember(candidates) { candidates.mapTo(HashSet()) { it.id } }
    val selectedCount = selectedIds.count { it in availableIds }
    BackHandler(onBack = back)
    MusePageScaffold(
        modifier = Modifier.navigationBarsPadding().imePadding(),
        topBar = {
            MuseTopBar(
                title = stringResource(R.string.folder_detail_add_existing),
                onBack = back,
                actions = {
                    if (candidates.isNotEmpty() || selecting) {
                        MuseTactileButton(
                            icon = if (selecting) MuseIcons.x else MuseIcons.check,
                            contentDescription = stringResource(if (selecting) R.string.favorites_exit_select else R.string.favorites_select_mode),
                            size = MuseIconSizes.touchTarget,
                            enabled = !add.pending,
                            onClick = {
                                selecting = !selecting
                                selectedIds = arrayListOf()
                            },
                        )
                    }
                },
            )
        },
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
                if (selecting) {
                    MuseTextAction(
                        text = stringResource(R.string.ui106_find_add_selected, selectedCount),
                        enabled = selectedCount > 0 && !add.pending,
                        onClick = {
                            val targets = selectedIds.filter { it in availableIds }
                            focusManager.clearFocus()
                            add.submit(onAdded) {
                                val failed = arrayListOf<String>()
                                for (id in targets) {
                                    if (!onPick(id)) failed += id
                                }
                                selectedIds = failed
                                failed.isEmpty()
                            }
                        },
                    )
                }
            }
            if (matches.isEmpty()) {
                val empty = if (candidates.isEmpty()) R.string.folder_detail_add_empty else R.string.command_palette_no_results
                MuseEmptyState(icon = MuseIcons.folder, title = stringResource(empty))
            } else {
                LazyColumn(
                    state = if (query.isBlank()) unfiltered else filtered,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(MusePaddings.screen),
                ) {
                    items(matches, key = { it.id }) { session ->
                        FolderSessionRow(
                            session = session,
                            onOpen = {
                                if (selecting) {
                                    selectedIds = ArrayList(
                                        if (session.id in selectedIds) selectedIds - session.id else selectedIds + session.id,
                                    )
                                } else {
                                    add.submit(onAdded) { onPick(session.id) }
                                }
                            },
                            enabled = !add.pending,
                            selected = (session.id in selectedIds).takeIf { selecting },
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
