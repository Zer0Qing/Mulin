package io.zer0.muse.data.proactive

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.BriefingSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Serializable
internal data class FollowUpEvidence(
    val source: BriefingSource,
    val eventStart: String? = null,
    val eventEnd: String? = null,
    val branchId: String? = null,
    val topic: String = "",
    val stage: String = "",
) {
    fun asSourceRef(): String = PREFIX + AppJson.encodeToString(serializer(), this)

    companion object {
        private const val PREFIX = "followup:"

        fun isPresent(value: String?): Boolean = value?.startsWith(PREFIX) == true

        fun fromSourceRef(value: String?): FollowUpEvidence? {
            if (value == null || !isPresent(value)) return null
            return try {
                AppJson.decodeFromString(serializer(), value.removePrefix(PREFIX))
            } catch (error: SerializationException) {
                Logger.w("ConversationFollowUp", "Could not read follow-up source", error)
                null
            }
        }
    }
}

internal data class FollowUpPlan(
    val topic: String,
    val stage: String,
    val seed: String,
    val triggerAt: Long?,
    val expiresAt: Long,
    val eventStart: LocalDate? = null,
    val eventEnd: LocalDate? = null,
    val status: ThoughtStatus = ThoughtStatus.OPEN,
)

internal object ConversationFollowUp {
    private val exam = Regex("考试|测验|\\b(?:exam|midterm|finals)\\b", RegexOption.IGNORE_CASE)
    private val travel = Regex("武汉|行程|出差|旅行|\\b(?:Wuhan|trip)\\b", RegexOption.IGNORE_CASE)
    private val travelIntent = Regex("去|回|返|到|行程|出差|旅行|\\b(?:go|going|return|trip|leave)\\b", RegexOption.IGNORE_CASE)
    private val cancel = Regex("取消(?:了|行程|考试)?|不考了|不去了|\\bcancell?ed\\b", RegexOption.IGNORE_CASE)
    private val done = Regex("考完了|回来了|已结束|已经结束|已经回来|\\b(?:finished|got back)\\b", RegexOption.IGNORE_CASE)
    private val unsupported = Regex("不是取消|没取消|还没取消|没有取消|不取消|没有考完|还没考完|还没回来|没有考试|没考试|(?:吗|么)[？?\\s]*$|[?？]$")
    private val timeTokens = Regex("\\d{4}-\\d{2}-\\d{2}|\\d{1,2}月\\d{1,2}[日号]|前天|昨天|今天|明天|后天|(?:下|本|这)?(?:周|星期)[一二三四五六日天]")
    private val homebound = Regex("回程|回来|回家|返回|返程|\\breturn\\b", RegexOption.IGNORE_CASE)
    private const val DAY_MS = 86_400_000L

    fun isManagedTopic(text: String): Boolean = exam.containsMatchIn(text) ||
        (travel.containsMatchIn(text) && travelIntent.containsMatchIn(text))

    fun derive(text: String, saidAt: Long, zone: ZoneId): List<FollowUpPlan> {
        val statement = text.trim()
        if (statement.isEmpty() || unsupported.containsMatchIn(statement)) return emptyList()
        val topic = when {
            exam.containsMatchIn(statement) -> "exam"
            travel.containsMatchIn(statement) && travelIntent.containsMatchIn(statement) -> "travel"
            else -> return emptyList()
        }
        val english = !statement.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN }
        if (cancel.containsMatchIn(statement) || done.containsMatchIn(statement)) {
            val status = if (cancel.containsMatchIn(statement)) ThoughtStatus.DROPPED else ThoughtStatus.DONE
            return listOf("before", "after").map { FollowUpPlan(topic, it, "", null, saidAt, status = status) }
        }
        val today = Instant.ofEpochMilli(saidAt).atZone(zone).toLocalDate()
        val groundedStatement = if (topic == "exam") {
            statement.split('，', ',', '。', '；', ';', '\n').firstOrNull { exam.containsMatchIn(it) }.orEmpty()
        } else {
            statement
        }
        val dates = timeTokens.findAll(groundedStatement).mapNotNull { resolveDate(it.value, today) }.distinct().toList()
        val start = dates.firstOrNull()
        if (start != null && start < today) return emptyList()
        val end = dates.lastOrNull()?.takeIf { it != start && it >= today && start != null && it > start }
            ?: start?.takeIf { homebound.containsMatchIn(statement) }
        val beforeText = when {
            english && topic == "exam" -> "Ask how exam preparation is going. Keep the date as stated by the user."
            english -> "Ask if the user would like help preparing for the trip."
            topic == "exam" -> "问问考试准备得怎么样，时间沿用用户自己的说法。"
            else -> "问问这次出行还有什么需要准备。"
        }
        fun LocalDate.atStart() = atStartOfDay(zone).toInstant().toEpochMilli()
        val opens = start?.minusDays(2)?.atStart()?.coerceAtLeast(saidAt)
        val closes = start?.plusDays(1)?.atStart() ?: saidAt + 7L * DAY_MS
        val before = FollowUpPlan(topic, "before", beforeText, opens, closes, start, end)
        if (topic != "travel") return listOf(before)
        if (end == null) return listOf(before, FollowUpPlan(topic, "after", "", null, saidAt, status = ThoughtStatus.DROPPED))
        val afterText = if (english) {
            "Ask how the trip went, without assuming it took place or that the user has returned."
        } else {
            "问问这趟行程后来怎么样，让用户自己说明有没有成行或返回。"
        }
        val after = FollowUpPlan(topic, "after", afterText, end.plusDays(1).atStart(), end.plusDays(3).atStart(), start, end)
        return listOf(before, after)
    }

    private fun resolveDate(token: String, today: LocalDate): LocalDate? = when (token) {
        "前天" -> today.minusDays(2)
        "昨天" -> today.minusDays(1)
        "今天" -> today
        "明天" -> today.plusDays(1)
        "后天" -> today.plusDays(2)
        else -> when {
            '-' in token -> runCatching { LocalDate.parse(token) }.getOrNull()
            '月' in token -> {
                val month = token.substringBefore('月').toInt()
                val day = token.substringAfter('月').dropLast(1).toInt()
                runCatching { LocalDate.of(today.year, month, day) }.getOrNull()
            }
            else -> {
                val dayNum = "一二三四五六日".indexOf(token.last().let { if (it == '天') '日' else it }) + 1
                val currentWeek = today.minusDays((today.dayOfWeek.value - 1).toLong())
                val day = currentWeek.plusDays((dayNum - 1).toLong())
                when {
                    token.startsWith("下") -> day.plusWeeks(1)
                    token.startsWith("本") || token.startsWith("这") -> day
                    day >= today -> day
                    else -> day.plusWeeks(1)
                }
            }
        }
    }
}
