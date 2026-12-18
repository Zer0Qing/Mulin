package io.zer0.muse.ui.memory

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.knowledge.KnowledgeDocTitleRow
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.rag.RagService
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun MemoryKnowledgeSheet(
    item: MemoryItem,
    spaceId: String,
    viewModel: MemoryViewModel,
    onOpenDocument: ((String) -> Unit)?,
    onOpenSession: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val owner = item.scope?.let { if (it == "main") "default" else it } ?: return
    val context = LocalContext.current
    val db = koinInject<MuseDb>()
    val assistants = koinInject<AssistantRepository>()
    val rag = koinInject<RagService>()
    val store = remember(context, db, assistants, rag) { MemoryKnowledgeLinks(context.applicationContext, db, assistants, rag) }
    val job = rememberCoroutineScope()
    var version by remember { mutableStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<MemoryKnowledgeReference?>(null) }
    var unlink by remember { mutableStateOf<MemoryKnowledgeReference?>(null) }
    val isCurrent: suspend () -> Boolean = { viewModel.knowledgeExperienceIsCurrent(item, spaceId) }
    LaunchedEffect(store) { store.accessChanges.collect { version += 1 } }
    val linked by produceState<List<MemoryKnowledgeReference>?>(null, item.id, spaceId, version) {
        value = resultOf {
            if (isCurrent()) store.references(owner, spaceId, item.id) else emptyList()
        }.onError { _, error ->
            Logger.w("MemoryKnowledge", "Could not read knowledge references", error)
            failed = true
        }.getOrNull()
    }

    fun submit(action: suspend () -> Boolean) {
        if (busy) return
        busy = true
        failed = false
        job.launch {
            val saved = resultOf { action() }.onError { _, error ->
                Logger.w("MemoryKnowledge", "Could not apply knowledge reference action", error)
            }.getOrNull() == true
            busy = false
            failed = !saved
            version += 1
        }
    }

    MuseBottomSheet(
        onDismissRequest = { if (!busy) onDismiss() },
        headerContent = { Ui106MemoryHeading(R.string.ui106_memory_experience_knowledge) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
            Text(item.title, style = MaterialTheme.typography.titleMedium)
            Text(item.content, style = MaterialTheme.typography.bodyMedium)
            item.sessionId?.let { sessionId ->
                Ui106MemoryRow(stringResource(R.string.memory_open_conversation), MuseIcons.messages, onClick = {
                    submit {
                        if (!isCurrent()) return@submit false
                        onDismiss()
                        onOpenSession(sessionId)
                        true
                    }
                })
            }
            Ui106MemoryHeading(R.string.ui107_memory_knowledge_links)
            val references = linked
            if (references == null) {
                if (!failed) MuseLoadingState()
            } else {
                if (references.isEmpty()) Text(stringResource(R.string.ui107_memory_knowledge_empty))
                references.forEach { reference ->
                    Ui106MemoryPanel {
                        Column {
                            if (onOpenDocument != null) {
                                Ui106MemoryRow(reference.title, MuseIcons.bookOpen, onClick = {
                                    submit {
                                        if (!isCurrent() || store.resolve(reference.link) == null) return@submit false
                                        onDismiss()
                                        onOpenDocument(reference.link.documentId)
                                        true
                                    }
                                })
                            } else {
                                Text(reference.title, style = MaterialTheme.typography.titleSmall)
                            }
                            Ui106MemoryRow(stringResource(R.string.ui107_memory_unlink), MuseIcons.trash, { unlink = reference })
                        }
                    }
                }
                Ui106MemoryRow(stringResource(R.string.ui107_memory_link), MuseIcons.link, { picking = true })
            }
            if (failed) {
                Text(stringResource(R.string.ui107_memory_retry), color = MaterialTheme.colorScheme.error)
                Ui106MemoryRow(stringResource(R.string.common_retry), MuseIcons.history, {
                    failed = false
                    version += 1
                })
            }
        }
    }
    if (picking) {
        MemoryKnowledgePicker(
            store = store, owner = owner, version = version, busy = busy, failed = failed,
            onDismiss = { if (!busy) picking = false },
            onChoose = { doc ->
                submit {
                    if (!isCurrent()) return@submit false
                    val link = store.prepare(owner, spaceId, item.id, doc.id) ?: return@submit false
                    picking = false
                    pending = MemoryKnowledgeReference(link, doc.title)
                    true
                }
            },
        )
    }
    pending?.let { reference ->
        MuseDialog(
            onDismissRequest = { if (!busy) pending = null },
            title = stringResource(R.string.ui107_memory_link), confirmText = stringResource(R.string.ui107_memory_link),
            confirmEnabled = !busy,
            onConfirm = {
                submit { store.link(reference.link, isCurrent).also { if (it) pending = null } }
            },
            content = {
                Text(stringResource(R.string.ui107_memory_link_detail, reference.title))
                if (failed) Text(stringResource(R.string.ui107_memory_retry), color = MaterialTheme.colorScheme.error)
            },
        )
    }
    unlink?.let { reference ->
        MuseDialog(
            onDismissRequest = { if (!busy) unlink = null },
            title = stringResource(R.string.ui107_memory_unlink), confirmText = stringResource(R.string.ui107_memory_unlink),
            confirmEnabled = !busy, destructive = true,
            onConfirm = {
                submit { store.unlink(reference.link, isCurrent).also { if (it) unlink = null } }
            },
            content = {
                Text(reference.title)
                if (failed) Text(stringResource(R.string.ui107_memory_retry), color = MaterialTheme.colorScheme.error)
            },
        )
    }
}

@Composable
private fun MemoryKnowledgePicker(
    store: MemoryKnowledgeLinks,
    owner: String,
    version: Int,
    busy: Boolean,
    failed: Boolean,
    onDismiss: () -> Unit,
    onChoose: (KnowledgeDocTitleRow) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var readFailed by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    val options by produceState<List<KnowledgeDocTitleRow>?>(null, owner, version, query, retry) {
        delay(150)
        value = resultOf { store.choices(owner, query) }.onError { _, error ->
            Logger.w("MemoryKnowledge", "Could not list available documents", error)
            readFailed = true
        }.getOrNull()
    }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.ui107_memory_link),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                MuseTextField(
                    value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
                    enabled = !busy, label = { Text(stringResource(R.string.ui107_memory_find_document)) },
                )
                val documents = options
                if (documents == null) {
                    if (!readFailed) MuseLoadingState()
                } else if (documents.isEmpty()) {
                    Text(stringResource(R.string.ui107_memory_no_documents))
                } else if (!busy) {
                    documents.forEach { doc -> Ui106MemoryRow(doc.title, MuseIcons.bookOpen, { onChoose(doc) }) }
                }
                if (failed || readFailed) {
                    Text(stringResource(R.string.ui107_memory_retry), color = MaterialTheme.colorScheme.error)
                }
                if (readFailed) Ui106MemoryRow(stringResource(R.string.common_retry), MuseIcons.history, {
                    readFailed = false
                    retry += 1
                })
            }
        },
    )
}
