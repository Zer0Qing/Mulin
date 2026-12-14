package io.zer0.muse.data.agentbot

import androidx.annotation.StringRes
import io.zer0.muse.R

/** A stored milestone is an opaque key. Only these facts can become user-facing text. */
internal object BotLiveProgressMilestone {
    const val VERIFIED = "verified-milestone"
    const val LOGIN_PAGE = "login-page"
    const val REPORT_FOUND = "report-found"
    const val VERIFIED_RESULT = "verified-result"
    const val REVIEWING = "reviewing"
}

internal data class BotLiveProgressBatch(
    val events: List<BotLiveProgressEvent>,
    val message: BotLiveProgressEvent?,
)

internal object BotLiveProgressPolicy {
    private const val COALESCE_MS = 15_000L
    private const val ORDINARY_MAX_AGE_MS = 120_000L
    private val milestoneText = mapOf(
        BotLiveProgressMilestone.VERIFIED to R.string.bot_live_progress_verified,
        BotLiveProgressMilestone.REPORT_FOUND to R.string.bot_live_progress_report_found,
        BotLiveProgressMilestone.VERIFIED_RESULT to R.string.bot_live_progress_verified_result,
        BotLiveProgressMilestone.REVIEWING to R.string.bot_live_progress_reviewing,
    )

    fun next(pending: List<BotLiveProgressEvent>, state: BotLiveState, now: Long): BotLiveProgressBatch? {
        val ordered = pending.asSequence()
            .filter { it.taskId == state.binding.taskId && it.deliveredAt == null && !it.superseded }
            .distinctBy(BotLiveProgressEvent::eventId)
            .sortedBy(BotLiveProgressEvent::sequence)
            .toList()
        val first = ordered.firstOrNull() ?: return null
        val silent = ordered.takeWhile { !shouldSpeak(it, state, now) }
        if (silent.isNotEmpty()) return BotLiveProgressBatch(silent, message = null)
        if (first.kind.urgent || first.kind == BotLiveProgressKind.ACCEPTED) {
            return BotLiveProgressBatch(listOf(first), first)
        }

        val beforeUrgent = ordered.takeWhile { !it.kind.urgent || !isCurrent(it, state) }
        val deadline = first.createdAt + COALESCE_MS
        if (now < deadline) {
            if (beforeUrgent.size == ordered.size) return null
            return BotLiveProgressBatch(beforeUrgent, message = null)
        }
        val window = beforeUrgent.takeWhile { it.createdAt < deadline }
        val latest = window.last { shouldSpeak(it, state, now) }
        return BotLiveProgressBatch(window, latest)
    }

    fun isCurrent(event: BotLiveProgressEvent, state: BotLiveState): Boolean {
        val binding = state.binding
        return !event.superseded && event.taskId == binding.taskId && event.runId == binding.runId &&
            event.revision == binding.revision && event.generation == binding.generation &&
            event.stateVersion == state.stateVersion && event.kind.isTerminal() == state.phase.terminal &&
            (!state.revoked || event.kind == BotLiveProgressKind.CANCELLED)
    }

    private fun shouldSpeak(event: BotLiveProgressEvent, state: BotLiveState, now: Long): Boolean =
        isCurrent(event, state) && message(event) != null &&
            (event.kind.urgent || now - event.createdAt in 0..ORDINARY_MAX_AGE_MS)

    @StringRes
    fun message(event: BotLiveProgressEvent): Int? = when (event.kind) {
        BotLiveProgressKind.ACCEPTED -> R.string.bot_live_progress_accepted
        BotLiveProgressKind.MILESTONE -> milestoneText[event.milestone]
        BotLiveProgressKind.CHECKPOINT -> null
        BotLiveProgressKind.NEEDS_USER -> when (event.milestone) {
            BotLiveProgressMilestone.LOGIN_PAGE -> R.string.bot_live_progress_login
            "recovery" -> R.string.bot_live_progress_recovery
            else -> R.string.bot_live_progress_needs_user
        }
        BotLiveProgressKind.CONTROL_APPLIED -> when (event.milestone) {
            BotLiveCommandKind.AMEND.name -> R.string.bot_live_progress_amended
            BotLiveCommandKind.RESUME.name -> R.string.bot_live_progress_resume
            else -> R.string.bot_live_progress_control_applied
        }
        BotLiveProgressKind.BLOCKED -> R.string.bot_live_progress_blocked
        BotLiveProgressKind.RISK -> if (event.milestone == "outcome-unknown") {
            R.string.bot_live_progress_unknown
        } else {
            R.string.bot_live_progress_risk
        }
        BotLiveProgressKind.PAUSED -> R.string.bot_live_progress_paused
        BotLiveProgressKind.TAKEN_OVER -> R.string.bot_live_progress_takeover
        BotLiveProgressKind.RETURNED -> R.string.bot_live_progress_returned
        BotLiveProgressKind.COMPLETED -> if (event.milestone == BotTaskStatus.PARTIAL) {
            R.string.bot_live_progress_partial
        } else {
            R.string.bot_live_progress_completed
        }
        BotLiveProgressKind.FAILED -> R.string.bot_live_progress_failed
        BotLiveProgressKind.CANCELLED -> if (event.milestone == "cancelled-with-unresolved") {
            R.string.bot_live_progress_cancelled_unknown
        } else {
            R.string.bot_live_progress_cancelled
        }
        BotLiveProgressKind.UNKNOWN -> R.string.bot_live_progress_unknown
    }

    @StringRes
    fun notice(kind: BotLiveProgressKind): Int? = when (kind) {
        BotLiveProgressKind.NEEDS_USER -> R.string.bot_live_progress_notice_action
        BotLiveProgressKind.RISK, BotLiveProgressKind.UNKNOWN -> R.string.bot_live_progress_notice_risk
        BotLiveProgressKind.COMPLETED, BotLiveProgressKind.FAILED -> R.string.bot_live_progress_notice_result
        BotLiveProgressKind.ACCEPTED, BotLiveProgressKind.MILESTONE, BotLiveProgressKind.CHECKPOINT,
        BotLiveProgressKind.CONTROL_APPLIED, BotLiveProgressKind.BLOCKED, BotLiveProgressKind.PAUSED,
        BotLiveProgressKind.TAKEN_OVER, BotLiveProgressKind.RETURNED, BotLiveProgressKind.CANCELLED,
        -> null
    }

    private fun BotLiveProgressKind.isTerminal(): Boolean = when (this) {
        BotLiveProgressKind.COMPLETED, BotLiveProgressKind.FAILED,
        BotLiveProgressKind.CANCELLED, BotLiveProgressKind.UNKNOWN,
        -> true
        BotLiveProgressKind.ACCEPTED, BotLiveProgressKind.MILESTONE, BotLiveProgressKind.CHECKPOINT,
        BotLiveProgressKind.NEEDS_USER, BotLiveProgressKind.CONTROL_APPLIED, BotLiveProgressKind.BLOCKED,
        BotLiveProgressKind.RISK, BotLiveProgressKind.PAUSED, BotLiveProgressKind.TAKEN_OVER,
        BotLiveProgressKind.RETURNED,
        -> false
    }
}
