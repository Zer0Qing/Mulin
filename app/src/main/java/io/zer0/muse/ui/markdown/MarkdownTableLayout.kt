package io.zer0.muse.ui.markdown

import androidx.compose.ui.text.style.TextAlign

/**
 * Markdown 表格布局的纯计算部分(列宽分配、行分页),便于单测直接覆盖。
 *
 * 口径:
 *  - 列宽按内容测量(表头 + 首屏采样),每列夹在 [MIN_COLUMN_DP]..[MAX_COLUMN_DP];
 *  - 首选宽度之和不超过可用宽度时按比例铺满,超过时保留首选宽度并横向滚动;
 *  - 行分页: 流式与静态首屏同为 [STREAMING_ROWS] 行（结束瞬间不新增行、不跳高度），每次「显示更多」追加 [ROW_PAGE] 行。
 */
internal object MarkdownTableLayout {
    const val MIN_COLUMN_DP = 24f
    const val MAX_COLUMN_DP = 640f
    const val STREAMING_ROWS = 30
    const val STATIC_ROWS = STREAMING_ROWS
    const val ROW_PAGE = 100

    fun initialRows(streaming: Boolean): Int = if (streaming) STREAMING_ROWS else STATIC_ROWS

    fun visibleRows(total: Int, revealed: Int, streaming: Boolean): Int =
        minOf(total.toLong(), revealed.coerceAtLeast(0).toLong() + initialRows(streaming)).toInt()

    fun hiddenRows(total: Int, revealed: Int, streaming: Boolean): Int =
        total - visibleRows(total, revealed, streaming)

    /**
     * 把测量出的首选列宽换算为实际列宽。
     * 总和不超过 [available] 时按比例铺满;超过时原样返回(由调用方横向滚动)。
     */
    fun columnWidths(preferred: List<Float>, available: Float): List<Float> {
        if (preferred.isEmpty()) return emptyList()
        val total = preferred.sum()
        if (total <= 0f || available <= 0f) return preferred
        return if (total <= available) preferred.map { it * (available / total) } else preferred
    }

    /** 内容测量宽度夹取到列宽上下限。 */
    fun clampColumnWidth(width: Float): Float = width.coerceIn(MIN_COLUMN_DP, MAX_COLUMN_DP)
}

internal fun TableAlignment.toTextAlign(): TextAlign = when (this) {
    TableAlignment.CENTER -> TextAlign.Center
    TableAlignment.END -> TextAlign.End
    TableAlignment.START, TableAlignment.NONE -> TextAlign.Start
}
