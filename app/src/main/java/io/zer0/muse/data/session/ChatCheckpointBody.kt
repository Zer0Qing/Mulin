package io.zer0.muse.data.session

import java.util.Base64

internal enum class CheckpointOwner { CHAT, OTHER_ENGINE, MISMATCH }

internal fun chatCheckpointOwner(
    origin: ChatCheckpointBody?,
    assistantId: String,
    agentSession: Boolean,
    external: Boolean,
): CheckpointOwner = when {
    origin == null && (agentSession || external) -> CheckpointOwner.OTHER_ENGINE
    origin != null && (external || origin.agentSession != agentSession || origin.assistantId != assistantId) -> CheckpointOwner.MISMATCH
    else -> CheckpointOwner.CHAT
}

/** Only generation_checkpoints.content stores this header. Message bodies and tool receipts stay unchanged. */
internal data class ChatCheckpointBody(
    val assistantId: String,
    val spaceId: String?,
    val body: String,
    val generationId: String,
    val agentSession: Boolean = false,
) {
    fun encode(sessionId: String, questionId: String, replyId: String, startedAt: Long): String {
        fun field(value: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(value.encodeToByteArray())
        val owner = listOf(sessionId, questionId, replyId, assistantId, spaceId.orEmpty(), generationId).joinToString(":") { field(it) }
        return "$PREFIX$startedAt:$agentSession:$owner:$body"
    }

    companion object {
        private const val PREFIX = "\u001echat-v1:"

        fun read(value: String, sessionId: String, questionId: String, replyId: String, startedAt: Long): ChatCheckpointBody? {
            if (!value.startsWith(PREFIX)) return null
            val parts = value.substring(PREFIX.length).split(':', limit = 9)
            require(parts.size == 9 && parts[0].toLongOrNull() == startedAt)
            fun field(encoded: String) = Base64.getUrlDecoder().decode(encoded).decodeToString(throwOnInvalidSequence = true)
            require(field(parts[2]) == sessionId && field(parts[3]) == questionId && field(parts[4]) == replyId)
            val generationId = field(parts[7])
            require(generationId.isNotBlank())
            return ChatCheckpointBody(field(parts[5]), field(parts[6]).ifEmpty { null }, parts[8], generationId, parts[1].toBooleanStrict())
        }
    }
}
