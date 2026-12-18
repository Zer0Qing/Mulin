package io.zer0.muse.web

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 工具结果实际来自哪里：只拿到搜索摘要、真读过原网页正文、或读取失败后降级为搜索摘要。 */
enum class WebEvidenceSource {
    /** 只有搜索结果里的摘要片段，没有读过原网页。 */
    SEARCH_SNIPPET_ONLY,

    /** 已抓取并解析原网页正文。 */
    PAGE_BODY,

    /** 读取原网页失败或被拦截，结果只能降级为搜索摘要。 */
    READ_FAILED,
}

/** 一条搜索/网页结果的证据头：来源、观察时间、搜索服务与降级路径。 */
data class WebEvidence(
    val source: WebEvidenceSource,
    val url: String? = null,
    val observedAtMs: Long,
    val provider: String? = null,
    /** 降级前首选服务的结局（超时 / HTTP 状态 / 付费墙），没有降级时为 null。 */
    val degradedFrom: String? = null,
)

/** 读取到的正文能否当作「已读正文」使用。 */
sealed interface WebBodyReadability {
    data object Readable : WebBodyReadability
    data class Unusable(val reason: WebBodyUnusableReason, val detail: String? = null) : WebBodyReadability
}

enum class WebBodyUnusableReason {
    /** 正文几乎为空，等于没读到内容。 */
    EMPTY,
    /** 页面是付费墙/登录墙，未订阅用户看不到正文。 */
    PAYWALL,
}

/**
 * 网页正文的**快照合同**（对比清单 P2-01「网页冻结正文」）。
 *
 * 浏览器工具返回的是**某一刻**抓到的正文。没有时间戳时，模型会把它当成"当前页面"，
 * 于是在用户已经翻页、登录态失效、内容更新之后，仍然基于旧正文作答 ——
 * 这类错误很难被用户察觉，因为回答看起来完全合理。
 *
 * 所以每次返回正文都带一行头：来源地址 + 抓取时刻 + "这是快照"。
 */
object WebSnapshotContract {

    /** 抓取时刻的展示格式：只到秒，够用且不占宽度。 */
    private const val TIME_PATTERN = "yyyy-MM-dd HH:mm:ss"

    /**
     * @param url 抓取时的页面地址；为空时写"未知"，不猜
     * @param fetchedAtMillis 抓取时刻
     */
    fun header(url: String?, fetchedAtMillis: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val formatter = SimpleDateFormat(TIME_PATTERN, Locale.getDefault()).apply { timeZone = zone }
        val stamp = formatter.format(Date(fetchedAtMillis))
        val source = url?.takeIf { it.isNotBlank() } ?: "未知"
        return "--- 网页快照 | url=$source | 抓取于 $stamp | 这是当时的正文，页面可能已变化；需要最新内容请重新抓取 ---"
    }

    /** 头信息 + 正文。 */
    fun render(url: String?, fetchedAtMillis: Long, body: String, zone: TimeZone = TimeZone.getDefault()): String =
        header(url, fetchedAtMillis, zone) + "\n" + body

    /** 正文至少这么长才算读到内容；更短按「几乎为空」处理。 */
    private const val MIN_READABLE_CHARS = 40

    private val PAYWALL_MARKERS = listOf(
        "登录后查看", "登录后继续", "登录以查看", "登录后阅读",
        "订阅后查看", "订阅后阅读", "订阅以继续", "开通会员",
        "付费阅读", "购买后查看", "支付后查看",
        "subscribe to continue", "subscribe to read", "sign in to continue",
        "log in to continue", "already a subscriber", "paywall",
    )

