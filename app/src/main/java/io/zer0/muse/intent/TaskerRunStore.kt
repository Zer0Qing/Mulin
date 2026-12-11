package io.zer0.muse.intent

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.AtomicFileStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import java.io.File
import java.util.UUID

@Serializable
internal enum class TaskerRunState {
    QUEUED, DISPATCHED, COMPLETED, MODEL_FAILED, TIMED_OUT, SAVE_FAILED, REVOKED, RESTORE_CHANGED, OUTCOME_UNKNOWN;

    val pending: Boolean get() = this == QUEUED || this == DISPATCHED
}

@Serializable
internal enum class TaskerNotice { NOT_ATTEMPTED, POLICY_SUPPRESSED, SYSTEM_BLOCKED, POSTED, FAILED, UNKNOWN }

@Serializable
internal data class TaskerRun(
    val id: String,
    val requestKey: String?,
    val promptDigest: String,
    val prompt: String?,
    val authorization: String,
    val acceptedAt: Long,
    val state: TaskerRunState = TaskerRunState.QUEUED,
    val dispatchedAt: Long? = null,
    val finishedAt: Long? = null,
    val sessionId: String? = null,
    val notice: TaskerNotice = TaskerNotice.NOT_ATTEMPTED,
) {
    val sourceKey: String get() = SOURCE_KEY
    fun messageId(role: String): String =
        UUID.nameUUIDFromBytes("$sourceKey:$id:$role".encodeToByteArray()).toString()

    companion object {
        const val SOURCE_KEY = "tasker"
    }
}

internal data class TaskerIntake(val status: String, val run: TaskerRun? = null)

internal class TaskerRunStore(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    @Serializable
    private data class Ledger(val sessionId: String? = null, val runs: List<TaskerRun> = emptyList())

    fun accept(
        id: String,
        requestId: String?,
        prompt: String,
        authorization: String?,
        generation: Long,
        elapsed: Long,
    ): TaskerIntake = synchronized(lock) {
        if (restoreChanged(generation)) return@synchronized TaskerIntake("restore_in_progress")
        if (authorization == null) return@synchronized TaskerIntake("rejected_disabled")
        val decision = TaskerTriggerGuard.evaluate(true, prompt.length, nowMs = elapsed, lastAcceptedAtMs = null)
        if (decision != TaskerTriggerGuard.Decision.ACCEPTED) return@synchronized TaskerIntake(decision.name.lowercase())
        val ledger = load()
        val digest = Hashing.sha256Hex(prompt)
        val requestKey = requestId?.let { "${TaskerRun.SOURCE_KEY}:$it" }
        val duplicate = ledger.runs.firstOrNull { requestKey != null && it.requestKey == requestKey }
        if (duplicate != null) {
            return@synchronized if (duplicate.promptDigest == digest) TaskerIntake("duplicate", duplicate)
            else TaskerIntake("request_id_conflict")
        }
        if (ledger.runs.count { it.state.pending } >= MAX_PENDING) return@synchronized TaskerIntake("queue_full")
        val claim = TaskerTriggerGuard.claimFromProcess(true, prompt.length, elapsed)
        if (claim != TaskerTriggerGuard.Decision.ACCEPTED) return@synchronized TaskerIntake(claim.name.lowercase())
        val run = TaskerRun(id, requestKey, digest, prompt, authorization, now())
        val history = ledger.runs.filterNot { it.state.pending }.sortedBy { it.finishedAt }.takeLast(MAX_HISTORY)
        val retained = ledger.runs.filter { it.state.pending } + history
        save(ledger.copy(runs = retained + run))
        TaskerIntake("accepted", run)
    }

    fun receipt(id: String): TaskerRun? = synchronized(lock) { load().runs.firstOrNull { it.id == id } }

    fun pending(): List<TaskerRun> = synchronized(lock) { load().runs.filter { it.state.pending } }

    fun sessionId(): String = synchronized(lock) {
        val ledger = load()
        ledger.sessionId ?: newSession(ledger)
    }

    fun replaceSession(expected: String): String = synchronized(lock) {
        val ledger = load()
        val current = requireNotNull(ledger.sessionId)
        if (current == expected) newSession(ledger) else current
    }

    fun dispatch(id: String, sessionId: String, generation: Long): Boolean = synchronized(lock) {
        if (restoreChanged(generation)) return@synchronized false
        change(id, TaskerRunState.QUEUED) {
            it.copy(sessionId = sessionId, state = TaskerRunState.DISPATCHED, dispatchedAt = now(), prompt = null)
        }
    }

    fun finish(
        id: String,
        from: TaskerRunState,
        to: TaskerRunState,
        notice: TaskerNotice = TaskerNotice.NOT_ATTEMPTED,
    ): Boolean = synchronized(lock) {
        change(id, from) { it.copy(state = to, finishedAt = now(), notice = notice, prompt = null) }
    }

    fun invalidateForRestore() = synchronized(lock) {
        val ledger = load()
        if (ledger.runs.none { it.state.pending }) return@synchronized
        val timestamp = now()
        save(
            ledger.copy(runs = ledger.runs.map { run ->
                if (run.state.pending) run.copy(state = TaskerRunState.RESTORE_CHANGED, finishedAt = timestamp, prompt = null)
                else run
            }),
        )
    }

    private fun change(id: String, from: TaskerRunState, update: (TaskerRun) -> TaskerRun): Boolean {
        val ledger = load()
        val index = ledger.runs.indexOfFirst { it.id == id && it.state == from }
        if (index < 0) return false
        val runs = ledger.runs.toMutableList()
        runs[index] = update(runs[index])
        save(ledger.copy(runs = runs))
        return true
    }

    private fun newSession(ledger: Ledger): String =
        UUID.randomUUID().toString().also { save(ledger.copy(sessionId = it)) }

    private fun load(): Ledger = if (file.exists()) AppJson.decodeFromString<Ledger>(file.readText()) else Ledger()

    private fun save(ledger: Ledger) = AtomicFileStore.writeText(file, AppJson.encodeToString(ledger))

    companion object {
        private const val MAX_PENDING = 16
        private const val MAX_HISTORY = 256
        private val lock = Any()

        fun forContext(context: Context) = TaskerRunStore(File(context.noBackupFilesDir, "tasker_runs.json"))

        fun invalidateForRestore(context: Context) {
            runCatching { forContext(context).invalidateForRestore() }
                .onFailure { Logger.w("TaskerRunStore", "备份恢复未能更新 Tasker 回执", it) }
        }

        fun restoreChanged(generation: Long): Boolean =
            ProcessWriteGate.restoring || ProcessWriteGate.generation != generation
    }
}
