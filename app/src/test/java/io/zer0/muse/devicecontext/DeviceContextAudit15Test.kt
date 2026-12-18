package io.zer0.muse.devicecontext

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

class DeviceContextAudit15Test {
    private val clock = MutableClock(Instant.parse("2026-12-11T00:00:00Z"))
    private val zone = ZoneId.of("Asia/Singapore")
    private val source = Source()
    private val consent = Consent()
    private val store = DeviceContextStore(source, consent, clock) { zone }

    @Test
    fun previewMatchesWhatWouldBeSentAndDoesNotReadOnItsOwn() = runBlocking {
        source.access = HealthAccess(true, setOf(HealthField.STEPS))
        source.read = { _, _ -> mapOf(HealthField.STEPS to HealthValue(900, setOf("watch"))) }
        store.setHealthEnabled(true)
        assertEquals("2026-12-11 (Asia/Singapore) steps: 900 steps", store.requestFacts())
        val readsBefore = source.reads
        val preview = store.promptPreview()
        assertEquals("2026-12-11 (Asia/Singapore) steps: 900 steps", preview)
        assertEquals(readsBefore, source.reads)
        assertFalse(preview!!.contains("city:"))
    }

    @Test
    fun oneTapDisableClearsBothSourcesAndNextPromptHasNoCachedValues() = runBlocking {
        assertTrue(store.chooseCity("Singapore"))
        source.access = HealthAccess(true, setOf(HealthField.STEPS))
        source.read = { _, _ -> mapOf(HealthField.STEPS to HealthValue(700, setOf("watch"))) }
        store.setHealthEnabled(true)
        assertTrue(store.requestFacts()!!.contains("steps: 700 steps"))
        store.disableAll()
        assertFalse(consent.cityEnabled)
        assertFalse(consent.healthEnabled)
        assertEquals(listOf(true, true, false, false), consent.saved)
        assertNull(store.state.value.city)
        assertNull(store.state.value.health)
        assertNull(store.promptPreview())
        assertNull(store.requestFacts())
    }

    @Test
    fun rejectingOneHealthItemStillAllowsChatWithRemainingFacts() = runBlocking {
        assertTrue(store.chooseCity("Singapore"))
        source.access = HealthAccess(true, setOf(HealthField.SLEEP, HealthField.STEPS))
        source.read = { _, fields ->
            fields.filter { it != HealthField.SLEEP }.associateWith { HealthValue(400, setOf("watch")) }
        }
        store.setHealthEnabled(true)
        val facts = store.requestFacts()
        assertTrue(facts!!.contains("2026-12-11 city: Singapore"))
        assertTrue(facts.contains("steps: 400 steps"))
        assertFalse(facts.contains("sleep"))
    }

    @Test
    fun yesterdaysStepsAreNotReusedToday() = runBlocking {
        source.access = HealthAccess(true, setOf(HealthField.STEPS))
        source.read = { _, _ -> mapOf(HealthField.STEPS to HealthValue(1234, setOf("watch"))) }
        store.setHealthEnabled(true)
        assertEquals("2026-12-11 (Asia/Singapore) steps: 1234 steps", store.requestFacts())
        clock.now = Instant.parse("2026-12-11T16:01:00Z")
        source.read = { _, _ -> emptyMap() }
        assertNull(store.requestFacts())
        assertNull(store.promptPreview())
    }

    @Test
    fun previewDropsStaleOrRevokedCache() = runBlocking {
        assertTrue(store.chooseCity("Singapore"))
        clock.now = clock.now.plus(Duration.ofHours(24))
        assertNull(store.promptPreview())
        assertEquals("Singapore", store.state.value.city?.name)

        source.access = HealthAccess(true, setOf(HealthField.STEPS))
        source.read = { _, _ -> mapOf(HealthField.STEPS to HealthValue(50, setOf("watch"))) }
        store.setHealthEnabled(true)
        assertTrue(store.requestFacts()!!.contains("steps: 50 steps"))
        assertTrue(store.promptPreview()!!.contains("steps: 50 steps"))
        store.setHealthEnabled(false)
        assertNull(store.promptPreview())
    }

    private class MutableClock(var now: Instant) : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = this
    }

    private class Consent : DeviceContextConsent {
        override var cityEnabled = false
        override var healthEnabled = false
        val saved = mutableListOf<Boolean>()
        override fun saveCityEnabled(enabled: Boolean) {
            cityEnabled = enabled
            saved += enabled
        }

        override fun saveHealthEnabled(enabled: Boolean) {
            healthEnabled = enabled
            saved += enabled
        }
    }

    private class Source : DeviceContextSource {
        var access = HealthAccess(false)
        var reads = 0
        var read: suspend (LocalHealthDay, Set<HealthField>) -> Map<HealthField, HealthValue> = { _, _ -> emptyMap() }
        override fun canUseLocation(): Boolean = true
        override suspend fun locateCity(): String? = "Singapore"
        override suspend fun healthAccess(): HealthAccess = access
        override suspend fun readHealth(day: LocalHealthDay, fields: Set<HealthField>): Map<HealthField, HealthValue> {
            reads++
            return read(day, fields)
        }
    }
}
