package io.zer0.muse.data.agentbot

import android.content.ContentResolver
import android.net.Uri
import java.time.Clock
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

internal data class BotLiveFilesScope(
    val month: YearMonth?,
    val region: String?,
    val requiresNewRange: Boolean,
    val allowedMonths: Set<YearMonth> = emptySet(),
) {
    fun accepts(sales: BotLiveDeliverySalesScope): Boolean =
        !requiresNewRange && sales.valid() && (month == null || month == sales.month) &&
            (allowedMonths.isEmpty() || sales.month in allowedMonths) &&
            (region == null || namesMatch(region, sales.region))

    companion object {
        private val isoMonth = Regex("""(?<![\d-])([0-9]{4}-[0-9]{2})(?![\d-])""")
        private val chineseMonth = Regex("""([0-9]{4})年\s*([0-9]{1,2})月(?!\s*[0-9]{1,2}日)""")
        private val dateOrRange = Regex(
            """[0-9]{4}-[0-9]{2}-[0-9]{2}|[0-9]{4}年\s*[0-9]{1,2}月\s*[0-9]{1,2}日|月[初中底末]|[上下中]旬|截至|至今|(?:最近|过去|近)\s*[0-9一二三四五六七八九十]+\s*(?:个?月|天|日|周)|month.to.date|to date|rolling|(?:last|past)\s+[0-9]+\s+(?:days?|weeks?|months?)""",
            RegexOption.IGNORE_CASE,
        )
        private val relative = Regex(BotLivePeriods.periodPattern, RegexOption.IGNORE_CASE)
        private val webAddress = Regex("""(?i)https?://[^\s,，。；！？<>]+""")
        private val bareMonth = Regex("""(?<![0-9])(?:0?[1-9]|1[0-2])\s*月""")
        private val comparison = Regex(
            """对比|比較|比对|比较|\bcompare\b|comparar|сравни|비교""",
            RegexOption.IGNORE_CASE,
        )
        private val rangeConnector = Regex("""至|到|–|—|\b(?:through|until|between)\b""", RegexOption.IGNORE_CASE)
        private val exclude = Regex(
            """(?:排除|不含|不包括|不查|不要|except\s+|excluding\s+)\s*(?:华东|華東|华南|華南|华北|華北|华中|華中|西南|西北|东北|東北|全国|全國|(?:east|south|north|central|southwest|northwest|northeast) china|nationwide)""",
            RegexOption.IGNORE_CASE,
        )
        private val regionNames = Regex(
            "华东|華東|华南|華南|华北|華北|华中|華中|西南|西北|东北|東北|全国|全國|" +
                "\\b(?:east|south|north|central|southwest|northwest|northeast) china\\b|\\bnationwide\\b",
            RegexOption.IGNORE_CASE,
        )

        fun from(messages: List<BotLiveActionSource>, zone: ZoneId = ZoneId.systemDefault()): BotLiveFilesScope {
            var month: YearMonth? = null
            var allowedMonths = emptySet<YearMonth>()
            var region: String? = null
            var ambiguousPeriod = false
            var ambiguousRegion = false
            for ((index, message) in messages.withIndex()) {
                val text = webAddress.replace(message.text, " ")
                val intent = BotLiveIntents.parse(text, emptyList())
                val amendments = intent.scopeChanges.associate { it.field to it.value }
                val proposedPeriod = amendments[BotLiveScopeField.PERIOD] ?: text.takeIf { index == 0 }
                if (proposedPeriod != null) {
                    val clock = Clock.fixed(Instant.ofEpochMilli(message.createdAt), zone)
                    val range = BotLivePeriods.parse(proposedPeriod, clock, zone)
                    val rangeMonth = range?.let {
                        YearMonth.from(it.startInclusive).takeIf { candidate ->
                            candidate.atDay(1) == it.startInclusive &&
                                candidate.plusMonths(1).atDay(1) == it.endExclusive
                        }
                    }
                    val explicit = explicitMonths(proposedPeriod)
                    val mentionsPeriod = relative.containsMatchIn(proposedPeriod)
                    val candidate = if (mentionsPeriod) rangeMonth else explicit.singleOrNull()
                    val hasRange = dateOrRange.containsMatchIn(proposedPeriod)
                    val explicitComparison = explicit.size == 2 && !mentionsPeriod && !hasRange &&
                        comparison.containsMatchIn(proposedPeriod) && !rangeConnector.containsMatchIn(proposedPeriod)
                    if (explicitComparison) {
                        month = null
                        allowedMonths = explicit.toSet()
                        ambiguousPeriod = false
                    } else if (hasRange || (mentionsPeriod && explicit.isNotEmpty()) ||
                        (explicit.isEmpty() && bareMonth.containsMatchIn(proposedPeriod)) ||
                        (candidate == null && (mentionsPeriod || explicit.isNotEmpty() || index > 0))
                    ) {
                        ambiguousPeriod = true
                    } else if (candidate != null) {
                        month = candidate
                        allowedMonths = emptySet()
                        ambiguousPeriod = false
                    }
                }
                val amended = amendments[BotLiveScopeField.REGION]
                val initial = if (index == 0) {
                    regionNames.findAll(text).map { canonicalRegion(it.value) }.distinct().toList()
                } else {
                    emptyList()
                }
                if (amended != null) {
                    region = canonicalRegion(amended)
                    ambiguousRegion = false
                } else if (index == 0 && exclude.containsMatchIn(text)) {
                    ambiguousRegion = true
                } else if (initial.size == 1) {
                    region = initial.single()
                } else if (initial.size > 1) {
                    ambiguousRegion = true
                }
            }
            return BotLiveFilesScope(month, region, ambiguousPeriod || ambiguousRegion, allowedMonths)
        }

        private fun explicitMonths(text: String): List<YearMonth> {
            val iso = isoMonth.findAll(text).mapNotNull { parseMonth(it.groupValues[1]) }
            val chinese = chineseMonth.findAll(text).mapNotNull {
                parseMonth(it.groupValues[1] + "-" + it.groupValues[2].padStart(2, '0'))
            }
            return (iso + chinese).distinct().toList()
        }

        fun parseMonth(value: String): YearMonth? = value.takeIf(isoMonth::matches)?.let { runCatching { YearMonth.parse(it) }.getOrNull() }

        private fun canonicalRegion(value: String): String =
            BotLiveActionsPolicy.comparableRegion(value) ?: value.trim().lowercase(Locale.ROOT)

        private fun namesMatch(expected: String, actual: String): Boolean = canonicalRegion(expected) == canonicalRegion(actual)
    }
}

internal fun botLivePickedReport(uri: Uri, mime: String?): BotLiveDeliveryFormat? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    return when (mime?.lowercase(Locale.ROOT)) {
        "text/csv", "application/csv", "application/vnd.ms-excel" -> BotLiveDeliveryFormat.CSV
        "text/tab-separated-values" -> BotLiveDeliveryFormat.TSV
        else -> null
    }
}
