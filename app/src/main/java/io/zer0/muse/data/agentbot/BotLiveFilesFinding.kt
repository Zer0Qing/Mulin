package io.zer0.muse.data.agentbot

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.ByteArrayInputStream

internal data class BotLiveFilesFinding private constructor(
    val url: String,
    val locator: String,
    val text: String,
    val observedAt: String,
) {
    fun sameLocation(other: BotLiveFilesFinding) = url == other.url && locator == other.locator

    companion object {
        private val locatorPattern = Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}")
        private val json = Json { prettyPrint = true }
        const val MAX_KEYWORD = 120
        private const val MAX_OBSERVED = 16_000
        private const val MAX_EXCERPT = 320

        fun capture(url: String, locator: String, text: String, observedAt: String): BotLiveFilesFinding? {
            if (BotLiveWebRoutes.safeUrl(url)?.toString() != url || !locatorPattern.matches(locator)) return null
            val readable = text.take(MAX_OBSERVED).filter { !it.isISOControl() || it.isWhitespace() }.trim()
            return readable.takeIf(String::isNotEmpty)?.let { BotLiveFilesFinding(url, locator, it, observedAt) }
        }

        fun filter(findings: List<BotLiveFilesFinding>, rawKeyword: String): List<BotLiveFilesFinding> {
            val keyword = rawKeyword.trim()
            if (keyword.length !in 1..MAX_KEYWORD || keyword.any(Char::isISOControl)) return emptyList()
            return findings.mapNotNull { finding ->
                val match = finding.text.indexOf(keyword, ignoreCase = true)
                if (match < 0) {
                    null
                } else {
                    val start = (match - MAX_EXCERPT / 3).coerceAtLeast(0)
                    val end = (start + MAX_EXCERPT).coerceAtMost(finding.text.length)
                    finding.copy(text = finding.text.substring(start, end))
                }
            }
        }

        fun encode(findings: List<BotLiveFilesFinding>, keyword: String): String {
            val records = findings.map { finding ->
                JsonObject(
                    mapOf(
                        "url" to JsonPrimitive(finding.url),
                        "location" to JsonPrimitive(finding.locator),
                        "observedAt" to JsonPrimitive(finding.observedAt),
                        "excerpt" to JsonPrimitive(finding.text),
                    ),
                )
            }
            return json.encodeToString(
                JsonObject.serializer(),
                JsonObject(
                    mapOf(
                        "keyword" to JsonPrimitive(keyword.trim()),
                        "sources" to JsonArray(records),
                    ),
                ),
            )
        }

        fun decode(text: String): List<BotLiveFilesFinding> {
            val document = runCatching { json.parseToJsonElement(text) }.getOrNull() as? JsonObject
                ?: return emptyList()
            val records = document["sources"] as? JsonArray ?: return emptyList()
            if (records.size !in 1..16) return emptyList()
            return records.map { entry ->
                val item = entry as? JsonObject ?: return emptyList()
                val url = item["url"] as? JsonPrimitive ?: return emptyList()
                val location = item["location"] as? JsonPrimitive ?: return emptyList()
                val excerpt = item["excerpt"] as? JsonPrimitive ?: return emptyList()
                val observed = item["observedAt"] as? JsonPrimitive ?: return emptyList()
                if (!url.isString || !location.isString || !excerpt.isString || !observed.isString ||
                    runCatching { java.time.Instant.parse(observed.content) }.getOrNull() == null
                ) {
                    return emptyList()
                }
                capture(url.content, location.content, excerpt.content, observed.content) ?: return emptyList()
            }
        }
    }
}

internal class BotLiveFilesBytes(private val bytes: ByteArray) : BotLiveDeliveryTransfer {
    private val cancelled = java.util.concurrent.atomic.AtomicBoolean()

    override fun open(): BotLiveDeliveryBody {
        if (cancelled.get()) rejectBotLiveDelivery(BotLiveDeliveryFailure.INTERRUPTED)
        return BotLiveDeliveryBody(ByteArrayInputStream(bytes), bytes.size.toLong())
    }

    override fun cancel() {
        cancelled.set(true)
    }
}
