package io.zer0.muse.ui.groupchat

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.tools.ToolResultJudge
import io.zer0.muse.transformer.InternalMarkupSanitizer
import io.zer0.muse.ui.common.chat.ReplyOperation
import io.zer0.muse.ui.common.chat.ReplyOperationStatus
import io.zer0.muse.ui.common.chat.ReplyProcess
import io.zer0.muse.ui.common.chat.ReplyProcessEntry
import io.zer0.muse.ui.common.chat.ReplyReasoningSegment
import io.zer0.muse.ui.common.chat.deduplicateReplyOperations
import io.zer0.muse.ui.common.chat.returnedSuccessfully
import io.zer0.muse.ui.common.chat.visibleReplyOperationKind
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject

@Serializable
data class GroupReasoningSlice(
    val end: Int,
    val afterOperations: Int,
    val durationMs: Long?,
)

@Serializable
data class GroupReplyProcessData(
    val operations: List<ReplyOperation> = emptyList(),
    val reasoningSlices: List<GroupReasoningSlice> = emptyList(),
    val toolSpanMs: Long? = null,
    val roundDurationMs: Long? = null,
) {
    internal val hasEvidence: Boolean get() = operations.isNotEmpty() || reasoningSlices.isNotEmpty()
}

data class GroupLiveProcess(
    val replyId: String,
    val speakerId: String,
    val epochStartedAt: Long,
    val elapsedOriginMs: Long,
    val data: GroupReplyProcessData,
)

internal class GroupReplyProcessTracker(private val now: () -> Long) {
    private val elapsedOriginMs = now()
    private val operations = linkedMapOf<String, ReplyOperation>()
    private val reasoningSlices = mutableListOf<GroupReasoningSlice>()
    private var firstToolAt: Long? = null
    private var lastToolAt: Long? = null
    private var lastReasoningDurationMs = 0L

    fun finishReasoning(end: Int, cumulativeDurationMs: Long?) {
        if (end <= (reasoningSlices.lastOrNull()?.end ?: 0)) return
        val duration = cumulativeDurationMs?.minus(lastReasoningDurationMs)?.takeIf { it >= 0 }
        if (cumulativeDurationMs != null) lastReasoningDurationMs = cumulativeDurationMs
        reasoningSlices += GroupReasoningSlice(end, operations.size, duration)
    }

    fun live(replyId: String, speakerId: String, epochStartedAt: Long): GroupLiveProcess =
        GroupLiveProcess(replyId, speakerId, epochStartedAt, elapsedOriginMs, snapshot(completed = false))

    fun snapshot(completed: Boolean): GroupReplyProcessData {
        val toolStart = firstToolAt
        val toolEnd = lastToolAt
        return GroupReplyProcessData(
            operations = operations.values.toList(),
            reasoningSlices = reasoningSlices.toList(),
            toolSpanMs = if (toolStart != null && toolEnd != null && operations.values.none { it.status.isOpen }) {
                (toolEnd - toolStart).takeIf { it >= 0 }
            } else {
                null
            },
            roundDurationMs = if (completed) (now() - elapsedOriginMs).takeIf { it >= 0 } else null,
        )
    }

    suspend fun execute(callId: String, toolName: String, onUpdate: () -> Unit, call: suspend () -> String): String {
        val kind = visibleReplyOperationKind(toolName) ?: return call()
        val start = now()
        if (firstToolAt == null) firstToolAt = start
        val attempts = (operations[callId]?.attempts ?: 0) + 1
        operations[callId] = ReplyOperation(callId, kind, ReplyOperationStatus.RUNNING, attempts = attempts)
        onUpdate()

        fun finish(status: ReplyOperationStatus) {
            val end = now()
            lastToolAt = end
            operations[callId] = ReplyOperation(callId, kind, status, (end - start).takeIf { it >= 0 }, attempts)
            onUpdate()
        }
        return try {
            val output = call()
            val status = when {
                output.isBlank() || output.startsWith(ToolResultJudge.UNKNOWN_OUTCOME_PREFIX) -> ReplyOperationStatus.UNKNOWN
                output == ToolResultJudge.UNAVAILABLE_OUTPUT || output == ToolResultJudge.MISSING_CONTEXT_OUTPUT || !ToolResultJudge.isSuccess(output) -> ReplyOperationStatus.FAILED
                else -> kind.returnedSuccessfully()
            }
            finish(status)
            output
        } catch (cancelled: CancellationException) {
            finish(ReplyOperationStatus.CANCELLED)
            throw cancelled
        } catch (failure: Exception) {
            finish(ReplyOperationStatus.FAILED)
            throw failure
        }
    }
}

