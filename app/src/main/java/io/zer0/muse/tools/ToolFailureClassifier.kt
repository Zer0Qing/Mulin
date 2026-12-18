package io.zer0.muse.tools

/**
 * 工具失败回执的结构化分类。
 *
 * 工具返回值没有统一结构，无法判断失败原因时保守归入 [FailureKind.UNKNOWN]。
 */
object ToolFailureClassifier {

    /** 失败类别。 */
    enum class FailureKind {
        /** 参数/路径/格式错误 —— 改参数后重试有意义。 */
        INVALID_ARGUMENT,

        /** 缺权限或通道未就绪 —— 重试无用，要用户去开。 */
        PERMISSION,

        /** 资源不存在（文件/记录/id）。 */
        NOT_FOUND,

        /** 网络或上游暂时不可用。 */
        TRANSIENT,

        /** 超时。 */
        TIMEOUT,

        /** 被取消或中断，非错误。 */
        CANCELLED,

        /** 命中安全/审批限制。 */
        BLOCKED,

        /** 无法归类的失败。 */
        UNKNOWN,
    }

    /** 一条失败回执的结构化结论。 */
    data class Verdict(
        val kind: FailureKind,
        val retryable: Boolean,
        /** 给模型的一句话建议，直接拼进回执。 */
        val hint: String,
    )

    /** Identifies terminal results previously stored with an orchestrator prefix. */
    internal fun syntheticTerminalKind(result: String): FailureKind? {
        val text = result.trimStart()
        return when {
            text.startsWith(TIMEOUT_MARKERS.first()) -> FailureKind.TIMEOUT
            text.startsWith(CANCELLED_MARKERS.first()) -> FailureKind.CANCELLED
            else -> null
        }
    }

    private val TIMEOUT_MARKERS = listOf("[超时]", "超时", "timed out", "timeout")
    private val CANCELLED_MARKERS = listOf("[中断]", "[取消]", "已取消", "cancelled", "canceled", "aborted")
    private val PERMISSION_MARKERS = listOf(
        "权限", "未授权", "permission denied", "unauthorized", "forbidden", "403",
        "shizuku", "root", "无障碍", "通知使用权", "使用情况访问",
    )
    private val NOT_FOUND_MARKERS = listOf(
        "不存在",
        "未找到",
        "找不到",
        "not found",
        "no such file",
        "404",
    )
    private val TRANSIENT_MARKERS = listOf(
        "网络", "连接失败", "连接超时", "timeout connecting", "connection", "503", "502", "429",
        "rate limit", "too many requests", "暂时", "稍后重试",
    )
    private val BLOCKED_MARKERS = listOf(
        "审批",
        "拒绝",
        "被拦截",
        "安全",
        "越权",
        "denied",
        "blocked",
        "approval",
    )
    private val INVALID_ARGUMENT_MARKERS = listOf(
        "缺少必填", "缺少参数", "参数", "格式", "不合法", "非法", "invalid", "must be", "required",
        "解析失败", "类型错误",
    )

    /**
     * 分类规则表。**顺序即优先级**：越靠前越先判定。
     *
     * 超时/取消必须排在权限之前 —— 取消消息里常夹带「授权」等词，
     * 先判权限会把它误报成「缺权限」。
     */
    private val RULES: List<Rule> = listOf(
        Rule(FailureKind.TIMEOUT, true, TIMEOUT_MARKERS, "超时。确认操作可安全重试后再试。"),
        Rule(FailureKind.CANCELLED, false, CANCELLED_MARKERS, "操作已取消，不是失败。不要重试，按用户当前意图继续。"),
        Rule(
            FailureKind.PERMISSION,
            false,
            PERMISSION_MARKERS,
            "缺权限/通道未就绪：重试无用。先调 tool_status 看缺什么，再把开通路径告诉用户。",
        ),
        Rule(FailureKind.BLOCKED, false, BLOCKED_MARKERS, "被安全策略或审批拦下：不要绕过，向用户说明被拦原因并等指示。"),
        Rule(
            FailureKind.NOT_FOUND,
            false,
            NOT_FOUND_MARKERS,
            "目标不存在：先确认路径/id 是否正确（必要时列目录或搜索），不要用同一个值重试。",
        ),
        Rule(FailureKind.TRANSIENT, true, TRANSIENT_MARKERS, "等待临时故障恢复后可重试。"),
        Rule(
            FailureKind.INVALID_ARGUMENT,
            true,
            INVALID_ARGUMENT_MARKERS,
            "按报错修正参数后可重试。缺少必要信息时向用户确认。",
        ),
    )

