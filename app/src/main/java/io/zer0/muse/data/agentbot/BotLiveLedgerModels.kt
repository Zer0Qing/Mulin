package io.zer0.muse.data.agentbot

import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

internal data class BotLiveBinding(
    val taskId: String,
    val botId: String,
    val originSessionId: String,
    val requestMessageId: String,
    val runId: String,
    val revision: Int,
    val spaceId: String,
    val generation: Long,
)

internal enum class BotLivePhase {
    QUEUED, RUNNING, WAITING_RESULT, PAUSED, USER_CONTROL, NEEDS_CONFIRMATION, RECOVERY, CANCELLED, FINISHED;

    val terminal: Boolean get() = this == CANCELLED || this == FINISHED
}

internal enum class BotLiveReceiptSource { TERMINAL, FILE, CHILD }

internal enum class BotLiveReceiptFact {
    EXITED, NONZERO_EXIT, INTERRUPTED, UNVERIFIED, FILE_VERIFIED, CHILD_COMPLETED, CHILD_FAILED,
}

internal enum class BotLiveReceiptStage {
    PREPARED, WAITING, READY, CLAIMED, CONSUMED, DELIVERED, OBSERVED, REVIEW, DISMISSED,
}

@Entity(
    tableName = "bot_live_receipts",
    foreignKeys = [
        ForeignKey(entity = BotLiveState::class, parentColumns = ["taskId"], childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE),
    ],
    indices = [
        Index(value = ["taskId", "runId", "source", "callId"], unique = true),
        Index(value = ["processId", "source", "sourceKey"], unique = true),
        Index(value = ["generation", "stage"]),
    ],
)
internal data class BotLiveReceipt(
    @PrimaryKey val receiptId: String,
    @Embedded val binding: BotLiveBinding,
    val processId: String,
    val controlSequence: Long,
    val stateVersion: Long,
    val attempt: Int,
    val fenceToken: Long,
    val enabledEpoch: Long,
    val autoEpoch: Long,
    val source: BotLiveReceiptSource,
    val callId: String,
    val sourceKey: String?,
    val stage: BotLiveReceiptStage,
    val fact: BotLiveReceiptFact?,
    val exitCode: Int?,
    val registeredAt: Long,
    val expiresAt: Long,
    val settledAt: Long?,
    val manual: Boolean = false,
    val followUpGoal: BotLiveWakeGoal? = null,
    val requestDigest: String? = null,
    val approvalControlSequence: Long? = null,
    val nextStep: BotLiveWakeNext? = null,
    val deliveredAt: Long? = null,
)

