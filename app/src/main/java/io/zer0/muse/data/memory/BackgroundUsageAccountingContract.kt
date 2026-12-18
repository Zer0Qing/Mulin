package io.zer0.muse.data.memory

import kotlinx.serialization.Serializable
import io.zer0.muse.data.stats.UsageRecordEntity
import io.zer0.muse.data.stats.UsageSource
import io.zer0.muse.data.routing.UtilityModelHealth

/** 模型调用归类，用于区分前台对话与各类后台整理开销。 */
@Serializable
enum class BackgroundWorkType {
    CHAT,
    SUMMARY,
    BACKFILL,
    REVIEW,
    PROACTIVE,
    VOICE,
}

/** 单次请求的用量可信度分级。 */
@Serializable
enum class TokenUsageStatus {
    REPORTED,
    ESTIMATED,
    PROVIDER_OMITTED,
}

/** 唯一标识同一次请求中的某一次尝试，用于重试归因与防重计。 */
@Serializable
data class UsageAttemptKey(
    val requestId: String,
    val attemptIndex: Int = 1,
) {
    init {
        require(requestId.isNotBlank()) { "requestId must not be blank" }
        require(attemptIndex >= 1) { "attemptIndex must be >= 1" }
    }
}

/** 单次调用的路由归属（助手、供应商、实际模型与回退来源模型）。 */
@Serializable
data class UsageRouteAttribution(
    val assistantId: String,
    val providerId: String,
    val modelId: String,
    val fallbackFromModelId: String? = null,
) {
    init {
        require(assistantId.isNotBlank()) { "assistantId must not be blank" }
        require(providerId.isNotBlank()) { "providerId must not be blank" }
        require(modelId.isNotBlank()) { "modelId must not be blank" }
    }
}

/**
 * 单次调用的 Token 计量结果。
 *
 * 强制约束：当 `status == TokenUsageStatus.PROVIDER_OMITTED` 时，`inputTokens` 与 `outputTokens`
 * 必须为 `null`，严禁在统计层虚构用量数字。
 */
@Serializable
data class TokenUsageMeasurement(
    val status: TokenUsageStatus,
    val inputTokens: Long? = null,
    val outputTokens: Long? = null,
) {
    init {
        when (status) {
            TokenUsageStatus.PROVIDER_OMITTED -> {
                require(inputTokens == null && outputTokens == null) {
                    "Tokens must be null when usageStatus is PROVIDER_OMITTED"
                }
            }

            TokenUsageStatus.REPORTED,
            TokenUsageStatus.ESTIMATED,
            -> {
                if (inputTokens != null) require(inputTokens >= 0L) { "inputTokens must be non-negative" }
                if (outputTokens != null) require(outputTokens >= 0L) { "outputTokens must be non-negative" }
            }
        }
    }

    /** 仅返回已确认或估算的已知 Token 总量；对 `PROVIDER_OMITTED` 恒返回 0 且不参与虚构。 */
    fun knownTotalTokens(): Long = when (status) {
        TokenUsageStatus.PROVIDER_OMITTED -> 0L
        TokenUsageStatus.REPORTED,
        TokenUsageStatus.ESTIMATED,
        -> (inputTokens ?: 0L) + (outputTokens ?: 0L)
    }

    companion object {
        /** 构造安全计量对象：遇到 `PROVIDER_OMITTED` 时主动清空输入/输出 Token。 */
        fun normalized(
            status: TokenUsageStatus,
            inputTokens: Long? = null,
            outputTokens: Long? = null,
        ): TokenUsageMeasurement = when (status) {
            TokenUsageStatus.PROVIDER_OMITTED -> TokenUsageMeasurement(status = TokenUsageStatus.PROVIDER_OMITTED)
            TokenUsageStatus.REPORTED,
            TokenUsageStatus.ESTIMATED,
            -> TokenUsageMeasurement(
                status = status,
                inputTokens = inputTokens?.coerceAtLeast(0L),
                outputTokens = outputTokens?.coerceAtLeast(0L),
            )
        }
    }
}

/**
 * 单次模型调用的用量账本记录。
 */
