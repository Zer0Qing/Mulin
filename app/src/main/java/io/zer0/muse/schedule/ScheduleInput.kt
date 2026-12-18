package io.zer0.muse.schedule

internal object ScheduleInput {
    fun hour(text: String): Int? = text.takeIf { it.length in 1..2 && it.all(Char::isDigit) }
        ?.toIntOrNull()?.takeIf { it in 0..23 }

    fun valid(interval: String, expression: String): Boolean {
        if (interval == "once") return true
        if (interval !in setOf("hourly", "daily", "weekly", "cron")) return false
        if (expression.isBlank()) return interval != "cron"
        return runCatching { CronExpression.parse(expression) }.isSuccess
    }

    // 非自定义周期只保留同一周期下已经保存的定点规则。
    fun toolExpression(interval: String, supplied: String?, previousInterval: String = "", previousExpr: String = ""): String {
        val retained = if (interval == previousInterval) previousExpr else ""
        return if (interval == "cron") supplied?.trim() ?: retained else retained
    }

    fun weeklyDay(expression: String, fallback: Int): String {
        val fields = expression.trim().split(Regex("\\s+"))
        if (fields.size == 5 && fields[4] !in setOf("*", "?") && valid("weekly", expression)) return fields[4]
        return fallback.toString()
    }
}
