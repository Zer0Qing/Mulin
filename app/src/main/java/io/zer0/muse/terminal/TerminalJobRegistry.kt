package io.zer0.muse.terminal

import io.zer0.common.Logger
import io.zer0.muse.data.computenode.ExecutionPlace
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class TerminalJobRegistry(
    private val maxConcurrent: Int = 4,
    private val maxRetained: Int = 16,
    private val tailChars: Int = 8_000,
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler,
    ),
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    enum class State { RUNNING, FINISHED, FAILED, LOST, KILLED }

    internal enum class ReadinessSignal { SERVICE_READY }

    data class Snapshot(
        val id: String,
        val label: String,
        val command: String,
        val state: State,
        val exitCode: Int?,
        val startedAt: Long,
        val endedAt: Long?,
        val tail: String,
        val executionPlace: ExecutionPlace? = null,
        val selectedTarget: String? = null,
        val taskRunId: String? = null,
        val operationId: String? = null,
    ) {
        val outcome: TerminalJobOutcome?
            get() = classifyTerminalJobOutcome(state, exitCode)
    }

    internal data class Binding(
        val ownerSessionId: String,
        val spaceId: String,
        val assistantId: String?,
        val taskId: String?,
        val requestUserMessageId: String?,
        val toolCallId: String?,
        val executionPlace: ExecutionPlace? = null,
        val selectedTarget: String? = null,
        val taskRunId: String? = null,
        val operationId: String? = null,
    )

    class StartedJob internal constructor(
        val jobId: String,
        val startedAt: Long,
        binding: Binding,
    ) {
        internal val generation = io.zer0.common.ProcessWriteGate.generation
        val ownerSessionId = binding.ownerSessionId
        val spaceId = binding.spaceId
        val assistantId = binding.assistantId
        val taskId = binding.taskId
        val requestUserMessageId = binding.requestUserMessageId
        val toolCallId = binding.toolCallId
        val executionPlace: ExecutionPlace? = binding.executionPlace
        val selectedTarget = binding.selectedTarget
        val taskRunId = binding.taskRunId
        val operationId = binding.operationId
    }

    enum class Rejection { TOO_MANY_RUNNING, EMPTY_COMMAND }

    sealed interface SubmitResult {
        data class Accepted(val job: Snapshot, val startedJob: StartedJob? = null) : SubmitResult
        data class Rejected(val reason: Rejection, val running: Int) : SubmitResult
    }

    fun interface Launcher {
        fun launch(command: String, onOutput: (String) -> Unit): Handle
    }

    /** 给能自行验明本地服务已就绪的宿主启动器，信号能力仅随本次启动交付。 */
    internal fun interface ReadinessLauncher {
        fun launch(command: String, onOutput: (String) -> Unit, reportServiceReady: () -> Unit): Handle
    }

    interface Handle {
        /** 返回已确认的退出码。无法确认进程退出时返回 null。 */
        fun waitFor(): Int?

        fun kill()

        /** 可判断进程已经退出的句柄应返回 false，避免覆盖自然退出。 */
        fun requestKill(): Boolean {
            kill()
            return true
        }
    }

    private data class Completion(val state: State, val exitCode: Int?)

    private class OneShot<T>(callback: (T) -> Unit) {
        private val pending = AtomicReference<(T) -> Unit>(callback)

        fun clear() {
            pending.set(null)
        }

        fun deliver(event: T) {
            val callback = pending.getAndSet(null) ?: return
            try {
                callback(event)
            } catch (_: Exception) {
                Logger.w(TAG, "终端作业观察回调异常，继续交付其他订阅")
            }
        }
    }

    private class Job(
        val id: String,
        val label: String,
        val command: String,
        val startedAt: Long,
        val ownerSessionId: String?,
        val startedJob: StartedJob?,
        val supportsReadiness: Boolean,
        val executionPlace: ExecutionPlace?,
    ) {
        lateinit var handle: Handle
        val output = StringBuilder()
        var completion: Completion? = null
        var endedAt: Long? = null
        var readiness: ReadinessSignal? = null
        val completionListeners = mutableSetOf<OneShot<Completion>>()
        val readinessListeners = mutableSetOf<OneShot<ReadinessSignal>>()
    }

    private class TerminalDelivery(
        val event: Completion,
        val listeners: List<OneShot<Completion>>,
    ) {
        fun deliver() = listeners.forEach { it.deliver(event) }
    }

    private val jobs = LinkedHashMap<String, Job>()

    fun submit(
        label: String,
        command: String,
        launcher: Launcher,
        ownerSessionId: String? = null,
        executionPlace: ExecutionPlace? = null,
    ): SubmitResult =
        submit(label, command, ownerSessionId, null, false, executionPlace) { job ->
            launcher.launch(job.command) { append(job, it) }
        }

    internal fun submitBound(label: String, command: String, launcher: Launcher, binding: Binding): SubmitResult =
        submit(label, command, binding.ownerSessionId, binding, false, binding.executionPlace) { job ->
            launcher.launch(job.command) { append(job, it) }
        }

    internal fun submitWithReadiness(label: String, command: String, binding: Binding, launcher: ReadinessLauncher): SubmitResult =
        submit(label, command, binding.ownerSessionId, binding, true, binding.executionPlace) { job ->
            launcher.launch(job.command, { append(job, it) }) { reportServiceReady(job) }
        }

    private fun submit(
        label: String,
        command: String,
        ownerSessionId: String?,
        binding: Binding?,
        supportsReadiness: Boolean,
        executionPlace: ExecutionPlace?,
        launch: (Job) -> Handle,
    ): SubmitResult {
        require(binding == null || binding.ownerSessionId.isNotBlank())
        val trimmed = command.trim()
        val (job, accepted) = synchronized(this) {
            val running = jobs.values.count { it.completion == null }
            if (trimmed.isEmpty()) return SubmitResult.Rejected(Rejection.EMPTY_COMMAND, running)
            if (running >= maxConcurrent) return SubmitResult.Rejected(Rejection.TOO_MANY_RUNNING, running)

            val id = "job-${UUID.randomUUID()}"
            val startedAt = now()
            val receipt = binding?.let { StartedJob(id, startedAt, it) }
            val job = Job(
                id = id,
                label = label,
                command = trimmed,
                startedAt = startedAt,
                ownerSessionId = ownerSessionId,
                startedJob = receipt,
                supportsReadiness = supportsReadiness,
                executionPlace = executionPlace ?: binding?.executionPlace,
            )
            jobs[id] = job
            // 启动器可以同步上报，归属和接收点必须已登记。
            var launched = false
            try {
                job.handle = launch(job)
                launched = true
            } finally {
                if (!launched) jobs.remove(id)
            }
            evictIfNeeded()
            job to SubmitResult.Accepted(snapshot(job), receipt)
        }
        scope.launch {
            val exit = try {
                runInterruptible { job.handle.waitFor() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Logger.w(TAG, "无法确认终端作业的退出码")
                null
            }
            finish(job, exit)
        }.invokeOnCompletion { cause ->
            if (cause != null) finish(job, null)
        }
        return accepted
    }

    @Synchronized
    internal fun ownsStartedJob(receipt: StartedJob, ownerSessionId: String): Boolean =
        receipt.ownerSessionId == ownerSessionId && jobs[receipt.jobId]?.startedJob === receipt

    @Synchronized
    internal fun matchesOwner(
        id: String,
        session: String,
        assistant: String?,
        space: String,
        taskId: String? = null,
    ): Boolean {
        val job = jobs[id]?.startedJob ?: return false
        return session.isNotBlank() && job.ownerSessionId == session && job.spaceId == space && job.assistantId == assistant &&
            (taskId == null || taskId.isNotBlank() && job.taskId == taskId) &&
            !io.zer0.common.ProcessWriteGate.restoring && job.generation == io.zer0.common.ProcessWriteGate.generation
    }

    @Synchronized
    fun get(id: String, ownerSessionId: String? = null): Snapshot? =
        jobs[id]?.takeIf { it.ownerSessionId == ownerSessionId }?.let(::snapshot)

    @Synchronized
    fun list(ownerSessionId: String? = null): List<Snapshot> = jobs.values.filter { it.ownerSessionId == ownerSessionId }.map(::snapshot)

    internal fun observeCompletion(id: String, ownerSessionId: String, onFinished: (State, Int?) -> Unit): AutoCloseable? {
        val listener = OneShot<Completion> { onFinished(it.state, it.exitCode) }
        val replay = synchronized(this) {
            val job = observableJob(id, ownerSessionId) ?: return null
            job.completion.also {
                if (it == null) job.completionListeners.add(listener)
            }
        }
        replay?.let(listener::deliver)
        return AutoCloseable {
            listener.clear()
            synchronized(this) { jobs[id]?.completionListeners?.remove(listener) }
        }
    }

    internal fun observeReadiness(id: String, ownerSessionId: String, onReady: (ReadinessSignal) -> Unit): AutoCloseable? {
        val listener = OneShot(onReady)
        val replay = synchronized(this) {
            val job = observableJob(id, ownerSessionId) ?: return null
            if (!job.supportsReadiness || job.completion != null) return null
            job.readiness.also {
                if (it == null) job.readinessListeners.add(listener)
            }
        }
        replay?.let(listener::deliver)
        return AutoCloseable {
            listener.clear()
            synchronized(this) { jobs[id]?.readinessListeners?.remove(listener) }
        }
    }

    fun kill(id: String, ownerSessionId: String? = null): Boolean {
        val delivery = synchronized(this) {
            val job = jobs[id]?.takeIf { it.ownerSessionId == ownerSessionId } ?: return false
            if (job.completion != null || !requestKill(job)) return false
            complete(job, Completion(State.KILLED, null))
        }
        delivery.deliver()
        return true
    }

    internal fun abandonStart(receipt: StartedJob) {
        val job = synchronized(this) { jobs[receipt.jobId]?.takeIf { it.startedJob === receipt } } ?: return
        finish(job, null)
    }

    internal fun stopSession(sessionId: String) {
        val ids = synchronized(this) {
            jobs.values.filter { it.ownerSessionId == sessionId && it.completion == null }.map { it.id }
        }
        ids.forEach { kill(it, sessionId) }
    }

    internal fun resetForTests() {
        val running = synchronized(this) {
            jobs.values.forEach { job ->
                job.completionListeners.forEach { it.clear() }
                job.readinessListeners.forEach { it.clear() }
            }
            jobs.values.filter { it.completion == null }.also { jobs.clear() }
        }
        running.forEach { requestKill(it) }
    }

    private fun observableJob(id: String, ownerSessionId: String): Job? =
        jobs[id]?.takeIf { ownerSessionId.isNotBlank() && it.ownerSessionId == ownerSessionId }

    private fun finish(job: Job, exit: Int?) {
        val delivery = synchronized(this) {
            if (jobs[job.id] !== job || job.completion != null) return
            val state = when (exit) {
                null -> State.LOST
                0 -> State.FINISHED
                else -> State.FAILED
            }
            if (state == State.LOST) requestKill(job)
            complete(job, Completion(state, exit))
        }
        delivery.deliver()
    }

    private fun requestKill(job: Job): Boolean = try {
        job.handle.requestKill()
    } catch (_: Exception) {
        Logger.w(TAG, "无法终止终端作业")
        false
    }

    private fun complete(job: Job, completion: Completion): TerminalDelivery {
        job.completion = completion
        job.endedAt = now()
        val delivery = TerminalDelivery(completion, job.completionListeners.toList())
        job.completionListeners.clear()
        job.readinessListeners.forEach { it.clear() }
        job.readinessListeners.clear()
        evictIfNeeded()
        return delivery
    }

    private fun reportServiceReady(job: Job) {
        val signal = ReadinessSignal.SERVICE_READY
        val listeners = synchronized(this) {
            if (jobs[job.id] !== job || job.completion != null || job.readiness != null) return
            job.readiness = signal
            job.readinessListeners.toList().also { job.readinessListeners.clear() }
        }
        listeners.forEach { it.deliver(signal) }
    }

    @Synchronized
    private fun append(job: Job, chunk: String) {
        if (jobs[job.id] !== job || chunk.isEmpty()) return
        // 先丢弃旧字符，避免单次追加临时分配超出尾部上限的缓冲区。
        val start = (chunk.length - tailChars).coerceAtLeast(0)
        val overflow = (job.output.length + chunk.length - start - tailChars).coerceAtLeast(0)
        if (overflow > 0) job.output.delete(0, overflow)
        job.output.append(chunk, start, chunk.length)
    }

    private fun snapshot(job: Job): Snapshot = Snapshot(
        id = job.id,
        label = job.label,
        command = job.command,
        state = job.completion?.state ?: State.RUNNING,
        exitCode = job.completion?.exitCode,
        startedAt = job.startedAt,
        endedAt = job.endedAt,
        tail = job.output.toString(),
        executionPlace = job.executionPlace,
        selectedTarget = job.startedJob?.selectedTarget,
        taskRunId = job.startedJob?.taskRunId,
        operationId = job.startedJob?.operationId,
    )

    /** 先淘汰最早完成的记录，给刚结束的短作业保留注册观察的机会。 */
    private fun evictIfNeeded() {
        val excess = jobs.size - maxRetained
        if (excess <= 0) return
        jobs.values.filter { it.completion != null }
            .sortedBy { it.endedAt }
            .take(excess)
            .forEach { jobs.remove(it.id) }
    }

    companion object {
        private const val TAG = "TerminalJobRegistry"
        internal val workspaceJobs by lazy { TerminalJobRegistry() }
    }
}

