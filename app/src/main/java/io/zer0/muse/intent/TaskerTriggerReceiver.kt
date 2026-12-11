package io.zer0.muse.intent

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 旧广播继续只需 prompt。Ordered broadcast 可用 request_id 幂等去重，
 * 并用返回的 run_id 查询 TASKER_RECEIPT。回执仅暴露状态与时间。
 */
class TaskerTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != ACTION_TASKER_TRIGGER && action != ACTION_TASKER_RECEIPT) return
        val app = context.applicationContext
        val ordered = isOrderedBroadcast
        if (!intakeSlots.tryAcquire()) {
            if (ordered) setResult(Activity.RESULT_CANCELED, null, TaskerIntake("receiver_busy").toExtras(null))
            return
        }
        val pending = goAsync()
        val done = AtomicBoolean()
        val fallbackRunId = if (action == ACTION_TASKER_TRIGGER) UUID.randomUUID().toString() else null

        fun finish(intake: TaskerIntake, fallbackId: String? = null) {
            if (!done.compareAndSet(false, true)) return
            try {
                if (ordered) {
                    pending.resultCode = if (intake.run != null) Activity.RESULT_OK else Activity.RESULT_CANCELED
                    pending.setResultExtras(intake.toExtras(fallbackId))
                }
            } finally {
                pending.finish()
            }
        }

        val task = scope.launch(Dispatchers.IO) {
            try {
                val store = TaskerRunStore.forContext(app)
                val result = if (action == ACTION_TASKER_RECEIPT) {
                    val id = intent.getStringExtra(EXTRA_RUN_ID)
                    val receipt = id?.takeIf { UUID_PATTERN.matches(it) }?.let(store::receipt)
                    TaskerIntake(if (receipt == null) "unknown_run" else "receipt", receipt)
                } else {
                    accept(app, intent, store, requireNotNull(fallbackRunId))
                }
                finish(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w(TAG, "Tasker 收件失败 (${failure.javaClass.simpleName})")
                finish(TaskerIntake("receive_failed"), fallbackRunId)
            }
        }
        val deadline = scope.launch {
            delay(RECEIVE_BUDGET_MS)
            finish(TaskerIntake("receive_timeout"), fallbackRunId)
            task.cancel()
        }
        task.invokeOnCompletion {
            intakeSlots.release()
            deadline.cancel()
        }
    }

    private suspend fun accept(app: Context, intent: Intent, store: TaskerRunStore, id: String): TaskerIntake {
        val requestId = intent.getStringExtra(EXTRA_REQUEST_ID)
        if (requestId != null && !REQUEST_ID_PATTERN.matches(requestId)) return TaskerIntake("invalid_request_id")
        val prompt = intent.getStringExtra(EXTRA_PROMPT)?.trim().orEmpty()
        val generation = ProcessWriteGate.generation
        val settings = GlobalContext.get().get<SettingsRepository>()
        val authorization = settings.taskerAuthorizationFlow.first()
        currentCoroutineContext().ensureActive()
        val accepted = store.accept(id, requestId, prompt, authorization, generation, SystemClock.elapsedRealtime())
        val run = accepted.run ?: return accepted
        if (run.state.pending) {
            try {
                TaskerRunWorker.enqueue(app, run.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Logger.w(TAG, "Tasker 收件已落盘，等待恢复调度 (${failure.javaClass.simpleName})")
                return TaskerIntake("schedule_pending", run)
            }
        }
        return accepted
    }

    private fun TaskerIntake.toExtras(fallbackId: String?): Bundle = Bundle().apply {
        putString("receipt_status", status)
        putString(EXTRA_RUN_ID, run?.id ?: fallbackId)
        run?.let {
            putString("source_key", it.sourceKey)
            putString("execution_state", it.state.name.lowercase())
            putString("notification_state", it.notice.name.lowercase())
            putLong("accepted_at", it.acceptedAt)
            it.dispatchedAt?.let { timestamp -> putLong("dispatched_at", timestamp) }
            it.finishedAt?.let { timestamp -> putLong("finished_at", timestamp) }
        }
    }

    companion object {
        const val ACTION_TASKER_TRIGGER = "io.zer0.muse.action.TASKER_TRIGGER"
        const val ACTION_TASKER_RECEIPT = "io.zer0.muse.action.TASKER_RECEIPT"
        const val EXTRA_PROMPT = "prompt"
        const val EXTRA_REQUEST_ID = "request_id"
        const val EXTRA_RUN_ID = "run_id"
        const val TASKER_SESSION_TITLE = "Tasker 触发"
        private const val RECEIVE_BUDGET_MS = 5_000L
        private const val TAG = "TaskerTriggerReceiver"
        private val UUID_PATTERN = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        private val REQUEST_ID_PATTERN = Regex("[a-zA-Z0-9._:-]{1,128}")
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val intakeSlots = Semaphore(8)
    }
}