    /** 一条分类规则。 */
    private class Rule(
        val kind: FailureKind,
        val retryable: Boolean,
        val markers: List<String>,
        val hint: String,
    ) {
        fun matches(lower: String): Boolean = markers.any { lower.contains(it) }
    }

    private val UNKNOWN = Verdict(
        kind = FailureKind.UNKNOWN,
        retryable = false,
        hint = "无法判断原因：不要盲目重试。先看错误原文；确实需要继续时先向用户说明情况。",
    )

    /**
     * 分类一条失败结果。
     *
     * @param result 工具返回的原始文本（未注入引导语的版本）
     * @param timedOut 是否由执行器的超时逻辑判定（比文本更可靠）
     */
    fun classify(result: String, timedOut: Boolean = false): Verdict {
        val lower = result.trimStart().lowercase()
        if (timedOut || "mcp tool outcome unknown" in lower) {
            val kind = if (timedOut) FailureKind.TIMEOUT else FailureKind.UNKNOWN
            return Verdict(kind, retryable = false, hint = "工具结果待核实。确认外部操作状态后再决定是否重试。")
        }
        val rule = RULES.firstOrNull { it.matches(lower) }
        return rule?.let { Verdict(it.kind, it.retryable, it.hint) } ?: UNKNOWN
    }

    /**
     * 生成拼进失败回执的结构化行。
     *
     * 形如：`[失败分类] kind=permission retryable=false hint=...`
     * 用 key=value 而不是自然语言，方便模型直接读取，也便于日志检索。
     */
    fun receiptLine(verdict: Verdict): String =
        "[失败分类] kind=${verdict.kind.name.lowercase()} retryable=${verdict.retryable} hint=${verdict.hint}"
}

/**
 * 按“是否真的向前走了一步”判断工具轮是否在原地打转。
 *
 * 只看成功的调用：同一工具、同一参数再次拿到同一结果，说明这一轮没有产生新信息；
 * 参数变了（翻页、换游标）或结果变了（文件版本更新、轮询到新状态）都算有进展，
 * 因此正常分页与合法轮询不会被误停。失败重试由 [ToolRetryBudget] 单独负责。
 */
internal class ToolProgressTracker(
    private val stopThreshold: Int = DEFAULT_STOP_THRESHOLD,
) {
    /** 一次成功调用的可比较指纹：工具名 + 参数指纹 → 已经见过的结果指纹集合。 */
    private val seenResults = LinkedHashMap<String, MutableSet<String>>()
    private var stalledRounds = 0

    /** 记录一轮成功的调用；返回本轮是否仍无进展，以及是否已达停止阈值。 */
    fun recordRound(observations: List<Observation>): Verdict {
        if (observations.isEmpty()) {
            stalledRounds = 0
            return Verdict(stalledRounds, stop = false)
        }
        var progressed = false
        for (item in observations) {
            val callKey = item.toolName + "\u001f" + digest(item.arguments)
            val results = seenResults.getOrPut(callKey) {
                if (seenResults.size >= MAX_TRACKED_CALLS) seenResults.remove(seenResults.keys.first())
                LinkedHashSet()
            }
            if (results.add(digest(item.result))) progressed = true
        }
        stalledRounds = if (progressed) 0 else stalledRounds + 1
        return Verdict(stalledRounds, stop = stalledRounds >= stopThreshold)
    }

    data class Observation(val toolName: String, val arguments: String, val result: String)

    data class Verdict(val stalledRounds: Int, val stop: Boolean)

    private fun digest(text: String): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xff) }

    companion object {
        const val DEFAULT_STOP_THRESHOLD = 10
        private const val MAX_TRACKED_CALLS = 200
    }
}
