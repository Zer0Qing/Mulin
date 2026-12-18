package io.zer0.muse.feedback

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class FeedbackControllers(
    persistence: FeedbackDraftPersistence,
    attachments: FeedbackAttachmentRepository,
    sender: FeedbackSender,
    scope: CoroutineScope,
) {
    private val controllers = FeedbackType.entries.associateWith { type ->
        FeedbackController(type, persistence, attachments, sender, scope)
    }

    operator fun get(type: FeedbackType): FeedbackController = controllers.getValue(type)
}

class FeedbackController(
    private val type: FeedbackType,
    private val persistence: FeedbackDraftPersistence,
    private val attachments: FeedbackAttachmentRepository,
    private val sender: FeedbackSender,
    private val scope: CoroutineScope,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val mutableState = MutableStateFlow(FeedbackUiState())
    val state = mutableState.asStateFlow()

    // Text and selection can advance while a previous snapshot writes to disk.
    private val stateLock = ReentrantLock()
    private val storage = Mutex()
    private var writing = false
    private var active: FeedbackSubmission? = null

    // Files remain readable until the saved draft and active upload both release them.
    private var lastSaved = StoredFeedbackDraft()
    private val retired = mutableSetOf<FeedbackAttachment>()

    suspend fun load(): Unit = storage.withLock {
        if (state.value.loaded) return
        val stored = try {
            persistence.load(type)
        } catch (error: IOException) {
            Logger.w(TAG, "Feedback draft could not be read: ${error.javaClass.simpleName}")
            mutableState.value = FeedbackUiState(draftSaveFailed = true)
            return
        }
        val invalid = invalidAttachments(stored.attachments)
        if (type == FeedbackType.ISSUE) {
            attachments.cleanup(stored.attachments.mapTo(mutableSetOf()) { it.storageName })
        }
        lastSaved = stored
        mutableState.value = FeedbackUiState(
            draft = stored,
            loaded = true,
            invalidAttachmentIds = invalid,
            status = when {
                invalid.isNotEmpty() -> FeedbackStatus.Failed(FeedbackSendResult.MissingAttachment)
                stored.pending != null -> FeedbackStatus.Failed(FeedbackSendResult.Uncertain)
                else -> FeedbackStatus.Idle
            },
        )
    }

    suspend fun prepareAttachments(block: suspend () -> Unit) {
        stateLock.withLock {
            val current = state.value
            if (!current.loaded || current.preparingAttachments || active != null) return
            mutableState.value = current.copy(preparingAttachments = true)
        }
        try {
            block()
        } finally {
            stateLock.withLock { mutableState.value = state.value.copy(preparingAttachments = false) }
        }
    }

    fun updateMessage(value: String) = edit { it.copy(message = value) }

    fun updateContact(value: String) = edit { it.copy(contact = value) }

    fun appendIssueDetails(value: String) = edit { draft ->
        if (draft.message.contains(value)) draft
        else draft.copy(message = if (draft.message.isBlank()) value else "${draft.message}\n\n$value")
    }

    suspend fun addAttachment(file: FeedbackAttachment): Boolean = storage.withLock {
        val added = stateLock.withLock add@{
            val current = state.value
            val limit = when (file.kind) {
                FeedbackAttachmentKind.SCREENSHOT -> FeedbackLimits.MAX_SCREENSHOTS
                FeedbackAttachmentKind.DEBUG_LOG -> 1
            }
            if (type != FeedbackType.ISSUE || !current.loaded ||
                current.draft.attachments.count { it.kind == file.kind } >= limit
            ) return@add false
            publishEdit(current, current.draft.copy(attachments = current.draft.attachments + file))
            true
        }
        if (added) persistLatest() else attachments.delete(file)
        added
    }

    suspend fun removeAttachment(id: String): Unit = storage.withLock {
        stateLock.withLock {
            val current = state.value
            val removed = current.draft.attachments.firstOrNull { it.id == id } ?: return
            retired.add(removed)
            publishEdit(
                current.copy(invalidAttachmentIds = current.invalidAttachmentIds - id),
                current.draft.copy(attachments = current.draft.attachments.filterNot { it.id == id }),
            )
        }
        persistLatest()
    }

    suspend fun saveDraft() {
        storage.withLock {
            if (state.value.loaded) persistLatest()
        }
    }

    suspend fun submit() {
        val (submission, submittedRevision) = stateLock.withLock {
            val current = state.value
            val draft = current.draft
            if (!current.loaded || current.preparingAttachments || active != null || draft.validation(type) != null) return
            val content = draft.content()
            val matching = draft.pending?.takeIf { it.content == content }
            if (matching != null && current.status == FeedbackStatus.Failed(FeedbackSendResult.Conflict)) return
            val pending = matching ?: FeedbackPending(newId(), content)
            val job = FeedbackSubmission(type, pending.requestId, content)
            active = job
            mutableState.value = current.copy(draft = draft.copy(pending = pending), status = FeedbackStatus.Sending)
            job to current.editRevision
        }

        val result = try {
            val invalid = invalidAttachments(submission.content.attachments)
            if (invalid.isNotEmpty()) {
                FeedbackSendResult.MissingAttachment
            } else if (storage.withLock { persistLatest() }) {
                sender.send(submission)
            } else {
                // 草稿未保存时没有发送请求，保留原有保存错误。
                null
            }
        } catch (error: CancellationException) {
            withContext(NonCancellable) { complete(submittedRevision, FeedbackSendResult.Uncertain) }
            throw error
        } catch (error: Exception) {
            Logger.w(TAG, "Feedback submission could not be confirmed: ${error.javaClass.simpleName}")
            FeedbackSendResult.Uncertain
        }
        withContext(NonCancellable) { complete(submittedRevision, result) }
    }

    private suspend fun complete(submittedRevision: Long, result: FeedbackSendResult?) = storage.withLock {
        val invalid = if (result == FeedbackSendResult.MissingAttachment) {
            invalidAttachments(state.value.draft.attachments)
        } else {
            state.value.invalidAttachmentIds
        }
        stateLock.withLock {
            val current = state.value
            active = null
            mutableState.value = when (result) {
                is FeedbackSendResult.Sent -> {
                    val newer = current.editRevision != submittedRevision
                    if (!newer) retired.addAll(current.draft.attachments)
                    current.copy(
                        draft = if (newer) current.draft.copy(pending = null) else StoredFeedbackDraft(),
                        invalidAttachmentIds = if (newer) invalid else emptySet(),
                        status = FeedbackStatus.Sent(result.receiptId, newer),
                    )
                }
                null -> current.copy(status = FeedbackStatus.Idle)
                else -> current.copy(invalidAttachmentIds = invalid, status = FeedbackStatus.Failed(result))
            }
        }
        if (result is FeedbackSendResult.Sent) persistLatest() else pruneRetired()
    }

    private suspend fun invalidAttachments(items: List<FeedbackAttachment>): Set<String> =
        items.filterNot { attachments.verify(it) }.mapTo(mutableSetOf()) { it.id }

    private fun edit(transform: (StoredFeedbackDraft) -> StoredFeedbackDraft) {
        stateLock.withLock {
            val current = state.value
            if (!current.loaded) return
            val draft = transform(current.draft)
            if (draft == current.draft) return
            publishEdit(current, draft)
            if (writing) return
            writing = true
        }
        scope.launch { writeEdits() }
    }

    private fun publishEdit(current: FeedbackUiState, draft: StoredFeedbackDraft) {
        val status = if (current.status is FeedbackStatus.Sent) FeedbackStatus.Idle else current.status
        mutableState.value = current.copy(draft = draft, status = status, editRevision = current.editRevision + 1)
    }

    private suspend fun writeEdits() {
        while (true) {
            val attempted = storage.withLock {
                val draft = state.value.draft
                persistLatest(draft)
                draft
            }
            stateLock.withLock {
                // A failed snapshot can be retried explicitly or when the user edits again.
                if (state.value.draft == attempted) {
                    writing = false
                    return
                }
            }
        }
    }

    private suspend fun persistLatest(draft: StoredFeedbackDraft = state.value.draft): Boolean {
        val saved = if (draft == lastSaved && !state.value.draftSaveFailed) {
            true
        } else {
            try {
                persistence.save(type, draft)
            } catch (error: IOException) {
                Logger.w(TAG, "Feedback draft could not be saved: ${error.javaClass.simpleName}")
                false
            }
        }
        if (saved) lastSaved = draft
        stateLock.withLock { mutableState.value = state.value.copy(draftSaveFailed = !saved) }
        pruneRetired()
        return saved
    }

    private suspend fun pruneRetired() {
        val uploading = stateLock.withLock { active?.content?.attachments.orEmpty() }
        val stillUsed = lastSaved.attachments + state.value.draft.attachments + uploading
        val disposable = retired.filterNot { it in stillUsed }
        disposable.forEach { attachments.delete(it) }
        retired.removeAll(disposable.toSet())
    }

    private companion object {
        const val TAG = "FeedbackController"
    }
}