@Serializable
data class BackgroundUsageRecord(
    val attempt: UsageAttemptKey,
    val workType: BackgroundWorkType,
    val route: UsageRouteAttribution,
    val triggerReason: String,
    val usage: TokenUsageMeasurement,
    val recordedAtMs: Long,
    val succeeded: Boolean = true,
) {
    init {
        require(recordedAtMs >= 0L) { "recordedAtMs must be non-negative" }
    }

    val requestId: String get() = attempt.requestId
    val attemptIndex: Int get() = attempt.attemptIndex
    val assistantId: String get() = route.assistantId
    val providerId: String get() = route.providerId
    val modelId: String get() = route.modelId
    val fallbackFromModelId: String? get() = route.fallbackFromModelId
    val usageStatus: TokenUsageStatus get() = usage.status
    val inputTokens: Long? get() = usage.inputTokens
    val outputTokens: Long? get() = usage.outputTokens

    fun attemptKey(): UsageAttemptKey = attempt

    fun knownTotalTokens(): Long = usage.knownTotalTokens()
}

/**
 * 构造安全的账本记录：自动清空 `PROVIDER_OMITTED` 误传的 Token 值，并忽略与当前模型相同的自回退标记。
 */
fun recordBackgroundUsage(
    attempt: UsageAttemptKey,
    workType: BackgroundWorkType,
    route: UsageRouteAttribution,
    triggerReason: String,
    usage: TokenUsageMeasurement,
    recordedAtMs: Long,
    succeeded: Boolean = true,
): BackgroundUsageRecord = BackgroundUsageRecord(
    attempt = attempt,
    workType = workType,
    route = route.copy(
        fallbackFromModelId = route.fallbackFromModelId?.takeIf { it.isNotBlank() && it != route.modelId },
    ),
    triggerReason = triggerReason,
    usage = TokenUsageMeasurement.normalized(
        status = usage.status,
        inputTokens = usage.inputTokens,
        outputTokens = usage.outputTokens,
    ),
    recordedAtMs = recordedAtMs,
    succeeded = succeeded,
)

/**
 * 按 `(requestId, attemptIndex)` 去重重试记录，防止回调重放或恢复重播导致同一尝试重复计费。
 *
 * 若同一 `(requestId, attemptIndex)` 出现多条上报，优先保留精度更高的记录
 * （`REPORTED` > `ESTIMATED` > `PROVIDER_OMITTED`），绝不将重复上报累加。
 */
fun deduplicateUsageRecords(records: List<BackgroundUsageRecord>): List<BackgroundUsageRecord> {
    val byAttempt = LinkedHashMap<UsageAttemptKey, BackgroundUsageRecord>()
    records.forEach { incoming ->
        val key = incoming.attemptKey()
        val existing = byAttempt[key]
        if (existing == null || usageFidelityRank(incoming.usageStatus) > usageFidelityRank(existing.usageStatus)) {
            byAttempt[key] = incoming
        }
    }
    return byAttempt.values.toList()
}

private fun usageFidelityRank(status: TokenUsageStatus): Int = when (status) {
    TokenUsageStatus.PROVIDER_OMITTED -> 0
    TokenUsageStatus.ESTIMATED -> 1
    TokenUsageStatus.REPORTED -> 2
}

/** 某一可信度级别（已上报或估算）的计数与 Token 合计。 */
@Serializable
data class TokenTotals(
    val count: Int = 0,
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
) {
    val totalTokens: Long
        get() = inputTokens + outputTokens
}

/** 单维度（按工作类型、助手或模型）的汇总统计，严格分离已上报、估算与未提供。 */
@Serializable
data class UsageBucketTotals(
    val distinctRequestCount: Int = 0,
    val totalAttemptCount: Int = 0,
    val retryAttemptCount: Int = 0,
    val fallbackCount: Int = 0,
    val reported: TokenTotals = TokenTotals(),
    val estimated: TokenTotals = TokenTotals(),
    val providerOmittedCount: Int = 0,
) {
    val reportedCount: Int get() = reported.count
    val reportedInputTokens: Long get() = reported.inputTokens
    val reportedOutputTokens: Long get() = reported.outputTokens
    val estimatedCount: Int get() = estimated.count
    val estimatedInputTokens: Long get() = estimated.inputTokens
    val estimatedOutputTokens: Long get() = estimated.outputTokens
    val knownTotalTokens: Long get() = reported.totalTokens + estimated.totalTokens
}

/** 汇总后的用量账本视图，支持按助手、模型与工作类型筛选。 */
@Serializable
data class BackgroundUsageSummary(
    val totals: UsageBucketTotals,
    val byWorkType: Map<BackgroundWorkType, UsageBucketTotals>,
    val byAssistant: Map<String, UsageBucketTotals>,
    val byModel: Map<String, UsageBucketTotals>,
)

