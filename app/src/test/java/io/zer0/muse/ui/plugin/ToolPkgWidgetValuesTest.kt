package io.zer0.muse.ui.plugin

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolPkgWidgetValuesTest {
    @Test fun calendarAcceptsOnlyUtcMidnightWithinThePickerRange() {
        assertEquals(-2208988800000L, toolPkgDateMillis(-2208988800000L))
        assertEquals(0L, toolPkgDateMillis(0L))
        assertEquals(4102358400000L, toolPkgDateMillis(4102358400000L))
        listOf(null, 1L, -1L, -2209075200000L, 4102444800000L, Long.MAX_VALUE).forEach {
            assertNull(toolPkgDateMillis(it))
        }
    }

    @Test fun dateInitialValueRequiresAnIntegralJsonNumber() {
        assertEquals(0L, buildJsonObject { put("initialSelectedDateMillis", 0L) }.toolPkgInitialDate())
        assertNull(buildJsonObject { put("initialSelectedDateMillis", "0") }.toolPkgInitialDate())
        assertNull(buildJsonObject { put("initialSelectedDateMillis", 0.5) }.toolPkgInitialDate())
    }

    @Test fun clockFallsBackToMidnightForOutOfRangeOrNonNumericInput() {
        assertEquals(
            ToolPkgTime(23, 59),
            buildJsonObject {
                put("initialHour", 23)
                put("initialMinute", 59)
            }.toolPkgInitialTime(),
        )
        assertEquals(
            ToolPkgTime(0, 0),
            buildJsonObject {
                put("initialHour", 24)
                put("initialMinute", "59")
            }.toolPkgInitialTime(),
        )
        assertEquals(
            ToolPkgTime(0, 0),
            buildJsonObject {
                put("initialHour", -1)
                put("initialMinute", 60)
            }.toolPkgInitialTime(),
        )
    }

    @Test fun clockReceiptUsesNumbersAndCarriesOnlyHourAndMinute() {
        val receipt = ToolPkgTime(7, 45).toJson()
        assertEquals(setOf("hour", "minute"), receipt.keys)
        assertEquals(JsonPrimitive(7), receipt["hour"])
        assertEquals(JsonPrimitive(45), receipt["minute"])
    }
}
