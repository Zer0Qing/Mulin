package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import java.util.UUID

internal class ToolPkgVisits(private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    data class Owner(val pkg: String, val identity: String, val source: String, val revision: Int, val permissionRevision: Int)
    private data class Visit(val owner: Owner, val links: List<String>, val images: List<String>, val expires: Long)
    private val history = linkedMapOf<String, Visit>()

    fun resolve(owner: Owner, args: JsonObject, download: Boolean): String {
        val link = args.int("link_number")
        val image = args.int("image_number")
        val key = args.string("visit_key")
        if (key == null) {
            require(link == null && image == null) { "A visit key is required" }
            return requireNotNull(args.string("url")) { "A URL is required" }
        }
        require((link == null) != (image == null) && (download || image == null)) { "Choose one visit link" }
        val visit = synchronized(history) { history[key]?.takeIf { it.owner == owner && it.expires > now() } }
        requireNotNull(visit) { "Visit key is unavailable for this source" }
        return requireNotNull(if (image != null) visit.images.getOrNull(image - 1) else visit.links.getOrNull(requireNotNull(link) - 1)) {
            "Visit link number is out of range"
        }
    }

    fun parse(owner: Owner, response: JsonObject, args: JsonObject): JsonObject {
        val code = requireNotNull(response.int("statusCode"))
        check(code in 200..299) { "Visit failed: $code" }
        val url = requireNotNull(response.string("url"))
        val body = requireNotNull(response.string("content"))
        val document = Jsoup.parse(body, url)
        document.select("script, style, template, noscript").remove()
        val links = document.select("a[href]").asSequence().mapNotNull { link ->
            safeLink(link.absUrl("href"))?.let { it to link.text().take(256) }
        }.distinctBy { it.first }.take(MAX_LINKS).toList()
        val images = if (args.bool("include_image_links")) {
            document.select("img[src]").asSequence()
                .mapNotNull { safeLink(it.absUrl("src")) }.distinct().take(MAX_LINKS).toList()
        } else {
            emptyList()
        }
        val key = UUID.randomUUID().toString()
        synchronized(history) {
            val time = now()
            history.entries.removeAll { it.value.expires <= time }
            if (history.size == MAX_VISITS) history.remove(history.keys.first())
            history[key] = Visit(owner, links.map { it.first }, images, time + EXPIRY_MS)
        }
        val text = document.selectFirst("main, article")?.wholeText() ?: document.body().wholeText()
        val content = text.trim()
        return buildJsonObject {
            put("url", url)
            put("title", document.title().take(512))
            put("content", content.take(MAX_TEXT))
            put("contentTruncated", content.length > MAX_TEXT)
            put("originalContentLength", content.length)
            put("visitKey", key)
            put(
                "metadata",
                buildJsonObject {
                    document.select("meta[name=description], meta[name=author], meta[property=og:description]").forEach {
                        put(it.attr("name").ifBlank { it.attr("property") }, it.attr("content").take(1024))
                    }
                },
            )
            put(
                "links",
                buildJsonArray {
                    links.forEach { (link, label) ->
                        add(
                            buildJsonObject {
                                put("url", link)
                                put("text", label)
                            },
                        )
                    }
                },
            )
            if (args.bool("include_image_links")) put("imageLinks", buildJsonArray { images.forEach { add(JsonPrimitive(it)) } })
        }
    }

    fun request(url: String, args: JsonObject): JsonObject = buildJsonObject {
        put("url", url)
        val headers = (args["headers"] as? JsonObject).orEmpty()
        val agent = args.string("user_agent")?.takeIf(String::isNotBlank)
        put(
            "headers",
            buildJsonObject {
                headers.forEach { (key, value) -> if (agent == null || !key.equals("User-Agent", true)) put(key, value) }
                if (agent != null) {
                    put("User-Agent", agent)
                } else if (headers.keys.none { it.equals("User-Agent", true) } && args.string("user_agent_preset") != null) {
                    val mobile = args.string("user_agent_preset")?.lowercase() in setOf("android", "mobile_android", "mobile")
                    put("User-Agent", if (mobile) "Mozilla/5.0 (Linux; Android) Mulin" else "Mozilla/5.0 Mulin")
                }
            },
        )
    }

    private fun safeLink(value: String): String? = value.toHttpUrlOrNull()
        ?.takeIf { it.username.isEmpty() && it.password.isEmpty() && value.length <= 2048 }?.toString()

    companion object {
        private const val MAX_LINKS = 100
        private const val MAX_VISITS = 24
        private const val MAX_TEXT = 12_000
        private const val EXPIRY_MS = 5 * 60_000L
    }
}
