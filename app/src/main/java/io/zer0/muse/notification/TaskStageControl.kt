package io.zer0.muse.notification

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.zer0.common.Logger
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.session.GenerationIdentity
import kotlinx.coroutines.withContext
import org.koin.core.context.GlobalContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** 一次工具调用对应一个通知。停止按钮只持有本进程签发的临时标识，不能指定任意会话。 */
internal class TaskStageControl(
    val sessionId: String,
    val callId: String,
    private val generation: GenerationIdentity?,
) : AbstractCoroutineContextElement(Key) {
    val id = UUID.randomUUID().toString()
    private var manager: MuseNotificationManager? = null

    fun update(notifications: MuseNotificationManager, text: String?, waiting: Boolean) {
        if (text == null) {
            finish()
            return
        }
        manager = notifications
        val stoppable = generation?.sessionId == sessionId
        if (stoppable) active[id] = this
        notifications.updateTaskStage(text, target(waiting, stoppable))
    }

    private fun target(waiting: Boolean, stoppable: Boolean) =
        MuseNotificationTarget.ToolStage(sessionId, id, callId.takeIf { waiting }, stoppable)

    private fun finish() {
        active.remove(id)
        val notifications = manager ?: return
        manager = null
        notifications.updateTaskStage(null, target(waiting = false, stoppable = false))
    }

    suspend fun <T> track(block: suspend () -> T): T = try {
        withContext(this) { block() }
    } finally {
        // 预检拦截、超时或取消都可能跳过结果回调。
        finish()
    }

    companion object Key : CoroutineContext.Key<TaskStageControl> {
        private val active = ConcurrentHashMap<String, TaskStageControl>()

        fun dispatch(intent: Intent, stop: (String, String) -> Unit) {
            if (intent.action != TaskStageActionReceiver.ACTION_STOP) return
            val id = intent.data?.schemeSpecificPart ?: return
            val generation = active[id]?.generation ?: return
            stop(generation.sessionId, generation.generationId)
        }
    }
}

class TaskStageActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        TaskStageControl.dispatch(intent) { sessionId, generationId ->
            val manager = GlobalContext.getOrNull()?.getOrNull<ChatGenerationManager>()
            if (manager != null) {
                manager.stopGeneration(sessionId, generationId)
            } else {
                Logger.w("TaskStageReceiver", "No generation owner is available")
            }
        }
    }

    companion object {
        const val ACTION_STOP = "io.zer0.muse.action.STOP_TASK_STAGE"
        const val NOTIF_ID_TASK_STAGE = 1005

        internal fun stopIntent(context: Context, id: String): Intent = Intent(context, TaskStageActionReceiver::class.java)
            .setAction(ACTION_STOP)
            .setData(android.net.Uri.fromParts("mulin-stage", id, null))
    }
}
