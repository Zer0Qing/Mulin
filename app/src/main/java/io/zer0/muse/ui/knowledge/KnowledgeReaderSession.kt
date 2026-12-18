package io.zer0.muse.ui.knowledge

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.knowledge.retrieval.withAssistantLookup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface KnowledgeReaderAccess {
    data object Checking : KnowledgeReaderAccess
    data object Unavailable : KnowledgeReaderAccess
    data class Ready(val source: KnowledgeReaderSource, val text: KnowledgeReaderText) : KnowledgeReaderAccess
}

@Composable
internal fun rememberKnowledgeReaderAccess(
    database: MuseDb,
    doc: KnowledgeDocEntity,
): KnowledgeReaderAccess {
    val context = LocalContext.current.applicationContext
    val visits = remember(doc.id) { MutableStateFlow(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { visits.value++ }
    val access by produceState<KnowledgeReaderAccess>(KnowledgeReaderAccess.Checking, database, doc.id) {
        value = KnowledgeReaderAccess.Checking
        val invalidations = database.invalidationTracker.createFlow(
            "knowledge_docs", "knowledge_bases", "knowledge_v2_docs",
            "knowledge_v2_revisions", "knowledge_v2_dataset_epoch",
        )
        resultOf {
            combine(invalidations, ProcessWriteGate.restoreChanges, visits) { _, _, _ ->
                readKnowledgeReaderSource(database, doc.id, context)
            }.collect { source ->
                val previous = value
                if (source == null) {
                    value = KnowledgeReaderAccess.Unavailable
                } else if (previous is KnowledgeReaderAccess.Ready &&
                    previous.source.version == source.version && previous.source.generation == source.generation &&
                    previous.source.originalText == source.originalText &&
                    previous.source.document.hasSameReaderMetadata(source.document)
                ) {
                    value = previous.copy(source = source)
                } else {
                    val text = withContext(Dispatchers.Default) {
                        buildKnowledgeReaderText(source.document, source.originalText)
                    }
                    value = KnowledgeReaderAccess.Ready(source, text)
                }
            }
        }.onError { _, error ->
            Logger.w("KnowledgeReader", "Could not verify the current document", error)
            value = KnowledgeReaderAccess.Unavailable
        }
    }
    val current = access
    return if (current is KnowledgeReaderAccess.Ready &&
        (!current.source.document.matchesReaderDocument(doc) ||
            current.source.generation != ProcessWriteGate.generation || ProcessWriteGate.restoring)
    ) {
        KnowledgeReaderAccess.Checking
    } else {
        current
    }
}

private fun KnowledgeDocEntity.matchesReaderDocument(other: KnowledgeDocEntity): Boolean =
    copy(metadataJson = other.metadataJson) == other && hasSameReaderMetadata(other)

// Permission changes do not affect the cached text or its anchors.
private fun KnowledgeDocEntity.hasSameReaderMetadata(other: KnowledgeDocEntity): Boolean =
    metadataJson == other.metadataJson || resultOf {
        withAssistantLookup(metadataJson, false) == withAssistantLookup(other.metadataJson, false)
    }.getOrNull() == true

internal class KnowledgeReaderSession(
    val source: KnowledgeReaderSource,
    private val store: KnowledgeReaderState,
    private val database: MuseDb,
    private val scope: CoroutineScope,
) {
    var record by mutableStateOf<KnowledgeReaderRecord?>(null)
        private set
    var typeSize by mutableStateOf(KnowledgeReaderTypeSize.STANDARD)
        private set
    var loading by mutableStateOf(true)
        private set
    var failed by mutableStateOf(false)
        private set
    var actionFailed by mutableStateOf(false)
        private set
    var positionFailed by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var retry by mutableIntStateOf(0)
        private set

    private val edits = Mutex()

    fun retry() { retry++ }

    suspend fun load() {
        loading = true
        failed = false
        resultOf { store.read(source) to store.readTypeSize() }
            .onSuccess { (saved, size) ->
                record = saved
                typeSize = size
            }
            .onError { _, error ->
                Logger.w("KnowledgeReader", "Could not load local reading state", error)
                failed = true
            }
        loading = false
    }

    private suspend fun stillCurrent(): Boolean {
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != source.generation) return false
        return readKnowledgeReaderSource(database, source.document.id)?.version == source.version
    }

    fun clearActionError() { actionFailed = false }

    fun changeMark(mark: KnowledgeReaderMark, remove: Boolean = false, onSaved: () -> Unit) = perform(onSaved) {
        if (!remove && mark.paragraphDigest.isNotBlank()) {
            val body = buildKnowledgeReaderText(source.document, source.originalText).body
            val current = io.zer0.muse.annotation.DocumentAnnotationAndArtifactContract.paragraphDigestAt(body, mark.start)
            if (current != mark.paragraphDigest) {
                throw IllegalStateException("original document paragraph changed")
            }
        }
        val changed = store.change(source, ::stillCurrent) { current ->
            if (remove) current.remove(mark) else current.save(mark)
        }
        checkNotNull(changed)
        record = changed
    }

    fun setTypeSize(size: KnowledgeReaderTypeSize, onSaved: () -> Unit) = perform(onSaved) {
        store.setTypeSize(size)
        typeSize = size
    }

    suspend fun savePosition(offset: Int) {
        if (record == null || record?.position == offset) return
        edits.withLock {
            resultOf {
                // Let a started atomic write finish if the reader is closed immediately afterwards.
                val saved = withContext(NonCancellable) {
                    store.change(source, isCurrent = ::stillCurrent) { it.copy(position = offset) }
                }
                if (saved != null) record = saved
                positionFailed = false
            }.onError { _, error ->
                Logger.w("KnowledgeReader", "Could not save the reading position", error)
                positionFailed = true
            }
        }
    }

    private fun perform(onSaved: () -> Unit, action: suspend () -> Unit) {
        if (saving || record == null) return
        saving = true
        actionFailed = false
        scope.launch {
            try {
                edits.withLock {
                    resultOf { action() }
                        .onSuccess { onSaved() }
                        .onError { _, error ->
                            Logger.w("KnowledgeReader", "Could not save the reading change", error)
                            actionFailed = true
                        }
                }
            } finally {
                saving = false
            }
        }
    }
}

@Composable
internal fun rememberKnowledgeReaderSession(
    database: MuseDb,
    source: KnowledgeReaderSource,
): KnowledgeReaderSession {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val session = remember(database, source.version, source.generation, context, scope) {
        KnowledgeReaderSession(source, KnowledgeReaderState(context), database, scope)
    }
    LaunchedEffect(session, session.retry) { session.load() }
    return session
}
