package io.zer0.muse.ui.workspace

import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.FileSizeFormatter
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.knowledge.domain.KnowledgeJobState
import io.zer0.muse.quicktask.QuickTaskActivity
import io.zer0.muse.quicktask.QuickTaskReceipt
import io.zer0.muse.ui.chat.ChatInputDraft
import io.zer0.muse.ui.chat.PendingDocument
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.navigation.LocalUi107Navigation
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.workspace.WorkspaceFileAccessState
import io.zer0.muse.workspace.WorkspaceFileProcessing
import io.zer0.muse.workspace.WorkspaceManager
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal enum class WorkspaceProcessingPage(@StringRes val title: Int) {
    SOURCE(R.string.ui107_workspace_source),
    TASK(R.string.ui107_workspace_task),
    IMPORT(R.string.ui107_workspace_import),
    DRAFT(R.string.ui107_workspace_draft),
}

internal data class WorkspaceProcessingSelection(
    val entry: WorkspaceManager.WorkspaceEntry,
    val initialPage: WorkspaceProcessingPage,
)

internal typealias OpenWorkspaceDraft = suspend (ChatInputDraft, suspend (String) -> Boolean) -> Boolean

@Composable
internal fun WorkspaceFileProcessingDialog(
    selection: WorkspaceProcessingSelection,
    manager: WorkspaceManager,
    processing: WorkspaceFileProcessing,
    onDismiss: () -> Unit,
    onOpenSource: ((String, String?) -> Unit)?,
    onOpenKnowledge: (() -> Unit)?,
    onOpenDraft: OpenWorkspaceDraft?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val openKnowledgeDocument = LocalUi107Navigation.current?.openKnowledgeDocument
    val libraries by processing.libraries.collectAsStateWithLifecycle(initialValue = emptyList())
    val settings: SettingsRepository = koinInject()
    val assistants: AssistantRepository = koinInject()
    val recipient by remember(settings, assistants) {
        combine(settings.defaultAssistantIdFlow, assistants.observeAll) { id, list ->
            list.firstOrNull { it.id == id.ifBlank { "default" } && it.enabled && it.name.isNotBlank() }
        }
    }.collectAsStateWithLifecycle(initialValue = null)
    val confirmedAssistant = recipient
    var source by remember(selection) { mutableStateOf<WorkspaceManager.ProcessingSource?>(null) }
    var loaded by remember(selection) { mutableStateOf(false) }
    var page by remember(selection) { mutableStateOf(selection.initialPage) }
    var details by remember(selection) { mutableStateOf<io.zer0.muse.workspace.WorkspaceProcessingDetails?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var instructions by remember(page) { mutableStateOf("") }
    var libraryId by remember { mutableStateOf<String?>(null) }
    val current = source
    val file = current?.version
    val receipt = details?.receipt
    val targetLibrary = libraries.firstOrNull { it.id == libraryId }
    val importSupported = file != null && processing.supportsImport(file)

    LaunchedEffect(selection) {
        source = manager.processingSource(selection.entry)
        loaded = true
    }
    LaunchedEffect(file, libraries, refresh) {
        if (file != null) {
            do {
                resultOf { processing.details(file, libraries) }
                    .onSuccess { details = it }
                    .onError { _, error ->
                        Logger.w("WorkspaceProcessing", "Could not load the file actions", error)
                        failed = true
                    }
                val importing = details?.imports.orEmpty().any {
                    it.state == KnowledgeJobState.QUEUED || it.state == KnowledgeJobState.RUNNING ||
                        it.state == KnowledgeJobState.CANCEL_REQUESTED
                }
                if (importing) delay(1_500)
            } while (importing)
        }
    }

    fun execute(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                resultOf { action() }.onError { _, error ->
                    Logger.w("WorkspaceProcessing", "File action failed", error)
                    failed = true
                }
            } finally {
                busy = false
            }
        }
    }

    fun close() {
        if (busy) return
        if (page != selection.initialPage) {
            page = selection.initialPage
            failed = false
        } else {
            onDismiss()
        }
    }

    val confirm: (() -> Unit)? = if (current == null) null else when (page) {
        WorkspaceProcessingPage.SOURCE -> null
        WorkspaceProcessingPage.TASK -> ({
            execute {
                val id = receipt?.let { existing ->
                    check(manager.isProcessingSourceCurrent(current.version))
                    existing.id
                } ?: processing.createTask(current.version, instructions)
                QuickTaskActivity.open(context, id)
                refresh++
                onDismiss()
            }
        })
        WorkspaceProcessingPage.IMPORT -> ({
            if (targetLibrary != null) {
                execute {
                    processing.importIntoLibrary(current, targetLibrary.id)
                    refresh++
                    page = WorkspaceProcessingPage.SOURCE
                }
            }
        })
        WorkspaceProcessingPage.DRAFT -> if (confirmedAssistant == null) null else onOpenDraft?.let { open ->
            {
                execute {
                    val version = current.version
                    val draft = ChatInputDraft(
                        text = instructions.trim(),
                        documents = listOf(
                            PendingDocument(
                                name = version.name,
                                content = context.getString(
                                    R.string.chat_attachment_workspace_ref,
                                    version.path,
                                    FileSizeFormatter.format(version.bytes),
                                ),
                                charCount = 0,
                                mimeType = version.mimeType,
                                sizeBytes = version.bytes,
                                workspacePath = version.path,
                                persistWithDraft = true,
                            ),
                        ),
                    )
                    val decision = UUID.randomUUID().toString()
                    val opened = try {
                        open(draft) { session ->
                            processing.authorizeDraft(version, decision, session, confirmedAssistant.id)
                        }
                    } catch (error: Exception) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { manager.revokeFileAccess(decision) }
                        throw error
                    }
                    if (opened) {
                        onDismiss()
                    } else {
                        manager.revokeFileAccess(decision)
                        failed = true
                    }
                }
            }
        }
    }

    MuseDialog(
        onDismissRequest = ::close,
        title = stringResource(page.title),
        dismissText = stringResource(R.string.common_close),
        onDismiss = ::close,
        confirmText = stringResource(
            when (page) {
                WorkspaceProcessingPage.SOURCE -> R.string.common_close
                WorkspaceProcessingPage.TASK -> if (receipt == null) R.string.ui107_workspace_task_create else R.string.ui107_workspace_task_open
                WorkspaceProcessingPage.IMPORT -> R.string.ui107_workspace_import_confirm
                WorkspaceProcessingPage.DRAFT -> R.string.ui107_workspace_draft_open
            },
        ),
        confirmEnabled = !busy && when (page) {
            WorkspaceProcessingPage.SOURCE -> true
            WorkspaceProcessingPage.TASK -> details != null && (receipt != null || instructions.isNotBlank())
            WorkspaceProcessingPage.IMPORT -> importSupported && targetLibrary != null
            WorkspaceProcessingPage.DRAFT -> confirmedAssistant != null
        },
        onConfirm = confirm,
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(selection.entry.name, style = MaterialTheme.typography.titleMedium)
                if (!loaded || busy) MuseSpinner()
                if (loaded && current == null) Text(stringResource(R.string.ui107_workspace_unavailable))
                if (failed) Text(stringResource(R.string.ui107_workspace_action_failed), color = MaterialTheme.colorScheme.error)
                if (file != null) {
                    when (page) {
                        WorkspaceProcessingPage.SOURCE -> {
                            Text(file.path, style = MaterialTheme.typography.bodyMedium)
                            val metadata = if (file.modifiedAt > 0L) {
                                stringResource(
                                    R.string.ui107_workspace_file_metadata,
                                    displayTime(file.modifiedAt),
                                    FileSizeFormatter.format(file.bytes),
                                )
                            } else {
                                FileSizeFormatter.format(file.bytes)
                            }
                            Text(metadata, style = MaterialTheme.typography.bodySmall)
                            val origin = details?.origin
                            if (origin != null && onOpenSource != null) {
                                WorkspaceProcessingRow(
                                    label = stringResource(R.string.ui107_workspace_source_chat),
                                    detail = origin.title + " · " + displayTime(origin.createdAt),
                                ) {
                                    execute {
                                        check(manager.isProcessingSourceCurrent(file))
                                        val latest = processing.details(file, libraries).origin
                                        check(latest == origin)
                                        onOpenSource(origin.sessionId, origin.messageId)
                                        onDismiss()
                                    }
                                }
                            } else if (details != null) {
                                Text(stringResource(R.string.ui107_workspace_source_no_chat), style = MaterialTheme.typography.bodySmall)
                            }
                            WorkspaceProcessingRow(
                                stringResource(R.string.ui107_workspace_task),
                                receipt?.let { taskProgress(it) },
                            ) { page = WorkspaceProcessingPage.TASK }
                            details?.imports.orEmpty().forEach { item ->
                                val status = item.revision?.let {
                                    stringResource(R.string.ui107_workspace_revision, it)
                                } ?: stringResource(importStatus(item.state))
                                val docId = item.documentId
                                if (docId != null && openKnowledgeDocument != null) {
                                    WorkspaceProcessingRow(item.library, status) {
                                        openKnowledgeDocument(docId)
                                        onDismiss()
                                    }
                                } else {
                                    Text(stringResource(R.string.ui107_workspace_import_status, item.library, status))
                                }
                            }
                            WorkspaceProcessingRow(stringResource(R.string.ui107_workspace_import)) {
                                page = WorkspaceProcessingPage.IMPORT
                            }
                            if (onOpenDraft != null) {
                                WorkspaceProcessingRow(stringResource(R.string.ui107_workspace_draft)) {
                                    page = WorkspaceProcessingPage.DRAFT
                                }
                            }
                            if (onOpenKnowledge != null && details?.imports?.isNotEmpty() == true) {
                                WorkspaceProcessingRow(stringResource(R.string.ui107_workspace_knowledge_open)) {
                                    onOpenKnowledge()
                                    onDismiss()
                                }
                            }
                        }
                        WorkspaceProcessingPage.TASK -> if (receipt == null) {
                            if (details != null) WorkspaceRequirements(instructions, { instructions = it }, busy)
                        } else {
                            Text(taskProgress(receipt))
                            receipt.draft.items.forEachIndexed { index, item ->
                                Text(
                                    stringResource(
                                        if (index in receipt.checkedItems) R.string.ui107_workspace_step_done
                                        else R.string.ui107_workspace_step_pending,
                                        item,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                        WorkspaceProcessingPage.IMPORT -> {
                            if (importSupported) {
                                Text(stringResource(R.string.ui107_workspace_import_hint), style = MaterialTheme.typography.bodyMedium)
                                if (libraries.isEmpty()) Text(stringResource(R.string.ui107_workspace_no_libraries))
                                Column(Modifier.selectableGroup()) {
                                    libraries.forEach { library ->
                                        MuseListItem(
                                            modifier = Modifier.selectable(
                                                selected = library.id == libraryId,
                                                enabled = !busy,
                                                role = Role.RadioButton,
                                                onClick = { libraryId = library.id },
                                            ),
                                            headlineContent = { Text(library.name) },
                                            supportingContent = {
                                                Text(stringResource(R.string.ui107_workspace_library_count, library.docCount))
                                            },
                                            trailingContent = if (library.id == libraryId) {
                                                { Icon(MuseIcons.check, contentDescription = null) }
                                            } else {
                                                null
                                            },
                                        )
                                    }
                                }
                            } else {
                                Text(stringResource(R.string.ui107_workspace_import_archive))
                            }
                            if (onOpenKnowledge != null) {
                                WorkspaceProcessingRow(stringResource(R.string.ui107_workspace_knowledge_open)) {
                                    if (!busy) {
                                        onOpenKnowledge()
                                        onDismiss()
                                    }
                                }
                            }
                        }
                        WorkspaceProcessingPage.DRAFT -> {
                            if (confirmedAssistant == null) {
                                Text(stringResource(R.string.ui107_workspace_assistant_unavailable))
                            } else {
                                Text(stringResource(R.string.ui107_workspace_assistant, confirmedAssistant.name))
                                Text(stringResource(R.string.ui107_workspace_draft_hint), style = MaterialTheme.typography.bodyMedium)
                                WorkspaceRequirements(instructions, { instructions = it }, busy)
                            }
                            MuseCapsuleButton(
                                text = stringResource(R.string.ui107_workspace_deny),
                                onClick = {
                                    execute {
                                        check(manager.recordFileAccess(file, UUID.randomUUID().toString(), null))
                                        onDismiss()
                                    }
                                },
                                enabled = !busy,
                                variant = IosCapsuleButtonVariant.Text,
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
internal fun WorkspaceFileAccessDialog(
    processing: WorkspaceFileProcessing,
    manager: WorkspaceManager,
    onOpenSource: ((String, String?) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var records by remember { mutableStateOf<List<io.zer0.muse.workspace.WorkspaceAccessRecord>?>(null) }
    var pendingRevoke by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh) {
        while (true) {
            resultOf { processing.accessRecords() }.onSuccess {
                failed = false
                records = it
            }.onError { _, error ->
                Logger.w("WorkspaceAccess", "Could not load recent file grants", error)
                failed = true
            }
            delay(10_000)
        }
    }
    MuseDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = stringResource(R.string.ui107_workspace_access),
        dismissText = stringResource(R.string.common_close),
        onDismiss = { if (!busy) onDismiss() },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(
                    text = stringResource(R.string.workspace_file_access_scope),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (records == null && !failed) MuseSpinner()
                if (failed) Text(stringResource(R.string.ui107_workspace_action_failed), color = MaterialTheme.colorScheme.error)
                if (records?.isEmpty() == true) Text(stringResource(R.string.ui107_workspace_no_access))
                records.orEmpty().forEach { record ->
                    val access = record.access
                    val state = record.state
                    Text(access.file.name, style = MaterialTheme.typography.titleSmall)
                    Text(access.file.path, style = MaterialTheme.typography.bodySmall)
                    Text(
                        stringResource(R.string.ui107_workspace_access_status, stringResource(accessStatus(state)), displayTime(access.createdAt)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (state == WorkspaceFileAccessState.ACTIVE) {
                        access.expiresAt?.let {
                            Text(stringResource(R.string.ui107_workspace_access_expires, displayTime(it)), style = MaterialTheme.typography.bodySmall)
                        }
                        WorkspaceProcessingRow(stringResource(R.string.ui107_workspace_revoke)) { pendingRevoke = access.id }
                    }
                    if (state != WorkspaceFileAccessState.ACTIVE) {
                        Text(
                            text = stringResource(R.string.workspace_file_access_restore),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val sessionId = access.sessionId
                    if (record.sessionExists && sessionId != null && onOpenSource != null) {
                        WorkspaceProcessingRow(stringResource(R.string.ui107_workspace_source_chat), record.sessionTitle) {
                            onOpenSource(sessionId, null)
                            onDismiss()
                        }
                    }
                }
            }
        },
    )
    val target = pendingRevoke
    if (target != null) {
        MuseDialog(
            onDismissRequest = { if (!busy) pendingRevoke = null },
            title = stringResource(R.string.ui107_workspace_revoke),
            confirmText = stringResource(R.string.ui107_workspace_revoke),
            content = { Text(stringResource(R.string.ui107_workspace_revoke_hint)) },
            confirmEnabled = !busy,
            onDismiss = { if (!busy) pendingRevoke = null },
            destructive = true,
            onConfirm = {
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            resultOf { manager.revokeFileAccess(target) }.onSuccess {
                                pendingRevoke = null
                                refresh++
                            }.onError { _, error ->
                                Logger.w("WorkspaceAccess", "Could not revoke a file grant", error)
                                pendingRevoke = null
                                failed = true
                            }
                        } finally {
                            busy = false
                        }
                    }
                }
            },
        )
    }
}

@Composable
private fun WorkspaceRequirements(value: String, change: (String) -> Unit, busy: Boolean) {
    MuseTextField(
        value = value,
        onValueChange = { change(it.take(2_000)) },
        enabled = !busy,
        label = { Text(stringResource(R.string.ui107_workspace_requirements)) },
        minLines = 2,
        maxLines = 5,
    )
}

@Composable
private fun WorkspaceProcessingRow(label: String, detail: String? = null, onClick: () -> Unit) {
    MuseListItem(
        onClick = onClick,
        headlineContent = { Text(label) },
        supportingContent = if (detail == null) null else ({ Text(detail) }),
    )
}

@Composable
private fun taskProgress(receipt: QuickTaskReceipt): String =
    stringResource(R.string.ui107_workspace_task_progress, receipt.checkedItems.size, receipt.draft.items.size)

@Composable
private fun displayTime(milliseconds: Long): String {
    val context = LocalContext.current
    val time = Date(milliseconds)
    return DateFormat.getDateFormat(context).format(time) + " " + DateFormat.getTimeFormat(context).format(time)
}

private fun importStatus(state: KnowledgeJobState): Int = when (state) {
    KnowledgeJobState.QUEUED -> R.string.ui107_workspace_import_queued
    KnowledgeJobState.RUNNING, KnowledgeJobState.CANCEL_REQUESTED -> R.string.ui107_workspace_import_running
    KnowledgeJobState.SUCCEEDED, KnowledgeJobState.SUCCEEDED_WITH_WARNINGS -> R.string.ui107_workspace_import_removed
    KnowledgeJobState.CANCELLED, KnowledgeJobState.WAITING_FOR_INPUT, KnowledgeJobState.FAILED -> R.string.ui107_workspace_import_attention
}

private fun accessStatus(state: WorkspaceFileAccessState): Int = when (state) {
    WorkspaceFileAccessState.ACTIVE -> R.string.ui107_workspace_access_active
    WorkspaceFileAccessState.EXPIRED -> R.string.ui107_workspace_access_expired
    WorkspaceFileAccessState.DENIED -> R.string.ui107_workspace_access_denied
    WorkspaceFileAccessState.REVOKED -> R.string.ui107_workspace_access_revoked
}
