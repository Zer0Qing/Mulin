package io.zer0.muse.diagnostics

import android.os.SystemClock
import kotlinx.serialization.Serializable

@Serializable
enum class WorkflowKind { STARTUP, MATERIAL, OCR, LIVE }

@Serializable
enum class WorkflowSource { ACTIVITY_CREATE, SHARE_TEXT, SHARE_FILES, SHARE_TEMPLATE, IMAGE, LIVE_START, LIVE_RECONNECT }

@Serializable
enum class WorkflowStage { FIRST_DRAW, READ, ARCHIVE, RECOGNITION, CONNECT, SESSION, FIRST_AUDIO, RELEASE_AUDIO }

@Serializable
enum class WorkflowCode {
    OK,
    PARTIAL,
    EMPTY,
    FAILED,
    CANCELLED,
    SAFE_MODE,
    ACCESS_DENIED,
    CAPACITY,
    CONNECTION_LOST,
    AUDIO_FAILED,
}

@Serializable
data class WorkflowTraceEntry(
    val run: Long,
    val kind: WorkflowKind,
    val source: WorkflowSource,
    val stage: WorkflowStage,
    val code: WorkflowCode,
    val elapsedMs: Long,
)

internal class WorkflowTraceRecorder(
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val capacity: Int = 192,
) {
    init {
        require(capacity > 0)
    }

    private var sequence = 0L
    private val entries = ArrayDeque<WorkflowTraceEntry>()

    @Synchronized
    fun start(kind: WorkflowKind, source: WorkflowSource, fromMillis: Long = clock()): Span =
        Span(this, ++sequence, kind, source, fromMillis)

    @Synchronized
    fun snapshot(): List<WorkflowTraceEntry> = entries.toList()

    private fun append(entry: WorkflowTraceEntry) = synchronized(this) {
        if (entries.size >= capacity) entries.removeFirst()
        entries.addLast(entry)
    }

    // 显式持有 owner 而非 inner class，避免增量编译时 Compose $stable 字段缺失。
    class Span internal constructor(
        private val owner: WorkflowTraceRecorder,
        private val run: Long,
        private val kind: WorkflowKind,
        private val source: WorkflowSource,
        private val startedAt: Long,
    ) {
        fun record(stage: WorkflowStage, code: WorkflowCode = WorkflowCode.OK, fromMillis: Long = startedAt) {
            owner.append(WorkflowTraceEntry(run, kind, source, stage, code, (owner.clock() - fromMillis).coerceAtLeast(0)))
        }
    }

    companion object {
        val shared = WorkflowTraceRecorder()
    }
}
