package io.zer0.muse.data.agentbot

import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 补充指令离开待接收队列后的结果依据。
 *
 * 只保存过程内可核实的收到或未执行事实；收到不等于已采用，跨进程的长期依据仍是任务历史中的接收回执。
 */
internal enum class TaskSteeringNotExecutedReason {
    CANCELLED,
    TASK_ENDED,
    ATTEMPT_ENDED,
    TARGET_CHANGED,
}

internal sealed interface TaskSteeringEvent {
    data class Received(val count: Int) : TaskSteeringEvent
    data class NotExecuted(val texts: List<String>, val reason: TaskSteeringNotExecutedReason) : TaskSteeringEvent
}

internal data class TaskSteeringOutcome(val events: List<TaskSteeringEvent> = emptyList())

internal data class TaskSteeringOutcomeKey(
    val taskId: String,
    val botId: String,
    val sessionId: String,
    val revision: Int,
    val generation: Long,
) {
    companion object {
        fun from(target: TaskSteeringTarget, generation: Long): TaskSteeringOutcomeKey =
            TaskSteeringOutcomeKey(target.taskId, target.botId, target.sessionId, target.revision, generation)
    }
}

/**
 * 按任务与执行轮次保存补充指令的过程内结果，供界面区分已排队、已收到与未执行。
 *
 * 指令正文不落库；收到依据来自执行端领取队列的那一刻，未执行依据来自调度器丢弃指令时。
 * 内存队列和这里的结果都不会跨进程恢复。
 */
internal object TaskSteeringOutcomeStore {
    private const val MAX_ENTRIES = 48
    private const val MAX_EVENTS_PER_ENTRY = 32
    private val lock = Any()
    private val _outcomes = MutableStateFlow<Map<TaskSteeringOutcomeKey, TaskSteeringOutcome>>(emptyMap())
    val outcomes: StateFlow<Map<TaskSteeringOutcomeKey, TaskSteeringOutcome>> = _outcomes.asStateFlow()

    fun outcomeFor(target: TaskSteeringTarget, generation: Long): TaskSteeringOutcome? =
        if (generation == ProcessWriteGate.generation) {
            _outcomes.value[TaskSteeringOutcomeKey.from(target, generation)]
        } else {
            null
        }

    fun recordReceived(target: TaskSteeringTarget, generation: Long, count: Int) {
        if (count <= 0) return
        append(target, generation, TaskSteeringEvent.Received(count))
    }

    fun recordNotExecuted(
        target: TaskSteeringTarget,
        generation: Long,
        instructions: List<PendingTaskInstruction>,
        reason: TaskSteeringNotExecutedReason,
    ) {
        val texts = instructions.map { it.text.trim() }.filter { it.isNotBlank() }
        if (texts.isEmpty()) return
        append(target, generation, TaskSteeringEvent.NotExecuted(texts, reason))
    }

    internal fun clearForTask(taskId: String) {
        synchronized(lock) {
            val remaining = _outcomes.value.filterKeys { it.taskId != taskId }
            if (remaining.size != _outcomes.value.size) _outcomes.value = remaining
        }
    }

    internal fun reset() {
        synchronized(lock) { _outcomes.value = emptyMap() }
    }

    private fun append(target: TaskSteeringTarget, generation: Long, event: TaskSteeringEvent) {
        if (generation != ProcessWriteGate.generation) return
        synchronized(lock) {
            val key = TaskSteeringOutcomeKey.from(target, generation)
            val existing = _outcomes.value[key] ?: TaskSteeringOutcome()
            val updated = existing.copy(events = (existing.events + event).takeLast(MAX_EVENTS_PER_ENTRY))
            val retained = _outcomes.value
                .filterKeys { it.generation == generation && it != key } + (key to updated)
            _outcomes.value = retained.entries.toList().takeLast(MAX_ENTRIES).associate { it.key to it.value }
        }
    }
}
