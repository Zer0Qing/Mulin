package io.zer0.muse.ui.groupchat

import java.io.File
import java.util.UUID
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.schedule.GroupOperationSerializer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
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

@Serializable
internal data class GroupComposerDraft(
    val text: String = "",
    val images: List<String> = emptyList(),
    val files: List<FileAttachment> = emptyList(),
    val sending: Boolean = false,
    val sendFailed: Boolean = false,
    val pendingMessageId: String? = null,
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
                val submitted = try {
                    saved?.pendingMessageId?.let { persistent.submitted(chatId, it) } == true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w("GroupChatComposer", "Could not check the saved group submission", error)
                    false
                }
                if (submitted) persistent.files.write(chatId, null)
                synchronized(this@GroupChatComposerStore) {
                    restored.add(chatId)
                    if (saved != null && !submitted && chatId !in drafts.value) {
                        put(chatId, saved.copy(sending = false, sendFailed = saved.sendFailed || saved.pendingMessageId != null))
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
        scheduleWrite(chatId, next)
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
        submit: suspend (writeGeneration: Long, messageId: String) -> Boolean,
    ): Boolean {
        val writeGeneration = ProcessWriteGate.generation
        val restoreInProgress = ProcessWriteGate.restoring
        val messageId = draft.pendingMessageId?.takeIf { clearOnSuccess } ?: UUID.randomUUID().toString()
        val saving = draft.copy(
            sending = true,
            sendFailed = false,
            pendingMessageId = messageId.takeIf { clearOnSuccess } ?: draft.pendingMessageId,
        )
        synchronized(this) {
            if (restoreInProgress || read(chatId) != draft || draft.sending ||
                (storage != null && chatId !in restored)
            ) return false
            put(chatId, saving)
        }
        appScope.launch {
            var saved = false
            try {
                saved = operations.runExclusive(chatId) {
                    val allowed = drafts.value[chatId] === saving && !restoreInProgress &&
                        !ProcessWriteGate.restoring && writeGeneration == ProcessWriteGate.generation
                    allowed && persist(chatId, saving, writeGeneration) &&
                        ((draft.pendingMessageId == messageId && storage?.submitted?.invoke(chatId, messageId) == true) ||
                            submit(writeGeneration, messageId))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("GroupChatComposer", "Could not save group message", error)
            } finally {
                finish(chatId, saving, saved, clearOnSuccess)
            }
        }
        return true
    }

    @Synchronized
    private fun finish(chatId: String, saving: GroupComposerDraft, saved: Boolean, clearOnSuccess: Boolean) {
        if (drafts.value[chatId] !== saving) return
        val next = if (saved && clearOnSuccess) emptyDraft else saving.copy(sending = false, sendFailed = !saved)
        put(chatId, next)
        scheduleWrite(chatId, next)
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

    private suspend fun persist(chatId: String, draft: GroupComposerDraft, generation: Long): Boolean =
        withContext(ioDispatcher) {
            diskLock.withLock {
                if (read(chatId) !== draft || ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                    return@withLock false
                }
                storage?.files?.write(chatId, draft.takeUnless { it == emptyDraft })
                true
            }
        }

    private fun put(chatId: String, draft: GroupComposerDraft) {
        drafts.value = if (draft == emptyDraft) drafts.value - chatId else drafts.value + (chatId to draft)
    }
}