/**
 * 汇总用量记录：先按 `(requestId, attemptIndex)` 去重，再分别统计已上报、估算与未提供计数。
 */
fun summarizeBackgroundUsage(
    records: List<BackgroundUsageRecord>,
    assistantIdFilter: String? = null,
    modelIdFilter: String? = null,
    workTypeFilter: Set<BackgroundWorkType>? = null,
): BackgroundUsageSummary {
    val deduplicated = deduplicateUsageRecords(records).filter { record ->
        val assistantOk = assistantIdFilter == null || record.assistantId == assistantIdFilter
        val modelOk = modelIdFilter == null || record.modelId == modelIdFilter
        val workTypeOk = workTypeFilter == null || record.workType in workTypeFilter
        assistantOk && modelOk && workTypeOk
    }

    return BackgroundUsageSummary(
        totals = aggregateBucket(deduplicated),
        byWorkType = deduplicated.groupBy { it.workType }.mapValues { (_, items) -> aggregateBucket(items) },
        byAssistant = deduplicated.groupBy { it.assistantId }.mapValues { (_, items) -> aggregateBucket(items) },
        byModel = deduplicated.groupBy { it.modelId }.mapValues { (_, items) -> aggregateBucket(items) },
    )
}

private fun aggregateBucket(records: List<BackgroundUsageRecord>): UsageBucketTotals {
    if (records.isEmpty()) return UsageBucketTotals()

    var reportedCount = 0
    var reportedIn = 0L
    var reportedOut = 0L
    var estimatedCount = 0
    var estimatedIn = 0L
    var estimatedOut = 0L
    var omittedCount = 0
    var fallbackCount = 0
    var retryAttempts = 0
    val distinctRequests = HashSet<String>()

    records.forEach { record ->
        distinctRequests += record.requestId
        if (record.attemptIndex > 1) retryAttempts += 1
        if (record.fallbackFromModelId != null) fallbackCount += 1
        when (record.usageStatus) {
            TokenUsageStatus.REPORTED -> {
                reportedCount += 1
                reportedIn += record.inputTokens ?: 0L
                reportedOut += record.outputTokens ?: 0L
            }

            TokenUsageStatus.ESTIMATED -> {
                estimatedCount += 1
                estimatedIn += record.inputTokens ?: 0L
                estimatedOut += record.outputTokens ?: 0L
            }

            TokenUsageStatus.PROVIDER_OMITTED -> {
                omittedCount += 1
            }
        }
    }

    return UsageBucketTotals(
        distinctRequestCount = distinctRequests.size,
        totalAttemptCount = records.size,
        retryAttemptCount = retryAttempts,
        fallbackCount = fallbackCount,
        reported = TokenTotals(count = reportedCount, inputTokens = reportedIn, outputTokens = reportedOut),
        estimated = TokenTotals(count = estimatedCount, inputTokens = estimatedIn, outputTokens = estimatedOut),
        providerOmittedCount = omittedCount,
    )
}

/** 可安全导出的用量诊断行，不含原始对话正文、密钥或私有凭证。 */
@Serializable
data class ExportableUsageDiagnosticRecord(
    val attempt: UsageAttemptKey,
    val workType: BackgroundWorkType,
    val route: UsageRouteAttribution,
    val sanitizedTriggerReason: String,
    val usage: TokenUsageMeasurement,
    val recordedAtMs: Long,
    val succeeded: Boolean,
) {
    val requestId: String get() = attempt.requestId
    val attemptIndex: Int get() = attempt.attemptIndex
    val assistantId: String get() = route.assistantId
    val providerId: String get() = route.providerId
    val modelId: String get() = route.modelId
    val fallbackFromModelId: String? get() = route.fallbackFromModelId
    val usageStatus: TokenUsageStatus get() = usage.status
    val inputTokens: Long? get() = usage.inputTokens
    val outputTokens: Long? get() = usage.outputTokens
}

private const val REDACTED_PLACEHOLDER = "[REDACTED]"
private const val MAX_DIAGNOSTIC_TEXT_LENGTH = 160

