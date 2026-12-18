package io.zer0.muse.ui.knowledge

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.withTransaction
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantExtensionKind
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.MISSING_KNOWLEDGE_SELECTION
import io.zer0.muse.data.assistant.hasKnowledgeSelection
import io.zer0.muse.data.knowledge.KnowledgeBaseEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal enum class LibraryBindingAction(val label: Int) {
    LimitToLibrary(R.string.ui107_library_limit_access),
    GrantWholeLibrary(R.string.ui107_library_grant_access),
    RevokeLibrary(R.string.ui107_library_revoke_access),
}

internal fun scopesAfterLibraryAccessChange(
    scopes: List<String>,
    libraryId: String,
    action: LibraryBindingAction,
    defaultLibraryIds: Set<String>,
): List<String> {
    val otherBindings = scopes.filterNot { it.substringBefore("::") == libraryId }
    return when (action) {
        LibraryBindingAction.LimitToLibrary -> listOf(libraryId + "::")
        LibraryBindingAction.GrantWholeLibrary -> otherBindings + (libraryId + "::")
        LibraryBindingAction.RevokeLibrary -> if (defaultLibraryIds.isEmpty()) otherBindings
        else (defaultLibraryIds - libraryId).map { it + "::" }
    }
}

@Composable
internal fun LibraryAssistantAccessDialog(library: KnowledgeBaseEntity, onDismiss: () -> Unit) {
    val database: MuseDb = koinInject()
    val repository: AssistantRepository = koinInject()
    val assistants by repository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val scope = rememberCoroutineScope()
    val kind = AssistantExtensionKind.KNOWLEDGE_BASE
    var editing by remember { mutableStateOf<AssistantEntity?>(null) }
    var confirmation by remember { mutableStateOf<Pair<AssistantEntity, LibraryBindingAction>?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }

    MuseDialog(
        title = stringResource(R.string.ui107_library_assistant_access),
        onDismissRequest = onDismiss,
        dismissText = stringResource(R.string.common_close),
        scrollContent = false,
        content = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                item(key = "library-name") { LibraryLocationText(library.name) }
                if (assistants.none { it.enabled }) {
                    item { Text(stringResource(R.string.ui107_library_no_assistants)) }
                }
                if (error) item { Text(stringResource(R.string.common_save_failed), color = MaterialTheme.colorScheme.error) }
                items(assistants.filter { it.enabled }, key = { "assistant:" + it.id }) { assistant ->
                    val scopes = repository.extensionIds(assistant, kind).filter { it.substringBefore("::") == library.id }
                    val state = when {
                        !assistant.hasKnowledgeSelection -> R.string.ui107_library_access_all
                        (library.id + "::") in scopes -> R.string.ui107_library_access_whole
                        scopes.isNotEmpty() -> R.string.ui107_library_access_folders
                        else -> R.string.ui107_library_access_none
                    }
                    Ui106LibraryAction(
                        label = assistant.name,
                        detail = stringResource(state),
                        icon = MuseIcons.bookOpen,
                        trailingIcon = MuseIcons.chevronRight,
                        enabled = !saving,
                        onClick = { editing = assistant },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    )
    editing?.let { assistant ->
        val scopes = repository.extensionIds(assistant, kind)
        val actions = when {
            !assistant.hasKnowledgeSelection -> listOf(LibraryBindingAction.LimitToLibrary, LibraryBindingAction.RevokeLibrary)
            (library.id + "::") in scopes -> listOf(LibraryBindingAction.RevokeLibrary)
            scopes.any { it.substringBefore("::") == library.id } ->
                listOf(LibraryBindingAction.GrantWholeLibrary, LibraryBindingAction.RevokeLibrary)
            else -> listOf(LibraryBindingAction.GrantWholeLibrary)
        }
        MuseDialog(
            title = assistant.name,
            onDismissRequest = { editing = null },
            dismissText = stringResource(R.string.common_cancel),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    actions.forEach { action ->
                        Ui106LibraryAction(
                            label = stringResource(action.label),
                            icon = MuseIcons.bookOpen,
                            onClick = {
                                editing = null
                                confirmation = assistant to action
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
        )
    }
    confirmation?.let { (assistant, action) ->
        val dismiss = { if (!saving) confirmation = null }
        MuseDialog(
            title = stringResource(action.label),
            onDismissRequest = dismiss,
            onDismiss = dismiss,
            dismissText = stringResource(R.string.common_cancel),
            confirmEnabled = !saving,
            content = {
                Text(stringResource(R.string.ui107_library_confirm_access, assistant.name, library.name))
                if (action == LibraryBindingAction.RevokeLibrary && !assistant.hasKnowledgeSelection) {
                    Text(stringResource(R.string.ui107_library_revoke_default_detail))
                }
            },
            onConfirm = {
                if (!saving) {
                    saving = true
                    error = false
                    val generation = ProcessWriteGate.generation
                    scope.launch {
                        try {
                            val saved = resultOf {
                                database.withTransaction {
                                    if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@withTransaction false
                                    val current = repository.getById(assistant.id) ?: return@withTransaction false
                                    if (!current.enabled || kind.fields(current) != kind.fields(assistant)) return@withTransaction false
                                    val libraryDao = database.knowledgeBaseDao()
                                    if (libraryDao.getById(library.id) == null) return@withTransaction false
                                    val defaultLibraries = if (!current.hasKnowledgeSelection) {
                                        libraryDao.getAll().map { it.id }.toSet()
                                    } else emptySet()
                                    val next = scopesAfterLibraryAccessChange(
                                        repository.extensionIds(current, kind), library.id, action, defaultLibraries,
                                    )
                                    if (next.isEmpty()) {
                                        repository.update(current.id) {
                                            it.copy(knowledgeBaseIdsJson = MISSING_KNOWLEDGE_SELECTION, knowledgeFolderScopesJson = "[]")
                                        }
                                        true
                                    } else {
                                        repository.saveExtensionIds(current.id, kind, kind.fields(current), next, generation)
                                    }
                                }
                            }.onError { _, cause ->
                                Logger.w("KnowledgeLibrary", "Could not update assistant library access", cause)
                            }.getOrNull() == true
                            error = !saved
                            confirmation = null
                        } finally {
                            saving = false
                        }
                    }
                }
            },
        )
    }
}
