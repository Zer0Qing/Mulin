package io.zer0.muse.ui.common.chat

/**
 * 过程时间线上的一个独立单元：思考块、单步操作或连续同类操作组。
 *
 * 归组只影响展示层级，不改变条目在原始 [ReplyProcess.entries] 中的先后顺序。
 */
internal sealed interface ReplyTimelineBlock {
    val key: String

    data class ReasoningBlock(val segment: ReplyReasoningSegment) : ReplyTimelineBlock {
        override val key: String get() = "reasoning:${segment.id}"
    }

    data class OperationRow(val operation: ReplyOperation) : ReplyTimelineBlock {
        override val key: String get() = "operation:${operation.id}"
    }

    data class OperationGroup(
        val kind: ReplyOperationKind,
        val operations: List<ReplyOperation>,
    ) : ReplyTimelineBlock {
        override val key: String get() = "group:${kind.name}:${operations.first().id}"
    }
}

/** 只有已成功的常规只读类操作才会并入连续同类工具组；失败、等待与进行中步骤始终独立露出。 */
internal val ReplyOperation.groupable: Boolean
    get() = status == ReplyOperationStatus.SUCCEEDED && kind in GROUPABLE_OPERATION_KINDS

private val GROUPABLE_OPERATION_KINDS = setOf(
    ReplyOperationKind.READ,
    ReplyOperationKind.SEARCH,
    ReplyOperationKind.WEB,
)

/**
 * 把有序过程条目折叠成时间线块。
 *
 * 连续 ≥2 次同类且成功的只读类操作合并为一个 [ReplyTimelineBlock.OperationGroup]；
 * 单次操作、异常/待关注/进行中操作与思考块各自独立成块，并保持原有先后顺序。
 */
internal fun groupReplyProcessEntries(entries: List<ReplyProcessEntry>): List<ReplyTimelineBlock> {
    val blocks = mutableListOf<ReplyTimelineBlock>()
    var pendingKind: ReplyOperationKind? = null
    val pendingOperations = mutableListOf<ReplyOperation>()

    fun flushPending() {
        val kind = pendingKind
        if (kind == null || pendingOperations.isEmpty()) return
        if (pendingOperations.size >= 2) {
            blocks += ReplyTimelineBlock.OperationGroup(kind, pendingOperations.toList())
        } else {
            pendingOperations.forEach { blocks += ReplyTimelineBlock.OperationRow(it) }
        }
        pendingOperations.clear()
        pendingKind = null
    }

    entries.forEach { entry ->
        when (entry) {
            is ReplyProcessEntry.Reasoning -> {
                flushPending()
                blocks += ReplyTimelineBlock.ReasoningBlock(entry.segment)
            }

            is ReplyProcessEntry.Operation -> {
                val operation = entry.operation
                if (operation.groupable) {
                    if (pendingKind == operation.kind) {
                        pendingOperations += operation
                    } else {
                        flushPending()
                        pendingKind = operation.kind
                        pendingOperations += operation
                    }
                } else {
                    flushPending()
                    blocks += ReplyTimelineBlock.OperationRow(operation)
                }
            }
        }
    }
    flushPending()
    return blocks
}

/** 连续工具组的总耗时：组内每一步都有耗时时才给出总和。 */
internal fun operationGroupDurationMs(operations: List<ReplyOperation>): Long? {
    if (operations.isEmpty()) return null
    var total = 0L
    for (operation in operations) {
        val duration = operation.durationMs ?: return null
        total += duration
    }
    return total
}

/** 当前进行中步骤在操作序列里的序号（从 1 开始）。 */
internal fun activeOperationStepIndex(operations: List<ReplyOperation>, operation: ReplyOperation): Int {
    val index = operations.indexOfFirst { it.id == operation.id }
    return if (index >= 0) index + 1 else operations.size.coerceAtLeast(1)
}

internal val ReplyOperationStatus.countsAsFailed: Boolean
    get() = this == ReplyOperationStatus.FAILED ||
        this == ReplyOperationStatus.TIMED_OUT ||
        this == ReplyOperationStatus.BLOCKED

internal data class ReplyProcessSummary(
    val thinkingCount: Int,
    val operationCount: Int,
    val failedCount: Int,
    val thinkingDurationMs: Long?,
    /** 无已知耗时时为 null，摘要不展示「耗时未知」占位。 */
    val durationMs: Long?,
)

/**
 * 汇总一轮过程的计数与耗时。
 *
 * [roundElapsedMs] 由调用方按实时计时给出；未知时仅回退到已记录的本轮耗时或思考总耗时，
 * 仍然未知则保持 null，而不是输出占位文案。
 */
internal fun summarizeReplyProcess(
    process: ReplyProcess,
    extraCount: Int = 0,
    roundElapsedMs: Long? = null,
): ReplyProcessSummary {
    val segments = process.entries.mapNotNull { (it as? ReplyProcessEntry.Reasoning)?.segment }
    val operations = process.operations
    val thinkingDurationMs = if (segments.isNotEmpty() && segments.all { it.durationMs != null }) {
        segments.sumOf { it.durationMs ?: 0L }
    } else {
        null
    }
    val recordedRoundMs = process.roundDurationMs?.takeIf { it >= 0 && !process.roundActive }
    val elapsed = roundElapsedMs?.takeIf { it >= 0 } ?: recordedRoundMs
    return ReplyProcessSummary(
        thinkingCount = segments.size,
        operationCount = operations.count { it.countable } + extraCount,
        failedCount = operations.count { it.status.countsAsFailed },
        thinkingDurationMs = thinkingDurationMs,
        durationMs = elapsed ?: thinkingDurationMs,
    )
}
