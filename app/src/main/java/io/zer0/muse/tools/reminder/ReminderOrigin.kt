package io.zer0.muse.tools.reminder

import android.content.Context
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.ToolExecutionContext
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

@Serializable
data class ReminderOrigin(
    val sessionId: String,
    val assistantId: String?,
    val canOpenChat: Boolean,
) {
    internal fun sameSource(other: ReminderOrigin?): Boolean =
        other != null && sessionId == other.sessionId && assistantId == other.assistantId
}

internal data class ReminderChatOwner(val assistantId: String, val canOpen: Boolean)

internal sealed interface ReminderOriginRead {
    data class Found(val owner: ReminderChatOwner) : ReminderOriginRead
    data object Missing : ReminderOriginRead
    data object Unavailable : ReminderOriginRead
}

internal enum class ReminderOriginAccess { CHAT, RECORD, UNAVAILABLE }

class ReminderOriginResolver internal constructor(private val read: suspend (String) -> ReminderOriginRead) {
    suspend fun capture(sessionId: String?, assistantId: String?): ReminderOrigin? {
        val id = sessionId?.takeIf(String::isNotBlank) ?: return null
        val declaredAssistant = assistantId?.takeIf(String::isNotBlank)
        val owner = (read(id) as? ReminderOriginRead.Found)?.owner
        val known = declaredAssistant ?: owner?.assistantId
        return ReminderOrigin(id, known, owner != null && owner.canOpen && owner.assistantId == known)
    }

    internal suspend fun verify(origin: ReminderOrigin): ReminderOriginAccess {
        if (!origin.canOpenChat || origin.assistantId == null) return ReminderOriginAccess.RECORD
        return when (val current = read(origin.sessionId)) {
            is ReminderOriginRead.Found -> if (current.owner.canOpen && current.owner.assistantId == origin.assistantId) {
                ReminderOriginAccess.CHAT
            } else {
                ReminderOriginAccess.RECORD
            }
            ReminderOriginRead.Missing -> ReminderOriginAccess.RECORD
            ReminderOriginRead.Unavailable -> ReminderOriginAccess.UNAVAILABLE
        }
    }

    companion object {
        fun from(context: Context): ReminderOriginResolver = ReminderOriginResolver { sessionId ->
            if (ProcessWriteGate.restoring) return@ReminderOriginResolver ReminderOriginRead.Unavailable
            val generation = ProcessWriteGate.generation
            try {
                val db = MuseDb.get(context)
                val session = db.sessionDao().getById(sessionId) ?: return@ReminderOriginResolver ReminderOriginRead.Missing
                val owned = db.messageDao().getWidgetConversation(session.assistantId, sessionId, messageId = null)
                if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                    ReminderOriginRead.Unavailable
                } else {
                    ReminderOriginRead.Found(ReminderChatOwner(session.assistantId, owned != null))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("ReminderOrigin", "无法核对提醒的来源会话", error)
                ReminderOriginRead.Unavailable
            }
        }
    }
}

internal fun reminderReplayKey(execution: ToolExecutionContext?, title: String, message: String, time: String): String? {
    val request = execution?.requestUserMessageId ?: execution?.toolCallId ?: return null
    return Hashing.sha256Hex(listOf(request, title, message, time).joinToString("") { "${it.length}:$it" }.encodeToByteArray())
}
