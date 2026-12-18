package io.zer0.muse.ui.common

import android.content.Context
import android.content.res.Resources
import io.zer0.common.Logger
import io.zer0.memory.fact.FactEntity
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository.Companion.BUILT_IN_ASSISTANT_NAME
import io.zer0.muse.data.dailyBriefingPlaceholders
import io.zer0.muse.data.isEmptyDailyBriefing
import java.time.LocalDate
import java.time.LocalTime

private val EventMonthDay = Regex("""(\d{1,2})[月/-](\d{1,2})""")
private val GreetingTimestampSuffix = Regex("[（(]\\s*\\u65F6\\u95F4\\s*[:：][^）)]*[）)]")
private val GreetingWhitespace = Regex("\\s+")
private val GreetingHorizontalWhitespace = Regex("[ \\t]+")
private val GreetingBlankLines = Regex("\\n{3,}")

object GreetingHelper {
    /** 首页问候区个性化提醒的单行字符预算（CJK 文本）。 */
    internal const val PERSONALIZED_HINT_MAX_LENGTH = 18

    /** 首页问候区个性化提醒的单行字符预算（拉丁/非 CJK 文本，对应约 8 词以内）。 */
    internal const val PERSONALIZED_HINT_MAX_LENGTH_LATIN = 48

    /** 按文本是否含 CJK 字符返回对应的单行个性化提醒上限。 */
    internal fun personalizedHintMaxLengthFor(text: String): Int =
        if (containsCjk(text)) PERSONALIZED_HINT_MAX_LENGTH else PERSONALIZED_HINT_MAX_LENGTH_LATIN

    internal fun hintCachePrefix(date: LocalDate, languageTag: String): String = "$date|$languageTag|"

    /** 文本是否包含中日韩表意/假名/谚文字符。 */
    internal fun containsCjk(text: String): Boolean = text.any { ch ->
        val code = ch.code
        code in 0x4E00..0x9FFF ||
            code in 0x3400..0x4DBF ||
            code in 0x3040..0x30FF ||
            code in 0xAC00..0xD7AF
    }

    /** 首页问候区每日总结的单行字符预算。 */
    internal const val DAILY_SUMMARY_HINT_MAX_LENGTH = 24

    /** 深夜问候的单行字符上限（按 Unicode 码点计，避免截断代理对）。 */
    internal const val LATE_NIGHT_GREETING_MAX_CHARS = 16

    fun isLateNightHour(hour: Int): Boolean = hour !in 5..22

    fun formatHomeGreeting(
        raw: String,
        isLateNight: Boolean,
        maxCodePoints: Int = LATE_NIGHT_GREETING_MAX_CHARS,
    ): String {
        val collapsed = raw.replace(Regex("[\\r\\n]+"), " ").replace(Regex("\\s+"), " ").trim()
        if (!isLateNight || maxCodePoints <= 0) return collapsed
        val count = collapsed.codePointCount(0, collapsed.length)
        if (count <= maxCodePoints) return collapsed
        val endIndex = collapsed.offsetByCodePoints(0, maxCodePoints)
        return collapsed.substring(0, endIndex).trimEnd()
    }

    /**
     * v2.7: 每日总结展示的**宽松**安全上限（非截断目标）。
     *
     * 展示层不再把总结硬压到 24 字；长度由生成侧控制。这里只防止模型异常输出
     * 极端长文撑爆首页，正常生成（≤60 字）远低于此值。
     */

    /** v2.3.1: 无资源环境(单元测试)下的日期模式兜底。 */
    private const val DEFAULT_DATE_PATTERN = "MMM d, EEEE"

    // 根据时间返回问候语
    fun getTimeGreeting(hour: Int = LocalTime.now().hour, res: Resources): String {
        val id = when (hour) {
            in 5..10 -> R.string.greeting_morning
            in 11..13 -> R.string.greeting_noon
            in 14..17 -> R.string.greeting_afternoon
            in 18..22 -> R.string.greeting_evening
            else -> R.string.greeting_late_night
        }
        return res.getString(id)
    }

