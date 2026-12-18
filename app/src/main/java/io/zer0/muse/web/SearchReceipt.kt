package io.zer0.muse.web

import java.net.URI
import java.net.URISyntaxException

internal data class SearchReceiptItem(val title: String, val url: String, val domain: String, val snippet: String)

/** Old receipts have no source line. A partial parse must not hide the original result. */
internal object SearchReceipt {
    private val heading = Regex("""^\[(\d{1,3})\]\s+(.+)$""")
    private val summary = Regex("""^(?:摘要|Snippet|Summary)[:：]\s*(.*)$""", RegexOption.IGNORE_CASE)

    fun parse(result: String): List<SearchReceiptItem> {
        if (result.length !in 1..131072) return emptyList()
        val lines = result.lines()
        val items = mutableListOf<SearchReceiptItem>()
        for ((index, line) in lines.withIndex()) {
            val match = heading.matchEntire(line.trim()) ?: continue
            if (items.size >= 50 || match.groupValues[1].toIntOrNull() != items.size + 1) return emptyList()
            val urlLine = lines.getOrNull(index + 1)?.trim() ?: return emptyList()
            if (!urlLine.startsWith("URL:")) return emptyList()
            val url = urlLine.removePrefix("URL:").trim()
            val uri = try {
                URI(url)
            } catch (invalid: URISyntaxException) {
                return emptyList()
            }
            val domain = uri.host ?: return emptyList()
            if (uri.scheme !in setOf("https", "http") || uri.rawUserInfo != null) return emptyList()
            val title = match.groupValues[2].trim()
            if (title.isEmpty()) return emptyList()
            val snippet = (index + 2..index + 3).firstNotNullOfOrNull { position ->
                lines.getOrNull(position)?.trim()?.let { summary.matchEntire(it)?.groupValues?.get(1) }
            }.orEmpty()
            items.add(SearchReceiptItem(title, url, domain.removePrefix("www."), snippet))
        }
        return items
    }
}