private val DIAGNOSTIC_REDACTION_PATTERNS = listOf(
    Regex("<memory_input>[\\s\\S]*?</memory_input>", RegexOption.IGNORE_CASE),
    Regex("(bearer\\s+)[A-Za-z0-9._\\-+/=]{8,}", RegexOption.IGNORE_CASE),
    Regex("\\b(sk-[A-Za-z0-9_\\-]{8,}|ghp_[A-Za-z0-9]{10,}|AIza[0-9A-Za-z_\\-]{16,}|xox[baprs]-[A-Za-z0-9\\-]{10,})"),
    Regex("(?i)(api[_-]?key|access[_-]?token|refresh[_-]?token|secret|password|authorization)\\s*[:=]\\s*[^\\s,;\"']+"),
    Regex("(?i)(message|prompt|content|body|transcript)\\s*[:=]\\s*.*$"),
    Regex("(?i)(https?://)([^:@\\s/]+:[^@\\s/]+@)"),
)

/**
 * 脱敏可导出诊断文本：清除 API 密钥、Bearer 令牌、URL 凭据与附带的原始消息正文片段。
 */
fun sanitizeDiagnosticText(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    var sanitized = raw.replace('\r', ' ').replace('\n', ' ').trim()
    DIAGNOSTIC_REDACTION_PATTERNS.forEach { regex ->
        sanitized = regex.replace(sanitized) { match ->
            when {
                match.value.startsWith("http://", ignoreCase = true) -> "http://$REDACTED_PLACEHOLDER@"
                match.value.startsWith("https://", ignoreCase = true) -> "https://$REDACTED_PLACEHOLDER@"
                else -> REDACTED_PLACEHOLDER
            }
        }
    }
    val collapsed = sanitized.replace(Regex("\\s+"), " ").trim()
    return if (collapsed.length > MAX_DIAGNOSTIC_TEXT_LENGTH) {
        collapsed.take(MAX_DIAGNOSTIC_TEXT_LENGTH)
    } else {
        collapsed
    }
}

/** 将账本记录去重并脱敏为可导出诊断记录列表。 */
fun toExportableUsageDiagnostics(records: List<BackgroundUsageRecord>): List<ExportableUsageDiagnosticRecord> =
    deduplicateUsageRecords(records).map { record ->
        ExportableUsageDiagnosticRecord(
            attempt = record.attempt,
            workType = record.workType,
            route = record.route,
            sanitizedTriggerReason = sanitizeDiagnosticText(record.triggerReason),
            usage = TokenUsageMeasurement.normalized(
                status = record.usageStatus,
                inputTokens = record.inputTokens,
                outputTokens = record.outputTokens,
            ),
            recordedAtMs = record.recordedAtMs,
            succeeded = record.succeeded,
        )
    }

/** 单助手的后台调用暂停与限额策略。 */
@Serializable
data class AssistantBackgroundQuotaPolicy(
    val assistantId: String,
    val backgroundPaused: Boolean = false,
    val allowedWorkTypes: Set<BackgroundWorkType> = setOf(
        BackgroundWorkType.SUMMARY,
        BackgroundWorkType.BACKFILL,
        BackgroundWorkType.REVIEW,
        BackgroundWorkType.PROACTIVE,
        BackgroundWorkType.VOICE,
    ),
    val dailyRequestLimit: Int? = null,
    val dailyTokenLimit: Long? = null,
) {
    init {
        require(assistantId.isNotBlank()) { "assistantId must not be blank" }
        if (dailyRequestLimit != null) require(dailyRequestLimit >= 0) { "dailyRequestLimit must be >= 0" }
        if (dailyTokenLimit != null) require(dailyTokenLimit >= 0L) { "dailyTokenLimit must be >= 0" }
    }
}

/** 后台调用门禁放行或拦截原因。 */
@Serializable
enum class BackgroundGateReason {
    ALLOWED,
    GLOBAL_PAUSED,
    ASSISTANT_PAUSED,
    WORK_TYPE_DISABLED,
    MODEL_UNAVAILABLE,
    DAILY_REQUEST_QUOTA_REACHED,
    DAILY_TOKEN_QUOTA_REACHED,
}

/** 后台调用门禁判定结果。 */
@Serializable
data class BackgroundGateDecision(
    val allowed: Boolean,
    val reason: BackgroundGateReason,
    val remainingRequests: Int? = null,
    val remainingTokens: Long? = null,
)

