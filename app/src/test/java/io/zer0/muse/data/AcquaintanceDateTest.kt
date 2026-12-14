package io.zer0.muse.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class AcquaintanceDateTest {
    private val today = LocalDate.of(2026, 12, 12)

    @Test
    fun savedDateTakesPrecedenceAndResetRecoversTheRecordedDate() {
        val created = Instant.parse("2026-05-01T14:00:00Z").toEpochMilli()
        val chosen = LocalDate.of(2020, 2, 29)
        assertEquals(chosen, resolveAcquaintanceDate(chosen.toEpochDay(), created, today, ZoneOffset.UTC))
        assertEquals(LocalDate.of(2026, 5, 1), resolveAcquaintanceDate(null, created, today, ZoneOffset.UTC))
    }

    @Test
    fun emptyLegacyAndFutureDatesDoNotInventAnAcquaintanceDay() {
        val tomorrow = today.plusDays(1)
        val futureCreation = tomorrow.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        assertNull(resolveAcquaintanceDate(null, null, today, ZoneOffset.UTC))
        assertNull(resolveAcquaintanceDate(null, 0L, today, ZoneOffset.UTC))
        assertNull(resolveAcquaintanceDate(tomorrow.toEpochDay(), futureCreation, today, ZoneOffset.UTC))
        assertNull(resolveAcquaintanceDate(Long.MIN_VALUE, -1L, today, ZoneOffset.UTC))
        assertEquals(today, validAcquaintanceDate(today.toEpochDay(), today))
        assertEquals(
            today.minusDays(1),
            resolveAcquaintanceDate(
                tomorrow.toEpochDay(),
                today.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
                today,
                ZoneOffset.UTC,
            ),
        )
    }

    @Test
    fun durationAdvancesAcrossLocalMidnightEvenWhenLessThanTwentyFourHoursElapsed() {
        val zone = ZoneId.of("America/Los_Angeles")
        val created = Instant.parse("2026-03-08T08:00:00Z").toEpochMilli()
        val dayOfCreation = LocalDate.of(2026, 3, 8)
        val nextDay = dayOfCreation.plusDays(1)
        val start = LocalDate.of(2026, 3, 8)
        assertEquals(start, resolveAcquaintanceDate(null, created, dayOfCreation, zone))
        assertEquals(0, acquaintanceDays(start, dayOfCreation))
        assertEquals(1, acquaintanceDays(start, nextDay))
    }

    @Test
    fun recordedInstantUsesTheLocalZoneAndManualDateStaysOnTheChosenDay() {
        val created = Instant.parse("2026-12-11T23:55:00Z").toEpochMilli()
        val singapore = ZoneId.of("Asia/Singapore")
        assertEquals(today, resolveAcquaintanceDate(null, created, today, singapore))
        assertEquals(today.minusDays(1), resolveAcquaintanceDate(null, created, today, ZoneOffset.UTC))
        assertEquals(today, resolveAcquaintanceDate(today.toEpochDay(), created, today, ZoneOffset.UTC))
    }

    @Test
    fun settingsOwnersKeepGroupsAndAssistantsSeparate() {
        val assistant = AcquaintanceOwner(AcquaintanceOwner.Kind.ASSISTANT, "same-id")
        val group = AcquaintanceOwner(AcquaintanceOwner.Kind.GROUP, "same-id")
        val otherAssistant = assistant.copy(id = "other-id")
        assertNotEquals(assistant.preferenceName, group.preferenceName)
        assertNotEquals(assistant.preferenceName, otherAssistant.preferenceName)
    }

    @Test
    fun classicLayoutKeepsExistingWireValuesAndTheOldDefault() {
        assertEquals(HomeLayoutMode.CLASSIC, HomeLayoutMode.fromWire(null))
        assertEquals(HomeLayoutMode.CLASSIC, HomeLayoutMode.fromWire("unknown"))
        assertEquals(HomeLayoutMode.CLASSIC, HomeLayoutMode.fromWire("classic"))
        assertEquals(HomeLayoutMode.DRAWER, HomeLayoutMode.fromWire("drawer"))
        assertEquals(HomeLayoutMode.MUSE_CLASSIC, HomeLayoutMode.fromWire("muse_classic"))
        assertTrue(HomeLayoutMode.MUSE_CLASSIC.usesHomeTabs)
        assertFalse(HomeLayoutMode.DRAWER.usesHomeTabs)
    }
}