    // 获取节气（v1.0.72: 用寿星公式按年份计算,替代固定日期表）
    //
    // 背景:旧实现是固定日期表(Triple(8,8,"立秋")),但节气是天文事件,
    // 每年日期不同(2026 立秋在 8/7,旧表报 8/8 → 用户反馈"立秋是昨天的事")。
    //
    // 寿星公式: D = floor(Y*0.2422 + C) - floor(Y/4)
    //   Y = 年份后两位,[] = 向下取整,C = 各节气世纪常数(21 世纪适用,误差 < 1 天;
    //   20 世纪需 C-1)
    fun getSolarTerm(date: LocalDate = LocalDate.now(), res: Resources): String? {
        // 24 节气世纪常数(顺序: 1月小寒/大寒 ... 12月大雪/冬至)
        val cValues = doubleArrayOf(
            5.4055, 20.12, // 1月
            3.87, 18.73, // 2月
            5.63, 20.646, // 3月
            4.81, 20.1, // 4月
            5.52, 21.04, // 5月
            5.678, 21.37, // 6月
            7.108, 22.83, // 7月
            7.5, 23.13, // 8月
            7.646, 23.042, // 9月
            8.318, 23.438, // 10月
            7.438, 22.36, // 11月
            7.18, 21.94, // 12月
        )
        val termNames = listOf(
            res.getString(R.string.greeting_solar_term_minor_cold),
            res.getString(R.string.greeting_solar_term_major_cold),
            res.getString(R.string.greeting_solar_term_spring_begins),
            res.getString(R.string.greeting_solar_term_rain_water),
            res.getString(R.string.greeting_solar_term_awakening_of_insects),
            res.getString(R.string.greeting_solar_term_spring_equinox),
            res.getString(R.string.greeting_solar_term_clear_and_bright),
            res.getString(R.string.greeting_solar_term_grain_rain),
            res.getString(R.string.greeting_solar_term_summer_begins),
            res.getString(R.string.greeting_solar_term_grain_buds),
            res.getString(R.string.greeting_solar_term_grain_in_ear),
            res.getString(R.string.greeting_solar_term_summer_solstice),
            res.getString(R.string.greeting_solar_term_minor_heat),
            res.getString(R.string.greeting_solar_term_major_heat),
            res.getString(R.string.greeting_solar_term_autumn_begins),
            res.getString(R.string.greeting_solar_term_end_of_heat),
            res.getString(R.string.greeting_solar_term_white_dew),
            res.getString(R.string.greeting_solar_term_autumn_equinox),
            res.getString(R.string.greeting_solar_term_cold_dew),
            res.getString(R.string.greeting_solar_term_frost_descent),
            res.getString(R.string.greeting_solar_term_winter_begins),
            res.getString(R.string.greeting_solar_term_minor_snow),
            res.getString(R.string.greeting_solar_term_major_snow),
            res.getString(R.string.greeting_solar_term_winter_solstice),
        )

        /** 寿星公式: 某年某节气(索引 0-23)落在几号。 */
        fun solarTermDay(year: Int, termIndex: Int): Int {
            val y = (year % 100).toDouble()
            val centuryAdj = if (year in 1900..1999) 1.0 else 0.0 // 20 世纪 C-1
            return (Math.floor(y * 0.2422 + cValues[termIndex] - centuryAdj) - Math.floor(y / 4.0)).toInt()
        }

        /** 某天命中的节气名(无则 null)。 */
        fun termFor(d: LocalDate): String? {
            for (idx in termNames.indices) {
                if (idx / 2 + 1 != d.monthValue) continue
                if (solarTermDay(d.year, idx) == d.dayOfMonth) return termNames[idx]
            }
            return null
        }

        // 检查今天或明天是否是节气（提前告知）
        termFor(date)?.let { return res.getString(R.string.greeting_calendar_today, it) }
        termFor(date.plusDays(1))?.let { return res.getString(R.string.greeting_calendar_tomorrow, it) }
        return null
    }