/**
 * 评估某个助手当前是否允许发起指定类型的后台模型调用。
 *
 * 配额消耗先对当日记录按 `(requestId, attemptIndex)` 去重，且不把 `PROVIDER_OMITTED` 虚构为 Token 消耗。
 */
fun evaluateBackgroundCallGate(
    workType: BackgroundWorkType,
    policy: AssistantBackgroundQuotaPolicy,
    globalBackgroundPaused: Boolean,
    modelAvailable: Boolean,
    todayRecordsForAssistant: List<BackgroundUsageRecord>,
): BackgroundGateDecision {
    val summary = summarizeBackgroundUsage(
        records = todayRecordsForAssistant,
        assistantIdFilter = policy.assistantId,
        workTypeFilter = policy.allowedWorkTypes,
    )
    val usedRequests = summary.totals.distinctRequestCount
    val usedKnownTokens = summary.totals.knownTotalTokens
    val remainingRequests = policy.dailyRequestLimit?.let { (it - usedRequests).coerceAtLeast(0) }
    val remainingTokens = policy.dailyTokenLimit?.let { (it - usedKnownTokens).coerceAtLeast(0L) }

    val reason = when {
        globalBackgroundPaused -> BackgroundGateReason.GLOBAL_PAUSED
        policy.backgroundPaused -> BackgroundGateReason.ASSISTANT_PAUSED
        workType !in policy.allowedWorkTypes -> BackgroundGateReason.WORK_TYPE_DISABLED
        !modelAvailable -> BackgroundGateReason.MODEL_UNAVAILABLE
        policy.dailyRequestLimit != null && usedRequests >= policy.dailyRequestLimit ->
            BackgroundGateReason.DAILY_REQUEST_QUOTA_REACHED

        policy.dailyTokenLimit != null && usedKnownTokens >= policy.dailyTokenLimit ->
            BackgroundGateReason.DAILY_TOKEN_QUOTA_REACHED

        else -> BackgroundGateReason.ALLOWED
    }
    return BackgroundGateDecision(
        allowed = reason == BackgroundGateReason.ALLOWED,
        reason = reason,
        remainingRequests = remainingRequests,
        remainingTokens = remainingTokens,
    )
}

/** 面向用户的真实记忆运行态枚举，避免无模型或已暂停时误报空闲或成功。 */
@Serializable
enum class MemoryRuntimeStatus {
    PAUSED,
    MODEL_UNAVAILABLE,
    CONSOLIDATING,
    IDLE,
    ERROR,
}

/** 最近一次真实成功的整理来源摘要。 */
@Serializable
data class LastConsolidationSuccess(
    val atMs: Long,
    val modelId: String,
    val source: String,
) {
    init {
        require(atMs >= 0L) { "atMs must be non-negative" }
        require(modelId.isNotBlank()) { "modelId must not be blank" }
        require(source.isNotBlank()) { "source must not be blank" }
    }
}

/** 推导记忆运行态快照所需的输入信号。 */
@Serializable
data class MemoryRuntimeInput(
    val globalMemoryPaused: Boolean,
    val assistantMemoryPaused: Boolean,
    val hasAvailableModel: Boolean,
    val isConsolidating: Boolean,
    val lastSuccess: LastConsolidationSuccess? = null,
    val activeErrorMessage: String? = null,
    val pendingConsolidationCount: Int = 0,
)

/** 记忆运行态快照，保留最近一次真实成功来源与脱敏后的错误摘要。 */
@Serializable
data class MemoryRuntimeSnapshot(
    val status: MemoryRuntimeStatus,
    val lastSuccess: LastConsolidationSuccess? = null,
    val lastErrorSummary: String? = null,
    val pendingConsolidationCount: Int = 0,
) {
    val lastSuccessAtMs: Long? get() = lastSuccess?.atMs
    val lastSuccessModelId: String? get() = lastSuccess?.modelId
    val lastSuccessSource: String? get() = lastSuccess?.source
}

/**
 * 推导真实的记忆运行状态。
 *
 * 优先级：暂停 > 模型不可用 > 正在整理 > 失败错误 > 空闲。
 * 错误信息经过脱敏后再输出，且失败态绝不覆盖或伪造最近一次成功整理记录。
 */
