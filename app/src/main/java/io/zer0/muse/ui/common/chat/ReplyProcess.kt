package io.zer0.muse.ui.common.chat

import io.zer0.muse.R
import kotlinx.serialization.Serializable

@Serializable
enum class ReplyOperationStatus {
    PREPARING, RUNNING, WAITING, SUBMITTED, SUCCEEDED, FAILED, CANCELLED, TIMED_OUT, BLOCKED, UNKNOWN;

    internal val label: Int get() = when (this) {
        PREPARING -> R.string.ux91_traceui_preparing
        RUNNING -> R.string.ux91_traceui_running
        WAITING -> R.string.ux91_traceui_waiting
        SUBMITTED -> R.string.ux91_traceui_submitted
        SUCCEEDED -> R.string.ux91_traceui_succeeded
        FAILED -> R.string.ux91_traceui_failed
        CANCELLED -> R.string.ux91_traceui_cancelled
        TIMED_OUT -> R.string.ux91_traceui_timed_out
        BLOCKED -> R.string.ux91_traceui_blocked
        UNKNOWN -> R.string.ux91_traceui_unknown
    }

    internal val needsAttention: Boolean
        get() = this == FAILED || this == TIMED_OUT || this == BLOCKED || this == UNKNOWN || this == CANCELLED

    internal val isOpen: Boolean get() = this == PREPARING || this == RUNNING || this == WAITING
}

@Serializable
enum class ReplyOperationKind(val label: Int, val activeLabel: Int) {
    READ(R.string.ux91_traceui_read, R.string.ux91_traceui_reading),
    WRITE(R.string.ux91_traceui_write, R.string.ux91_traceui_writing),
    COMMAND(R.string.ux91_traceui_command, R.string.ux91_traceui_command_running),
    SUBMIT_COMMAND(R.string.ux91_traceui_submit_command, R.string.ux91_traceui_submitting_command),
    SEARCH(R.string.ux91_traceui_search, R.string.ux91_traceui_searching),
    WEB(R.string.ux91_traceui_web, R.string.ux91_traceui_browsing),
    IMAGE(R.string.ux91_traceui_image, R.string.ux91_traceui_generating_image),
    DELEGATE(R.string.ux91_traceui_delegate, R.string.ux91_traceui_delegating),
    OTHER(R.string.ux91_traceui_operation, R.string.ux91_traceui_operating),
}

internal fun visibleReplyOperationKind(toolName: String): ReplyOperationKind? = when (toolName) {
    "send_sticker", "list_stickers", "task_plan", "update_plan_step", "find_tools",
    "terminal_poll", "terminal_status", "terminal_job_status", "terminal_job_list",
    "browser_status", "channel_pass", "channel_reply" -> null
    "read_file", "workspace_read", "channel_read_context" -> ReplyOperationKind.READ
    "write_file", "workspace_write", "workspace_edit" -> ReplyOperationKind.WRITE
    "terminal_exec", "shell", "execute_code" -> ReplyOperationKind.COMMAND
    "terminal_job_start" -> ReplyOperationKind.SUBMIT_COMMAND
    "web_search", "search", "search_knowledge", "workspace_search" -> ReplyOperationKind.SEARCH
    "generate_image", "generate_qrcode", "generate_qr_code" -> ReplyOperationKind.IMAGE
    "delegate_agent", "subagent_task" -> ReplyOperationKind.DELEGATE
    "web_fetch" -> ReplyOperationKind.WEB
    else -> if (toolName.startsWith("browser_")) ReplyOperationKind.WEB else ReplyOperationKind.OTHER
}

@Serializable
data class ReplyOperation(
    val id: String,
    val kind: ReplyOperationKind,
    val status: ReplyOperationStatus,
    val durationMs: Long? = null,
    val attempts: Int = 1,
    val countable: Boolean = true,
)

internal fun ReplyOperationKind.returnedSuccessfully(): ReplyOperationStatus =
    if (this == ReplyOperationKind.SUBMIT_COMMAND) ReplyOperationStatus.SUBMITTED else ReplyOperationStatus.SUCCEEDED

internal data class ReplyReasoningSegment(
    val id: String,
    val text: String,
    val durationMs: Long?,
    val active: Boolean = false,
)

internal sealed interface ReplyProcessEntry {
    data class Reasoning(val segment: ReplyReasoningSegment) : ReplyProcessEntry
    data class Operation(val operation: ReplyOperation) : ReplyProcessEntry
}

internal data class ReplyProcess(
    val entries: List<ReplyProcessEntry> = emptyList(),
    val toolSpanMs: Long? = null,
    val roundDurationMs: Long? = null,
    val roundElapsedOriginMs: Long? = null,
    val roundActive: Boolean = false,
) {
    val operations: List<ReplyOperation>
        get() = entries.mapNotNull { (it as? ReplyProcessEntry.Operation)?.operation }
}

internal fun deduplicateReplyOperations(operations: Iterable<ReplyOperation>): List<ReplyOperation> {
    val byId = linkedMapOf<String, ReplyOperation>()
    operations.forEach { operation ->
        if (operation.id.isBlank()) return@forEach
        val previous = byId[operation.id]
        if (previous == null || operation.attempts > previous.attempts ||
            (operation.attempts == previous.attempts && (!operation.status.isOpen || previous.status.isOpen))
        ) byId[operation.id] = operation
    }
    return byId.values.toList()
}

internal fun featuredReplyOperation(operations: List<ReplyOperation>, thinking: Boolean): ReplyOperation? =
    operations.lastOrNull { it.status == ReplyOperationStatus.WAITING }
        ?: operations.lastOrNull { it.status.needsAttention }
        ?: operations.lastOrNull { it.status.isOpen }
        ?: operations.lastOrNull().takeUnless { thinking }

internal fun measuredReplyElapsed(originMs: Long?, nowMs: Long): Long? =
    originMs?.takeIf { it <= nowMs }?.let { nowMs - it }
