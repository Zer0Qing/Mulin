package io.zer0.muse.devicecontext

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class DeviceContextStoreTest {
    private val clock = AdjustableClock(Instant.parse("2026-12-11T00:00:00Z"))
    private val zone = ZoneId.of("Asia/Singapore")
    private val source = FakeSource()
    private val store = DeviceContextStore(source, FakeConsent(), clock) { zone }

    @Test
    fun switchesAreIndependentAndOffByDefault() = runBlocking {
        assertNull(store.requestFacts())
        assertEquals(0, source.accessChecks)
        assertTrue(store.chooseCity("Singapore"))
        assertEquals("Singapore", store.authorizedCity()?.name)
        assertTrue(store.state.value.cityEnabled)
        assertFalse(store.state.value.healthEnabled)
        assertEquals("2026-12-11 city: Singapore", store.requestFacts())
        store.disableCity()
        assertNull(store.authorizedCity())
        assertNull(store.requestFacts())
        assertNull(store.state.value.city)
        assertEquals(0, source.locationReads)
    }

    @Test
    fun partialPermissionAndRevocationFilterValuesOnTheNextRequest() = runBlocking {
        val values = mapOf(
            HealthField.STEPS to value(800),
            HealthField.ACTIVE_ENERGY to value(200),
            HealthField.SLEEP to value(300),
            HealthField.RESTING_HEART_RATE to value(56),
        )
        source.read = { _, _ -> values }
        source.access = HealthAccess(true, setOf(HealthField.ACTIVE_ENERGY, HealthField.RESTING_HEART_RATE))
        store.setHealthEnabled(true)
        assertEquals(
            "2026-12-11 (Asia/Singapore) active energy: 200 kcal\n" +
                "2026-12-11 (Asia/Singapore) latest resting heart rate: 56 bpm",
            store.requestFacts(),
        )
        source.access = HealthAccess(true, setOf(HealthField.ACTIVE_ENERGY))
        assertEquals("2026-12-11 (Asia/Singapore) active energy: 200 kcal", store.requestFacts())
        assertEquals(setOf(HealthField.ACTIVE_ENERGY), store.state.value.health?.values?.keys)
        source.access = HealthAccess(false)
        assertNull(store.requestFacts())
        assertNull(store.state.value.health)
    }

    @Test
    fun noRecordsDoNotTurnIntoZero() = runBlocking {
        source.access = HealthAccess(true, setOf(HealthField.STEPS))
        store.setHealthEnabled(true)
        assertNull(store.requestFacts())
        source.read = { _, _ -> mapOf(HealthField.STEPS to value(0)) }
        assertEquals("2026-12-11 (Asia/Singapore) steps: 0 steps", store.requestFacts())
    }

    @Test
    fun previousDayAndTimezoneChangesUseANewWindow() = runBlocking {
        val sleepStart = Instant.parse("2026-12-10T15:00:00Z")
        val sleepEnd = Instant.parse("2026-12-10T22:00:00Z")
        source.access = HealthAccess(true, setOf(HealthField.SLEEP))
        source.read = { day, _ ->
            val start = maxOf(day.start, sleepStart)
            val end = minOf(day.end, sleepEnd)
            if (end > start) {
                mapOf(HealthField.SLEEP to value(Duration.between(start, end).toMinutes()))
            } else {
                emptyMap()
            }
        }
        store.setHealthEnabled(true)
        assertEquals("2026-12-11 (Asia/Singapore) sleep session duration: 360 min", store.requestFacts())
        assertEquals(Instant.parse("2026-12-10T16:00:00Z"), source.lastDay?.start)
        clock.now = Instant.parse("2026-12-11T16:01:00Z")
        assertNull(store.requestFacts())
        assertEquals(Instant.parse("2026-12-11T16:00:00Z"), source.lastDay?.start)
        val dstDay = LocalHealthDay(
            java.time.LocalDate.parse("2026-03-08"),
            ZoneId.of("America/New_York"),
            Instant.parse("2026-03-09T04:00:00Z"),
        )
        assertEquals(Duration.ofHours(23), Duration.between(dstDay.start, dstDay.end))
    }

    @Test
    fun switchOffDuringReadCannotRepopulateHealth() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        source.access = HealthAccess(true, setOf(HealthField.STEPS))
        source.read = { _, _ ->
            started.complete(Unit)
            finish.await()
            mapOf(HealthField.STEPS to value(900))
        }
        store.setHealthEnabled(true)
        val read = launch { assertNull(store.requestFacts()) }
        started.await()
        store.setHealthEnabled(false)
        finish.complete(Unit)
        read.join()
        assertNull(store.state.value.health)
    }

    @Test
    fun consentIsCheckedAfterTheReplyIsMarkedForPrivateHistory() = runBlocking {
        source.access = HealthAccess(true, setOf(HealthField.STEPS))
        source.read = { _, _ -> mapOf(HealthField.STEPS to value(900)) }
        store.setHealthEnabled(true)
        var marked = false
        assertNull(
            store.requestFacts {
                marked = true
                source.access = HealthAccess(true)
                true
            },
        )
        assertTrue(marked)
        assertNull(store.requestFacts())
        assertNull(store.state.value.health)
    }

    @Test
    fun locationRevocationAndExpiryClearTheValueWithoutAnAutomaticRead() = runBlocking {
        source.locationAllowed = true
        assertTrue(store.locateCity())
        assertTrue(store.state.value.cityEnabled)
        source.locationAllowed = false
        assertNull(store.requestFacts())
        assertEquals(1, source.locationReads)
        assertFalse(store.chooseCity("1.3647, 103.9915"))
        assertFalse(store.chooseCity("Somewhere\nAnother place"))
        assertTrue(store.chooseCity("Singapore"))
        clock.now = clock.now.plus(Duration.ofHours(24))
        assertNull(store.requestFacts())
        assertNull(store.state.value.city)
    }

    private fun value(amount: Long) = HealthValue(amount, setOf("fake.source"))

    private class FakeConsent : DeviceContextConsent {
        override var cityEnabled = false
        override var healthEnabled = false
        override fun saveCityEnabled(enabled: Boolean) {
            cityEnabled = enabled
        }
        override fun saveHealthEnabled(enabled: Boolean) {
            healthEnabled = enabled
        }
    }

    private class FakeSource : DeviceContextSource {
        var access = HealthAccess(false)
        var accessChecks = 0
        var locationAllowed = false
        var locationReads = 0
        var lastDay: LocalHealthDay? = null
        var read: suspend (LocalHealthDay, Set<HealthField>) -> Map<HealthField, HealthValue> = { _, _ -> emptyMap() }

        override fun canUseLocation(): Boolean = locationAllowed

        override suspend fun locateCity(): String {
            locationReads++
            return "Singapore"
        }

        override suspend fun healthAccess(): HealthAccess {
            accessChecks++
            return access
        }

        override suspend fun readHealth(day: LocalHealthDay, fields: Set<HealthField>): Map<HealthField, HealthValue> {
            lastDay = day
            return read(day, fields)
        }
    }

    private class AdjustableClock(var now: Instant) : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
    }
}