fun resolveMemoryRuntimeSnapshot(input: MemoryRuntimeInput): MemoryRuntimeSnapshot {
    val sanitizedError = input.activeErrorMessage?.let(::sanitizeDiagnosticText)?.takeIf { it.isNotEmpty() }
    val status = when {
        input.globalMemoryPaused || input.assistantMemoryPaused -> MemoryRuntimeStatus.PAUSED
        !input.hasAvailableModel -> MemoryRuntimeStatus.MODEL_UNAVAILABLE
        input.isConsolidating -> MemoryRuntimeStatus.CONSOLIDATING
        sanitizedError != null -> MemoryRuntimeStatus.ERROR
        else -> MemoryRuntimeStatus.IDLE
    }
    return MemoryRuntimeSnapshot(
        status = status,
        lastSuccess = input.lastSuccess,
        lastErrorSummary = sanitizedError,
        pendingConsolidationCount = input.pendingConsolidationCount.coerceAtLeast(0),
    )
}

/** 费用口径：本地模型、免费调用与未知价格必须分开，未知成本不得写成 0。 */
@Serializable
enum class UsageCostKnowledge {
    LOCAL_MODEL,
    FREE_CALL,
    UNKNOWN,
}

/** 用量详情中的单次后台任务行：用途、时间、估算费用、来源与失败/重试口径。 */
@Serializable
data class BackgroundUsageDetail(
    val purpose: String,
    val workType: BackgroundWorkType,
    val modelId: String,
    val providerId: String,
    val totalTokens: Long,
    val costKnowledge: UsageCostKnowledge,
    val recordedAtMs: Long,
    /** 1 = 首次尝试；>1 表示同一请求的重试。 */
    val attemptIndex: Int = 1,
    /** 流式响应中断（未收到结束标记）的调用，单独记账。 */
    val interrupted: Boolean = false,
    /** 免费调用（零计费），与本地模型、未知价格分列。 */
    val freeCall: Boolean = false,
    /** 已知模型价格时的估算美元成本；null 表示无法估算（不写作 0）。 */
    val estimatedCostUsd: Double? = null,
    /** 最近一次后台调用失败原因（来自 UtilityModelHealth，仅用于定位失败）。 */
    val failureReason: String? = null,
    /** 失败项对应的设置入口（用于从用量详情跳回对应设置）。 */
    val settingsEntry: String? = null,
)

private const val USAGE_SOURCE_TAG_SEPARATOR = "|"

/** 用量来源编码后的解析结果。 */
data class ParsedUsageSource(
    val base: String,
    val attemptIndex: Int = 1,
    val interrupted: Boolean = false,
    val freeCall: Boolean = false,
)

/**
 * 把重试/流式中断/免费调用编码进既有 `source` 字段。
 *
 * 不改 `usage_records` 表结构（避免迁移），既有聚合与来源展示仍按基础名识别。
 */
fun encodeUsageSourceTag(
    base: String,
    attemptIndex: Int = 1,
    interrupted: Boolean = false,
    freeCall: Boolean = false,
): String {
    val cleanBase = base.trim().ifBlank { UsageSource.OTHER }
    val tags = buildList {
        if (attemptIndex > 1) add("retry=$attemptIndex")
        if (interrupted) add("interrupted")
        if (freeCall) add("free")
    }
    return if (tags.isEmpty()) cleanBase else (listOf(cleanBase) + tags).joinToString(USAGE_SOURCE_TAG_SEPARATOR)
}

/** 解析带标签的用量来源；无标签的旧记录保持原样。 */
fun parseUsageSource(raw: String): ParsedUsageSource {
    val parts = raw.split(USAGE_SOURCE_TAG_SEPARATOR)
    val base = parts.firstOrNull().orEmpty().ifBlank { UsageSource.OTHER }
    var attemptIndex = 1
    var interrupted = false
    var freeCall = false
    parts.drop(1).forEach { tag ->
        when {
            tag.startsWith("retry=") -> attemptIndex = tag.removePrefix("retry=").toIntOrNull()?.takeIf { it > 1 } ?: 1
            tag == "interrupted" -> interrupted = true
            tag == "free" -> freeCall = true
        }
    }
    return ParsedUsageSource(base = base, attemptIndex = attemptIndex, interrupted = interrupted, freeCall = freeCall)
}

/** 将用量来源字符串归入后台任务类型。 */
fun backgroundWorkTypeOfSource(source: String): BackgroundWorkType = when (parseUsageSource(source).base) {
    UsageSource.CHAT -> BackgroundWorkType.CHAT
    UsageSource.MEMORY, UsageSource.COMPRESS -> BackgroundWorkType.SUMMARY
    UsageSource.TITLE, UsageSource.SUGGESTION, UsageSource.TRANSLATE, UsageSource.OCR,
    -> BackgroundWorkType.REVIEW
    else -> BackgroundWorkType.REVIEW
}

