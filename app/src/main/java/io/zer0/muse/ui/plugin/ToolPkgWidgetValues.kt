package io.zer0.muse.ui.plugin

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.time.LocalDate

internal val ToolPkgDateYears = 1900..2099
private const val MillisPerDay = 86_400_000L

internal fun toolPkgDateMillis(value: Long?): Long? {
    if (value == null || value % MillisPerDay != 0L) return null
    val date = LocalDate.ofEpochDay(value / MillisPerDay)
    return value.takeIf { date.year in ToolPkgDateYears }
}

internal fun JsonObject.toolPkgInitialDate(): Long? =
    toolPkgDateMillis((this["initialSelectedDateMillis"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull)

internal data class ToolPkgTime(val hour: Int, val minute: Int) {
    fun toJson(): JsonObject = buildJsonObject {
        put("hour", hour)
        put("minute", minute)
    }
}

internal fun JsonObject.toolPkgInitialTime(): ToolPkgTime {
    val hour = (this["initialHour"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    val minute = (this["initialMinute"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
    return ToolPkgTime(hour?.takeIf { it in 0..23 } ?: 0, minute?.takeIf { it in 0..59 } ?: 0)
}
