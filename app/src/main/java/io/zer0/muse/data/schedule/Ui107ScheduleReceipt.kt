package io.zer0.muse.data.schedule

import io.zer0.common.Logger
import io.zer0.muse.data.quicknote.Ui107NoteTaskSource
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