/** 根据供应商/模型识别成本口径；无价目表的一律标未知，不写作 0。 */
fun resolveUsageCostKnowledge(providerId: String, modelId: String): UsageCostKnowledge = when {
    providerId.equals("local", ignoreCase = true) || modelId.startsWith("local", ignoreCase = true) ->
        UsageCostKnowledge.LOCAL_MODEL
    providerId.equals("free", ignoreCase = true) || modelId.endsWith(":free", ignoreCase = true) ->
        UsageCostKnowledge.FREE_CALL
    else -> UsageCostKnowledge.UNKNOWN
}

/**
 * 计算单次调用的估算费用。
 *
 * 只有价目表已知且不是本地/免费调用时才返回数值；未知一律返回 null，绝不写 0。
 */
fun estimateUsageCostUsd(
    providerId: String,
    modelId: String,
    promptTokens: Long,
    completionTokens: Long,
    costKnowledge: UsageCostKnowledge,
    cachedTokens: Long = 0,
    cacheWriteTokens: Long = 0,
): Double? {
    if (costKnowledge != UsageCostKnowledge.UNKNOWN) return null
    if (promptTokens <= 0L && completionTokens <= 0L) return null
    val cost = runCatching {
        io.zer0.ai.core.TokenCostCalculator.costFor(
            provider = providerId,
            modelId = modelId,
            usage = io.zer0.ai.core.TokenCostCalculator.Usage(
                promptTokens = promptTokens,
                cachedTokens = cachedTokens,
                cacheWriteTokens = cacheWriteTokens,
                completionTokens = completionTokens,
            ),
        )
    }.getOrNull() ?: return null
    return if (cost.known) cost.usd else null
}

/** 失败的后台任务对应的设置入口（与深链 host 一致）。 */
fun usageSettingsEntryFor(purpose: String): String? = when (parseUsageSource(purpose).base) {
    UsageSource.MEMORY, UsageSource.COMPRESS -> "memory"
    UsageSource.TITLE, UsageSource.SUGGESTION, UsageSource.TRANSLATE, UsageSource.OCR, UsageSource.OTHER -> "settings-model"
    else -> null
}

/** 从用量流水投影出后台任务明细（不含前台对话），供用量详情展示。 */
fun backgroundUsageDetails(
    records: List<UsageRecordEntity>,
    limit: Int = 20,
    failureLookup: (providerId: String, modelId: String) -> String? = { providerId, modelId ->
        UtilityModelHealth.lastFor(providerId, modelId)?.message
    },
): List<BackgroundUsageDetail> = records
    .asSequence()
    .map { record -> record to parseUsageSource(record.source) }
    .filter { (_, parsed) -> parsed.base != UsageSource.CHAT }
    .sortedByDescending { (record, _) -> record.createdAt }
    .take(limit)
    .map { (record, parsed) ->
        val costKnowledge = if (parsed.freeCall) UsageCostKnowledge.FREE_CALL else resolveUsageCostKnowledge(record.providerId, record.modelId)
        val promptTokens = record.promptTokens.toLong()
        val completionTokens = record.completionTokens.toLong()
        val modelId = record.modelId.ifBlank { "unknown" }
        val providerId = record.providerId.ifBlank { "unknown" }
        BackgroundUsageDetail(
            purpose = parsed.base,
            workType = backgroundWorkTypeOfSource(parsed.base),
            modelId = modelId,
            providerId = providerId,
            totalTokens = promptTokens + completionTokens,
            costKnowledge = costKnowledge,
            recordedAtMs = record.createdAt,
            attemptIndex = parsed.attemptIndex,
            interrupted = parsed.interrupted,
            freeCall = parsed.freeCall,
            estimatedCostUsd = estimateUsageCostUsd(
                providerId, modelId, promptTokens, completionTokens, costKnowledge,
                record.cachedTokens.toLong(), record.cacheWriteTokens.toLong(),
            ),
            failureReason = if (parsed.interrupted) null else failureLookup(providerId, modelId),
            settingsEntry = if (parsed.interrupted) null else usageSettingsEntryFor(parsed.base),
        )
    }
    .toList()
