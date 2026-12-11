package io.zer0.muse.tools

/** Budgets and execution counters for one turn. The caller serializes access in parallel rounds. */
class ToolExecutionPolicy(
    private val limits: ToolExecutionLimits = ToolExecutionLimits(),
) {
    enum class StopReason {
        MAX_TOTAL_CALLS,
        MAX_TOTAL_OUTPUT_CHARS,
        TIME_BUDGET_EXHAUSTED,
    }

    data class Decision(val reason: StopReason? = null, val detail: String = "") {
        val allowed: Boolean get() = reason == null
    }

    val startedAtMs = System.currentTimeMillis()

    var executedCalls: Int = 0
        private set

    var totalOutputChars: Long = 0
        private set

    var emittedToolCallCount: Int = 0
        private set

    var streamedCharCount: Int = 0
        private set

    fun recordEmittedToolCalls(count: Int) {
        emittedToolCallCount += count
    }

    fun recordStreamedChars(count: Int) {
        streamedCharCount += count
    }

    fun recordOutputChars(chars: Int) {
        if (chars > 0) {
            totalOutputChars += minOf(chars.toLong(), Long.MAX_VALUE - totalOutputChars)
        }
    }

    /** Count the call before dispatch so parallel calls cannot all use the same remaining slot. */
    fun tryStartCall(): Decision = checkRoundBudget().also { decision ->
        if (decision.allowed) executedCalls++
    }

    fun checkRoundBudget(nowMs: Long = System.currentTimeMillis()): Decision {
        val elapsedMs = nowMs - startedAtMs
        val budgetMs = limits.totalBudgetMs
        return when {
            executedCalls >= limits.maxTotalCalls -> Decision(
                StopReason.MAX_TOTAL_CALLS,
                "totalCalls=$executedCalls max=${limits.maxTotalCalls}",
            )
            totalOutputChars >= limits.maxTotalOutputChars -> Decision(
                StopReason.MAX_TOTAL_OUTPUT_CHARS,
                "totalOutputChars=$totalOutputChars max=${limits.maxTotalOutputChars}",
            )
            budgetMs != null && elapsedMs > budgetMs -> Decision(
                StopReason.TIME_BUDGET_EXHAUSTED,
                "elapsedMs=$elapsedMs budget=$budgetMs",
            )
            else -> Decision()
        }
    }

    /** Large results are normally file-backed before applying an explicitly configured limit. */
    fun clampOutput(output: String): Pair<String, Boolean> {
        if (output.length <= limits.maxOutputChars) return output to false
        val head = output.take(limits.maxOutputChars)
        return head + "\n\n[输出已截断: 原始 ${output.length} 字符, 上限 ${limits.maxOutputChars}]" to true
    }
}

data class ToolExecutionLimits(
    /** Counts calls dispatched in this turn, including calls that fail. */
    val maxTotalCalls: Int = 300,
    val totalBudgetMs: Long? = null,
    val maxOutputChars: Int = Int.MAX_VALUE,
    val maxTotalOutputChars: Long = Long.MAX_VALUE,
)
