package io.zer0.muse.automation.core

import androidx.annotation.StringRes
import io.zer0.muse.R

internal enum class AutomationExecutionState(@StringRes val label: Int) {
    NOT_DISPATCHED(R.string.automation_execution_not_dispatched),
    RUNNING(R.string.agent_bot_status_running),
    COMPLETED(R.string.common_done),
    SKIPPED(R.string.quick_task_team_skipped),
    CANCELLED(R.string.agent_bot_status_cancelled),
    RESULT_UNKNOWN(R.string.agent_bot_status_unknown),
    NEEDS_REVIEW(R.string.automation_execution_needs_review),
    FAILED(R.string.agent_bot_status_failed),
}

/** A completed action may still have a notification in the delivery queue. */
internal data class AutomationExecutionPresentation(
    val state: AutomationExecutionState,
    val noticePending: Boolean = false,
)
