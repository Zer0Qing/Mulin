package io.zer0.muse.ui.groupchat

import io.zer0.muse.knowledge.retrieval.allowsAssistantLookup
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
import io.zer0.muse.R
import io.zer0.muse.data.knowledge.KnowledgeBaseDao
import io.zer0.muse.data.knowledge.KnowledgeDocDao
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.rag.KnowledgeFolderBrowser
import io.zer0.muse.ui.knowledge.Ui106StudyDocumentRow
import io.zer0.muse.ui.knowledge.Ui106StudyDocumentSheet
import io.zer0.muse.ui.knowledge.ui106StudyDocumentRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun GroupChatKnowledgePicker(
    chatId: String,
    initialIds: List<String>,
    onSelect: suspend (List<String>, Set<String>) -> Boolean,
    onOpenLibrary: () -> Unit,
    onDismiss: () -> Unit,
    dao: KnowledgeDocDao = koinInject(),
) {
    var query by rememberSaveable(chatId) { mutableStateOf("") }
    var libraryId by rememberSaveable(chatId) { mutableStateOf<String?>(null) }
    val original = remember(chatId) { initialIds.distinct() }
    var selectedIds by rememberSaveable(chatId) { mutableStateOf(ArrayList(original)) }
    var retry by remember(chatId) { mutableIntStateOf(0) }
    var adding by remember(chatId) { mutableStateOf(false) }
    var rejected by rememberSaveable(chatId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val baseDao = koinInject<KnowledgeBaseDao>()
    val bases by baseDao.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val term = query.trim()
    val results = key(chatId, dao, retry) {
        produceState<Result<List<KnowledgeDocEntity>>?>(null) {
            try {
                dao.observeLibraryDocuments().collect { value = Result.success(it.filter(KnowledgeDocEntity::allowsAssistantLookup)) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("GroupChatKnowledge", "Could not list documents for the group", error)
                value = Result.failure(error)
            }
        }.value
    }
    val rows = results?.getOrNull()
    val byId = remember(rows) { rows.orEmpty().associateBy { it.id } }
    val selected = remember(byId, selectedIds) { selectedIds.mapNotNull { byId[it]?.ui106StudyDocumentRow() } }
    LaunchedEffect(rows, adding) {
        if (rows != null && !adding) {
            val available = selectedIds.filter { it in original || it in byId }
            if (available != selectedIds) selectedIds = ArrayList(available)
        }
    }
    val libraries = remember(bases, rows) {
        val names = bases.associate { it.id to it.name }
        rows.orEmpty().map { it.kbId }.distinct().associateWith { names[it] ?: it }
    }
    val shown = key(rows, libraries, libraryId, term) {
        produceState<List<Ui106StudyDocumentRow>?>(null) {
            if (term.isNotEmpty()) delay(180)
            value = withContext(Dispatchers.Default) {
                rows.orEmpty().asSequence()
                    .filter { libraryId == null || it.kbId == libraryId }
                    .filter { doc ->
                        term.isEmpty() || doc.title.contains(term, ignoreCase = true) ||
                            doc.content.contains(term, ignoreCase = true) ||
                            libraries[doc.kbId]?.contains(term, ignoreCase = true) == true ||
                            KnowledgeFolderBrowser.folderPath(doc).contains(term, ignoreCase = true)
                    }
                    .map { it.ui106StudyDocumentRow(term) }
                    .toList()
            }
        }.value
    }
    Ui106StudyDocumentSheet(
        query = query,
        onQueryChange = {
            query = it
            rejected = false
        },
        libraryId = libraryId,
        onLibraryChange = {
            libraryId = it
            rejected = false
        },
        libraries = libraries,
        documents = shown.orEmpty(),
        emptyText = stringResource(
            if (query.isBlank() && libraryId == null) R.string.knowledge_empty_title else R.string.groupchat_knowledge_no_matches,
        ),
        selected = selected,
        dirty = selectedIds != original,
        onToggle = { id ->
            rejected = false
            selectedIds = ArrayList(if (id in selectedIds) selectedIds - id else selectedIds + id)
        },
        onApply = {
            if (!adding) {
                val additions = selectedIds.filterNot(original::contains)
                val removals = (original - selectedIds.toSet()).toSet()
                adding = true
                rejected = false
                scope.launch {
                    try {
                        if (onSelect(additions, removals)) onDismiss() else rejected = true
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Logger.w("GroupChatKnowledge", "Could not attach a document to the group", error)
                        rejected = true
                    } finally {
                        adding = false
                    }
                }
            }
        },
        onDismiss = onDismiss,
        onOpenLibrary = onOpenLibrary,
        openLibraryLabel = stringResource(R.string.groupchat_open_knowledge),
        loading = results == null || shown == null,
        onRetry = if (results?.isFailure == true) ({ retry++ }) else null,
        adding = adding,
        addFailed = rejected,
    )
}
