package io.zer0.muse.ui.common

import io.zer0.muse.tools.parseWeatherObservation
import java.time.ZonedDateTime
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class HomeSummaryFactsTest {
    @Test
    fun lunarDateRespectsTheLocalGregorianDay() {
        val local = ZonedDateTime.parse("2026-02-17T00:30:00+08:00[Asia/Singapore]")
        val previous = local.withZoneSameInstant(java.time.ZoneId.of("America/Los_Angeles"))
        val newYear = lunarDate(local, Locale.SIMPLIFIED_CHINESE)
        assertTrue(newYear, newYear.contains("正月") && (newYear.contains("初一") || newYear.contains("1")))
        assertTrue(lunarDate(previous, Locale.SIMPLIFIED_CHINESE) != newYear)
    }

    @Test
    fun weatherReadsARealConditionAndRejectsAnEmptyResponse() {
        val body = """{"data":{"current_condition":[{"temp_C":"28","lang_xx":[{"value":"多云"}]}]}}"""
        val current = requireNotNull(parseWeatherObservation(body, "zh"))
        assertEquals("28", current.temperatureCelsius)
        assertEquals("多云", current.description)
        assertNull(parseWeatherObservation("""{"current_condition":[]}""", "en"))
        assertNull(parseWeatherObservation("""{"weather":[{"temp_C":"15"}]}""", "en"))
    }
}
