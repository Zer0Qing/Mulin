package io.zer0.muse.data.plugin

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.zer0.common.Logger
import io.zer0.common.resultOf
import org.koin.core.context.GlobalContext

class PluginScheduleWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        if (PluginKillSwitch.isDisabled(applicationContext)) return Result.success()
        resultOf { GlobalContext.get().get<PluginScheduleRunner>().tick(PluginScheduleSource.WORKER) }
            .onError { _, error -> Logger.w(TAG, "插件定时唤醒失败", error) }
        return Result.success()
    }

    companion object {
        private const val TAG = "PluginScheduleWorker"
        const val UNIQUE_WORK_NAME = "muse_plugin_schedule_worker_v1"
    }
}
