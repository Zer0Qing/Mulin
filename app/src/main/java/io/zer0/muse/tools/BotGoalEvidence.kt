package io.zer0.muse.tools

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.web.PerplexitySearchProvider
import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchMode
import io.zer0.muse.web.WebSearchQueryNormalizer
import io.zer0.muse.web.WebSearchResponse
import io.zer0.muse.web.WebSearchService
import io.zer0.muse.web.WebSearchStatus
import java.net.URI
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

internal object BotGoalEvidenceQueries {
    const val MAX_QUERIES = 3
    private const val MAX_QUERY_CHARS = 100
    const val MAX_INPUT_CHARS = (MAX_QUERY_CHARS + 1) * MAX_QUERIES
    private val words = Regex("""[\p{L}\p{M}\p{N} .+\-]+""")
    private val address = Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b""")
    private val externalFacts = Regex(
        """(?iu)官方资料|官方来源|官方文档|官网|定价|资费|现价|当前价格|最新版本|时效价格|公开资料|目前主流|""" +
            """核验来源|核对来源|\bofficial (?:sources?|docs?|documentation|pricing)\b|""" +
            """\b(?:pricing|current prices?|latest releases?|latest versions?|verify sources?)\b|""" +
            """公式資料|公式文書|最新バージョン|공식 자료|공식 문서|최신 버전|""" +
            """fuentes oficiales|precios actuales|fontes oficiais|preços atuais|официальн\w+ источни\w+|актуальн\w+ цен\w+""",
    )

    fun needed(title: String, steps: List<String>, criteria: List<String>): Boolean =
        sequenceOf(title).plus(steps).plus(criteria).any(externalFacts::containsMatchIn)

    fun parse(input: String): List<String>? {
        if (input.length > MAX_INPUT_CHARS) return null
        val lines = input.lineSequence().map(String::trim).filter(String::isNotEmpty).map(WebSearchQueryNormalizer::normalize).toList()
        return lines.takeIf(::valid)
    }

    fun valid(queries: List<String>): Boolean =
        queries.size <= MAX_QUERIES && queries.distinctBy { it.lowercase(Locale.ROOT) }.size == queries.size &&
            queries.all { query ->
                query.length in 2..MAX_QUERY_CHARS && WebSearchQueryNormalizer.normalize(query) == query && words.matches(query) &&
                    query.any(Char::isLetter) && !address.containsMatchIn(query) && ToolDataPrivacy.redactText(query) == query
            }
}

internal class BotGoalEvidenceAuthorization(
    val queries: List<String>,
    val mayDispatch: suspend () -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BotGoalEvidenceAuthorization>
}

internal class BotGoalSearchDispatch(private val enabled: suspend (WebSearchConfig) -> Boolean) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BotGoalSearchDispatch>

    private var attempted = false
    var stoppedByPermission = false
        private set

    suspend fun allow(provider: WebSearchService, config: WebSearchConfig): Boolean {
        if (attempted || stoppedByPermission) return false
        if (!enabled(config)) {
            stoppedByPermission = true
            return false
        }
        if (provider is PerplexitySearchProvider) return false
        attempted = true
        return true
    }
}

internal fun WebSearchConfig.allowsGoalPublicSearch(): Boolean =
    enabled && (mode == WebSearchMode.LOCAL || mode == WebSearchMode.AUTO) && maxSearchesPerTurn > 0 && maxResults > 0

@Serializable
internal enum class BotGoalEvidenceGap {
    APPROVAL, UNAVAILABLE, NO_RESULTS,
}

@Serializable
internal data class BotGoalEvidenceSource(
    val title: String,
    val url: String,
    val excerpt: String,
    val retrievedAt: String,
)

internal class BotGoalEvidencePacket(val sources: List<BotGoalEvidenceSource>) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BotGoalEvidencePacket> {
        private val citation = Regex("""\[E(\d+)\]""")
        private val externalLink = Regex("""(?i)\b(?:https?|file|content|ftp):|www\.|\]\s*\(|<\s*(?:a|img)\b|(?m)^\s*\[[^]]+]:""")
    }

    val modelEvidence = sources.mapIndexed { index, source ->
        "[E${index + 1}] ${source.title}\n${source.url}\n${source.retrievedAt}\n${source.excerpt}"
    }.joinToString("\n\n")

    fun hasValidCitations(text: String): Boolean =
        !externalLink.containsMatchIn(text) && citation.findAll(text).all { match ->
            val number = match.groupValues[1]
            number.toIntOrNull()?.let { it in 1..sources.size && it.toString() == number } == true
        }

    fun supportsReview(criteria: List<String>, decision: BotGoalReviewDecision): Boolean {
        if (!hasValidCitations(decision.summary)) return false
        val citedCriteria = decision.checks.filter { hasValidCitations(it.quote) && citation.containsMatchIn(it.quote) }
            .map(BotGoalReviewCheck::criterionIndex).toSet()
        return citedCriteria.isNotEmpty() && criteria.indices.all { index ->
            !BotGoalEvidenceQueries.needed(criteria[index], emptyList(), emptyList()) || index in citedCriteria
        }
    }

    fun render(heading: String, retrievalLabel: String): String = buildString {
        appendLine("## $heading")
        sources.forEachIndexed { index, source ->
            val title = source.title.replace(Regex("""[\[\]<>\\]"""), "")
            appendLine("- E${index + 1} · [$title](<${source.url}>) · $retrievalLabel ${source.retrievedAt}")
        }
    }.trimEnd()
}

internal sealed interface BotGoalEvidenceResult {
    data class Ready(val packet: BotGoalEvidencePacket) : BotGoalEvidenceResult
    data class Missing(val reason: BotGoalEvidenceGap) : BotGoalEvidenceResult
}

internal class BotGoalEvidenceCollector(
    private val read: suspend (String) -> String?,
    private val write: suspend (String, String) -> Boolean,
    private val now: () -> Instant,
    private val maxQueries: Int,
    private val search: suspend (query: String, index: Int) -> WebSearchResponse?,
) {
    suspend fun collect(queries: List<String>): BotGoalEvidenceResult {
        if (queries.isEmpty() || !BotGoalEvidenceQueries.valid(queries)) {
            return BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.APPROVAL)
        }
        if (queries.size > maxQueries) return BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE)
        val records = mutableListOf<BotGoalEvidenceSource>()
        for ((index, query) in queries.withIndex()) {
            val key = "public-evidence-$index"
            val digest = Hashing.sha256Hex(query)
            val held = read("$key-intent")
            val saved = read(key)
            val receipt = when {
                held?.substringBefore(':') == digest && saved != null -> decode(saved)
                held != null || saved != null -> return BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE)
                !write("$key-intent", "$digest:${UUID.randomUUID()}") ->
                    return BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE)
                else -> runSearch(query, index).also {
                    if (!write(key, AppJson.encodeToString(SearchReceipt.serializer(), it))) {
                        return BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE)
                    }
                }
            } ?: return BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE)
            receipt.gap?.let { return BotGoalEvidenceResult.Missing(it) }
            if (receipt.sources.isEmpty()) return BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.NO_RESULTS)
            records.addAll(receipt.sources)
        }
        return BotGoalEvidenceResult.Ready(BotGoalEvidencePacket(records.distinctBy(BotGoalEvidenceSource::url)))
    }

    private fun decode(body: String): SearchReceipt? = try {
        AppJson.decodeFromString(SearchReceipt.serializer(), body)
    } catch (_: IllegalArgumentException) {
        Logger.w("BotGoalEvidence", "Could not decode the local search receipt")
        null
    }

    private suspend fun runSearch(query: String, index: Int): SearchReceipt {
        val response = withTimeoutOrNull(15_000) { search(query, index) }
            ?: return SearchReceipt(gap = BotGoalEvidenceGap.UNAVAILABLE)
        val sources = if (response.status == WebSearchStatus.RESULTS) {
            val retrievedAt = now().toString()
            response.results.mapNotNull { result ->
                val url = safeUrl(result.url) ?: return@mapNotNull null
                val title = compact(result.title, 120).ifBlank { URI(url).host }
                val excerpt = compact(result.snippet, 350)
                if (result.source.equals("Perplexity", ignoreCase = true) || excerpt.isBlank()) return@mapNotNull null
                BotGoalEvidenceSource(title, url, excerpt, retrievedAt)
            }.distinctBy(BotGoalEvidenceSource::url).take(MAX_RESULTS)
        } else {
            emptyList()
        }
        val gap = when (response.status) {
            WebSearchStatus.EMPTY, WebSearchStatus.RECALL_IRRELEVANT, WebSearchStatus.RESULTS -> BotGoalEvidenceGap.NO_RESULTS
            WebSearchStatus.BLOCKED, WebSearchStatus.RATE_LIMITED, WebSearchStatus.FAILED,
            WebSearchStatus.BUDGET_EXCEEDED, WebSearchStatus.DUPLICATE_QUERY -> BotGoalEvidenceGap.UNAVAILABLE
        }
        return if (sources.isEmpty()) SearchReceipt(gap = gap) else SearchReceipt(sources = sources)
    }

    private fun compact(text: String, max: Int): String =
        ToolDataPrivacy.redactText(text).replace(Regex("""[\s\p{Cc}]+"""), " ").trim().take(max)

    private fun safeUrl(value: String): String? {
        if (value.length !in 8..500 || value.any(Char::isWhitespace) || ToolDataPrivacy.redactText(value) != value) return null
        val uri = try {
            URI(value)
        } catch (_: java.net.URISyntaxException) {
            // Search responses can include malformed records alongside valid URLs.
            return null
        }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        return value.takeIf {
            uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") && uri.userInfo == null &&
                host.contains('.') && host.any(Char::isLetter) && !host.endsWith(".local") &&
                !host.endsWith(".localhost") && !host.endsWith(".internal")
        }
    }

    @Serializable
    private data class SearchReceipt(val sources: List<BotGoalEvidenceSource> = emptyList(), val gap: BotGoalEvidenceGap? = null)

    companion object {
        const val GAP_RECEIPT = "public-evidence-gap"
        const val MAX_RESULTS = 2
    }
}