    // 获取节日
    fun getFestival(date: LocalDate = LocalDate.now(), res: Resources): String? {
        val festivals = listOf(
            Triple(1, 1, res.getString(R.string.greeting_festival_new_year)),
            Triple(2, 14, res.getString(R.string.greeting_festival_valentines_day)),
            Triple(3, 8, res.getString(R.string.greeting_festival_womens_day)),
            Triple(5, 1, res.getString(R.string.greeting_festival_labour_day)),
            Triple(5, 4, res.getString(R.string.greeting_festival_china_youth_day)),
            Triple(6, 1, res.getString(R.string.greeting_festival_childrens_day)),
            Triple(7, 1, res.getString(R.string.greeting_festival_cpc_founding_anniversary)),
            Triple(8, 1, res.getString(R.string.greeting_festival_china_army_day)),
            Triple(9, 10, res.getString(R.string.greeting_festival_china_teachers_day)),
            Triple(10, 1, res.getString(R.string.greeting_festival_china_national_day)),
            Triple(12, 25, res.getString(R.string.greeting_festival_christmas)),
        )
        val today = festivals.firstOrNull { it.first == date.monthValue && it.second == date.dayOfMonth }
        if (today != null) return res.getString(R.string.greeting_calendar_today, today.third)
        val tomorrow = date.plusDays(1)
        val tmr = festivals.firstOrNull { it.first == tomorrow.monthValue && it.second == tomorrow.dayOfMonth }
        if (tmr != null) return res.getString(R.string.greeting_calendar_tomorrow, tmr.third)
        return null
    }

    /**
     * 近期事项关键词 — 命中这些词的记忆会被视为"近期事件"（考试/出行/会议等）。
     * 命中后配合记忆的 time 字段（明天/后天/3 天内）生成个性化提醒。
     */
    private val EVENT_KEYWORDS = listOf(
        "考试", "考研", "高考", "期末", "答辩", "面试",
        "航班", "火车", "高铁", "飞机", "机票", "出发", "回程", "出差", "旅行", "旅游",
        "会议", "开会", "报告", "截止", "报名", "提交",
        "体检", "复诊", "复查", "手术", "取药",
        "还款", "交租", "缴费", "deadline", "DDL",
        "生日", "纪念日", "约会", "聚会", "婚礼",
    )

    private val eventLabelIds = mapOf(
        "考试" to R.string.greeting_event_exam,
        "考研" to R.string.greeting_event_postgraduate_entrance_exam,
        "高考" to R.string.greeting_event_college_entrance_exam,
        "期末" to R.string.greeting_event_final_exams,
        "答辩" to R.string.greeting_event_thesis_defence,
        "面试" to R.string.greeting_event_interview,
        "航班" to R.string.greeting_event_flight,
        "火车" to R.string.greeting_event_train,
        "高铁" to R.string.greeting_event_high_speed_train,
        "飞机" to R.string.greeting_event_plane,
        "机票" to R.string.greeting_event_flight_ticket,
        "出发" to R.string.greeting_event_departure,
        "回程" to R.string.greeting_event_return_trip,
        "出差" to R.string.greeting_event_business_trip,
        "旅行" to R.string.greeting_event_trip,
        "旅游" to R.string.greeting_event_holiday_trip,
        "会议" to R.string.greeting_event_meeting,
        "开会" to R.string.greeting_event_attend_meeting,
        "报告" to R.string.greeting_event_report,
        "截止" to R.string.greeting_event_deadline,
        "报名" to R.string.greeting_event_registration,
        "提交" to R.string.greeting_event_submission,
        "体检" to R.string.greeting_event_medical_checkup,
        "复诊" to R.string.greeting_event_followup_appointment,
        "复查" to R.string.greeting_event_followup_examination,
        "手术" to R.string.greeting_event_surgery,
        "取药" to R.string.greeting_event_prescription_pickup,
        "还款" to R.string.greeting_event_repayment,
        "交租" to R.string.greeting_event_rent_payment,
        "缴费" to R.string.greeting_event_payment,
        "deadline" to R.string.greeting_event_deadline_english,
        "DDL" to R.string.greeting_event_deadline_abbreviation,
        "生日" to R.string.greeting_event_birthday,
        "纪念日" to R.string.greeting_event_anniversary,
        "约会" to R.string.greeting_event_date,
        "聚会" to R.string.greeting_event_gathering,
        "婚礼" to R.string.greeting_event_wedding,
    )

