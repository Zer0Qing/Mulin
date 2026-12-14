package io.zer0.muse.schedule

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Locale

internal data class Ui107ScheduleDraft(
    val title: String,
    val prompt: String,
    val interval: String,
    val expression: String,
    val onceAt: Long,
    val notify: Boolean,
)

internal object Ui107ScheduleRequest {
    const val MAX_LENGTH = 300

    private val dayNames = listOf(
        "sunday|domingo|日曜日?|일요일|воскресенье",
        "monday|lunes|月曜日?|월요일|понедельник",
        "tuesday|martes|terça(?:-feira)?|火曜日?|화요일|вторник",
        "wednesday|miércoles|quarta(?:-feira)?|水曜日?|수요일|среду",
        "thursday|jueves|quinta(?:-feira)?|木曜日?|목요일|четверг",
        "friday|viernes|sexta(?:-feira)?|金曜日?|금요일|пятницу",
        "saturday|sábado|土曜日?|토요일|субботу",
    ).map { Regex(it, RegexOption.IGNORE_CASE) }
    private val weekdays = Regex(
        "每(?:个)?工作日|工作日|weekdays|every weekday|entre semana|días laborables|nos dias úteis|平日(?:の)?|평일|по будням",
        RegexOption.IGNORE_CASE,
    )
    private val daily = Regex(
        "每天|每日|daily|every day|cada día|todos los días|todos os dias|毎日(?:の)?|매일|каждый день|ежедневно",
        RegexOption.IGNORE_CASE,
    )
    private val today = Regex("今天|今日(?:の)?|today|hoy|hoje|오늘|сегодня", RegexOption.IGNORE_CASE)
    private val tomorrow = Regex("明天|明日(?:の)?|tomorrow|mañana|amanhã|내일|завтра", RegexOption.IGNORE_CASE)
    private val isoDate = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val weeklyPrefix = Regex("^(?:每周|every\\s+|cada\\s+|toda\\s+|毎週|매주\\s*|каждый\\s+|каждую\\s+)", RegexOption.IGNORE_CASE)
    private val chineseDay = "日一二三四五六"
    private val timeAndTask = Regex(
        """^(.+?)\s*(?:(?:at|a las|às|в)\s+)?(凌晨|早上|上午|中午|下午|傍晚|晚上)?\s*([0-9]{1,2})(?:(?::|：)([0-9]{2})|\s*点(?:\s*([0-9]{1,2})\s*分)?)\s*(?:[,，、]\s*|\s+|(?=\p{IsHan}))(\S.*)$""",
        RegexOption.IGNORE_CASE,
    )
    private val notifySuffix = Regex(
        """[,，、.。]\s*(?:完成后(?:通知|提醒)我|(?:then )?notify me(?: when done)?|avísame al terminar|avise-me ao terminar|完了したら通知して|완료되면 알려 줘|сообщи о завершении)[.!。！]?$""",
        RegexOption.IGNORE_CASE,
    )
    private val chineseRequest = Regex("^(?:请(?:小聆)?|让小聆)\\s*")

    fun parse(raw: String, now: Instant, zone: ZoneId): Ui107ScheduleDraft? {
        val input = raw.trim()
        if (input.length !in 1..MAX_LENGTH) return null
        val match = timeAndTask.matchEntire(input) ?: return null
        val (prefix, period, rawHour, colonMinutes, pointMinutes, taskText) = match.destructured
        val hour = resolveHour(rawHour.toInt(), period) ?: return null
        val minute = colonMinutes.ifEmpty { pointMinutes }.ifEmpty { "0" }.toInt()
        if (minute !in 0..59) return null

        val notify = notifySuffix.containsMatchIn(taskText)
        val prompt = taskText.replace(notifySuffix, "").replace(chineseRequest, "").trim().trimEnd('。', '！', '.', '!').trim()
        if (prompt.isEmpty() || prompt.none(Char::isLetterOrDigit)) return null
        val title = prompt.take(45).trimEnd()
        val rule = prefix.trim().lowercase(Locale.ROOT)
        val day = weeklyDay(rule)
        val firstDate = now.atZone(zone).toLocalDate()
        return when {
            daily.matches(rule) -> Ui107ScheduleDraft(title, prompt, "daily", "$minute $hour * * *", 0L, notify)
            weekdays.matches(rule) -> Ui107ScheduleDraft(title, prompt, "cron", "$minute $hour * * 1-5", 0L, notify)
            day != null -> Ui107ScheduleDraft(title, prompt, "weekly", "$minute $hour * * $day", 0L, notify)
            else -> {
                val date = when {
                    today.matches(rule) -> firstDate
                    tomorrow.matches(rule) -> firstDate.plusDays(1)
                    isoDate.matches(rule) -> parseDate(rule) ?: return null
                    else -> return null
                }
                val local = date.atTime(LocalTime.of(hour, minute))
                val offset = zone.rules.getValidOffsets(local).singleOrNull() ?: return null
                val at = local.toInstant(offset).takeIf { it.isAfter(now) } ?: return null
                Ui107ScheduleDraft(title, prompt, "once", "", at.toEpochMilli(), notify)
            }
        }
    }

    private fun weeklyDay(rule: String): Int? {
        val prefix = weeklyPrefix.find(rule) ?: return null
        val day = rule.removeRange(prefix.range).trim()
        if (prefix.value == "每周") return chineseDay.indexOf(day.replace('天', '日')).takeIf { day.length == 1 && it >= 0 }
        return dayNames.indexOfFirst { it.matches(day.removeSuffix("の")) }.takeIf { it >= 0 }
    }

    private fun parseDate(value: String): LocalDate? {
        return try {
            LocalDate.parse(value)
        } catch (_: DateTimeException) {
            // An invalid calendar date must be edited before it can become a draft.
            null
        }
    }

    private fun resolveHour(hour: Int, period: String): Int? {
        return when (period) {
            "" -> hour.takeIf { it in 0..23 }
            "凌晨", "早上", "上午" -> when (hour) {
                12 -> 0
                in 0..11 -> hour
                else -> null
            }
            "中午" -> when (hour) {
                11, 12, 13 -> hour
                1 -> 13
                else -> null
            }
            "下午", "傍晚", "晚上" -> when (hour) {
                in 1..11 -> hour + 12
                in 12..23 -> hour
                else -> null
            }
            else -> null
        }
    }
}
