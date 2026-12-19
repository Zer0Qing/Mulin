package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeBaseDao
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.storage.KnowledgeLibraryChanged
import io.zer0.muse.knowledge.storage.KnowledgeLibraryEdit
import io.zer0.muse.knowledge.storage.KnowledgeLibraryEditor
import io.zer0.muse.knowledge.storage.KnowledgeLibraryUnavailable
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.rag.KnowledgeIndexTarget
import io.zer0.muse.rag.KnowledgeRestoreInProgress
import io.zer0.muse.tools.KnowledgeCascade
import io.zer0.muse.tools.KnowledgeCascade.FolderResult
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.settings.SettingField
import io.zer0.muse.ui.theme.MusePaddings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class KnowledgeFolderAction { Create, Rename, Delete }

internal data class KnowledgeFolderRequest(val action: KnowledgeFolderAction, val kbId: String, val path: String) : java.io.Serializable

internal data class LibraryDeleteRequest(val id: String, val name: String, val generation: Long = ProcessWriteGate.generation)

private fun Throwable?.libraryWriteMessage(fallback: Int): Int = when (this) {
    is KnowledgeLibraryChanged -> R.string.kb_manage_changed
    is KnowledgeLibraryUnavailable -> R.string.kb_manage_unavailable
    is KnowledgeRestoreInProgress -> R.string.knowledge_document_restore_busy
    else -> fallback
}

