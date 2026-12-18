package io.zer0.muse.hook

import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.notification.TaskStageControl
import kotlin.coroutines.coroutineContext

class TaskStageNotificationHook(
    private val notificationManager: MuseNotificationManager,
) : ToolLifecycleHook {

    override val id: String = "task_stage_notification"

    /** 放在最后执行：前面的 hook 可能拦截调用，被拦下的不该出现在通知里。 */
    override val priority: Int = 1

    private suspend fun publish(toolName: String?, waiting: Boolean = false) {
        val stage = coroutineContext[TaskStageControl]
        val text = toolName?.let { notificationManager.taskStageText(it, waiting) }
        if (stage == null) {
            notificationManager.updateTaskStage(text)
        } else {
            stage.update(notificationManager, text, waiting)
        }
    }

    override suspend fun onToolCallRequested(toolName: String, params: Map<String, Any>): ToolCallAction {
        publish(toolName)
        return ToolCallAction.Allow
    }

    override suspend fun onToolApprovalRequested(toolName: String) = publish(toolName, waiting = true)

    override suspend fun onToolPermissionChecked(toolName: String, approved: Boolean) = publish(toolName.takeIf { approved })

    override suspend fun onToolExecutionResult(result: ToolExecutionResult) = publish(null)
}
