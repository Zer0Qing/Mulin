package io.zer0.muse.schedule

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.groupchat.GroupChatEntity
import io.zer0.muse.data.groupchat.GroupChatRepository
import io.zer0.muse.data.schedule.AutomationConfig
import io.zer0.muse.data.schedule.SCHEDULED_TASK_IN_PROGRESS
import io.zer0.muse.data.schedule.ScheduledTaskEntity
import kotlinx.serialization.json.JsonArray
import io.zer0.muse.data.schedule.scheduledAssistantBinding
import kotlinx.serialization.Serializable
import org.koin.core.context.GlobalContext

@Serializable
internal data class GroupTaskBinding(
    val groupId: String,
    val groupCreatedAt: Long,
    val assistantId: String,
    val assistantCreatedAt: Long,
) {
    fun matches(chat: GroupChatEntity): Boolean = groupId == chat.id && groupCreatedAt == chat.createdAt

    fun matches(assistant: AssistantEntity): Boolean =
        assistantId == assistant.id && assistantCreatedAt == assistant.createdAt && assistant.enabled && assistant.allowGroupChat

    fun encode(): String = AppJson.encodeToString(serializer(), this)
}

internal object Ui107GroupScheduledTask {
    const val ACTION_TYPE = "ui107_group_task"
    const val RESULT_MESSAGE_TYPE = "ui107_group_schedule_result"

    fun binding(task: ScheduledTaskEntity): GroupTaskBinding? {
        if (task.actionType != ACTION_TYPE || task.actionConfigJson.isBlank()) return null
        return try {
            AppJson.decodeFromString(GroupTaskBinding.serializer(), task.actionConfigJson)
                .takeIf { it.groupId.isNotBlank() && it.assistantId == scheduledAssistantBinding(task.assistantId) }
        } catch (error: IllegalArgumentException) {
            Logger.w("GroupScheduledTask", "Could not decode group task binding", error)
            null
        }
    }

    fun canBind(task: ScheduledTaskEntity): Boolean {
        if (task.actionType != AutomationConfig.Action.AI_PROMPT || task.createdBy != "user" || task.enabled ||
            task.prompt.isBlank() || task.dedicatedSessionId.isNotBlank() || task.parentTaskId.isNotBlank() ||
            task.nextRunAt == SCHEDULED_TASK_IN_PROGRESS
        ) return false
        return try {
            val simpleCondition = task.conditionJson.isBlank() ||
                AppJson.decodeFromString(AutomationConfig.Condition.serializer(), task.conditionJson) == AutomationConfig.Condition()
            val noChain = task.nextTaskIdsJson.isBlank() || AppJson.parseToJsonElement(task.nextTaskIdsJson) == JsonArray(emptyList())
            simpleCondition && noChain
        } catch (error: IllegalArgumentException) {
            Logger.w("GroupScheduledTask", "Could not read the existing task configuration", error)
            false
        }
    }

    fun resultMessageId(executionId: String): String = "group-schedule:$executionId"

    suspend fun execute(task: ScheduledTaskEntity, executionId: String, beforeDispatch: suspend () -> Unit): String =
        GlobalContext.get().get<GroupChatScheduler>().executeScheduledGroupTask(task, executionId, beforeDispatch)

    suspend fun recoverResult(task: ScheduledTaskEntity, executionId: String): String? {
        if (ProcessWriteGate.restoring) return null
        val target = binding(task) ?: return null
        val groups = GlobalContext.get().get<GroupChatRepository>()
        val chat = groups.getChat(target.groupId)?.takeIf { target.matches(it) } ?: return null
        return groups.readMessageInGroup(chat.id, resultMessageId(executionId))
            ?.takeIf { it.senderType == "assistant" && it.senderId == target.assistantId &&
                it.whisperTargetId == null && it.messageType == RESULT_MESSAGE_TYPE }
            ?.body?.takeIf(String::isNotBlank)
    }

    suspend fun allowsNotification(task: ScheduledTaskEntity): Boolean {
        if (ProcessWriteGate.restoring) return false
        val target = binding(task) ?: return false
        val koin = GlobalContext.get()
        val groups = koin.get<GroupChatRepository>()
        val chat = groups.getChat(target.groupId)?.takeIf { target.matches(it) && !it.isArchived } ?: return false
        val assistant = koin.get<AssistantRepository>().getById(target.assistantId) ?: return false
        if (!target.matches(assistant) || assistant.id !in groups.parseMemberIds(chat)) return false
        return try {
            !groups.participation.read(chat).muted
        } catch (error: IllegalStateException) {
            Logger.w("GroupScheduledTask", "Could not verify group notification preference", error)
            false
        }
    }
}