@Composable
internal fun KnowledgeLibraryDialogs(
    editingKb: KnowledgeLibraryEdit?,
    deletingKb: LibraryDeleteRequest?,
    reindexConfirmKb: KnowledgeBaseEntity?,
    folderRequest: KnowledgeFolderRequest?,
    reindexing: Boolean,
    database: MuseDb,
    kbDao: KnowledgeBaseDao,
    cascade: KnowledgeCascade,
    appScope: CoroutineScope,
    scope: CoroutineScope,
    onCloseEditor: () -> Unit,
    onCloseDeletion: () -> Unit,
    onLibraryDeleted: (String) -> Unit,
    onCloseReindex: () -> Unit,
    onReindex: (KnowledgeIndexTarget) -> Unit,
    onCloseFolder: () -> Unit,
    onFolderRenamed: (libraryId: String, oldPath: String, newPath: String) -> Unit,
) {
    val resources by rememberUpdatedState(LocalResources.current)
    editingKb?.let { target ->
        key(target) {
            val creating = target.name == null
            val editor = remember(database, kbDao) { KnowledgeLibraryEditor(database, kbDao) }
            val displayName = target.name?.let { resources.defaultLibraryName(target.id, it) }.orEmpty()
            val displayDescription = resources.defaultLibraryDescription(target.id, target.description)
            KbEditDialog(
                title = stringResource(if (creating) R.string.kb_manage_create else R.string.kb_manage_edit),
                initialName = displayName,
                initialDescription = displayDescription,
                onSave = { name, description ->
                    val storedName = if (name == displayName) target.name ?: name else name
                    val storedDescription = if (description == displayDescription) target.description else description
                    when (val result = resultOf { editor.save(target, storedName, storedDescription) }) {
                        is io.zer0.common.Result.Success -> {
                            val message = if (creating) R.string.kb_manage_created else R.string.kb_manage_updated
                            MuseToast.show(resources.getString(message, name))
                            null
                        }
                        is io.zer0.common.Result.Error -> {
                            Logger.w("KnowledgeScreen", "Could not save the knowledge base", result.throwable)
                            result.throwable.libraryWriteMessage(R.string.common_save_failed)
                        }
                    }
                },
                onDismiss = onCloseEditor,
            )
        }
    }

    deletingKb?.let { target ->
        key(target) {
            var deleting by remember { mutableStateOf(false) }
            var error by remember { mutableStateOf<Int?>(null) }
            val dismiss = { if (!deleting) onCloseDeletion() }
            val canDelete = !deleting && error != R.string.kb_manage_changed && error != R.string.kb_manage_unavailable
            MuseDialog(
                title = stringResource(R.string.kb_manage_delete_confirm, target.name),
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                        Text(stringResource(R.string.kb_manage_delete_consequence))
                        error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmText = stringResource(if (deleting) R.string.knowledge_folder_deleting else R.string.common_delete),
                confirmEnabled = canDelete,
                destructive = true,
                dismissText = if (deleting) null else stringResource(R.string.common_cancel),
                onDismissRequest = dismiss,
                onDismiss = dismiss,
                onConfirm = {
                    if (canDelete && !deleting) {
                        deleting = true
                        error = null
                        // 使用应用级长生命周期作用域，关闭弹窗或退出页面也不会中途打断删库事务
                        appScope.launch(kotlinx.coroutines.NonCancellable) {
                            try {
                                val result = cascade.deleteKnowledgeBase(target.id, target.name, target.generation)
                                withContext(Dispatchers.Main) {
                                    when (result) {
                                        is io.zer0.common.Result.Success -> {
                                            onLibraryDeleted(target.id)
                                            onCloseDeletion()
                                            MuseToast.show(resources.getString(R.string.kb_manage_deleted, target.name))
                                        }
                                        is io.zer0.common.Result.Error -> {
                                            error = result.throwable.libraryWriteMessage(R.string.kb_manage_delete_failed)
                                        }
                                    }
                                }
                            } finally {
                                withContext(Dispatchers.Main) { deleting = false }
                            }
                        }
                    }
                },
            )
        }
    }

    reindexConfirmKb?.let { kb ->
        MuseDialog(
            onDismissRequest = onCloseReindex,
            title = stringResource(R.string.kb_reindex_all),
            content = {
                Text(
                    text = stringResource(R.string.kb_reindex_kb_confirm, kb.name, kb.docCount),
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmText = stringResource(R.string.kb_reindex_all),
            confirmEnabled = !reindexing,
            onConfirm = {
                onCloseReindex()
                onReindex(KnowledgeIndexTarget.Library(kb.id, kb.name))
            },
            onDismiss = onCloseReindex,
        )
    }

    folderRequest?.let { request ->
        key(request) {
            val action = request.action
            val deleting = action == KnowledgeFolderAction.Delete
            val originalName = if (action == KnowledgeFolderAction.Create) "" else request.path.substringAfterLast('/')
            var name by rememberSaveable { mutableStateOf(originalName) }
            var saving by remember { mutableStateOf(false) }
            var message by remember { mutableStateOf<String?>(null) }
            val trimmed = name.trim()
            val validName = KnowledgeFolderBrowser.isValidName(trimmed)
            val canSave = !saving && (deleting || validName && trimmed != originalName)
            val dismiss = { if (!saving) onCloseFolder() }
            MuseDialog(
                title = stringResource(
                    when (action) {
                        KnowledgeFolderAction.Create -> R.string.knowledge_folder_new
                        KnowledgeFolderAction.Rename -> R.string.knowledge_folder_rename
                        KnowledgeFolderAction.Delete -> R.string.knowledge_folder_delete
                    },
                ),
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                        if (deleting) {
                            Text(stringResource(R.string.knowledge_folder_delete_confirm, request.path))
                        } else {
                            SettingField(
                                label = stringResource(R.string.knowledge_folder_name_label),
                                value = name,
                                onValueChange = {
                                    name = it
                                    message = null
                                },
                                enabled = !saving,
                            )
                            if (name.isNotEmpty() && !validName) {
                                Text(
                                    stringResource(R.string.knowledge_folder_invalid_name),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                        message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                },
                confirmText = stringResource(
                    when {
                        deleting && saving -> R.string.knowledge_folder_deleting
                        deleting -> R.string.common_delete
                        saving -> R.string.knowledge_document_saving
                        else -> R.string.common_save
                    },
                ),
                destructive = deleting,
                confirmEnabled = canSave,
                dismissText = if (saving) null else stringResource(R.string.common_cancel),
                onDismissRequest = dismiss,
                onDismiss = dismiss,
                onConfirm = {
                    if (canSave && !saving) {
                        saving = true
                        message = null
                        scope.launch {
                            try {
                                resultOf {
                                    when (action) {
                                        KnowledgeFolderAction.Create -> {
                                            val path = listOf(request.path, trimmed).filter(String::isNotEmpty).joinToString("/")
                                            cascade.createFolder(request.kbId, path)
                                        }
                                        KnowledgeFolderAction.Rename -> cascade.renameFolder(request.kbId, request.path, trimmed)
                                        KnowledgeFolderAction.Delete -> cascade.deleteFolder(request.kbId, request.path)
                                    }
                                }.onSuccess { result ->
                                    when (result) {
                                        is FolderResult.Ok -> {
                                            if (action == KnowledgeFolderAction.Rename) {
                                                onFolderRenamed(request.kbId, request.path, result.path)
                                            }
                                            onCloseFolder()
                                            MuseToast.show(
                                                when (action) {
                                                    KnowledgeFolderAction.Create -> resources.getString(
                                                        R.string.knowledge_folder_created,
                                                        result.path,
                                                    )
                                                    KnowledgeFolderAction.Rename -> resources.getString(
                                                        R.string.knowledge_folder_renamed,
                                                        trimmed,
                                                    )
                                                    KnowledgeFolderAction.Delete -> resources.getString(R.string.knowledge_folder_deleted)
                                                },
                                            )
                                        }
                                        FolderResult.NameConflict ->
                                            message =
                                                resources.getString(R.string.knowledge_folder_name_duplicate, trimmed)
                                        FolderResult.InvalidName -> message = resources.getString(R.string.knowledge_folder_invalid_name)
                                        FolderResult.NotFound -> message = resources.getString(R.string.knowledge_folder_unavailable)
                                    }
                                }.onError { _, error ->
                                    Logger.w("KnowledgeScreen", "Could not update the knowledge folder", error)
                                    message = resources.getString(
                                        if (deleting) R.string.knowledge_folder_delete_failed else R.string.common_save_failed,
                                    )
                                }
                            } finally {
                                saving = false
                            }
                        }
                    }
                },
            )
        }
    }
}
