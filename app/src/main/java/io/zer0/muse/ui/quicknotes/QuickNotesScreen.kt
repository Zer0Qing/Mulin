@file:Suppress("FunctionNaming", "LongMethod", "LongParameterList", "CyclomaticComplexMethod")

package io.zer0.muse.ui.quicknotes

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.quicknote.QuickNoteEntity
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.util.UUID

@Composable
internal fun QuickNotesScreen(
    onBack: () -> Unit,
    viewModel: QuickNotesViewModel,
    chatActions: QuickNoteChatActions,
    initialNoteId: String? = null,
    onOpenScheduledTask: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val settings: SettingsRepository = koinInject()
    val quickCaptureEnabled by settings.quickCaptureEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val quickCaptureOverlayEnabled by settings.quickCaptureOverlayEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val listState = rememberLazyListState()
    // 前端修复 (性能-3): 页面级共享时间 ticker — 单协程每 60s 广播一次
    // 当前时间戳,所有卡片共用;替代原先每张卡片一个 produceState 无限循环。
    val timeTicker by produceState(initialValue = System.currentTimeMillis()) {
        while (true) {
            delay(60_000)
            value = System.currentTimeMillis()
        }
    }
    var activeNoteId by rememberSaveable { mutableStateOf<String?>(null) }
    var creatingNoteId by rememberSaveable { mutableStateOf<String?>(null) }
    var showListActions by remember { mutableStateOf(false) }
    var editingNoteId by rememberSaveable { mutableStateOf<String?>(null) }
    var savingEdit by remember { mutableStateOf(false) }
    var updatingChecklist by remember { mutableStateOf(false) }
    var noteToDelete by remember { mutableStateOf<QuickNoteEntity?>(null) }
    var noteForMenu by remember { mutableStateOf<QuickNoteEntity?>(null) }
    var sendConfirmation by remember { mutableStateOf<QuickNoteSendConfirmation?>(null) }
    // 前端修复 (持久化-6): 输入草稿改 rememberSaveable,旋转/进程重建不丢已输入内容
    var inputText by rememberSaveable { mutableStateOf("") }
    var draftId by rememberSaveable { mutableStateOf<String?>(null) }
    var savingInput by remember { mutableStateOf(false) }
    // 回收站相关弹窗状态
    // 前端修复 (持久化-6): 弹窗目标为 QuickNoteEntity 复杂对象,无法直接 saveable,保持 remember
    var noteToPermanentDelete by remember { mutableStateOf<QuickNoteEntity?>(null) }
    var trashToClear by remember { mutableStateOf<List<QuickNoteEntity>>(emptyList()) }
    // 导出/导入菜单 + 文件夹设置 + 提醒设置 弹窗状态
    // 前端修复 (持久化-6): Boolean 弹窗态改 rememberSaveable;实体引用保持 remember
    var showExportMenu by rememberSaveable { mutableStateOf(false) }
    var showQuickCaptureSettings by rememberSaveable { mutableStateOf(false) }
    var noteForFolder by remember { mutableStateOf<QuickNoteEntity?>(null) }
    var noteForReminder by remember { mutableStateOf<QuickNoteEntity?>(null) }
    // v2.6.7: 待加附件的笔记（选图器异步回调时菜单已关，必须先把目标存下来）
    var noteIdForAttachment by rememberSaveable { mutableStateOf<String?>(null) }
    // v2.6.7: 附件选图器。用 PickVisualMedia（系统照片选择器）而不是 OpenDocument，
    // 避免为了读一张图去申请全库权限。
    val attachImageLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent(),
    ) { uri: Uri? ->
        val noteId = noteIdForAttachment
        noteIdForAttachment = null
        if (uri != null && noteId != null) {
            viewModel.attachImage(noteId, uri)
        }
    }
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                resultOf {
                    val json = withContext(Dispatchers.IO) {
                        checkNotNull(context.contentResolver.openInputStream(uri)).bufferedReader().use { it.readText() }
                    }
                    viewModel.importFromJson(json)
                }.onSuccess { summary ->
                    val message = if (summary.alreadyPresent > 0) {
                        context.getString(R.string.quick_notes_import_with_duplicates, summary.added, summary.alreadyPresent)
                    } else if (summary.added > 0) {
                        context.getString(R.string.quick_notes_import_done, summary.added)
                    } else {
                        context.getString(R.string.quick_notes_import_no_notes)
                    }
                    val warning = if (summary.failedReminders > 0) {
                        context.getString(R.string.notes_import_reminders_failed, summary.failedReminders)
                    } else {
                        ""
                    }
                    MuseToast.show(listOf(message, warning).filter { it.isNotEmpty() }.joinToString("\n"))
                }.onError { _, cause ->
                    Logger.w("QuickNotes", "导入文件失败", cause)
                    MuseToast.show(context.getString(R.string.quick_notes_import_failed))
                }
            }
        }
    }

    // 分页 — 列表滚动接近底部时自动加载更多
    val reachedBottom by remember {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = listState.layoutInfo.totalItemsCount
            total > 0 && lastVisible >= total - 3
        }
    }
    LaunchedEffect(reachedBottom, state.hasMore, state.notes.size, activeNoteId, editingNoteId, creatingNoteId) {
        if (reachedBottom && state.hasMore && activeNoteId == null && editingNoteId == null && creatingNoteId == null) {
            viewModel.loadMore()
        }
    }
    var positioned by rememberSaveable(initialNoteId) { mutableStateOf(false) }
    LaunchedEffect(initialNoteId) {
        initialNoteId?.let(viewModel::revealNote)
    }
    LaunchedEffect(initialNoteId, state.notes) {
        val targetIndex = initialNoteId?.let { id -> state.notes.indexOfFirst { it.id == id } } ?: -1
        if (!positioned && targetIndex >= 0) {
            listState.requestScrollToItem(targetIndex + if (state.hasPrevious) 2 else 1)
            activeNoteId = initialNoteId
            positioned = true
        }
    }

    fun saveInput() {
        val draft = inputText
        val text = draft.trim()
        if (text.isBlank() || savingInput) return
        val tags = extractHashTags(text)
        val title = deriveTitle(text, tags)
        val id = draftId ?: UUID.randomUUID().toString().also { draftId = it }
        savingInput = true
        viewModel.add(id, title, text, tags, folder = state.selectedFolder.orEmpty()) { saved ->
            if (saved) {
                if (draftId == id) {
                    inputText = ""
                    draftId = null
                }
                MuseToast.show(context.getString(R.string.quick_notes_saved))
            }
            savingInput = false
        }
    }

    fun copyNote(note: QuickNoteEntity) {
        val text = buildString {
            if (note.title.isNotBlank()) appendLine(note.title)
            if (!note.encrypted && note.content.isNotBlank()) appendLine(note.content)
            if (note.tags.isNotEmpty()) {
                appendLine(note.tags.joinToString(" ") { "#$it" })
            }
        }.trim()
        clipboard.setText(AnnotatedString(text))
        MuseToast.show(context.getString(R.string.quick_notes_copied))
    }

    val exportResources by rememberUpdatedState(localizedResources)
    fun saveExport(uri: Uri?, produce: suspend () -> String) {
        if (uri == null) return
        scope.launch {
            resultOf {
                withContext(Dispatchers.IO) {
                    val text = produce()
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(text) }
                }
            }.onSuccess {
                MuseToast.show(context.getString(R.string.quick_notes_export_saved))
            }.onError { _, cause ->
                Logger.w("QuickNotes", "写出文件失败", cause)
                MuseToast.show(
                    exportResources.getString(
                        if (cause is NoteExportConflict) {
                            R.string.notes_export_conflict
                        } else {
                            R.string.quick_notes_export_failed
                        },
                    ),
                )
            }
        }
    }
    val markdownExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        saveExport(uri, viewModel::exportToMarkdown)
    }
    val jsonExport = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        saveExport(uri, viewModel::exportToJson)
    }

    val selectedNoteId = editingNoteId ?: activeNoteId
    val liveNote = key(selectedNoteId) {
        selectedNoteId?.let { id ->
            val noteFlow = remember(viewModel, id) { viewModel.observeActiveNote(id) }
            noteFlow.collectAsStateWithLifecycle(initialValue = state.notes.firstOrNull { it.id == id }).value
        }
    }
    val editingNote = liveNote?.takeIf { it.id == editingNoteId }
    val activeNote = liveNote?.takeIf { it.id == activeNoteId }
    val newId = creatingNoteId
    when {
        editingNote != null -> {
            val original = remember(editingNote.id) { editingNote }
            QuickNoteDialog(
                existing = original,
                saving = savingEdit,
                onDismiss = { editingNoteId = null },
                onSave = { title, content, tags, contentType ->
                    if (!savingEdit) {
                        savingEdit = true
                        viewModel.edit(original, title, content, tags, contentType) { saved ->
                            if (saved) editingNoteId = null
                            savingEdit = false
                        }
                    }
                },
                knownTags = state.allTags,
            )
        }
        newId != null -> QuickNoteDialog(
            existing = null,
            saving = savingEdit,
            onDismiss = { creatingNoteId = null },
            onSave = { title, content, tags, _ ->
                if (!savingEdit) {
                    savingEdit = true
                    viewModel.add(newId, title, content, tags.distinct(), folder = state.selectedFolder.orEmpty()) { saved ->
                        if (saved) {
                            creatingNoteId = null
                            MuseToast.show(context.getString(R.string.quick_notes_saved))
                        }
                        savingEdit = false
                    }
                }
            },
            knownTags = state.allTags,
        )
        activeNote != null -> Ui106QuickNoteDetail(
            note = activeNote,
            noteActions = {
                Ui107QuickNoteActions(activeNote, viewModel, state.allTags, onOpenScheduledTask)
            },
            now = timeTicker,
            reminderFailed = state.failedReminders[activeNote.id] == activeNote.reminderAt,
            onBack = { activeNoteId = null },
            onEdit = { editingNoteId = activeNote.id },
            onMore = { noteForMenu = activeNote },
            updatingChecklist = updatingChecklist,
            onChecklistChange = { body ->
                if (!updatingChecklist) {
                    updatingChecklist = true
                    viewModel.edit(activeNote, activeNote.title, body, activeNote.tags, activeNote.contentType) {
                        updatingChecklist = false
                    }
                }
            },
        )
        else -> io.zer0.muse.ui.common.surface.MusePageScaffold(
            topBar = {
                MuseTopBar(
                    title = stringResource(R.string.quick_notes_title),
                    onBack = onBack,
                    actions = {
                        MuseTactileButton(
                            icon = MuseIcons.plus,
                            onClick = { creatingNoteId = UUID.randomUUID().toString() },
                            contentDescription = stringResource(R.string.quick_notes_new),
                        )
                        Box {
                            MuseTactileButton(
                                icon = MuseIcons.moreVertical,
                                onClick = { showListActions = true },
                                contentDescription = stringResource(R.string.quick_notes_more),
                            )
                            MuseAnchoredMenu(showListActions, { showListActions = false }, alignEnd = true) {
                                MuseListItem(
                                    onClick = {
                                        showListActions = false
                                        showQuickCaptureSettings = true
                                    },
                                    headlineContent = { Text(stringResource(R.string.settings_screen_quick_notes)) },
                                )
                                MuseListItem(
                                    onClick = {
                                        showListActions = false
                                        showExportMenu = true
                                    },
                                    headlineContent = { Text(stringResource(R.string.quick_notes_file_actions)) },
                                )
                                MuseListItem(
                                    onClick = {
                                        showListActions = false
                                        viewModel.toggleTrash(true)
                                    },
                                    headlineContent = { Text(stringResource(R.string.quick_notes_trash)) },
                                )
                            }
                        }
                    },
                )
            },
            containerColor = MaterialTheme.colorScheme.background,
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    item(key = "browse") {
                        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                            MuseSearchField(
                                query = state.searchKeyword,
                                onQueryChange = viewModel::onSearchKeywordChange,
                                placeholder = stringResource(R.string.quick_notes_search),
                                clearActionLabel = stringResource(R.string.quick_notes_clear_search),
                            )
                            if (state.folders.isNotEmpty()) {
                                QuickNoteFolderFilterRow(state.folders, state.selectedFolder, viewModel::onFolderSelected)
                            }
                            if (state.allTags.isNotEmpty()) {
                                QuickNoteTagFilterRow(state.allTags, state.selectedTag, viewModel::onTagSelected)
                            }
                        }
                    }
                    val filtered = state.searchKeyword.isNotBlank() || state.selectedTag != null || state.selectedFolder != null
                    val loadError = state.error
                    if (loadError != null) {
                        item(key = "error") {
                            MuseErrorStateBox(message = loadError, onRetry = viewModel::retryLoad)
                        }
                    } else if (state.isInitialLoading) {
                        item(key = "loading") { MuseLoadingState() }
                    } else if (state.notes.isEmpty()) {
                        item(key = "empty") {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                MuseEmptyState(
                                    icon = MuseIcons.bulb,
                                    title = stringResource(
                                        if (filtered) R.string.quick_notes_empty_search_title else R.string.quick_notes_empty_title,
                                    ),
                                )
                                if (filtered) {
                                    MuseTextAction(stringResource(R.string.quick_notes_clear_filters), viewModel::clearFilters)
                                }
                            }
                        }
                    }
                    if (state.hasPrevious) {
                        item(key = "load_previous") {
                            MuseTextAction(stringResource(R.string.notes_load_newer), viewModel::loadPrevious)
                        }
                    }
                    items(state.notes, key = { "note-" + it.id }) { note ->
                        Ui106QuickNoteCard(
                            note = note,
                            now = timeTicker,
                            reminderFailed = state.failedReminders[note.id] == note.reminderAt,
                            onOpen = { activeNoteId = note.id },
                            onMore = { noteForMenu = note },
                        )
                    }
                    if (state.hasMore) {
                        item(key = "load_more") {
                            MuseTextAction(stringResource(R.string.quick_notes_load_more), viewModel::loadMore)
                        }
                    }
                }
                Ui106QuickNoteCapture(
                    value = inputText,
                    onValueChange = { text ->
                        if (text != inputText) draftId = null
                        inputText = text
                    },
                    onSave = ::saveInput,
                    saving = savingInput,
                )
            }
        }
    }

    if (showQuickCaptureSettings) {
        QuickCaptureSettingsSheet(
            quickCaptureEnabled = quickCaptureEnabled,
            quickCaptureOverlayEnabled = quickCaptureOverlayEnabled,
            context = context,
            settings = settings,
            onDismiss = { showQuickCaptureSettings = false },
        )
    }

    noteToDelete?.let { note ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.quick_notes_delete_title),
            itemName = note.title,
            consequence = stringResource(R.string.quick_notes_move_to_trash_hint),
            onConfirm = {
                // 改为 soft delete(移入回收站),用户可在回收站恢复或永久删除
                viewModel.delete(note.id)
                if (activeNoteId == note.id) activeNoteId = null
                noteToDelete = null
            },
            onDismiss = { noteToDelete = null },
        )
    }

    noteForMenu?.let { selected ->
        val note = state.notes.firstOrNull { it.id == selected.id } ?: return@let
        val chatText = note.chatHandoffText()?.takeUnless { chatActions.opening }
        QuickNoteActionMenu(
            note = note,
            onDismiss = { noteForMenu = null },
            onEdit = {
                noteForMenu = null
                editingNoteId = note.id
            },
            onCopy = {
                noteForMenu = null
                copyNote(note)
            },
            onOpenChatDraft = chatText?.let { text ->
                open@{
                    if (noteForMenu?.id != note.id) return@open
                    noteForMenu = null
                    chatActions.open(text, null)
                }
            },
            directRecipient = chatActions.recipient?.takeIf { chatText?.supportsDirectSend == true },
            onConfirmDirectSend = { recipient ->
                if (chatText != null && noteForMenu?.id == note.id) {
                    noteForMenu = null
                    sendConfirmation = QuickNoteSendConfirmation(note.id, chatText, recipient)
                }
            },
            onSetFolder = {
                noteForMenu = null
                noteForFolder = note
            },
            onSetReminder = {
                noteForMenu = null
                noteForReminder = note
            },
            onToggleEncrypt = {
                noteForMenu = null
                viewModel.setEncrypted(note.id, !note.encrypted)
            },
            // v2.6.7: 附件读写入口。读侧（卡片显示「N 个附件」）早就在，
            // 但全仓没人能写进去，addAttachment 一直是零调用。
            attachments = QuickNotesViewModel.parseAttachments(note.attachmentsJson),
            onAttachImage = {
                noteForMenu = null
                noteIdForAttachment = note.id
                attachImageLauncher.launchSafely(
                    "image/*",
                    context,
                )
            },
            onRemoveAttachment = { path ->
                noteForMenu = null
                viewModel.removeAttachment(note.id, path)
            },
            onDelete = {
                noteForMenu = null
                noteToDelete = note
            },
        )
    }

    sendConfirmation?.let { confirmation ->
        QuickNoteSendDialog(
            confirmation = confirmation,
            onDismiss = { sendConfirmation = null },
            onConfirm = confirm@{
                if (sendConfirmation != confirmation) return@confirm
                val current = viewModel.state.value.notes.firstOrNull { it.id == confirmation.noteId }?.chatHandoffText()
                sendConfirmation = null
                if (current != null) {
                    chatActions.open(current, confirmation.recipientFor(current))
                }
            },
        )
    }

    // 导出/导入菜单
    if (showExportMenu) {
        QuickNoteExportMenu(
            onDismiss = { showExportMenu = false },
            onExportMarkdown = {
                showExportMenu = false
                if (state.hasActiveNotes) {
                    markdownExport.launchSafely("Mulin-quick-notes.md", context)
                } else {
                    MuseToast.show(localizedResources.getString(R.string.quick_notes_export_empty))
                }
            },
            onExportJson = {
                showExportMenu = false
                if (state.hasActiveNotes) {
                    jsonExport.launchSafely("Mulin-quick-notes.json", context)
                } else {
                    MuseToast.show(localizedResources.getString(R.string.quick_notes_export_empty))
                }
            },
            onImportJson = {
                showExportMenu = false
                importLauncher.launchSafely(arrayOf("application/json", "text/plain", "*/*"), context)
            },
        )
    }

    // 文件夹设置弹窗
    noteForFolder?.let { note ->
        QuickNoteFolderDialog(
            folders = state.folders,
            onDismiss = { noteForFolder = null },
            onSelect = { folder ->
                viewModel.setFolder(note.id, folder)
                noteForFolder = null
            },
        )
    }

    // 提醒设置弹窗(日期 + 时间选择器)
    noteForReminder?.let { selected ->
        val note = state.notes.firstOrNull { it.id == selected.id } ?: selected
        QuickNoteReminderDialog(
            currentReminderAt = note.reminderAt,
            deliveryFailed = state.failedReminders[note.id] == note.reminderAt,
            onDismiss = { noteForReminder = null },
            onSet = { timestamp ->
                viewModel.setReminder(note.id, timestamp)
                noteForReminder = null
            },
            onCancel = {
                viewModel.cancelReminder(note.id, note.reminderAt)
                noteForReminder = null
            },
        )
    }

    // 回收站面板
    if (state.showTrash) {
        QuickNoteTrashDialog(
            items = state.trashItems,
            onDismiss = { viewModel.toggleTrash(false) },
            onRestore = { viewModel.restore(it.id) },
            onPermanentDelete = { noteToPermanentDelete = it },
            onClearAll = { trashToClear = state.trashItems.toList() },
        )
    }

    // 永久删除单条确认
    noteToPermanentDelete?.let { note ->
        MuseDialog(
            onDismissRequest = { noteToPermanentDelete = null },
            title = stringResource(R.string.quick_notes_delete_permanent_title),
            content = {
                Text(
                    text = stringResource(R.string.quick_notes_delete_permanent_confirm, note.title),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmText = stringResource(R.string.quick_notes_delete_permanent),
            destructive = true,
            onConfirm = {
                viewModel.deletePermanent(listOf(note))
                noteToPermanentDelete = null
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { noteToPermanentDelete = null },
        )
    }

    // 清空回收站确认
    if (trashToClear.isNotEmpty()) {
        MuseDialog(
            onDismissRequest = { trashToClear = emptyList() },
            title = stringResource(R.string.quick_notes_clear_trash),
            content = {
                Text(
                    text = stringResource(
                        R.string.quick_notes_clear_trash_confirm,
                        trashToClear.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmText = stringResource(R.string.quick_notes_clear_trash),
            destructive = true,
            onConfirm = {
                viewModel.deletePermanent(trashToClear)
                trashToClear = emptyList()
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { trashToClear = emptyList() },
        )
    }
}

@Composable
private fun QuickCaptureSettingsSheet(
    quickCaptureEnabled: Boolean,
    quickCaptureOverlayEnabled: Boolean,
    context: Context,
    settings: SettingsRepository,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    MuseBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = stringResource(R.string.quick_notes_settings_title),
                style = MaterialTheme.typography.titleLarge,
            )
            QuickCaptureSettingsRows(
                quickCaptureEnabled = quickCaptureEnabled,
                quickCaptureOverlayEnabled = quickCaptureOverlayEnabled,
                canDrawOverlays = { Settings.canDrawOverlays(context) },
                openOverlayPermission = {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:${context.packageName}"),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                },
                onCaptureChange = { enabled ->
                    scope.launch {
                        settings.saveQuickCaptureEnabled(enabled)
                        if (!enabled) QuickCaptureOverlayService.stop(context)
                    }
                },
                onOverlayChange = { enabled ->
                    scope.launch { settings.saveQuickCaptureOverlayEnabled(enabled) }
                },
            )
        }
    }
}

@Composable
internal fun QuickCaptureSettingsRows(
    quickCaptureEnabled: Boolean,
    quickCaptureOverlayEnabled: Boolean,
    canDrawOverlays: () -> Boolean,
    openOverlayPermission: () -> Unit,
    onCaptureChange: (Boolean) -> Unit,
    onOverlayChange: (Boolean) -> Unit,
) {
    var needsPermission by rememberSaveable { mutableStateOf(false) }
    var permissionRequestLaunched by rememberSaveable { mutableStateOf(false) }
    var permissionGranted by remember { mutableStateOf(canDrawOverlays()) }
    val permissionError = stringResource(R.string.quick_capture_overlay_permission_error)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        permissionGranted = canDrawOverlays()
        if (permissionRequestLaunched) {
            permissionRequestLaunched = false
            if (quickCaptureEnabled && permissionGranted) {
                needsPermission = false
                onOverlayChange(true)
            }
        }
    }
    val rowPadding = PaddingValues(vertical = MuseSpacing.xs)
    SettingsSwitchRow(
        title = stringResource(R.string.quick_capture_settings_in_app_entry),
        checked = quickCaptureEnabled,
        onCheckedChange = { enabled ->
            if (!enabled) {
                needsPermission = false
                permissionRequestLaunched = false
            }
            onCaptureChange(enabled)
        },
        titleMaxLines = 3,
        contentPadding = rowPadding,
    )
    Column {
        val showPermission = quickCaptureEnabled && needsPermission && !permissionGranted
        SettingsSwitchRow(
            title = stringResource(R.string.quick_capture_settings_cross_app),
            checked = quickCaptureEnabled && quickCaptureOverlayEnabled && permissionGranted,
            enabled = quickCaptureEnabled,
            onCheckedChange = { enabled ->
                permissionGranted = canDrawOverlays()
                needsPermission = enabled && !permissionGranted
                if (!needsPermission) onOverlayChange(enabled)
            },
            titleMaxLines = 3,
            contentPadding = rowPadding,
        )
        if (showPermission) {
            Text(
                text = stringResource(R.string.quick_capture_settings_overlay_needed),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            MuseTextAction(
                text = stringResource(R.string.quick_capture_settings_open_overlay_permission),
                onClick = {
                    runCatching {
                        permissionRequestLaunched = true
                        openOverlayPermission()
                    }.onFailure { failure ->
                        permissionRequestLaunched = false
                        Logger.w("QuickCaptureSettings", "Could not open overlay permission settings", failure)
                        MuseToast.show(permissionError)
                    }
                },
            )
        }
    }
}

@Composable
private fun QuickNoteTagFilterRow(
    tags: List<String>,
    selectedTag: String?,
    onTagSelected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        modifier = modifier.selectableGroup().fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
        contentPadding = PaddingValues(horizontal = MuseSpacing.xxs),
    ) {
        items(tags, key = { it }) { tag ->
            MuseChip(
                chipRole = MuseChipRole.RadioButton,
                selected = tag == selectedTag,
                onClick = { onTagSelected(tag) },
                label = "#$tag",
                modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
            )
        }
    }
}
