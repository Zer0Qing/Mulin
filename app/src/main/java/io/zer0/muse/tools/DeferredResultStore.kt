package io.zer0.muse.tools

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** Stores child tasks and their receipts before publishing either to observers. */
class DeferredResultStore(
    private val journalFile: File? = GlobalContext.getOrNull()?.getOrNull<Context>()
        ?.let { File(it.filesDir, "deferred_subagent_results.json") },
) {
    @Serializable
    enum class TaskStatus { PENDING, RESOLVED, FAILED, ABORTED }

    @Serializable
    data class DeferredTask(
        val taskId: String,
        val parentSessionId: String,
        val threadId: String?,
        val label: String?,
        val taskSummary: String,
        val status: TaskStatus,
        val result: String? = null,
        val error: String? = null,
        val createdAt: Long = System.currentTimeMillis(),
        val completedAt: Long? = null,
        val origin: DelegationOrigin? = null,
    ) {
        val receiptMessageId: String
            get() = UUID.nameUUIDFromBytes("deferred-subagent:$taskId".toByteArray(Charsets.UTF_8)).toString()
    }

    private val journalSerializer = ListSerializer(DeferredTask.serializer())
    private val unacknowledged = loadJournal().associateByTo(linkedMapOf()) { it.taskId }
    private val _tasks = MutableStateFlow<Map<String, DeferredTask>>(unacknowledged.toMap())
    val tasks: StateFlow<Map<String, DeferredTask>> = _tasks.asStateFlow()

    private val _completedTasks = MutableStateFlow(
        unacknowledged.values.filter { it.status != TaskStatus.PENDING }.groupBy { it.parentSessionId },
    )
    val completedTasks: StateFlow<Map<String, List<DeferredTask>>> = _completedTasks.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val lock = Any()

    fun attachJob(taskId: String, job: Job) {
        val accepted = synchronized(lock) {
            val status = _tasks.value[taskId]?.status
            if (status != null && status != TaskStatus.PENDING) return@synchronized false
            jobs[taskId] = job
            true
        }
        if (accepted) {
            job.invokeOnCompletion { jobs.remove(taskId, job) }
        } else {
            job.cancel()
        }
    }

    fun defer(
        taskId: String,
        parentSessionId: String,
        threadId: String?,
        label: String?,
        taskSummary: String,
        origin: DelegationOrigin? = null,
    ) {
        require(origin == null || origin.sessionId == parentSessionId)
        val task = DeferredTask(taskId, parentSessionId, threadId, label, taskSummary, TaskStatus.PENDING, origin = origin)
        synchronized(lock) {
            check(taskId !in _tasks.value) { "Deferred task id is already in use" }
            persistJournal(unacknowledged.values + task)
            unacknowledged[taskId] = task
            _tasks.value = _tasks.value + (taskId to task)
        }
    }

    fun resolve(taskId: String, result: String) = complete(taskId) { it.copy(status = TaskStatus.RESOLVED, result = result) }

    fun fail(taskId: String, error: String) = complete(taskId) { it.copy(status = TaskStatus.FAILED, error = error) }

    private fun complete(taskId: String, transform: (DeferredTask) -> DeferredTask) {
        synchronized(lock) {
            val task = _tasks.value[taskId]?.takeIf { it.status == TaskStatus.PENDING } ?: return
            val completed = transform(task).copy(completedAt = System.currentTimeMillis())
            val journal = unacknowledged + (taskId to completed)
            persistJournal(journal.values)
            unacknowledged[taskId] = completed
            jobs.remove(taskId)
            _tasks.value = _tasks.value + (taskId to completed)
            val queued = _completedTasks.value
            _completedTasks.value = queued + (task.parentSessionId to (queued[task.parentSessionId].orEmpty() + completed))
        }
    }

    fun abort(taskId: String) {
        val job = synchronized(lock) {
            val task = _tasks.value[taskId]
            if (task == null) return@synchronized jobs.remove(taskId)
            if (task.status != TaskStatus.PENDING) return
            val aborted = task.copy(status = TaskStatus.ABORTED, completedAt = System.currentTimeMillis())
            try {
                persistJournal((unacknowledged - taskId).values)
            } catch (error: java.io.IOException) {
                Logger.w("DeferredResultStore", "子任务已取消，重启后可能显示中断回执", error)
            }
            unacknowledged.remove(taskId)
            _tasks.value = _tasks.value + (taskId to aborted)
            jobs.remove(taskId)
        }
        job?.cancel()
    }

    /** Returns receipts waiting for their parent conversation, including in-flight deliveries. */
    fun pendingCompletions(sessionId: String): List<DeferredTask> = synchronized(lock) {
        unacknowledged.values.filter { it.parentSessionId == sessionId && it.status != TaskStatus.PENDING }
    }

    /** Call after the conversation has committed the receipt under [DeferredTask.receiptMessageId]. */
    fun acknowledgeCompletion(taskId: String) {
        synchronized(lock) {
            val task = unacknowledged[taskId]?.takeUnless { it.status == TaskStatus.PENDING } ?: return
            persistJournal((unacknowledged - taskId).values)
            unacknowledged.remove(taskId)
            val queue = _completedTasks.value
            val remaining = queue[task.parentSessionId].orEmpty().filterNot { it.taskId == taskId }
            _completedTasks.value = if (remaining.isEmpty()) {
                queue - task.parentSessionId
            } else {
                queue + (task.parentSessionId to remaining)
            }
        }
    }

    /** Claims the current batch for the legacy in-process subscriber. Durable receipts still require acknowledgement. */
    fun consumeCompleted(sessionId: String): List<DeferredTask> = synchronized(lock) {
        val queued = _completedTasks.value
        _completedTasks.value = queued - sessionId
        queued[sessionId].orEmpty()
    }

    fun consumeUnowned(): List<DeferredTask> = consumeCompleted("")

    fun getTask(taskId: String): DeferredTask? = _tasks.value[taskId]

    fun listPendingTasks(): List<DeferredTask> = _tasks.value.values.filter { it.status == TaskStatus.PENDING }

    fun cleanupCompleted(maxAgeMs: Long = 30 * 60 * 1000L) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            _tasks.value = _tasks.value.filter { (id, task) ->
                id in unacknowledged || task.completedAt?.let { now - it < maxAgeMs } == true
            }
        }
    }

    private fun loadJournal(): List<DeferredTask> {
        val file = journalFile?.takeIf(File::exists) ?: return emptyList()
        val tasks = runCatching { AppJson.decodeFromString(journalSerializer, file.readText()) }
            .getOrElse { error ->
                Logger.e("DeferredResultStore", "读取子任务回执失败", error)
                AtomicFileStore.quarantine(file, "invalid-deferred-results")
                return emptyList()
            }
        return tasks.map { task ->
            if (task.status == TaskStatus.PENDING) {
                task.copy(
                    status = TaskStatus.FAILED,
                    error = "子任务因应用退出中断。请先核实已发出的操作，再决定是否重试。",
                    completedAt = System.currentTimeMillis(),
                )
            } else {
                task
            }
        }.also { recovered ->
            if (recovered != tasks) persistJournal(recovered)
        }
    }

    private fun persistJournal(tasks: Collection<DeferredTask>) {
        val file = journalFile ?: return
        AtomicFileStore.writeText(file, AppJson.encodeToString(journalSerializer, tasks.toList()))
    }
}
