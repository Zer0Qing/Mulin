package io.zer0.muse.data.agentbot

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.util.UUID

internal class AgentTurnCheckpoint(
    private val repository: SessionRepository,
    private val identity: AgentTurnIdentity,
) {
    private val startedAt = System.currentTimeMillis()
    val id: String = UUID.nameUUIDFromBytes(
        "agent-draft:\u001f${identity.sessionId}\u001f${identity.requestId}\u001f${identity.requestRevision}".encodeToByteArray(),
    ).toString()
    private var lastWriteAt = 0L
    private var lastText = ""
    private var unresolvedCall = ""
    private val receipts = ArrayDeque<ToolReceipt>()

    suspend fun write(text: String, pendingTool: String = "", force: Boolean = false): Boolean {
        val now = System.currentTimeMillis()
        if (!force && (text.isBlank() || text == lastText || now - lastWriteAt < 1_000L)) return true
        return try {
            repository.upsertGenerationCheckpoint(
                sessionId = identity.sessionId,
                userMessageId = identity.requestId,
                assistantMessageId = id,
                content = text,
                createdAt = startedAt,
                pendingToolCallId = unresolvedCall.ifBlank { pendingTool },
                toolResultsJson = if (receipts.isEmpty()) "" else AppJson.encodeToString(receipts.toList()),
            )
            lastWriteAt = now
            lastText = text
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("AgentTurnCheckpoint", "保存前台回合进度失败", error)
            false
        }
    }

    suspend fun settle(text: String, toolCallId: String, result: String, toolName: String = ""): Boolean {
        if (io.zer0.muse.tools.TaskActionPolicy.isUnknownOutcome(result, toolName) && unresolvedCall.isBlank()) {
            unresolvedCall = toolCallId
        }
        if (receipts.size >= 16) receipts.removeFirst()
        val safe = io.zer0.muse.tools.ToolDataPrivacy.safeResultForPersistence(toolName, result)
        receipts.addLast(ToolReceipt(toolCallId, io.zer0.common.VerificationPrivacy.forOutput(safe).take(4_096)))
        return write(text, force = true)
    }

    suspend fun clear() {
        repository.deleteGenerationCheckpoint(id)
    }

    @Serializable
    private data class ToolReceipt(val id: String, val result: String)
}
