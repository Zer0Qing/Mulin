package io.zer0.muse.chat

/** Identifies one reply's batch across process recreation. */
@ConsistentCopyVisibility
data class ToolRecoveryKey internal constructor(
    val turnId: String?,
    val generationId: String?,
    val legacyBatchTime: Long?,
)

internal val PendingToolCallStore.PendingToolCall.recoveryKey: ToolRecoveryKey
    get() {
        val turn = turnId?.takeIf(String::isNotBlank)
        val generation = generationId?.takeIf(String::isNotBlank)
        return ToolRecoveryKey(turn, generation, createdAt.takeIf { turn == null && generation == null })
    }