internal data class GroupReplyProcessMetadata(
    val receipt: String?,
    val process: GroupReplyProcessData?,
) {
    companion object {
        private const val PROCESS_KEY = "replyProcess"

        fun encode(receipt: String?, process: GroupReplyProcessData): String? {
            if (!process.hasEvidence) return receipt
            val root = receipt?.let { AppJson.parseToJsonElement(it) as? JsonObject }?.toMutableMap() ?: mutableMapOf()
            root[PROCESS_KEY] = AppJson.encodeToJsonElement(GroupReplyProcessData.serializer(), process)
            return JsonObject(root).toString()
        }

        fun decode(raw: String?): GroupReplyProcessMetadata {
            if (raw == null) return GroupReplyProcessMetadata(null, null)
            return try {
                val root = AppJson.parseToJsonElement(raw) as? JsonObject ?: return GroupReplyProcessMetadata(raw, null)
                val process = root[PROCESS_KEY] ?: return GroupReplyProcessMetadata(raw, null)
                val metadata = (root - PROCESS_KEY).takeIf { it.isNotEmpty() }?.let { JsonObject(it).toString() }
                val decoded = try {
                    AppJson.decodeFromJsonElement(GroupReplyProcessData.serializer(), process)
                } catch (error: SerializationException) {
                    Logger.w("GroupReplyProcess", "Could not read group process metadata", error)
                    null
                }
                GroupReplyProcessMetadata(metadata, decoded)
            } catch (error: SerializationException) {
                Logger.w("GroupReplyProcess", "Could not read group reply metadata", error)
                GroupReplyProcessMetadata(null, null)
            }
        }
    }
}

internal fun groupReplyProcess(
    data: GroupReplyProcessData?,
    reasoning: String?,
    showOperations: Boolean,
    reasoningDurationMs: Long?,
    thinking: Boolean = false,
    live: GroupLiveProcess? = null,
): ReplyProcess {
    val operations = if (showOperations) {
        deduplicateReplyOperations(data?.operations.orEmpty()).map {
            if (live == null && it.status.isOpen) it.copy(status = ReplyOperationStatus.UNKNOWN) else it
        }
    } else {
        emptyList()
    }
    val text = reasoning.orEmpty()
    val entries = mutableListOf<ReplyProcessEntry>()
    var start = 0
    var nextOperation = 0
    for (slice in data?.reasoningSlices.orEmpty()) {
        if (slice.end !in (start + 1)..text.length) continue
        while (nextOperation < slice.afterOperations.coerceAtMost(operations.size)) {
            entries += ReplyProcessEntry.Operation(operations[nextOperation++])
        }
        val segment = InternalMarkupSanitizer.stripForDisplay(text.substring(start, slice.end)).trim()
        if (segment.isNotBlank()) {
            entries += ReplyProcessEntry.Reasoning(ReplyReasoningSegment(start.toString(), segment, slice.durationMs))
        }
        start = slice.end
    }
    operations.drop(nextOperation).forEach { entries += ReplyProcessEntry.Operation(it) }
    val latest = InternalMarkupSanitizer.stripForDisplay(text.substring(start)).trim()
    if (latest.isNotBlank()) {
        val knownPreviousMs = data?.reasoningSlices.orEmpty().mapNotNull { it.durationMs }.sum()
        val latestMs = reasoningDurationMs?.minus(knownPreviousMs)?.takeIf { it >= 0 }
        entries += ReplyProcessEntry.Reasoning(ReplyReasoningSegment(start.toString(), latest, latestMs, thinking))
    }
    return ReplyProcess(
        entries = entries,
        toolSpanMs = data?.toolSpanMs.takeIf { operations.isNotEmpty() },
        roundDurationMs = data?.roundDurationMs,
        roundElapsedOriginMs = live?.elapsedOriginMs,
        roundActive = live != null || thinking,
    )
}
