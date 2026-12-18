package io.zer0.muse.data.schedule

import io.zer0.common.Logger
import io.zer0.muse.automation.core.AutomationExecutionState
import io.zer0.muse.data.quicknote.Ui107NoteTaskSource
import io.zer0.muse.schedule.ScheduledTaskRunner
import io.zer0.muse.schedule.Ui107GroupScheduledTask
import io.zer0.muse.data.schedule.AutomationConfig.Action
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.util.UUID

internal enum class ScheduleRunSource(internal val key: String) {
    AUTOMATIC("auto"),
    AUTOMATIC_RETRY("auto-retry"),
    CHAIN("chain"),
    MANUAL("manual"),
    RETRY("retry");

    fun newId(): String = "$ID_PREFIX$key~" + UUID.randomUUID()

    companion object {
        private const val ID_PREFIX = "exec-ui107-"

        fun fromExecutionId(id: String): ScheduleRunSource? {
            if (!id.startsWith(ID_PREFIX)) return null
            val key = id.removePrefix(ID_PREFIX).substringBefore('~')
            return entries.firstOrNull { it.key == key }
        }

        fun retryId(taskId: String, failedId: String): String {
            val key = UUID.nameUUIDFromBytes("$taskId\u0000$failedId".toByteArray(Charsets.UTF_8))
            return ID_PREFIX + RETRY.key + "~" + key
        }
    }
}

internal enum class ScheduleRunStage(internal val key: String) {
    RULE("rule"),
    CONDITION("condition"),
    SOURCE("source"),
    MODEL("model"),
    TOOL("tool"),
    ACTION("action"),
    SAVE("save");

    fun encode(message: String): String = "$PREFIX$key\n$message"

    companion object {
        private const val PREFIX = "@mulin/schedule-stage/1/"

        fun decode(value: String): ScheduleRunStage? {
            if (!value.startsWith(PREFIX) || '\n' !in value) return null
            val key = value.removePrefix(PREFIX).substringBefore('\n')
            return entries.firstOrNull { it.key == key }
        }
    }
}

// The stage travels in the same execution row, including in backups made without a schema migration.
internal val ScheduledTaskExecutionEntity.scheduleStage: ScheduleRunStage?
    get() = ScheduleRunStage.decode(errorMessage)

internal val ScheduledTaskExecutionEntity.scheduleErrorDetail: String
    get() = if (scheduleStage != null) errorMessage.substringAfter('\n') else errorMessage

internal const val SCHEDULE_COMPLETION_NOTICE = "ui107CompletionNotice"

internal fun ScheduledTaskEntity.completionNoticeEnabled(): Boolean {
    if (actionType != Action.AI_PROMPT || actionConfigJson.isBlank()) return true
    return try {
        val value = readScheduledActionConfig(actionType, actionConfigJson).config[SCHEDULE_COMPLETION_NOTICE]
        (value as? JsonPrimitive)?.booleanOrNull ?: (value == null)
    } catch (error: IllegalArgumentException) {
        Logger.w("ScheduledTask", "Could not read completion notice configuration", error)
        false
    }
}

internal val ScheduledTaskEntity.hasScopedScheduleSource: Boolean
    get() = actionType == Ui107GroupScheduledTask.ACTION_TYPE || actionType == Ui107NoteTaskSource.ACTION_TYPE

/** 定时任务记录在历史里可区分的结局状态；错过、权限过期与失败退避各不相同。 */
internal enum class ScheduleRunBadge {
    MISSED,
    PERMISSION_EXPIRED,
    FAILURE_BACKOFF,
    FAILED,
    STOPPED,
    COMPLETED,
    UNKNOWN,
}

internal fun ScheduledTaskEntity.scheduleRunBadge(execution: ScheduledTaskExecutionEntity): ScheduleRunBadge = when {
    execution.status == ScheduledTaskRunner.STATUS_MISSED -> ScheduleRunBadge.MISSED
    execution.status == ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED ||
        (execution.scheduleStage == ScheduleRunStage.SOURCE &&
            execution.executionPresentation().state == AutomationExecutionState.FAILED) -> ScheduleRunBadge.PERMISSION_EXPIRED
    execution.status == ScheduledTaskRunner.STATUS_STOPPED || execution.status == "cancelled" ||
        execution.status == "not_dispatched" -> ScheduleRunBadge.STOPPED
    execution.status == "success" -> ScheduleRunBadge.COMPLETED
    execution.executionPresentation().state == AutomationExecutionState.FAILED && enabled && retryCount > 0 &&
        nextRunAt > 0 && !ScheduledTaskRunner.isPlaceholderNextRun(nextRunAt) -> ScheduleRunBadge.FAILURE_BACKOFF
    execution.executionPresentation().state == AutomationExecutionState.FAILED -> ScheduleRunBadge.FAILED
    else -> ScheduleRunBadge.UNKNOWN
}

/** 单条历史失败记录允许的手动重试范围；与调度里的自动退避/权限状态保持一致。 */
internal sealed interface ScheduleRetryBoundary {
    data object Allowed : ScheduleRetryBoundary
    data object NotFailed : ScheduleRetryBoundary
    data object MissedWindow : ScheduleRetryBoundary
    data object PermissionExpired : ScheduleRetryBoundary
    data class BackoffPending(val nextRunAt: Long) : ScheduleRetryBoundary
    data object SaveStageCannotRetry : ScheduleRetryBoundary
    data class AlreadyRetried(val retryExecutionId: String) : ScheduleRetryBoundary
    data object TaskBusy : ScheduleRetryBoundary
    data object TaskUnavailable : ScheduleRetryBoundary
}

internal fun scheduleRetryBoundary(
    task: ScheduledTaskEntity?,
    execution: ScheduledTaskExecutionEntity,
    retried: ScheduledTaskExecutionEntity?,
): ScheduleRetryBoundary {
    if (retried != null && retried.status != SCHEDULED_TOOL_DISPATCHED) {
        return ScheduleRetryBoundary.AlreadyRetried(retried.id)
    }
    if (task == null || task.actionType == Ui107GroupScheduledTask.ACTION_TYPE) {
        return ScheduleRetryBoundary.TaskUnavailable
    }
    if (task.nextRunAt == SCHEDULED_TASK_IN_PROGRESS) return ScheduleRetryBoundary.TaskBusy
    if (execution.status == ScheduledTaskRunner.STATUS_MISSED) return ScheduleRetryBoundary.MissedWindow
    if (execution.status == ScheduledTaskRunner.STATUS_PERMISSION_EXPIRED) {
        return ScheduleRetryBoundary.PermissionExpired
    }
    if (execution.executionPresentation().state != AutomationExecutionState.FAILED) {
        return ScheduleRetryBoundary.NotFailed
    }
    if (execution.scheduleStage == ScheduleRunStage.SAVE) return ScheduleRetryBoundary.SaveStageCannotRetry
    if (execution.scheduleStage == ScheduleRunStage.SOURCE) return ScheduleRetryBoundary.PermissionExpired
    if (task.enabled && task.retryCount > 0 && task.nextRunAt > 0 &&
        !ScheduledTaskRunner.isPlaceholderNextRun(task.nextRunAt)
    ) {
        return ScheduleRetryBoundary.BackoffPending(task.nextRunAt)
    }
    return ScheduleRetryBoundary.Allowed
}
