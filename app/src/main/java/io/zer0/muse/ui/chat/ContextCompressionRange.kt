package io.zer0.muse.ui.chat

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 压缩前后可见范围与恢复点（H45）。
 *
 * @param coveredCount 已并入摘要的原文条数（压缩前可见范围）
 * @param visibleAfterCount 压缩后模型仍逐条可见的原文条数
 * @param boundaryMessageId 界面锚点：分隔线所在的那条原文消息
 * @param strategy 产出方式：summary / local / truncate
 * @param rawHistoryPreserved 原文是否仍可在界面展开查看
 */
data class ContextCompressionRange(
    val coveredCount: Int,
    val visibleAfterCount: Int,
    val boundaryMessageId: String?,
    val strategy: String,
    val rawHistoryPreserved: Boolean = true,
) {
    /** 摘要由模型生成还是本地摘录降级（失败可恢复）。 */
    val degradedToLocalDigest: Boolean
        get() = strategy != "summary"
}

/** 根据检查点与当前会话原文条数计算压缩前后可见范围。 */
fun computeContextCompressionRange(
    coveredCount: Int,
    boundaryMessageId: String?,
    strategy: String,
    totalMessageCount: Int,
): ContextCompressionRange {
    val covered = coveredCount.coerceAtLeast(0)
    val visibleAfter = (totalMessageCount - covered).coerceAtLeast(0)
    return ContextCompressionRange(
        coveredCount = covered,
        visibleAfterCount = visibleAfter,
        boundaryMessageId = boundaryMessageId?.takeIf { it.isNotBlank() },
        strategy = strategy.ifBlank { "summary" },
    )
}

/** 当前会话的压缩范围显示状态，由聊天 ViewModel/压缩编排更新，分隔线读取。 */
object ContextCompressionDisplay {
    private val _range = MutableStateFlow<ContextCompressionRange?>(null)
    val range: StateFlow<ContextCompressionRange?> = _range.asStateFlow()

    fun update(range: ContextCompressionRange?) {
        _range.value = range
    }

    fun clear() {
        _range.value = null
    }
}
