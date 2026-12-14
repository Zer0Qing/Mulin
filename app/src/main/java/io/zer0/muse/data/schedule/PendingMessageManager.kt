package io.zer0.muse.data.schedule

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.util.UUID
import kotlin.uuid.Uuid

private val Context.pendingMessageStore: DataStore<Preferences> by preferencesDataStore(name = "pending_messages")

class PendingMessageManager internal constructor(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.pendingMessageStore)

    private val deliveries = MutableSharedFlow<PendingMessage>()
    internal val deliveredMessages = deliveries.asSharedFlow()

    val pendingMessagesFlow = store.data.map { preferences ->
        resultOf { read(preferences) }
            .onError { _, cause -> Logger.w(TAG, "Cannot read scheduled messages", cause) }
            .getOrNull().orEmpty()
    }.distinctUntilChanged()

    suspend fun scheduleMessage(content: String, sessionId: String, assistantId: String, sendAtMillis: Long): PendingMessage =
        checkNotNull(scheduleIfAvailable(content, sessionId, assistantId, sendAtMillis) { true })

    internal suspend fun scheduleIfAvailable(
        content: String,
        sessionId: String,
        assistantId: String,
        sendAtMillis: Long,
        available: suspend () -> Boolean,
    ): PendingMessage? {
        require(content.isNotBlank() && sessionId.isNotBlank())
        require(sendAtMillis > System.currentTimeMillis())
        val message = PendingMessage(
            id = "pm-${UUID.randomUUID()}",
            content = content,
            sessionId = sessionId,
            assistantId = assistantId,
            sendAtMillis = sendAtMillis,
        )
        val generation = ProcessWriteGate.generation
        var scheduled = false
        store.edit { preferences ->
            if (!available() || ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@edit
            write(preferences, read(preferences) + message)
            scheduled = true
        }
        return message.takeIf { scheduled }
    }

    internal suspend fun cancelForSessions(sessionIds: Set<String>, generation: Long) {
        if (sessionIds.isEmpty()) return
        // 投递也在 edit 内进入 Room，删除方须先提交 Room 再取此锁。
        store.edit { preferences ->
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val messages = read(preferences)
            val kept = messages.filterNot { it.sessionId in sessionIds }
            if (kept.size != messages.size) write(preferences, kept)
        }
    }

    internal suspend fun cancelMessage(sessionId: String, messageId: String, hasDelivered: suspend (PendingMessage) -> Boolean): Boolean =
        updateMessage(sessionId, messageId, hasDelivered) { null }

    internal suspend fun rescheduleMessage(
        sessionId: String,
        messageId: String,
        sendAtMillis: Long,
        hasDelivered: suspend (PendingMessage) -> Boolean,
    ): Boolean = updateMessage(sessionId, messageId, hasDelivered) { pending ->
        require(sendAtMillis > System.currentTimeMillis())
        pending.copy(sendAtMillis = sendAtMillis)
    }

    private suspend fun updateMessage(
        sessionId: String,
        messageId: String,
        hasDelivered: suspend (PendingMessage) -> Boolean,
        replacement: (PendingMessage) -> PendingMessage?,
    ): Boolean {
        val generation = ProcessWriteGate.generation
        var changed = false
        store.edit { preferences ->
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val current = read(preferences)
            val pending = current.firstOrNull { it.sessionId == sessionId && it.id == messageId } ?: return@edit
            changed = !hasDelivered(pending)
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val updated = if (changed) replacement(pending) else null
            write(preferences, current.mapNotNull { if (it == pending) updated else it })
        }
        return changed
    }

    internal suspend fun deliverDueMessages(
        now: Long,
        persist: suspend (PendingMessage) -> ScheduledMessageDelivery,
    ): List<PendingMessage> {
        val generation = ProcessWriteGate.generation
        val due = read(store.data.first()).filter { it.sendAtMillis <= now }.sortedBy { it.sendAtMillis }
        return due.mapNotNull { candidate ->
            var delivered: PendingMessage? = null
            // Serialize cancellation and delivery. Room uses a stable ID so a process exit between
            // the message commit and this acknowledgement cannot insert a second copy.
            store.edit { preferences ->
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@edit
                val current = read(preferences)
                val message = current.firstOrNull { it.id == candidate.id && it.sessionId == candidate.sessionId } ?: return@edit
                if (message.sendAtMillis > now) return@edit
                val result = persist(message)
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) return@edit
                when (result) {
                    ScheduledMessageDelivery.RETRY -> Unit
                    ScheduledMessageDelivery.DELIVERED -> {
                        write(preferences, current - message)
                        delivered = message
                    }
                    ScheduledMessageDelivery.SESSION_UNAVAILABLE -> write(preferences, current - message)
                }
            }
            delivered?.also { deliveries.emit(it) }
        }
    }

    private fun read(preferences: Preferences): List<PendingMessage> =
        preferences[KEY_PENDING_MESSAGES]?.let { AppJson.decodeFromString(serializer, it) }.orEmpty()

    private fun write(preferences: MutablePreferences, messages: List<PendingMessage>) {
        if (messages.isEmpty()) {
            preferences.remove(KEY_PENDING_MESSAGES)
        } else {
            preferences[KEY_PENDING_MESSAGES] = AppJson.encodeToString(serializer, messages)
        }
    }

    private companion object {
        const val TAG = "PendingMessage"
        val KEY_PENDING_MESSAGES = stringPreferencesKey("pending_messages_json")
        val serializer = ListSerializer(PendingMessage.serializer())
    }
}

internal enum class ScheduledMessageDelivery {
    DELIVERED,
    SESSION_UNAVAILABLE,
    RETRY,
}

@Serializable
data class PendingMessage(
    val id: String,
    val content: String,
    val sessionId: String,
    val assistantId: String,
    val sendAtMillis: Long,
    val createdAtMillis: Long = System.currentTimeMillis(),
) {
    internal val deliveredMessageId: Uuid get() =
        Uuid.parse(UUID.nameUUIDFromBytes("scheduled-message:$sessionId:$id".encodeToByteArray()).toString())
}
