package io.zer0.muse.ui.common

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.BriefingPlacement
import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.HomeSummaryRecord
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.museSettingsDataStore
import io.zer0.muse.devicecontext.AndroidDeviceContextConsent
import io.zer0.muse.devicecontext.CityReading
import io.zer0.muse.devicecontext.CitySource
import io.zer0.muse.devicecontext.DeviceContextConsent
import io.zer0.muse.devicecontext.DeviceContextSource
import io.zer0.muse.devicecontext.DeviceContextStore
import io.zer0.muse.devicecontext.HealthAccess
import io.zer0.muse.devicecontext.HealthField
import io.zer0.muse.devicecontext.HealthValue
import io.zer0.muse.devicecontext.LocalHealthDay
import io.zer0.muse.devicecontext.extractCityFromAddress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN")
class HomeWeatherAndSummaryMigrationTest {

    @get:Rule
    val tempDir = TemporaryFolder()

    private val context by lazy {
        val application = ApplicationProvider.getApplicationContext<Application>()
        val files = tempDir.newFolder()
        object : ContextWrapper(application) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
        }
    }
    private val repositories = mutableListOf<SettingsRepository>()

    private fun repository(): SettingsRepository =
        SettingsRepository(context, mockk(relaxed = true)).also { repositories.add(it) }

    @After
    fun tearDown() {
        repositories.forEach(SettingsRepository::shutdown)
    }

    @Test
    fun weatherTemperatureParsesIntegersDecimalsAndFormatsShortChinese() {
        assertEquals(5, parseTemperatureCelsius("5"))
        assertEquals(5, parseTemperatureCelsius("5.4"))
        assertEquals(6, parseTemperatureCelsius("5.5"))
        assertEquals(-3, parseTemperatureCelsius(" -2.6°C "))
        assertNull(parseTemperatureCelsius("N/A"))
        assertNull(parseTemperatureCelsius(""))

        val formatted = context.getString(R.string.home_summary_weather, "成都", 5)
        assertEquals("成都 5 度", formatted)
    }

    @Test
    fun lateNightGreetingEnforcesSingleLineAndSurrogateSafeCap() {
        assertTrue(GreetingHelper.isLateNightHour(23))
        assertTrue(GreetingHelper.isLateNightHour(0))
        assertFalse(GreetingHelper.isLateNightHour(8))

        val multiline = "深夜了\n记得早点休息，不要熬夜太久🌙🌙🌙🌙🌙"
        val formatted = GreetingHelper.formatHomeGreeting(multiline, isLateNight = true, maxCodePoints = 10)
        assertFalse(formatted.contains('\n'))
        assertEquals(10, formatted.codePointCount(0, formatted.length))
        // Ensure no unpaired surrogate at end.
        assertFalse(Character.isHighSurrogate(formatted.last()))
    }

    @Test
    fun cityStatePersistsAcrossRestartExpiresAfter24hAndAutoRefreshesOnlyWhenAuthorized() = runBlocking {
        val prefs = context.getSharedPreferences("test_city_persist", Context.MODE_PRIVATE)
        val consent = AndroidDeviceContextConsent(prefs)
        val clock = MutableClock(Instant.parse("2026-12-18T00:00:00Z"))
        val source = StubSource(locationAllowed = true, cityToReturn = "成都")

        val store1 = DeviceContextStore(source, consent, clock) { ZoneId.of("Asia/Shanghai") }
        // Unauthorized: auto refresh must NOT turn on city or read location.
        assertFalse(store1.refreshAuthorizedCityIfNeeded())
        assertFalse(store1.state.value.cityEnabled)
        assertEquals(0, source.reads)

        // Manual locate persists city + source + timestamp.
        assertTrue(store1.locateCity())
        assertEquals("成都", store1.authorizedCity()?.name)
        assertEquals(1, source.reads)

        // Process restart restores both cityEnabled and city name.
        val store2 = DeviceContextStore(source, AndroidDeviceContextConsent(prefs), clock) { ZoneId.of("Asia/Shanghai") }
        assertTrue(store2.state.value.cityEnabled)
        assertEquals("成都", store2.authorizedCity()?.name)

        // Within 30 min interval, auto refresh is a no-op.
        assertFalse(store2.refreshAuthorizedCityIfNeeded())
        assertEquals(1, source.reads)

        // After 31 min, authorized approximate location auto-refreshes.
        clock.now = clock.now.plus(Duration.ofMinutes(31))
        source.cityToReturn = "重庆"
        assertTrue(store2.refreshAuthorizedCityIfNeeded())
        assertEquals("重庆", store2.authorizedCity()?.name)
        assertEquals(2, source.reads)

        // If location fails, valid cached city stays intact.
        clock.now = clock.now.plus(Duration.ofMinutes(35))
        source.cityToReturn = null
        assertFalse(store2.refreshAuthorizedCityIfNeeded())
        assertEquals("重庆", store2.authorizedCity()?.name)

        // After 24h expiry, restart clears stale city.
        clock.now = clock.now.plus(Duration.ofHours(24))
        val store3 = DeviceContextStore(source, AndroidDeviceContextConsent(prefs), clock) { ZoneId.of("Asia/Shanghai") }
        assertTrue(store3.state.value.cityEnabled)
        assertNull(store3.authorizedCity())
        assertNull(consent.savedCity())
    }

    @Test
    fun geocoderAddressFallsBackFromLocalityToSubAdminAndAdminArea() {
        assertEquals("成都", extractCityFromAddress("成都", "成都市", "四川省"))
        assertEquals("成都市", extractCityFromAddress(null, "成都市", "四川省"))
        assertEquals("北京市", extractCityFromAddress("", null, "北京市"))
        assertNull(extractCityFromAddress("12345", null, ""))
    }

    @Test
    fun legacyMuseAndHomeSummariesProjectIdempotentlyAcrossSpacesAndBackupRestore() = runTest {
        val settings = repository()
        val legacyRecord = HomeSummaryRecord(
            id = "legacy-home-1",
            assistantId = "bot-a",
            assistantName = "小聆",
            createdAt = 1_800_000_000_000L,
            text = "旧版手写每日总结",
        )
        // Seed legacy home_daily_summary_entry_* and legacy daily_summary_date/text directly.
        context.museSettingsDataStore.edit { prefs ->
            prefs[stringPreferencesKey("home_daily_summary_entry_${legacyRecord.id}")] =
                AppJson.encodeToString(HomeSummaryRecord.serializer(), legacyRecord)
            prefs[stringPreferencesKey("daily_summary_date")] = "2026-12-08"
            prefs[stringPreferencesKey("daily_summary_text")] = "旧 Muse 每日总结"
        }

        // Both homeSummariesFlow and dailyBriefingsFlow see the unified records.
        val briefings = settings.dailyBriefingsFlow.first()
        assertEquals(2, briefings.size)
        assertTrue(briefings.any { it.id == "home-summary:legacy-home-1" && it.read && it.source == null })
        assertTrue(briefings.any { it.id == "legacy:2026-12-08" && it.read && it.source == null })

        val homeSummaries = settings.homeSummariesFlow.first()
        assertEquals(listOf("旧版手写每日总结", "旧 Muse 每日总结"), homeSummaries.map { it.text })

        // New write with explicit spaceId is space-scoped; duplicate write is idempotent.
        val spaceASummary = HomeSummaryRecord(
            id = "space-a-1",
            assistantId = "bot-a",
            assistantName = "小聆",
            createdAt = 1_800_000_100_000L,
            text = "空间 A 总结",
            spaceId = "space-a",
        )
        settings.appendHomeSummary(spaceASummary)
        settings.appendHomeSummary(spaceASummary)

        // Default space sees legacy (spaceId=null) records, NOT space-a record.
        assertEquals(2, settings.homeSummariesFlow.first().size)
        assertFalse(settings.homeSummariesFlow.first().any { it.id == "space-a-1" })

        // Switching to space-a shows space-a summary + legacy records without duplication.
        settings.saveCurrentSpaceId("space-a")
        val spaceASummaries = settings.homeSummariesFlow.first()
        assertEquals(3, spaceASummaries.size)
        assertEquals("空间 A 总结", spaceASummaries.first().text)

        // Backup restore re-introducing old keys remains idempotent (no duplicate entries).
        val snapshot = mapOf(
            "daily_summary_date" to "2026-12-08",
            "daily_summary_text" to "旧 Muse 每日总结",
            "home_daily_summary_entry_${legacyRecord.id}" to
                AppJson.encodeToString(HomeSummaryRecord.serializer(), legacyRecord),
        )
        settings.restoreSettingsSnapshot(snapshot)
        assertEquals(3, settings.dailyBriefingsFlow.first().size)
    }

    private class StubSource(
        var locationAllowed: Boolean,
        var cityToReturn: String?,
    ) : DeviceContextSource {
        var reads = 0
        override fun canUseLocation(): Boolean = locationAllowed
        override suspend fun locateCity(): String? {
            reads++
            return cityToReturn
        }
        override suspend fun healthAccess(): HealthAccess = HealthAccess(false)
        override suspend fun readHealth(day: LocalHealthDay, fields: Set<HealthField>): Map<HealthField, HealthValue> = emptyMap()
    }

    private class MutableClock(var now: Instant) : Clock() {
        override fun instant(): Instant = now
        override fun getZone(): ZoneId = ZoneOffset.UTC
        override fun withZone(zone: ZoneId): Clock = fixed(now, zone)
    }
}
