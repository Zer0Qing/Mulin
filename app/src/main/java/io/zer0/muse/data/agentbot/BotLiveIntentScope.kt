package io.zer0.muse.data.agentbot

import java.time.Clock
import java.time.ZoneId

internal enum class BotLiveScopeField {
    REGION,
    PERIOD,
    RECIPIENT,
    FILE,
    AMOUNT,
    DELIVERY,
    RESEARCH,
}

internal data class BotLiveScopeChange(val field: BotLiveScopeField, val value: String)

/**
 * A reducer for the ordered native control stream of one task. Store an Applied result at the
 * same revision and sequence fence used to claim the command so a losing writer cannot overwrite it.
 */
internal data class BotLiveScopeState(
    val taskId: String,
    val lastAppliedSequence: Long = 0,
    val values: Map<BotLiveScopeField, String> = emptyMap(),
    val dateRange: BotLiveDateRange? = null,
    val blockDownload: Boolean = false,
    val blockSubmission: Boolean = false,
) {
    /**
     * [sequence] is contiguous within this task's control stream. [receivedAt] uses the original
     * message instant so replays after a date boundary resolve the same range.
     */
    fun apply(sequence: Long, intent: BotLiveIntent, receivedAt: Clock, zoneId: ZoneId): BotLiveScopeUpdate {
        if (sequence <= lastAppliedSequence) return BotLiveScopeUpdate.Stale
        if (sequence - 1 != lastAppliedSequence) return BotLiveScopeUpdate.OutOfOrder
        if (intent.targetTaskId != taskId || intent.needsClarification) return BotLiveScopeUpdate.Unresolved
        val acceptsControl = when (intent.command) {
            BotLiveIntentKind.PAUSE, BotLiveIntentKind.CANCEL, BotLiveIntentKind.AMEND, BotLiveIntentKind.TAKEOVER -> true
            BotLiveIntentKind.RESUME, BotLiveIntentKind.RETURN -> !intent.requiresActionConfirmation
            BotLiveIntentKind.STATUS, BotLiveIntentKind.ASK, BotLiveIntentKind.NEW_TASK, BotLiveIntentKind.CHAT -> false
        }
        if (!acceptsControl) return BotLiveScopeUpdate.Unresolved
        val changesScope = intent.scopeChanges.isNotEmpty()
        if ((intent.command == BotLiveIntentKind.AMEND) != changesScope) {
            return BotLiveScopeUpdate.Unresolved
        }

        val newValues = intent.scopeChanges.associate { it.field to it.value }
        val range = newValues[BotLiveScopeField.PERIOD]?.let { value ->
            val period = BotLivePeriods.recognize(value) ?: return BotLiveScopeUpdate.Unresolved
            BotLivePeriods.resolve(period, receivedAt, zoneId)
        }
        val summaryOnly = BotLiveScopeField.DELIVERY in newValues
        return BotLiveScopeUpdate.Applied(
            copy(
                lastAppliedSequence = sequence,
                values = values + newValues,
                dateRange = range ?: dateRange,
                blockDownload = blockDownload || intent.blockDownload || summaryOnly,
                blockSubmission = blockSubmission || intent.blockSubmission,
            ),
        )
    }
}

internal sealed interface BotLiveScopeUpdate {
    data class Applied(val state: BotLiveScopeState) : BotLiveScopeUpdate
    data object Stale : BotLiveScopeUpdate
    data object OutOfOrder : BotLiveScopeUpdate
    data object Unresolved : BotLiveScopeUpdate
}
