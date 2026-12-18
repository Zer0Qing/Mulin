package io.zer0.muse.ui.knowledge

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.hasKnowledgeSelection
import io.zer0.muse.data.knowledge.KnowledgeBaseDao
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.knowledge.domain.KnowledgeScope
import io.zer0.muse.knowledge.retrieval.KnowledgeReadAccess
import io.zer0.muse.knowledge.retrieval.resolveReadAccess
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.rag.RagService
import io.zer0.muse.ui.navigation.LocalOpenKnowledgeLibrary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun KnowledgeDocumentPicker(
    assistant: AssistantEntity?,
    knowledgeDocs: List<KnowledgeDocEntity>,
    initialIds: List<String>,
    onApply: (List<KnowledgeDocEntity>, Set<String>) -> Boolean,
    onDismiss: () -> Unit,
    requiredAssistantId: String? = null,
) {
    val libraryDao = koinInject<KnowledgeBaseDao>()
    val documentDao = koinInject<KnowledgeDocDao>()
    val scope = rememberCoroutineScope()
    val original = remember { initialIds.distinct() }
    var selectedIds by rememberSaveable { mutableStateOf(ArrayList(original)) }
    var applying by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val libraryRows by libraryDao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val assistantRepository = koinInject<AssistantRepository>()
    val rag = koinInject<RagService>()
    var retry by remember { mutableIntStateOf(0) }
    var query by rememberSaveable(assistant?.id) { mutableStateOf("") }
    var libraryId by rememberSaveable(assistant?.id) { mutableStateOf<String?>(null) }
    val assistantId = assistant?.id ?: requiredAssistantId
    val access = key(assistant, assistantId, knowledgeDocs, retry) {
        produceState<Result<KnowledgeReadAccess>?>(null) {
            value = try {
                val current = assistantId?.let { assistantRepository.getById(it) }
                val resolved = if (assistantId == null || current != null) {
                    rag.resolveReadAccess(current, assistantRepository)
                } else {
                    KnowledgeReadAccess.Denied
                }
                Result.success(resolved)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("KnowledgePicker", "Could not resolve assistant document access", error)
                Result.failure(error)
            }
        }.value
    }
    val readAccess = access?.getOrNull()
    val visible = remember(readAccess, knowledgeDocs) {
        knowledgeDocs.filter { readAccess?.allows(it) == true }.sortedByDescending { it.updatedAt }
    }
    val byId = remember(visible) { visible.associateBy { it.id } }
    LaunchedEffect(byId, readAccess, applying) {
        if (readAccess != null && !applying) {
            val available = selectedIds.filter { it in original || it in byId }
            if (available != selectedIds) selectedIds = ArrayList(available)
        }
    }
    val selected = remember(byId, selectedIds) { selectedIds.mapNotNull { byId[it]?.ui106StudyDocumentRow() } }
    val names = remember(libraryRows) { libraryRows.associate { it.id to it.name } }
    val libraries = remember(visible, names) {
        visible.map { it.kbId }.distinct().sortedBy { names[it] ?: it }.associateWith { names[it] ?: it }
    }
    val selectedLibrary = libraryId?.takeIf(libraries::containsKey)
    val matching = key(visible, names, query, selectedLibrary) {
        produceState<List<Ui106StudyDocumentRow>?>(null) {
            value = withContext(Dispatchers.Default) {
                val term = query.trim()
                visible.asSequence()
                    .filter { selectedLibrary == null || it.kbId == selectedLibrary }
                    .filter {
                        term.isEmpty() || it.title.contains(term, ignoreCase = true) ||
                            it.content.contains(term, ignoreCase = true) ||
                            names[it.kbId]?.contains(term, ignoreCase = true) == true ||
                            KnowledgeFolderBrowser.folderPath(it).contains(term, ignoreCase = true)
                    }
                    .map { it.ui106StudyDocumentRow(term) }
                    .toList()
            }
        }.value
    }
    val openLibrary = LocalOpenKnowledgeLibrary.current
    Ui106StudyDocumentSheet(
        query = query,
        onQueryChange = { query = it },
        libraryId = selectedLibrary,
        onLibraryChange = { libraryId = it },
        libraries = libraries,
        documents = matching.orEmpty(),
        emptyText = stringResource(
            when {
                visible.isEmpty() && knowledgeDocs.isNotEmpty() -> R.string.knowledge_picker_no_access
                visible.isEmpty() -> R.string.chat_knowledge_empty
                else -> R.string.groupchat_knowledge_no_matches
            },
        ),
        selected = selected,
        dirty = selectedIds != original,
        onToggle = { id ->
            failed = false
            selectedIds = ArrayList(if (id in selectedIds) selectedIds - id else selectedIds + id)
        },
        onApply = apply@{
            if (applying) return@apply
            val additions = selectedIds.filterNot(original::contains)
            val removals = (original - selectedIds.toSet()).toSet()
            val generation = ProcessWriteGate.generation
            applying = true
            failed = false
            scope.launch {
                try {
                    val latestAssistant = assistantId?.let { assistantRepository.getById(it) }
                    val latestAccess = if (assistantId == null || latestAssistant != null) {
                        rag.resolveReadAccess(latestAssistant, assistantRepository)
                    } else {
                        KnowledgeReadAccess.Denied
                    }
                    val fresh = additions.chunked(800).flatMap { ids -> documentDao.getByIds(ids) }
                        .filter(latestAccess::allows).associateBy { it.id }
                    val currentVersions = additions.all { id ->
                        val seen = byId[id]
                        val current = fresh[id]
                        seen != null && current != null && current.createdAt == seen.createdAt &&
                            current.updatedAt == seen.updatedAt && current.contentHash == seen.contentHash
                    }
                    if (!currentVersions || ProcessWriteGate.restoring || generation != ProcessWriteGate.generation ||
                        !onApply(additions.map(fresh::getValue), removals)
                    ) {
                        failed = true
                        retry++
                    } else {
                        onDismiss()
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w("KnowledgePicker", "Could not apply the selected documents", error)
                    failed = true
                } finally {
                    applying = false
                }
            }
        },
        onDismiss = onDismiss,
        onOpenLibrary = openLibrary?.let { open ->
            {
                onDismiss()
                open()
            }
        },
        loading = access == null || matching == null,
        onRetry = if (access?.isFailure == true || readAccess?.scope is KnowledgeScope.Failed) ({ retry++ }) else null,
        assistantScope = assistant?.hasKnowledgeSelection == true && visible.isNotEmpty(),
        adding = applying,
        addFailed = failed,
    )
}