    /**
     * 筛选近期事项候选(未来 1-3 天内、关键词命中),返回原始事项文本列表。
     * 供 LLM 生成个性化提醒时作为输入;无候选返回空列表。
     */
    fun recentEvents(facts: List<FactEntity>, today: LocalDate = LocalDate.now()): List<String> {
        if (facts.isEmpty()) return emptyList()
        val events = mutableListOf<String>()
        for (fact in facts) {
            val text = fact.fact ?: continue
            val time = fact.time ?: continue
            if (!EVENT_KEYWORDS.any { text.contains(it) }) continue
            val eventDate = runCatching { LocalDate.parse(time.substringBefore("T")) }
                .onFailure { Logger.w("GreetingHelper", "忽略无法解析的记忆时间字段", it) }
                .getOrNull() ?: continue
            val diff = java.time.temporal.ChronoUnit.DAYS.between(today, eventDate)
            if (diff !in 1..3) continue
            val whenText = when (diff) {
                1L -> "明天"
                2L -> "后天"
                else -> "${diff}天后"
            }
            events += "$whenText$text"
        }
        return events
    }

    /**
     * 从记忆中提取个性化提示（生日、近期事项）。
     *
     * 优先级：明天 > 后天 > 3 天内。同一优先级取第一条。
     * 返回的提示已按首页单行预算截断（≤ 18 字）。
     */
    fun getMemoryHint(facts: List<FactEntity>, today: LocalDate = LocalDate.now(), res: Resources): String? {
        if (facts.isEmpty()) return null
        var best: Pair<Int, String>? = null // (diffDays, hint)
        for (fact in facts) {
            val text = fact.fact ?: continue
            // 检查生日（支持"生日是 X月X日"）
            if (text.contains("生日") || text.contains("出生")) {
                val dateMatch = EventMonthDay.find(text)
                if (dateMatch != null) {
                    val month = dateMatch.groupValues[1].toIntOrNull() ?: continue
                    val day = dateMatch.groupValues[2].toIntOrNull() ?: continue
                    // 审计修复 (2.2): 非法日期(如"13月45日")抛 DateTimeException 崩溃;
                    // 空会话引导页必执行本函数,记忆含此类文本即崩。
                    if (month !in 1..12 || day !in 1..31) continue
                    val birthdayThisYear = runCatching { LocalDate.of(today.year, month, day) }.getOrNull() ?: continue
                    val diff = java.time.temporal.ChronoUnit.DAYS.between(today, birthdayThisYear)
                    // I18N-01: 提示语走资源,测试回退中文。
                    val hint = when {
                        diff == 0L -> res.getString(R.string.greeting_today_birthday)
                        diff == 1L -> res.getString(R.string.greeting_tomorrow_birthday)
                        diff in 2..7L -> res.getString(R.string.greeting_days_birthday, diff)
                        else -> null
                    }
                    if (hint != null) best = betterHint(best, diff, hint)
                }
                continue
            }
            // 近期事项：关键词命中 + time 字段在 3 天内
            if (EVENT_KEYWORDS.any { text.contains(it) }) {
                val time = fact.time
                if (time == null) continue
                val eventDate = runCatching { LocalDate.parse(time.substringBefore("T")) }
                    .onFailure { Logger.w("GreetingHelper", "忽略无法解析的记忆时间字段", it) }
                    .getOrNull() ?: continue
                val diff = java.time.temporal.ChronoUnit.DAYS.between(today, eventDate)
                if (diff !in 1..3) continue
                val rawKeyword = EVENT_KEYWORDS.firstOrNull { text.contains(it) } ?: "事"
                val keyword = eventLabelIds[rawKeyword]?.let { res.getString(it) } ?: rawKeyword
                val hint = when (diff) {
                    1L -> res.getString(R.string.greeting_tomorrow_event, keyword, text.take(16))
                    else -> res.getString(R.string.greeting_days_event, diff, keyword, text.take(14))
                }
                best = betterHint(best, diff, hint)
            }
        }
        return best?.second
            ?.replace("用户", "你")
            ?.let { compactGreetingText(it, personalizedHintMaxLengthFor(it)) }
    }