/**
 * 终端作业终态分类：只记录进程退出事实，不将退出码为 0 直接等同于业务任务成功。
 */
enum class TerminalJobOutcome {
    EXITED_OK,
    EXITED_NONZERO,
    STOPPED_BY_USER,
    RESULT_UNKNOWN_LOST;

    /** 仅表示进程以退出码 0 结束；业务结果是否达标仍需上层核验。 */
    val isProcessExitConfirmedZero: Boolean
        get() = this == EXITED_OK

    val requiresVerification: Boolean
        get() = this == RESULT_UNKNOWN_LOST
}

/**
 * 将注册表状态与退出码映射为显式终态分类；运行中返回 null。
 */
fun classifyTerminalJobOutcome(
    state: TerminalJobRegistry.State,
    exitCode: Int?,
): TerminalJobOutcome? = when (state) {
    TerminalJobRegistry.State.RUNNING -> null
    TerminalJobRegistry.State.FINISHED -> when (exitCode) {
        0 -> TerminalJobOutcome.EXITED_OK
        null -> TerminalJobOutcome.RESULT_UNKNOWN_LOST
        else -> TerminalJobOutcome.EXITED_NONZERO
    }
    TerminalJobRegistry.State.FAILED -> if (exitCode != null && exitCode != 0) {
        TerminalJobOutcome.EXITED_NONZERO
    } else {
        TerminalJobOutcome.RESULT_UNKNOWN_LOST
    }
    TerminalJobRegistry.State.KILLED -> TerminalJobOutcome.STOPPED_BY_USER
    TerminalJobRegistry.State.LOST -> TerminalJobOutcome.RESULT_UNKNOWN_LOST
}
