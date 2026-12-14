package io.zer0.muse.data.agentbot

import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

internal data class BotLiveDateRange(
    val startInclusive: LocalDate,
    val endExclusive: LocalDate,
    val zoneId: ZoneId,
) {
    val startInstant: Instant get() = startInclusive.atStartOfDay(zoneId).toInstant()
    val endInstant: Instant get() = endExclusive.atStartOfDay(zoneId).toInstant()
}

internal enum class BotLiveRelativePeriod(vararg val phrases: String) {
    LAST_MONTH(
        "上个月", "上個月", "上月", "last month", "先月", "지난달", "지난 달",
        "le mois dernier", "mois dernier", "letzten monat", "el mes pasado", "mes pasado",
        "mês passado", "прошлый месяц",
    ),
    THIS_MONTH(
        "这个月", "這個月", "本月", "当月", "當月", "this month", "今月", "이번 달",
        "ce mois-ci", "diesen monat", "este mes", "este mês", "текущий месяц",
    ),
    LAST_WEEK(
        "上个星期", "上個星期", "上个礼拜", "上個禮拜", "上星期", "上礼拜", "上禮拜", "上周", "上週",
        "last week", "先週", "지난주", "지난 주", "la semaine dernière", "semaine dernière",
        "letzte woche", "la semana pasada", "semana pasada", "semana passada", "прошлая неделя",
    ),
    THIS_WEEK(
        "这个星期", "這個星期", "本星期", "这周", "這週", "这週", "本周", "本週", "this week",
        "今週", "이번 주", "cette semaine", "diese woche", "esta semana", "текущая неделя",
    ),
    NEXT_MONTH(
        "下个月", "下個月", "下月", "next month", "来月", "다음 달", "le mois prochain",
        "nächsten monat", "el mes próximo", "próximo mês", "следующий месяц",
    ),
    NEXT_WEEK(
        "下星期", "下周", "下週", "next week", "来週", "다음 주", "la semaine prochaine",
        "nächste woche", "la próxima semana", "próxima semana", "следующая неделя",
    ),
    YESTERDAY("昨天", "昨日", "yesterday", "きのう", "어제", "hier", "gestern", "ayer", "ontem", "вчера"),
    TODAY("今天", "今日", "today", "きょう", "오늘", "aujourd'hui", "heute", "hoy", "hoje", "сегодня"),
}

internal object BotLivePeriods {
    private val phrases = BotLiveRelativePeriod.entries.flatMap { period -> period.phrases.map { it to period } }
    internal val periodPattern = phrases.map { it.first }.sortedByDescending { it.length }
        .joinToString("|") { Regex.escape(it) }
    private val periodWord = Regex(
        """(?<![a-z])(?:$periodPattern)(?![a-z])""",
        RegexOption.IGNORE_CASE,
    )
    private val negatedOrRolling = Regex(
        """(?:不要|不用|不是|别用|別用|排除|之前|以后|以後|以来|以來|截至|至今|^近|^最近|月[初底末]|[上下中]旬|第[一二三四五]周|\b(?:not|except|excluding|before|after|since|until|through|prior to|to date|so far|ago|rolling|pas|nicht|no)\b)""",
        RegexOption.IGNORE_CASE,
    )

    fun recognize(text: String): BotLiveRelativePeriod? {
        val normalized = normalizeBotLiveText(text)
        return phrases.firstOrNull { (phrase, _) -> phrase.equals(normalized, ignoreCase = true) }?.second
    }

    fun parse(text: String, clock: Clock, zoneId: ZoneId): BotLiveDateRange? {
        val periods = BotLiveIntentText.clauses(text)
            .filter { it.isDirect && !negatedOrRolling.containsMatchIn(it.text) }
            .flatMap { clause -> periodWord.findAll(clause.text).mapNotNull { recognize(it.value) }.toList() }
            .distinct()
        return periods.singleOrNull()?.let { resolve(it, clock, zoneId) }
    }

    fun resolve(period: BotLiveRelativePeriod, clock: Clock, zoneId: ZoneId): BotLiveDateRange {
        val today = LocalDate.now(clock.withZone(zoneId))
        val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val firstOfMonth = today.withDayOfMonth(1)
        val (start, end) = when (period) {
            BotLiveRelativePeriod.LAST_MONTH -> firstOfMonth.minusMonths(1) to firstOfMonth
            BotLiveRelativePeriod.THIS_MONTH -> firstOfMonth to firstOfMonth.plusMonths(1)
            BotLiveRelativePeriod.NEXT_MONTH -> firstOfMonth.plusMonths(1) to firstOfMonth.plusMonths(2)
            BotLiveRelativePeriod.LAST_WEEK -> monday.minusWeeks(1) to monday
            BotLiveRelativePeriod.THIS_WEEK -> monday to monday.plusWeeks(1)
            BotLiveRelativePeriod.NEXT_WEEK -> monday.plusWeeks(1) to monday.plusWeeks(2)
            BotLiveRelativePeriod.YESTERDAY -> today.minusDays(1) to today
            BotLiveRelativePeriod.TODAY -> today to today.plusDays(1)
        }
        return BotLiveDateRange(start, end, zoneId)
    }
}
