package io.zer0.muse.schedule

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow

class ScheduleClockWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val generation = ProcessWriteGate.generation
            val dao = MuseDb.get(applicationContext).scheduledTaskDao()
            val now = System.currentTimeMillis()
            for (task in dao.getAll()) {
                currentCoroutineContext().ensureActive()
                val next = nextWallClockRun(task, now) ?: continue
                if (ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return Result.retry()
                dao.rescheduleWallClock(task.id, task.nextRunAt, task.updatedAt, task.cronExpr, task.interval, next)
            }
            DailySummaryWorker.scheduleNext(applicationContext, replaceDelays = true)
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("ScheduleClock", "时间变更后重新排期失败", error)
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        internal val changes = MutableStateFlow(0L)

        fun enqueue(context: Context) {
            changes.value += 1
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    "mulin_schedule_clock_change",
                    ExistingWorkPolicy.REPLACE,
                    OneTimeWorkRequestBuilder<ScheduleClockWorker>().build(),
                )
            }.onFailure { Logger.w("ScheduleClock", "无法安排时间变更检查", it) }
        }

        // 已到期的轮次留给补跑流程，领取中、退避中和绝对时间任务保留原始锚点。
        internal fun nextWallClockRun(task: ScheduledTaskEntity, now: Long): Long? {
            if (!task.enabled || task.interval == "once" || task.cronExpr.isBlank() || task.retryCount != 0 ||
                task.nextRunAt <= now || ScheduledTaskRunner.isPlaceholderNextRun(task.nextRunAt)
            ) {
                return null
            }
            return ScheduledTaskRunner.computeNextRun(task.interval, task.cronExpr, now)
                .takeIf { it > now && it != task.nextRunAt && !ScheduledTaskRunner.isPlaceholderNextRun(it) }
        }
    }
}
