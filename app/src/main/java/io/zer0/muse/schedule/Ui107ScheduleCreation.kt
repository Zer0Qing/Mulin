package io.zer0.muse.schedule

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.schedule.ScheduledTaskDao
import io.zer0.muse.data.schedule.ScheduledTaskEntity

object Ui107ScheduleCreation {
    suspend fun save(dao: ScheduledTaskDao, task: ScheduledTaskEntity): Boolean {
        if (ProcessWriteGate.restoring || task.id.isBlank() || task.name.isBlank() ||
            !ScheduleInput.valid(task.interval, task.cronExpr) ||
            (task.enabled && (task.nextRunAt <= 0 || ScheduledTaskRunner.isPlaceholderNextRun(task.nextRunAt)))
        ) return false
        return dao.createFromConfirmedSchedule(task)
    }
}
