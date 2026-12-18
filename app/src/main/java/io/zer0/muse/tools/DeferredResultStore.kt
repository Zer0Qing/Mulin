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
    enum class WaiterStatus { WAITING, CANCELLED, DELIVERED }

    @Serializable
    data class WaiterRecord(
        val taskId: String,
        val sessionId: String,
        val waiterId: String,
        val status: WaiterStatus,
        val registeredAt: Long = System.currentTimeMillis(),
        val updatedAt: Long = registeredAt,
        val cancelledAt: Long? = null,
        val deliveredAt: Long? = null,
    )

    @Serializable
    private data class WaiterJournalState(
        val waiters: List<WaiterRecord> = emptyList(),
        val deliveredTaskIds: List<String> = emptyList(),
    )

    sealed interface WaiterRegistrationResult {
        data class Registered(
            val record: WaiterRecord,
            val alreadyRegistered: Boolean,
            val taskAlreadyTerminal: Boolean,
        ) : WaiterRegistrationResult

        data class AlreadyDelivered(val taskId: String) : WaiterRegistrationResult
        data object TaskNotFound : WaiterRegistrationResult
        data object SessionMismatch : WaiterRegistrationResult
    }

    sealed interface WaiterCancelResult {
        data class Cancelled(
            val record: WaiterRecord,
            val alreadyCancelled: Boolean,
            val taskPreserved: Boolean,
        ) : WaiterCancelResult

        data object NotFound : WaiterCancelResult
        data object AlreadyDelivered : WaiterCancelResult
    }

    sealed interface DeliveryClaimResult {
        data class Claimed(val task: DeferredTask) : DeliveryClaimResult
        data class AlreadyDelivered(val taskId: String) : DeliveryClaimResult
        data class WaiterCancelled(val task: DeferredTask) : DeliveryClaimResult
        data class NotTerminal(val task: DeferredTask) : DeliveryClaimResult
        data object TaskNotFound : DeliveryClaimResult
        data object SessionMismatch : DeliveryClaimResult
    }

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
        val terminal: TerminalWait? = null,
        @kotlinx.serialization.Transient val waitCancelled: Boolean = false,
    ) {
        val receiptMessageId: String
            get() = UUID.nameUUIDFromBytes("deferred-subagent:$taskId".toByteArray(Charsets.UTF_8)).toString()
    }

    private val journalSerializer = ListSerializer(DeferredTask.serializer())
    private val waiterJournalFile: File? = journalFile?.let { file -> File(file.parentFile, "${file.name}.waiters.json") }
    private val waiterJournalState = loadWaiterJournal()
    private val waiters = waiterJournalState.waiters.associateByTo(linkedMapOf()) { it.taskId }
    private val deliveredTaskIds = waiterJournalState.deliveredTaskIds.toCollection(linkedSetOf())
    private val unacknowledged = loadJournal()
        .filterNot { it.taskId in deliveredTaskIds }
        .associateByTo(linkedMapOf()) { it.taskId }
    private val _tasks = MutableStateFlow<Map<String, DeferredTask>>(unacknowledged.toMap())
    val tasks: StateFlow<Map<String, DeferredTask>> = _tasks.asStateFlow()

    private val _completedTasks = MutableStateFlow(
        unacknowledged.values
            .filter { it.status != TaskStatus.PENDING && waiters[it.taskId]?.status != WaiterStatus.CANCELLED }
            .groupBy { it.parentSessionId },
    )
    val completedTasks: StateFlow<Map<String, List<DeferredTask>>> = _completedTasks.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()
    private val lock = Any()

    fun attachJob(taskId: String, job: Job) {
        val accepted = synchronized(lock) {
            if (taskId in deliveredTaskIds) return@synchronized false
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
        enqueue(DeferredTask(taskId, parentSessionId, threadId, label, taskSummary, TaskStatus.PENDING, origin = origin))
    }

    internal fun awaitTerminal(origin: DelegationOrigin, terminal: TerminalWait) = synchronized(lock) {
        val taskId = terminal.taskId
        if (taskId in deliveredTaskIds || taskId in _tasks.value) return@synchronized false
        val task = DeferredTask(taskId, origin.sessionId, null, null, "", TaskStatus.PENDING, origin = origin, terminal = terminal)
        enqueue(task)
        registerWaiter(taskId, origin.sessionId, origin.runId) is WaiterRegistrationResult.Registered
    }

    internal fun settleTerminal(terminal: TerminalWait) = complete(terminal.taskId) { task ->
        check(task.terminal == terminal.pending())
        task.copy(status = if (terminal.confirmedZero) TaskStatus.RESOLVED else TaskStatus.FAILED, terminal = terminal)
    }

    private fun enqueue(task: DeferredTask) {
        val taskId = task.taskId
        synchronized(lock) {
            check(taskId !in deliveredTaskIds && taskId !in _tasks.value) { "Deferred task id is already in use" }
            persistJournal(unacknowledged.values + task)
            unacknowledged[taskId] = task
            _tasks.value = _tasks.value + (taskId to task)
        }
    }

    fun resolve(taskId: String, result: String) = complete(taskId) { it.copy(status = TaskStatus.RESOLVED, result = result) }

    fun fail(taskId: String, error: String) = complete(taskId) { it.copy(status = TaskStatus.FAILED, error = error) }

    private fun complete(taskId: String, transform: (DeferredTask) -> DeferredTask) {
        synchronized(lock) {
            if (taskId in deliveredTaskIds) return
            val task = _tasks.value[taskId]?.takeIf { it.status == TaskStatus.PENDING } ?: return
            val completed = transform(task).copy(completedAt = System.currentTimeMillis())
            val journal = unacknowledged + (taskId to completed)
            persistJournal(journal.values)
            unacknowledged[taskId] = completed
            jobs.remove(taskId)
            _tasks.value = _tasks.value + (taskId to completed)
            if (waiters[taskId]?.status != WaiterStatus.CANCELLED) {
                val queued = _completedTasks.value
                _completedTasks.value = queued + (task.parentSessionId to (queued[task.parentSessionId].orEmpty() + completed))
            }
        }
    }

    fun abort(taskId: String) {
        val job = synchronized(lock) {
            val task = _tasks.value[taskId]
            if (task == null) return@synchronized jobs.remove(taskId)
            if (task.status != TaskStatus.PENDING) return
            if (task.terminal != null) return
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
        unacknowledged.values.filter {
            it.parentSessionId == sessionId && it.status != TaskStatus.PENDING && it.taskId !in deliveredTaskIds
        }
    }

    /**
     * 幂等登记任务结果等待者；重复登记同一等待者不会产生重复唤醒，已送达任务不再重新登记。
     */
    fun registerWaiter(
        taskId: String,
        sessionId: String,
        waiterId: String = sessionId,
    ): WaiterRegistrationResult {
        require(taskId.isNotBlank()) { "taskId is required" }
        require(sessionId.isNotBlank()) { "sessionId is required" }
        require(waiterId.isNotBlank()) { "waiterId is required" }
        return synchronized(lock) {
            if (taskId in deliveredTaskIds) {
                return@synchronized WaiterRegistrationResult.AlreadyDelivered(taskId)
            }
            val task = _tasks.value[taskId] ?: return@synchronized WaiterRegistrationResult.TaskNotFound
            if (task.parentSessionId != sessionId) {
                return@synchronized WaiterRegistrationResult.SessionMismatch
            }
            val terminal = task.status != TaskStatus.PENDING
            val existing = waiters[taskId]
            if (existing != null && existing.status == WaiterStatus.WAITING &&
                existing.sessionId == sessionId && existing.waiterId == waiterId
            ) {
                return@synchronized WaiterRegistrationResult.Registered(
                    record = existing,
                    alreadyRegistered = true,
                    taskAlreadyTerminal = terminal,
                )
            }
            val now = System.currentTimeMillis()
            val record = WaiterRecord(
                taskId = taskId,
                sessionId = sessionId,
                waiterId = waiterId,
                status = WaiterStatus.WAITING,
                registeredAt = existing?.registeredAt ?: now,
                updatedAt = now,
                cancelledAt = null,
                deliveredAt = null,
            )
            persistWaiterJournal(waiters + (taskId to record))
            waiters[taskId] = record
            if (task.waitCancelled) _tasks.value = _tasks.value + (taskId to task.copy(waitCancelled = false))
            if (terminal && taskId in unacknowledged) {
                val queue = _completedTasks.value
                val other = queue[sessionId].orEmpty().filterNot { it.taskId == taskId }
                _completedTasks.value = queue + (sessionId to (other + task))
            }
            WaiterRegistrationResult.Registered(
                record = record,
                alreadyRegistered = false,
                taskAlreadyTerminal = terminal,
            )
        }
    }

    /**
     * 取消等待但不中止原任务，也不会丢弃已产生或后续产生的任务结果。
     */
    fun cancelWaiter(taskId: String, waiterId: String? = null): WaiterCancelResult = synchronized(lock) {
        if (taskId in deliveredTaskIds) {
            return@synchronized WaiterCancelResult.AlreadyDelivered
        }
        val existing = waiters[taskId] ?: return@synchronized WaiterCancelResult.NotFound
        if (waiterId != null && existing.waiterId != waiterId) {
            return@synchronized WaiterCancelResult.NotFound
        }
        val taskPreserved = _tasks.value[taskId] != null
        if (existing.status == WaiterStatus.CANCELLED) {
            return@synchronized WaiterCancelResult.Cancelled(
                record = existing,
                alreadyCancelled = true,
                taskPreserved = taskPreserved,
            )
        }
        val now = System.currentTimeMillis()
        val updated = existing.copy(
            status = WaiterStatus.CANCELLED,
            updatedAt = now,
            cancelledAt = now,
        )
        persistWaiterJournal(waiters + (taskId to updated))
        waiters[taskId] = updated
        val task = _tasks.value[taskId]
        if (task != null) {
            if (task.terminal != null) _tasks.value = _tasks.value + (taskId to task.copy(waitCancelled = true))
            val queue = _completedTasks.value
            val remaining = queue[task.parentSessionId].orEmpty().filterNot { it.taskId == taskId }
            _completedTasks.value = if (remaining.isEmpty()) {
                queue - task.parentSessionId
            } else {
                queue + (task.parentSessionId to remaining)
            }
        }
        WaiterCancelResult.Cancelled(
            record = updated,
            alreadyCancelled = false,
            taskPreserved = taskPreserved,
        )
    }

    /**
     * 原子标记任务终态已送达一次：重复终态事件或进程重启后均不会二次唤醒所属会话。
     * 当 [requireActiveWaiter] 为 true 且等待已取消时，不唤醒会话但仍保留原任务结果。
     */
    fun markDeliveredOnce(
        taskId: String,
        sessionId: String? = null,
        requireActiveWaiter: Boolean = false,
    ): DeliveryClaimResult = synchronized(lock) {
        if (taskId in deliveredTaskIds) {
            return@synchronized DeliveryClaimResult.AlreadyDelivered(taskId)
        }
        val task = _tasks.value[taskId] ?: return@synchronized DeliveryClaimResult.TaskNotFound
        if (sessionId != null && task.parentSessionId != sessionId) {
            return@synchronized DeliveryClaimResult.SessionMismatch
        }
        if (task.status == TaskStatus.PENDING) {
            return@synchronized DeliveryClaimResult.NotTerminal(task)
        }
        val existingWaiter = waiters[taskId]
        if (requireActiveWaiter && existingWaiter?.status != WaiterStatus.WAITING) {
            return@synchronized DeliveryClaimResult.WaiterCancelled(task)
        }
        val now = System.currentTimeMillis()
        val delivered = (deliveredTaskIds.toList() + taskId).takeLast(MAX_DELIVERED_RECEIPTS)
        val records = waiters.filterValues { it.status != WaiterStatus.DELIVERED || it.taskId in delivered }.toMutableMap()
        if (existingWaiter != null) {
            records[taskId] = existingWaiter.copy(status = WaiterStatus.DELIVERED, updatedAt = now, deliveredAt = now)
        }
        // 先落签收，再清正文。两次写之间退出时，启动仍可依据签收排除已送达的结果。
        persistWaiterJournal(records, delivered)
        deliveredTaskIds.clear()
        deliveredTaskIds.addAll(delivered)
        waiters.clear()
        waiters.putAll(records)
        if (unacknowledged.remove(taskId) != null) {
            try {
                persistJournal(unacknowledged.values)
            } catch (error: java.io.IOException) {
                Logger.w("DeferredResultStore", "签收已保存，残留的结果会在下次写入时清理", error)
            }
        }
        val queue = _completedTasks.value
        val remaining = queue[task.parentSessionId].orEmpty().filterNot { it.taskId == taskId }
        _completedTasks.value = if (remaining.isEmpty()) {
            queue - task.parentSessionId
        } else {
            queue + (task.parentSessionId to remaining)
        }
        DeliveryClaimResult.Claimed(task)
    }

    fun getWaiter(taskId: String): WaiterRecord? = synchronized(lock) { waiters[taskId] }

    fun isDelivered(taskId: String): Boolean = synchronized(lock) { taskId in deliveredTaskIds }

    fun shouldWakeSession(taskId: String): Boolean = synchronized(lock) {
        if (taskId in deliveredTaskIds) return@synchronized false
        val task = _tasks.value[taskId] ?: return@synchronized false
        if (task.status == TaskStatus.PENDING) return@synchronized false
        val waiter = waiters[taskId]
        if (task.terminal != null) {
            waiter?.status == WaiterStatus.WAITING && waiter.sessionId == task.parentSessionId && waiter.waiterId == task.origin?.runId
        } else {
            waiter?.status != WaiterStatus.CANCELLED
        }
    }

    /** Call after the conversation has committed the receipt under [DeferredTask.receiptMessageId]. */
    fun acknowledgeCompletion(taskId: String) {
        markDeliveredOnce(taskId)
    }

    /** 旧任务在首次交付时补登记，切会话或重启不能隐式恢复已取消的等待。 */
    fun prepareDelivery(taskId: String, sessionId: String): Boolean = synchronized(lock) {
        if (sessionId.isBlank() || !shouldWakeSession(taskId)) return@synchronized false
        val task = unacknowledged[taskId] ?: return@synchronized false
        if (task.parentSessionId != sessionId) return@synchronized false
        val existing = waiters[taskId]
        if (existing != null) return@synchronized existing.sessionId == sessionId && existing.status == WaiterStatus.WAITING
        registerWaiter(taskId, sessionId) is WaiterRegistrationResult.Registered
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
                    terminal = task.terminal?.lost(),
                    error = if (task.terminal == null) "子任务因应用退出中断。请先核实已发出的操作，再决定是否重试。" else null,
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

    private fun loadWaiterJournal(): WaiterJournalState {
        val file = waiterJournalFile?.takeIf(File::exists) ?: return WaiterJournalState()
        return runCatching { AppJson.decodeFromString(WaiterJournalState.serializer(), file.readText()) }
            .getOrElse { error ->
                Logger.w("DeferredResultStore", "读取等待登记与送达记录失败，隔离损坏文件", error)
                AtomicFileStore.quarantine(file, "invalid-deferred-waiters")
                WaiterJournalState()
            }
    }

    private fun persistWaiterJournal(records: Map<String, WaiterRecord>, delivered: List<String> = deliveredTaskIds.toList()) {
        val file = waiterJournalFile ?: return
        val state = WaiterJournalState(
            waiters = records.values.toList(),
            deliveredTaskIds = delivered,
        )
        AtomicFileStore.writeText(file, AppJson.encodeToString(WaiterJournalState.serializer(), state))
    }

    private companion object {
        const val MAX_DELIVERED_RECEIPTS = 512
    }
}