@Entity(
    tableName = "bot_live_tasks",
    primaryKeys = ["taskId"],
    foreignKeys = [
        ForeignKey(
            entity = BotTaskEntity::class,
            parentColumns = ["taskId"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["botId", "originSessionId", "spaceId"]),
        Index(value = ["requestMessageId"], unique = true),
    ],
)
internal data class BotLiveState(
    @Embedded val binding: BotLiveBinding,
    val requestRevision: Long,
    val processId: String,
    val phase: BotLivePhase,
    val stateVersion: Long,
    val controlSequence: Long,
    val appliedSequence: Long,
    val lastInputSequence: Long,
    val confirmedSteps: Int,
    val lastConfirmedStepId: String?,
    val unresolvedActions: Int,
    val revoked: Boolean,
    val eventSequence: Long,
    val lastProgressSequence: Long,
    val reviewStateVersion: Long?,
    val updatedAt: Long,
) {
    val hasPendingControl: Boolean get() = appliedSequence != controlSequence
}

@Entity(
    tableName = "bot_live_inputs",
    foreignKeys = [
        ForeignKey(
            entity = io.zer0.muse.data.session.MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
internal data class BotLiveInput(
    @PrimaryKey val messageId: String,
    val botId: String,
    val originSessionId: String,
    val spaceId: String,
    val requestRevision: Long,
    val messageSequence: Long,
    val generation: Long,
    val processId: String,
)

internal enum class BotLiveCommandKind {
    PAUSE, RESUME, CANCEL, AMEND, TAKEOVER, RETURN, REVOKE, FREEZE,
}

internal enum class BotLiveCommandStatus {
    RECEIVED, CLAIMED, APPLIED, SUPERSEDED, NEEDS_CONFIRMATION, NOT_EXECUTED,
}

internal enum class BotLiveCommandOutcome {
    APPLIED, SUPERSEDED, NEEDS_CONFIRMATION, NOT_EXECUTED,
}

internal data class BotLiveInputCommand(val binding: BotLiveBinding, val kind: BotLiveCommandKind)

@Entity(
    tableName = "bot_live_commands",
    primaryKeys = ["taskId", "sequence"],
    foreignKeys = [
        ForeignKey(
            entity = BotLiveState::class,
            parentColumns = ["taskId"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["taskId", "sourceId"], unique = true), Index("sourceId")],
)
internal data class BotLiveCommand(
    val taskId: String,
    val sequence: Long,
    val kind: BotLiveCommandKind,
    val sourceId: String,
    val sourceMessageId: String?,
    val inputRevision: Long?,
    val status: BotLiveCommandStatus,
    val claimToken: String?,
    val receivedAt: Long,
    val settledAt: Long?,
    val phaseBeforeFreeze: BotLivePhase? = null,
)

internal data class BotLiveCommandClaim internal constructor(
    val binding: BotLiveBinding,
    val command: BotLiveCommand,
)

internal data class BotLivePermit internal constructor(
    val binding: BotLiveBinding,
    val controlSequence: Long,
    val stateVersion: Long,
    val fenceToken: Long,
)

internal enum class BotLiveActionKind {
    DOWNLOAD, SUBMIT, SEND, DELETE, SAVE, REMOTE, WRITE,
}

internal enum class BotLiveActionStatus {
    PREPARED, APPROVED, SENT, VERIFIED, UNKNOWN, ABANDONED, INVALIDATED,
}

internal data class BotLiveActionSpec(
    val actionId: String,
    val kind: BotLiveActionKind,
    val actionDigest: String,
)

@Entity(
    tableName = "bot_live_actions",
    primaryKeys = ["taskId", "actionId"],
    foreignKeys = [
        ForeignKey(
            entity = BotLiveState::class,
            parentColumns = ["taskId"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["taskId", "kind", "actionDigest"], unique = true),
        Index(value = ["approvalId"], unique = true),
    ],
)
internal data class BotLiveActionReceipt(
    val taskId: String,
    val actionId: String,
    val kind: BotLiveActionKind,
    val actionDigest: String,
    val runId: String,
    val revision: Int,
    val generation: Long,
    val processId: String,
    val controlSequence: Long,
    val stateVersion: Long,
    val status: BotLiveActionStatus,
    val confirmationId: String,
    val approvalId: String?,
    val approvalExpiresAt: Long,
    val updatedAt: Long,
)

internal enum class BotLiveProgressKind(val urgent: Boolean) {
    ACCEPTED(false), MILESTONE(false), CHECKPOINT(false), NEEDS_USER(true), CONTROL_APPLIED(true),
    BLOCKED(true), RISK(true), PAUSED(true), TAKEN_OVER(true), RETURNED(true),
    COMPLETED(true), FAILED(true), CANCELLED(true), UNKNOWN(true),
}

@Entity(
    tableName = "bot_live_progress",
    foreignKeys = [
        ForeignKey(
            entity = BotLiveState::class,
            parentColumns = ["taskId"],
            childColumns = ["taskId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["taskId", "sequence"], unique = true),
        Index(value = ["taskId", "stateVersion", "kind", "milestone"], unique = true),
    ],
)
internal data class BotLiveProgressEvent(
    @PrimaryKey val eventId: String,
    val taskId: String,
    val runId: String,
    val revision: Int,
    val generation: Long,
    val stateVersion: Long,
    val sequence: Long,
    val kind: BotLiveProgressKind,
    val milestone: String,
    val createdAt: Long,
    val deliveredAt: Long?,
    val superseded: Boolean,
) {
    val messageId: String get() = eventId
}
