package io.zer0.muse.schedule

import io.zer0.common.Hashing
import io.zer0.muse.data.DiscoveryStory
import io.zer0.muse.tools.ToolDataPrivacy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.nio.charset.Charset
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * Parses public feeds (RSS 2.0, RSS 1.0/RDF, Atom) and MediaWiki random-article replies into
 * [DiscoveryStory] values. Parsing is pure so it can be unit tested without network access.
 *
 * Text fields are stripped of HTML, redacted for credential-shaped strings, whitespace-collapsed
 * and length-limited. Items older than [FRESH_DAYS] (or dated in the future) are dropped; items
 * without a usable date are kept with an empty `published`.
 */
internal object DiscoveryFeed {
    private const val TITLE_LIMIT = 120
    private const val EXCERPT_LIMIT = 180
    private const val TOPIC_LIMIT = 16
    private const val RAW_LIMIT = 4_000
    private const val MAX_ITEMS = 12
    private const val FRESH_DAYS = 30L
    private const val FUTURE_DAYS = 1L
    private const val DEFAULT_TOPIC = "资讯"
    private const val WIKI_TOPIC = "百科"
    private val ZONE: ZoneOffset = ZoneOffset.ofHours(8)
    private val CHANNEL_TOPICS = mapOf("culture" to "文化", "history" to "历史", "tech" to "科技", "wiki" to WIKI_TOPIC)
    private val WHITESPACE = Regex("\\s+")
    private val XML_ENCODING = Regex("""<\?xml[^>]*encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""", RegexOption.IGNORE_CASE)
    private val RFC_1123 = DateTimeFormatter.RFC_1123_DATE_TIME
    private val LOCAL_PATTERNS = listOf(
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT),
        DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss", Locale.ROOT),
    )

    /** Decodes feed bytes using BOM, the XML declaration's encoding, or UTF-8 as fallback. */
    fun decodeXml(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        return String(bytes, xmlCharset(bytes)).removePrefix("\uFEFF")
    }

    private fun xmlCharset(bytes: ByteArray): Charset {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return Charsets.UTF_8
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return Charsets.UTF_16LE
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return Charsets.UTF_16BE
        val head = String(bytes, 0, minOf(bytes.size, 256), Charsets.ISO_8859_1)
        val declared = XML_ENCODING.find(head)?.groupValues?.getOrNull(1) ?: return Charsets.UTF_8
        // Legacy Chinese labels map to the superset GB18030 so GB2312/GBK feeds decode on every runtime.
        val name = when (declared.lowercase(Locale.ROOT)) {
            "gb2312", "gbk", "x-gbk", "gb_2312-80" -> "GB18030"
            else -> declared
        }
        // Unknown or unsupported charset names fall back to UTF-8 instead of failing the whole feed.
        return runCatching { Charset.forName(name) }.getOrDefault(Charsets.UTF_8)
    }

    fun parseFeed(xml: String, source: String, now: Long): List<DiscoveryStory> {
        if (xml.isBlank()) return emptyList()
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val root = doc.children().firstOrNull() ?: return emptyList()
        val fallbackTopic = CHANNEL_TOPICS[source] ?: feedTopic(doc)
        val entries = descendants(doc, "entry")
        val items = descendants(doc, "item")
        val atom = localName(root) == "feed" || (entries.isNotEmpty() && items.isEmpty())
        val stories = if (atom) {
            entries.mapNotNull { atomStory(it, source, fallbackTopic, now) }
        } else {
            items.mapNotNull { rssStory(it, source, fallbackTopic, now) }
        }
        return stories.distinctBy { it.id }.take(MAX_ITEMS)
    }

    fun parseWiki(json: String, source: String): List<DiscoveryStory> {
        val root = runCatching { Json.parseToJsonElement(json) }.getOrNull() as? JsonObject ?: return emptyList()
        val query = root["query"] as? JsonObject ?: return emptyList()
        val pages: List<JsonObject> = when (val value = query["pages"]) {
            is JsonArray -> value.mapNotNull { it as? JsonObject }
            is JsonObject -> value.values.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        return pages.mapNotNull { page ->
            val title = clean(stringOf(page["title"]), TITLE_LIMIT)
            if (title.isEmpty()) return@mapNotNull null
            val url = normalizeUrl(stringOf(page["fullurl"])) ?: return@mapNotNull null
            val excerpt = clean(stringOf(page["extract"]), EXCERPT_LIMIT)
            story(source, url, title, excerpt, published = "", topic = WIKI_TOPIC)
        }.distinctBy { it.id }.take(MAX_ITEMS)
    }

    private fun rssStory(item: Element, source: String, fallbackTopic: String, now: Long): DiscoveryStory? {
        val url = normalizeUrl(rssLink(item)) ?: return null
        val title = clean(childText(item, "title"), TITLE_LIMIT)
        if (title.isEmpty()) return null
        val rawDate = childText(item, "pubDate").ifBlank { childText(item, "date") }
            .ifBlank { childText(item, "published") }.ifBlank { childText(item, "updated") }
        val published = publishedDate(rawDate, now) ?: return null
        val rawExcerpt = childText(item, "description").ifBlank { childText(item, "encoded") }
            .ifBlank { childText(item, "summary") }
        val excerpt = clean(rawExcerpt, EXCERPT_LIMIT)
        return story(source, url, title, excerpt, published, topicFor(item, fallbackTopic))
    }

    private fun atomStory(entry: Element, source: String, fallbackTopic: String, now: Long): DiscoveryStory? {
        val url = normalizeUrl(atomLink(entry)) ?: return null
        val title = clean(childText(entry, "title"), TITLE_LIMIT)
        if (title.isEmpty()) return null
        val rawDate = childText(entry, "published").ifBlank { childText(entry, "updated") }
            .ifBlank { childText(entry, "issued") }
        val published = publishedDate(rawDate, now) ?: return null
        val rawExcerpt = childText(entry, "summary").ifBlank { childText(entry, "content") }
        val excerpt = clean(rawExcerpt, EXCERPT_LIMIT)
        return story(source, url, title, excerpt, published, topicFor(entry, fallbackTopic))
    }

    private fun story(
        source: String,
        url: String,
        title: String,
        excerpt: String,
        published: String,
        topic: String,
    ): DiscoveryStory = DiscoveryStory(
        id = Hashing.sha256Hex(url),
        source = source,
        title = title,
        excerpt = excerpt,
        url = url,
        published = published,
        topic = topic,
    )

    private fun normalizeUrl(raw: String): String? {
        val value = raw.trim()
        if (!DiscoverySources.validArticle(value)) return null
        val url = value.toHttpUrlOrNull() ?: return null
        return url.newBuilder().fragment(null).build().toString()
    }

    private fun rssLink(item: Element): String {
        val links = item.children().filter { localName(it) == "link" }
        links.firstOrNull { it.text().isNotBlank() }?.let { return it.text() }
        links.firstOrNull { element ->
            val rel = attr(element, "rel")
            attr(element, "href").isNotBlank() && (rel.isBlank() || rel.equals("alternate", ignoreCase = true))
        }?.let { return attr(it, "href") }
        return childText(item, "guid")
    }

    private fun atomLink(entry: Element): String {
        val links = entry.children().filter { localName(it) == "link" }
        links.firstOrNull { element ->
            val rel = attr(element, "rel")
            attr(element, "href").isNotBlank() && (rel.isBlank() || rel.equals("alternate", ignoreCase = true))
        }?.let { return attr(it, "href") }
        links.firstOrNull { attr(it, "href").isNotBlank() }?.let { return attr(it, "href") }
        return links.firstOrNull { it.text().isNotBlank() }?.text().orEmpty()
    }

    private fun topicFor(item: Element, fallback: String): String {
        val category = item.children().firstOrNull { localName(it) == "category" }
        val raw = if (category == null) "" else attr(category, "term").ifBlank { attr(category, "label") }.ifBlank { category.text() }
        val cleaned = clean(raw, TOPIC_LIMIT + 1)
        return if (cleaned.length in 1..TOPIC_LIMIT && !cleaned.startsWith("http", ignoreCase = true)) cleaned else fallback
    }

    private fun feedTopic(doc: Document): String {
        val channel = descendants(doc, "channel").firstOrNull() ?: doc.children().firstOrNull() ?: return DEFAULT_TOPIC
        val cleaned = clean(childText(channel, "title"), TOPIC_LIMIT + 1)
        return if (cleaned.length in 1..TOPIC_LIMIT) cleaned else DEFAULT_TOPIC
    }

    /** Returns the ISO date for [raw], "" when it cannot be parsed, or null when it is too old or in the future. */
    private fun publishedDate(raw: String, now: Long): String? {
        if (raw.isBlank()) return ""
        val date = parseDate(raw) ?: return ""
        val today = Instant.ofEpochMilli(now).atOffset(ZONE).toLocalDate()
        if (date.isBefore(today.minusDays(FRESH_DAYS)) || date.isAfter(today.plusDays(FUTURE_DAYS))) return null
        return date.toString()
    }

    private fun parseDate(raw: String): LocalDate? {
        val value = raw.trim().replace(WHITESPACE, " ")
        if (value.isEmpty()) return null
        attempt { OffsetDateTime.parse(value, RFC_1123).toLocalDate() }?.let { return it }
        attempt { ZonedDateTime.parse(value, RFC_1123).toLocalDate() }?.let { return it }
        attempt { OffsetDateTime.parse(value).toLocalDate() }?.let { return it }
        attempt { ZonedDateTime.parse(value).toLocalDate() }?.let { return it }
        attempt { Instant.parse(value).atOffset(ZONE).toLocalDate() }?.let { return it }
        attempt { LocalDateTime.parse(value).toLocalDate() }?.let { return it }
        attempt { LocalDate.parse(value) }?.let { return it }
        for (pattern in LOCAL_PATTERNS) {
            attempt { LocalDateTime.parse(value, pattern).toLocalDate() }?.let { return it }
        }
        return null
    }

    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (_: DateTimeParseException) {
        // An unparseable date is reported as absent; callers keep the item with an empty date.
        null
    }

    /** Strips HTML, collapses whitespace, redacts credential-shaped text and limits length. */
    internal fun clean(raw: String, limit: Int): String {
        if (raw.isBlank()) return ""
        val decoded = Jsoup.parse(raw.take(RAW_LIMIT)).text()
        val plain = if (decoded.indexOf('<') >= 0) Jsoup.parse(decoded).text() else decoded
        val safe = ToolDataPrivacy.redactText(plain).replace(WHITESPACE, " ").filterNot(Char::isISOControl).trim()
        return safe.takeSafely(limit).trim()
    }

    private fun String.takeSafely(limit: Int): String {
        if (length <= limit) return this
        val cut = if (Character.isHighSurrogate(this[limit - 1])) limit - 1 else limit
        return substring(0, cut)
    }

    private fun descendants(parent: Element, name: String): List<Element> =
        parent.allElements.filter { it !== parent && localName(it) == name }

    private fun localName(element: Element): String =
        element.tagName().substringAfterLast(':').lowercase(Locale.ROOT)

    private fun childText(parent: Element, name: String): String =
        parent.children().firstOrNull { localName(it).equals(name, ignoreCase = true) }?.text().orEmpty().trim()

    private fun attr(element: Element, name: String): String =
        element.attributes().asList().firstOrNull { it.key.substringAfterLast(':').equals(name, ignoreCase = true) }
            ?.value.orEmpty().trim()

    private fun stringOf(element: JsonElement?): String =
        (element as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
}
