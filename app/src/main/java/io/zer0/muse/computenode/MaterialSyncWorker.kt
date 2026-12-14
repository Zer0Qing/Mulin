package io.zer0.muse.computenode

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.flow.first
import org.koin.core.context.GlobalContext
import java.util.concurrent.TimeUnit

internal class MaterialSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        resultOf {
            val koin = GlobalContext.get()
            val settings = koin.get<SettingsRepository>()
            if (settings.scheduleWorkEnabledFlow.first()) {
                koin.get<MaterialSyncCoordinator>().runCycle { settings.scheduleWorkEnabledFlow.first() }
            }
        }.onError { _, failure -> Logger.w(TAG, "Material relay round failed: ${failure?.javaClass?.simpleName}") }
        return Result.success()
    }

    companion object {
        private const val TAG = "MaterialSyncWorker"
        private const val PERIODIC = "muse_material_sync_periodic"
        private const val IMMEDIATE = "muse_material_sync_immediate"

        fun schedule(context: Context) {
            val manager = WorkManager.getInstance(context)
            manager.enqueueUniquePeriodicWork(
                PERIODIC,
                ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<MaterialSyncWorker>(15, TimeUnit.MINUTES).build(),
            )
            manager.enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP, OneTimeWorkRequestBuilder<MaterialSyncWorker>().build())
        }
    }
}
