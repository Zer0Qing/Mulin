package io.zer0.muse.ui.groupchat

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.schedule.GroupOperationSerializer
import io.zer0.muse.ui.chat.SavedTextBubble
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
internal data class GroupComposerDraft(
    val text: String = "",
    val images: List<String> = emptyList(),
    val files: List<FileAttachment> = emptyList(),
    val sending: Boolean = false,
    val sendFailed: Boolean = false,
    val pendingMessageId: String? = null,
    val savedText: List<SavedTextBubble> = emptyList(),
    val pendingSavedTextId: String? = null,
    val submittedText: List<SavedTextBubble> = emptyList(),
)

internal class GroupChatComposerStore(
    private val appScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val operations = GroupOperationSerializer()
    private val emptyDraft = GroupComposerDraft()
    private val drafts = MutableStateFlow<Map<String, GroupComposerDraft>>(emptyMap())
    private val diskLock = Mutex()
    private val restored = mutableSetOf<String>()

    @Volatile
    private var storage: DraftStorage? = null

    private class DraftStorage(
        val files: GroupChatDraftFiles,
        val submitted: suspend (chatId: String, messageId: String) -> Boolean,
    )

    @Synchronized
    fun configureStorage(directory: File, submitted: suspend (String, String) -> Boolean) {
        if (storage == null) storage = DraftStorage(GroupChatDraftFiles(directory), submitted)
    }

    fun read(chatId: String): GroupComposerDraft = drafts.value[chatId] ?: emptyDraft

    fun observe(chatId: String) = flow {
        restore(chatId)
        emitAll(drafts.map { it[chatId] ?: emptyDraft }.distinctUntilChanged())
    }

    private suspend fun restore(chatId: String) = withContext(ioDispatcher) {
        val persistent = storage ?: return@withContext
        diskLock.withLock {
            if (synchronized(this@GroupChatComposerStore) { chatId in restored }) return@withLock
            try {
                val saved = persistent.files.read(chatId)
                val repaired = try {
                    saved?.let {
                        val normal = it.pendingMessageId?.let { id -> persistent.submitted(chatId, id) } == true
                        val group = it.pendingSavedTextId?.let { id -> persistent.submitted(chatId, id) } == true
                        var restoredDraft = if (normal) it.withoutEditor() else it
                        if (group) restoredDraft = restoredDraft.withoutSubmittedText()
                        restoredDraft
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w("GroupChatComposer", "Could not check the saved group submission", error)
                    saved
                }
                if (repaired != saved) persistent.files.write(chatId, repaired?.takeUnless { it == emptyDraft })
                synchronized(this@GroupChatComposerStore) {
                    restored.add(chatId)
                    if (repaired != null && chatId !in drafts.value) {
                        put(
                            chatId,
                            repaired.copy(
                                sending = false,
                                sendFailed = repaired.sendFailed || repaired.pendingMessageId != null ||
                                    repaired.pendingSavedTextId != null,
                            ),
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("GroupChatComposer", "Could not restore the group draft", error)
                synchronized(this@GroupChatComposerStore) { restored.add(chatId) }
            }
        }
    }

    @Synchronized
    fun update(chatId: String, transform: (GroupComposerDraft) -> GroupComposerDraft?): Boolean {
        val current = read(chatId)
        if (current.sending || ProcessWriteGate.restoring || (storage != null && chatId !in restored)) return false
        val edited = transform(current) ?: return false
        val next = edited.copy(pendingMessageId = if (edited == current) current.pendingMessageId else null)
        put(chatId, next)
        // StateFlow retains the previous reference for equal values. Queue that exact snapshot.
        scheduleWrite(chatId, read(chatId))
        return true
    }

    @Synchronized
    fun remove(chatId: String): GroupComposerDraft {
        val current = read(chatId)
        restored.add(chatId)
        put(chatId, emptyDraft)
        scheduleWrite(chatId, emptyDraft)
        return current
    }

    fun send(
        chatId: String,
        draft: GroupComposerDraft,
        clearOnSuccess: Boolean,
        selectedText: List<SavedTextBubble> = emptyList(),
        onNewMessageQueued: ((String) -> Unit)? = null,
        submit: suspend (writeGeneration: Long, messageId: String) -> Boolean,
    ): Boolean {
        val writeGeneration = ProcessWriteGate.generation
        val restoreInProgress = ProcessWriteGate.restoring
        val grouped = selectedText.isNotEmpty()
        val priorId = if (grouped) {
            draft.pendingSavedTextId?.takeIf { draft.submittedText == selectedText }
        } else {
            draft.pendingMessageId?.takeIf { clearOnSuccess }
        }
        val messageId = priorId ?: UUID.randomUUID().toString()
        val saving = draft.copy(
            sending = true,
            sendFailed = false,
            pendingMessageId = messageId.takeIf { clearOnSuccess } ?: draft.pendingMessageId,
            pendingSavedTextId = messageId.takeIf { grouped } ?: draft.pendingSavedTextId,
            submittedText = selectedText.takeIf { grouped } ?: draft.submittedText,
        )
        synchronized(this) {
            if (restoreInProgress || read(chatId) != draft || draft.sending ||
                (storage != null && chatId !in restored)
            ) {
                return false
            }
            put(chatId, saving)
        }
        if (priorId == null) onNewMessageQueued?.invoke(messageId)
        appScope.launch {
            var saved = false
            try {
                saved = operations.runExclusive(chatId) {
                    val allowed = drafts.value[chatId] === saving && !restoreInProgress &&
                        !ProcessWriteGate.restoring && writeGeneration == ProcessWriteGate.generation
                    allowed && persist(chatId, saving, writeGeneration) &&
                        (
                            (priorId == messageId && storage?.submitted?.invoke(chatId, messageId) == true) ||
                                submit(writeGeneration, messageId)
                            )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("GroupChatComposer", "Could not save group message", error)
            } finally {
                finish(chatId, saving, saved, clearOnSuccess, grouped)
            }
        }
        return true
    }

    @Synchronized
    private fun finish(chatId: String, saving: GroupComposerDraft, saved: Boolean, clearOnSuccess: Boolean, grouped: Boolean) {
        if (drafts.value[chatId] !== saving) return
        val finished = saving.copy(sending = false, sendFailed = !saved)
        val next = when {
            saved && grouped -> finished.withoutSubmittedText()
            saved && clearOnSuccess -> finished.withoutEditor()
            else -> finished
        }
        put(chatId, next)
        // StateFlow retains the previous reference for equal values. Queue that exact snapshot.
        scheduleWrite(chatId, read(chatId))
    }

    suspend fun changeSavedText(chatId: String, transform: (GroupComposerDraft) -> GroupComposerDraft?): Boolean {
        val generation = ProcessWriteGate.generation
        val (original, next, claim) = synchronized(this) {
            val current = read(chatId)
            if (current.sending || ProcessWriteGate.restoring || (storage != null && chatId !in restored)) return false
            val changed = transform(current) ?: return false
            val saving = current.copy(sending = true)
            put(chatId, saving)
            Triple(current, changed, saving)
        }
        return withContext(NonCancellable) {
            var saved = false
            try {
                saved = persist(chatId, claim, generation, next)
                saved
            } catch (error: Exception) {
                Logger.w("GroupChatComposer", "Could not save text bubbles", error)
                false
            } finally {
                synchronized(this@GroupChatComposerStore) {
                    if (read(chatId) === claim) put(chatId, if (saved) next else original)
                }
            }
        }
    }

    private fun scheduleWrite(chatId: String, draft: GroupComposerDraft) {
        val generation = ProcessWriteGate.generation
        appScope.launch {
            try {
                persist(chatId, draft, generation)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w("GroupChatComposer", "Could not save the group draft", error)
            }
        }
    }

    private suspend fun persist(chatId: String, draft: GroupComposerDraft, generation: Long, stored: GroupComposerDraft = draft): Boolean =
        withContext(ioDispatcher) {
            diskLock.withLock {
                if (read(chatId) !== draft || ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                    return@withLock false
                }
                storage?.files?.write(chatId, stored.takeUnless { it == emptyDraft })
                true
            }
        }

    private fun put(chatId: String, draft: GroupComposerDraft) {
        drafts.value = if (draft == emptyDraft) drafts.value - chatId else drafts.value + (chatId to draft)
    }
}

private fun GroupComposerDraft.withoutEditor() = copy(
    text = "",
    images = emptyList(),
    files = emptyList(),
    pendingMessageId = null,
    sendFailed = false,
)

private fun GroupComposerDraft.withoutSubmittedText(): GroupComposerDraft {
    val submittedIds = submittedText.map { it.id }.toSet()
    return copy(
        savedText = savedText.filterNot { it.id in submittedIds },
        pendingSavedTextId = null,
        submittedText = emptyList(),
    )
}