    /**
     * 将模型、缓存或规则文本压缩成首页问候区可用的单行提示。
     *
     * 提示词与 maxTokens 只是软约束,旧缓存或异常 Provider 仍可能返回长文本,
     * 因此展示前必须统一归一化并执行硬长度上限。
     */
    internal fun compactGreetingText(text: String?, maxChars: Int): String? {
        if (text.isNullOrBlank() || maxChars <= 0) return null
        // UI-FIX: 规则版提示会把事实原文连"(时间:…)"一起拼进来,展示前剥掉这段尾注
        // 既是内部元数据、又容易把整行挤满导致看起来像被截断。
        // 注:字样用 \u 转义,避免中文硬编码闸门把正则当成用户可见文案。
        val normalized = text
            .replace(GreetingTimestampSuffix, " ")
            .replace(GreetingWhitespace, " ")
            .trim()
        val isCjk = containsCjk(normalized)
        val effectiveMaxChars = if (maxChars == PERSONALIZED_HINT_MAX_LENGTH && !isCjk) {
            PERSONALIZED_HINT_MAX_LENGTH_LATIN
        } else {
            maxChars
        }
        val compacted = normalized
            .take(effectiveMaxChars)
            .trimEnd(' ', ',', '，', '.', '。', ';', '；', ':', '：')
        if (compacted.isBlank()) return null
        // v1.0.92: 超长时用省略号显式收尾 — 旧实现直接硬切,用户反馈"老是显示不全";
        // 保持总长≤effectiveMaxChars(非 CJK 优先在词边界断开，避免截断英文单词)。
        return if (normalized.length > effectiveMaxChars) {
            val headLimit = (effectiveMaxChars - 1).coerceAtLeast(1)
            val head = compacted.take(headLimit)
            val wordBound = if (!isCjk) {
                val space = head.lastIndexOf(' ')
                if (space >= headLimit / 2) head.substring(0, space).trimEnd() else head.trimEnd()
            } else {
                head
            }
            wordBound + "…"
        } else {
            compacted
        }
    }

    /** 只显示今天或昨天的总结，保留正文换行并移除内部尾注。 */
    fun getDailySummaryHint(summary: String?, summaryDate: String?, today: LocalDate = LocalDate.now()): String? {
        if (summary.isNullOrBlank() || summaryDate.isNullOrBlank()) return null
        val date = runCatching {
            LocalDate.parse(summaryDate.substringBefore("T"))
        }.getOrNull() ?: return null
        val age = java.time.temporal.ChronoUnit.DAYS.between(date, today)
        if (age !in 0..1) return null
        return normalizeGreetingText(summary)
    }

    internal fun getDrawerSummaryHint(context: Context, summary: String?, summaryDate: String?, today: LocalDate): String? {
        val hint = getDailySummaryHint(summary, summaryDate, today) ?: return null
        return hint.takeUnless { it.isEmptyDailyBriefing(dailyBriefingPlaceholders(context)) }
    }

    internal fun normalizeGreetingText(text: String): String? = text
        .replace(GreetingTimestampSuffix, " ")
        .replace(GreetingHorizontalWhitespace, " ")
        .replace(GreetingBlankLines, "\n\n")
        .trim()
        .takeIf { it.isNotEmpty() }

    /** 保留更紧急（diff 更小）的提示。 */
    private fun betterHint(best: Pair<Int, String>?, diff: Long, hint: String): Pair<Int, String> {
        return if (best == null || diff < best.first) diff.toInt() to hint else best
    }

