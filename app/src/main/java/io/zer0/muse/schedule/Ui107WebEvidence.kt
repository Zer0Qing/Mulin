package io.zer0.muse.schedule

import io.zer0.muse.runtime.RuntimeUrlPolicy
import io.zer0.muse.tools.ToolDataPrivacy
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.safety.Safelist
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Locale

@Serializable
internal data class Ui107WebScope(val spaceId: String, val assistantId: String, val topicId: String)

@Serializable
internal data class Ui107WebUpdate(
    val scope: Ui107WebScope,
    val grant: String,
    val title: String,
    val excerpt: String,
    val url: String,
    val publishedOn: String,
    val checkedAt: Long,
)

internal object Ui107WebEvidence {
    private const val CACHE_MS = 24 * 60 * 60 * 1_000L
    private const val FRESH_DAYS = 7L
    private val keywordShape = Regex("""[\p{L}\p{M}\p{N}][\p{L}\p{M}\p{N} ._+#-]*""")
    private val firstPartyPaths = mapOf(
        "developer.android.com" to listOf("/jetpack/androidx/releases/", "/about/versions/"),
        "android-developers.googleblog.com" to listOf("/"),
        "blog.jetbrains.com" to listOf("/kotlin/"),
        "kotlinlang.org" to listOf("/docs/whatsnew"),
        "nodejs.org" to listOf("/en/blog/release/"),
        "www.python.org" to listOf("/downloads/release/"),
        "blog.rust-lang.org" to listOf("/"),
        "go.dev" to listOf("/blog/"),
        "www.mozilla.org" to listOf("/en-US/firefox/"),
        "chromereleases.googleblog.com" to listOf("/"),
        "code.visualstudio.com" to listOf("/updates/"),
        "openai.com" to listOf("/index/"),
        "www.anthropic.com" to listOf("/news/"),
    )
    private val releasePath = Regex("""/[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+/releases/tag/[^/]+""")
    private val datePath = Regex("""/\d{4}/\d{2}/[^/]+\.html""")
    private val releaseOwners = setOf(
        "android", "jetbrains", "kotlin", "nodejs", "python", "rust-lang", "golang", "microsoft", "google", "square",
    )

    fun publicQuery(keywords: List<String>): String? {
        if (keywords.size !in 1..8 || keywords.any { keyword ->
                keyword.any(Char::isISOControl) || !keywordShape.matches(keyword.trim())
            }
        ) return null
        val query = keywords.map(String::trim).distinct().joinToString(" ").replace(Regex(" +"), " ")
        return query.takeIf { it.length <= 100 && ToolDataPrivacy.redactText(it) == it }
    }

    fun originalUrl(raw: String): HttpUrl? {
        if (!RuntimeUrlPolicy.isPublicShape(raw)) return null
        val url = raw.toHttpUrlOrNull() ?: return null
        if (url.port != 443 || url.encodedPath.contains('%')) return null
        val firstParty = firstPartyPaths[url.host].orEmpty().any { url.encodedPath.startsWith(it) }
        val officialRelease = url.host == "github.com" && releasePath.matches(url.encodedPath) &&
            url.pathSegments.firstOrNull()?.lowercase(Locale.ROOT) in releaseOwners
        if (!firstParty && !officialRelease) return null
        if (url.host.endsWith(".googleblog.com") && !datePath.matches(url.encodedPath)) return null
        return url.newBuilder().query(null).fragment(null).build()
    }

    fun extract(
        scope: Ui107WebScope,
        grant: String,
        url: HttpUrl,
        html: String,
        query: String,
        checkedAt: Long,
    ): Ui107WebUpdate? {
        if (originalUrl(url.toString()) != url) return null
        val doc = Jsoup.parse(html, url.toString())
        val canonical = doc.selectFirst("link[rel=canonical]")?.absUrl("href").orEmpty()
        if (canonical.isNotEmpty() && originalUrl(canonical) != url) return null
        doc.select("script, style, noscript, nav, aside, footer, [hidden], [aria-hidden=true]").remove()
        val body = doc.selectFirst("main article, [role=main] article, main, [role=main], article") ?: return null
        val published = publishedOn(doc, body, url) ?: return null
        if (!isRecent(published, checkedAt)) return null
        val title = clean(doc.selectFirst("meta[property=og:title]")?.attr("content").orEmpty(), 180)
            .ifBlank { clean(body.selectFirst("h1")?.text().orEmpty(), 180) }
        val excerpt = body.select(if (url.host == "github.com") ".markdown-body p, .markdown-body li" else "p")
            .asSequence().map { clean(it.text(), 360) }.firstOrNull { it.length >= 32 } ?: return null
        if (title.isBlank() || !matchesTopic(query, "$title $excerpt")) return null
        return Ui107WebUpdate(scope, grant, title, excerpt, url.toString(), published.toString(), checkedAt)
    }

    fun isVisible(update: Ui107WebUpdate, now: Long): Boolean {
        val date = parseDate(update.publishedOn) ?: return false
        return now in update.checkedAt until (update.checkedAt + CACHE_MS) &&
            isRecent(date, now) && originalUrl(update.url)?.toString() == update.url
    }

    private fun isRecent(publishedOn: LocalDate, at: Long): Boolean {
        val today = Instant.ofEpochMilli(at).atOffset(ZoneOffset.UTC).toLocalDate()
        return publishedOn in today.minusDays(FRESH_DAYS)..today
    }

    private fun publishedOn(doc: Document, body: Element, url: HttpUrl): LocalDate? {
        val metadata = doc.select(
            "meta[property=article:published_time], meta[itemprop=datePublished], meta[name=datePublished]",
        ).map { it.attr("content") }
        val published = body.select("time[itemprop=datePublished][datetime], [itemprop=datePublished][content]")
            .map { it.attr("datetime").ifBlank { it.attr("content") } }
        val explicit = metadata + published
        val available = if (explicit.isNotEmpty()) explicit else when (url.host) {
            "github.com" -> body.select("relative-time[datetime]").map { it.attr("datetime") }
            else -> body.select("time[datetime]:not([itemprop=dateModified])").map { it.attr("datetime") }
        }
        val dates = available.map { parseDate(it) ?: return null }.distinct()
        return dates.singleOrNull()
    }

    private fun parseDate(raw: String): LocalDate? {
        return try {
            if (raw.length == 10) LocalDate.parse(raw)
            else OffsetDateTime.parse(raw).toLocalDate()
        } catch (_: DateTimeParseException) {
            // An unparseable or relative date provides no publication evidence.
            return null
        }
    }

    private fun clean(value: String, limit: Int): String = ToolDataPrivacy.redactText(
        Jsoup.parseBodyFragment(Jsoup.clean(value.take(4_000), Safelist.none())).text(),
    ).filterNot(Char::isISOControl).take(limit).trim()

    private fun matchesTopic(query: String, text: String): Boolean {
        val terms = query.split(' ').filter { term -> term.any(Char::isLetterOrDigit) }
        val matches = terms.count { term -> text.contains(term, ignoreCase = true) }
        return matches > 0 && matches >= (terms.size + 1) / 2
    }
}
