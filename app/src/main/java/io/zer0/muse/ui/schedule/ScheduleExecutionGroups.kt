package io.zer0.muse.ui.schedule

import io.zer0.muse.automation.core.AutomationExecutionState
import io.zer0.muse.data.schedule.ScheduledTaskExecutionEntity
import io.zer0.muse.data.schedule.executionPresentation
import io.zer0.muse.schedule.ScheduledTaskRunner

/**
 * H34：定时运行历史按组收起。
 *
 * 连续成功的运行只占一个可展开组（组行显示最近一次运行）；失败、结果未知和需要复核的运行
 * 始终单独成行，用户不展开也能看到异常。纯函数，由任务详情页直接使用。
 */
internal sealed interface ScheduleHistoryEntry {
    /** 单条运行：异常运行或组内成员。 */
    data class Single(val execution: ScheduledTaskExecutionEntity) : ScheduleHistoryEntry

    /** 连续成功运行的折叠组，[executions] 为时间倒序。 */
    data class Group(
        val executions: List<ScheduledTaskExecutionEntity>,
        val expanded: Boolean,
    ) : ScheduleHistoryEntry {
        val latest: ScheduledTaskExecutionEntity get() = executions.first()
        val count: Int get() = executions.size
    }
}

internal fun groupScheduleExecutions(
    executions: List<ScheduledTaskExecutionEntity>,
    groupExpanded: Boolean,
    alwaysVisible: Int = 0,
): List<ScheduleHistoryEntry> {
    if (executions.isEmpty()) return emptyList()
    val entries = mutableListOf<ScheduleHistoryEntry>()
    var index = 0
    while (index < executions.size) {
        val execution = executions[index]
        if (!execution.isCollapsibleRun()) {
            entries += ScheduleHistoryEntry.Single(execution)
            index++
            continue
        }
        var end = index
        while (end < executions.size && executions[end].isCollapsibleRun()) end++
        val run = executions.subList(index, end)
        val singles = alwaysVisible.coerceAtLeast(0)
        when {
            run.size <= singles + 1 -> run.forEach { entries += ScheduleHistoryEntry.Single(it) }
            else -> {
                run.take(singles).forEach { entries += ScheduleHistoryEntry.Single(it) }
                val grouped = run.drop(singles)
                entries += ScheduleHistoryEntry.Group(grouped, groupExpanded)
                if (groupExpanded) grouped.drop(1).forEach { entries += ScheduleHistoryEntry.Single(it) }
            }
        }
        index = end
    }
    return entries
}

/** 只有确定完成且没有异常标记的运行才允许折进组里。 */
internal fun ScheduledTaskExecutionEntity.isCollapsibleRun(): Boolean {
    if (status == ScheduledTaskRunner.STATUS_MISSED) return false
    return executionPresentation().state == AutomationExecutionState.COMPLETED
}