    /**
     * v2.6.7 fix (AUDIT F8): 跨会话未完成待办的提示（“还有 N 个会话留着没做完的事”）。
     *
     * `SessionTodoRepository` 的 `sessionsWithOpenItems` / `countSessionsWithOpenItems`
     * 之前全仓零调用 —— 数据存了但“能主动提醒”的目标没交付。
     * 首页问候是成本最低的交付位置：不打扰、不弹窗、用户一打开就看得到。
     *
     * @param openSessionCount 还有未完成项的会话数（0 或负数返回 null）
     */
    fun getOpenTodoHint(openSessionCount: Int, res: Resources): String? {
        if (openSessionCount <= 0) return null
        return res.getString(R.string.greeting_open_todos, openSessionCount)
    }

    fun getMemoryCountText(count: Int, assistantName: String = BUILT_IN_ASSISTANT_NAME, res: Resources): String {
        return when (count) {
            0 -> res.getString(R.string.greeting_memory_0, assistantName)
            in 1..9 -> res.getString(R.string.greeting_memory_few, assistantName)
            in 10..49 -> res.getString(R.string.greeting_memory_mid, assistantName, count)
            in 50..99 -> res.getString(R.string.greeting_memory_many, assistantName)
            in 100..199 -> res.getString(R.string.greeting_memory_max, assistantName)
            else -> res.getString(R.string.greeting_memory_huge, assistantName, count)
        }
    }

    /**
     * v2.x: 首页日期行(替代原"熟悉度"记忆计数行) — 例:9月27日 星期六。
     *
     * v2.3.1: 日期模式由字符串资源 [R.string.home_date_pattern] 按语言提供
     * (zh/ja「M月d日 EEEE」、ko「M월 d일 EEEE」、其余「MMM d, EEEE」),不再在代码里硬编码;
     * 无资源(单元测试)时退回 [DEFAULT_DATE_PATTERN]。格式化异常时回退 ISO 日期。
     */
    fun getDateLine(date: LocalDate = LocalDate.now(), res: Resources): String {
        val locale = runCatching { res.configuration.locales[0] }.getOrNull()
            ?: java.util.Locale.getDefault()
        val pattern = runCatching { res.getString(R.string.home_date_pattern) }.getOrNull()
            ?: DEFAULT_DATE_PATTERN
        return runCatching {
            date.format(java.time.format.DateTimeFormatter.ofPattern(pattern, locale))
        }.getOrElse { date.toString() }
    }

    /**
     * 组装完整问候语。
     *
     * 个性化优先：记忆里有近期事项（考试/航班/会议等）时，只用记忆提示；
     * 没有时再从节气/节日里随机选一个作为通用信息（避免每次都一样）。
     * 长度控制：后缀只保留一条，整体 ≤ 约 28 字。
     */
    fun buildGreeting(
        facts: List<FactEntity>,
        hour: Int = LocalTime.now().hour,
        date: LocalDate = LocalDate.now(),
        dailySummary: String? = null,
        dailySummaryDate: String? = null,
        res: Resources,
    ): String {
        val prefix = getTimeGreeting(hour, res)
        // 1. 每日总结优先,让晚间生成的事项能在下一次打开首页时接上问候语
        getDailySummaryHint(dailySummary, dailySummaryDate, date)?.let { hint ->
            return res.getString(R.string.greeting_with_hint, prefix, hint)
        }
        // 2. 记忆提示优先（个性化）
        getMemoryHint(facts, date, res)?.let { hint ->
            return res.getString(R.string.greeting_with_hint, prefix, hint)
        }
        // 3. 无个性化提示：节气/节日随机选一（通用信息随机替换）
        val extras = listOfNotNull(getSolarTerm(date, res), getFestival(date, res))
        if (extras.isNotEmpty()) {
            return res.getString(R.string.greeting_with_hint, prefix, extras.random())
        }
        return prefix
    }
}