    /**
     * 判断一段解析后的网页正文能不能当作「已读正文」交给模型。
     * 付费墙/登录墙页面即使 HTTP 200，也只能按读取失败降级，不能当正文引用。
     */
    fun classifyBody(text: String): WebBodyReadability {
        val compact = text.replace(Regex("\\s+"), " ").trim()
        if (compact.length < MIN_READABLE_CHARS) {
            return WebBodyReadability.Unusable(WebBodyUnusableReason.EMPTY, "正文仅 ${compact.length} 字符")
        }
        val matched = PAYWALL_MARKERS.firstOrNull { marker ->
            if (marker.any { it.code > 127 }) compact.contains(marker) else compact.contains(marker, ignoreCase = true)
        }
        if (matched != null) {
            return WebBodyReadability.Unusable(WebBodyUnusableReason.PAYWALL, "命中付费墙标记：$matched")
        }
        return WebBodyReadability.Readable
    }

    /**
     * 证据来源头：必带来源种类、观察时间；搜索或降级时带搜索服务与降级原因。
     * 三种来源（仅搜索摘要 / 已读正文 / 读取失败）文字不同，模型和用户都能分辨。
     */
    fun evidenceHeader(evidence: WebEvidence, zone: TimeZone = TimeZone.getDefault()): String {
        val formatter = SimpleDateFormat(TIME_PATTERN, Locale.getDefault()).apply { timeZone = zone }
        val stamp = formatter.format(Date(evidence.observedAtMs))
        val url = evidence.url?.takeIf { it.isNotBlank() } ?: "未知"
        val provider = evidence.provider?.takeIf { it.isNotBlank() } ?: "未知"
        val degraded = evidence.degradedFrom?.takeIf { it.isNotBlank() }
        return when (evidence.source) {
            WebEvidenceSource.SEARCH_SNIPPET_ONLY ->
                "--- 来源：仅搜索摘要（未读原网页） | url=$url | 搜索服务=$provider | 搜索于 $stamp ---"

            WebEvidenceSource.PAGE_BODY ->
                "--- 来源：已读网页正文 | url=$url | 抓取于 $stamp | 这是当时的正文，页面可能已变化 ---"

            WebEvidenceSource.READ_FAILED ->
                "--- 来源：读取失败（未取得原网页正文） | url=$url | 尝试于 $stamp | 原因=${degraded ?: "未知"} | " +
                    "以下为降级结果：仅搜索摘要（未读原网页），搜索服务=$provider ---"
        }
    }

    /** 证据头 + 正文。 */
    fun renderEvidence(evidence: WebEvidence, body: String, zone: TimeZone = TimeZone.getDefault()): String =
        evidenceHeader(evidence, zone) + "\n" + body

    /** 按供应商顺序拼出每次尝试的结局（超时/失败/有结果），保留顺序便于区分首选降级。 */
    fun providerChainSummary(attempts: List<WebSearchAttempt>): String? {
        if (attempts.isEmpty()) return null
        return attempts.joinToString(" → ") { attempt ->
            val outcome = if (attempt.status == WebSearchAttemptStatus.SUCCESS && attempt.resultCount > 0) {
                "有结果(${attempt.resultCount})"
            } else {
                attemptOutcomeLabel(attempt)
            }
            "${attempt.provider}：$outcome"
        }
    }

    /** 让「超时」与普通失败分开显示，首选服务超时才不会被当成「没搜索」。 */
    fun attemptOutcomeLabel(attempt: WebSearchAttempt): String {
        val message = attempt.message.orEmpty()
        val timedOut = Regex("(?i)timeout|timed out|超时").containsMatchIn(message)
        return when {
            attempt.status == WebSearchAttemptStatus.SUCCESS && attempt.resultCount > 0 -> "有结果(${attempt.resultCount})"
            attempt.status == WebSearchAttemptStatus.RATE_LIMITED -> "被限速"
            timedOut -> "超时"
            attempt.status == WebSearchAttemptStatus.EMPTY -> "返回空"
            attempt.status == WebSearchAttemptStatus.BLOCKED -> "被拦截"
            attempt.status == WebSearchAttemptStatus.SUCCESS -> "返回空"
            else -> "失败"
        }
    }
}
