package io.zer0.muse.devicecontext

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal enum class HealthField { STEPS, ACTIVE_ENERGY, SLEEP, RESTING_HEART_RATE }
internal enum class CitySource { MANUAL, APPROXIMATE_LOCATION }

internal data class LocalHealthDay(val date: LocalDate, val zone: ZoneId, val end: Instant) {
    val start: Instant = date.atStartOfDay(zone).toInstant()
}

internal data class HealthValue(val amount: Long, val sources: Set<String>)
internal data class HealthReading(
    val day: LocalHealthDay,
    val values: Map<HealthField, HealthValue>,
)

internal data class CityReading(val name: String, val source: CitySource, val updatedAt: Instant)
internal data class HealthAccess(val available: Boolean, val fields: Set<HealthField> = emptySet())

internal data class DeviceContextState(
    val cityEnabled: Boolean = false,
    val healthEnabled: Boolean = false,
    val city: CityReading? = null,
    val health: HealthReading? = null,
    val healthAccess: HealthAccess? = null,
)

internal interface DeviceContextSource {
    fun canUseLocation(): Boolean
    suspend fun locateCity(): String?
    suspend fun healthAccess(): HealthAccess
    suspend fun readHealth(day: LocalHealthDay, fields: Set<HealthField>): Map<HealthField, HealthValue>
}

internal interface DeviceContextConsent {
    val cityEnabled: Boolean
    val healthEnabled: Boolean
    fun saveCityEnabled(enabled: Boolean)
    fun saveHealthEnabled(enabled: Boolean)
    fun savedCity(): CityReading? = null
    fun saveCity(reading: CityReading?) {}
}

internal class DeviceContextStore(
    private val source: DeviceContextSource,
    private val consent: DeviceContextConsent,
    private val clock: Clock = Clock.systemUTC(),
    private val currentZone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val lock = Any()
    private var cityRevision = 0L
    private var healthRevision = 0L
    private val healthRefresh = Mutex()
    private val mutableState = MutableStateFlow(
        DeviceContextState(
            cityEnabled = consent.cityEnabled,
            healthEnabled = consent.healthEnabled,
            city = restoreInitialCity(),
        ),
    )
    val state = mutableState.asStateFlow()

    private fun restoreInitialCity(): CityReading? {
        if (!consent.cityEnabled) return null
        val saved = consent.savedCity() ?: return null
        val valid = isValidCityReading(saved, clock.instant())
        if (!valid) consent.saveCity(null)
        return saved.takeIf { valid }
    }

    private fun isValidCityReading(reading: CityReading, now: Instant): Boolean {
        val age = Duration.between(reading.updatedAt, now)
        return !age.isNegative && age < CITY_LIFETIME &&
            (reading.source != CitySource.APPROXIMATE_LOCATION || source.canUseLocation())
    }

    fun disableCity() = synchronized(lock) {
        cityRevision++
        consent.saveCityEnabled(false)
        consent.saveCity(null)
        mutableState.value = mutableState.value.copy(cityEnabled = false, city = null)
    }

    fun chooseCity(name: String): Boolean {
        val city = cityName(name) ?: return false
        synchronized(lock) {
            cityRevision++
            val reading = CityReading(city, CitySource.MANUAL, clock.instant())
            consent.saveCityEnabled(true)
            consent.saveCity(reading)
            mutableState.value = mutableState.value.copy(
                cityEnabled = true,
                city = reading,
            )
        }
        return true
    }

    suspend fun locateCity(): Boolean {
        if (!source.canUseLocation()) return false
        val revision = synchronized(lock) { ++cityRevision }
        val city = source.locateCity()?.let(::cityName) ?: return false
        return synchronized(lock) {
            if (revision != cityRevision || !source.canUseLocation()) return@synchronized false
            val reading = CityReading(city, CitySource.APPROXIMATE_LOCATION, clock.instant())
            consent.saveCityEnabled(true)
            consent.saveCity(reading)
            mutableState.value = mutableState.value.copy(
                cityEnabled = true,
                city = reading,
            )
            true
        }
    }

    /** 仅在用户已授权城市且已获粗略定位权限时自动刷新定位，不扩大隐私边界。 */
    suspend fun refreshAuthorizedCityIfNeeded(): Boolean {
        val revision = synchronized(lock) {
            clearExpiredCityLocked()
            val current = mutableState.value
            if (!current.cityEnabled || !source.canUseLocation()) return false
            val existing = current.city
            if (existing != null) {
                if (existing.source == CitySource.MANUAL) return false
                val age = Duration.between(existing.updatedAt, clock.instant())
                if (!age.isNegative && age < CITY_AUTO_REFRESH_INTERVAL) return false
            }
            cityRevision
        }
        val located = source.locateCity()?.let(::cityName) ?: return false
        return synchronized(lock) {
            val current = mutableState.value
            if (revision != cityRevision || !current.cityEnabled || !source.canUseLocation()) return@synchronized false
            val reading = CityReading(located, CitySource.APPROXIMATE_LOCATION, clock.instant())
            consent.saveCity(reading)
            mutableState.value = current.copy(city = reading)
            true
        }
    }

    fun setHealthEnabled(enabled: Boolean) = synchronized(lock) {
        healthRevision++
        consent.saveHealthEnabled(enabled)
        mutableState.value = mutableState.value.copy(healthEnabled = enabled, health = null, healthAccess = null)
    }

    /** 一键停用城市与健康摘要，并清空已缓存的值，下一次请求不再包含任何本机环境信息。 */
    fun disableAll() = synchronized(lock) {
        cityRevision++
        healthRevision++
        consent.saveCityEnabled(false)
        consent.saveCity(null)
        consent.saveHealthEnabled(false)
        mutableState.value = DeviceContextState(cityEnabled = false, healthEnabled = false)
    }

    /** 仅按当前授权与缓存生成预览，不触发新的读取，也不改动已存状态。 */
    fun promptPreview(): String? = synchronized(lock) {
        val current = mutableState.value
        val now = clock.instant()
        val zone = currentZone()
        val city = current.city?.takeIf {
            val age = Duration.between(it.updatedAt, now)
            !age.isNegative && age < CITY_LIFETIME &&
                (it.source != CitySource.APPROXIMATE_LOCATION || source.canUseLocation())
        }
        val health = current.health?.takeIf {
            current.healthEnabled && it.day.zone == zone && it.day.date == now.atZone(zone).toLocalDate() &&
                it.day.end <= now && Duration.between(it.day.end, now) < HEALTH_LIFETIME
        }
        buildFacts(current.copy(city = city), health, zone)
    }

    fun clearExpiredCity() = synchronized(lock) {
        clearExpiredCityLocked()
    }

    private fun clearExpiredCityLocked() {
        val current = mutableState.value
        val city = current.city ?: return
        if (!isValidCityReading(city, clock.instant())) {
            cityRevision++
            consent.saveCity(null)
            mutableState.value = current.copy(city = null)
        }
    }

    fun authorizedCity(): CityReading? = synchronized(lock) {
        clearExpiredCity()
        val current = mutableState.value
        current.city.takeIf { current.cityEnabled }
    }

    suspend fun refreshHealth(): Unit = healthRefresh.withLock {
        val revision = synchronized(lock) {
            if (!mutableState.value.healthEnabled) return
            healthRevision
        }
        val access = source.healthAccess()
        val now = clock.instant()
        val zone = currentZone()
        val day = LocalHealthDay(now.atZone(zone).toLocalDate(), zone, now)
        synchronized(lock) {
            if (revision != healthRevision) return
            val current = mutableState.value
            val valid = current.health?.takeIf {
                it.day.date == day.date && it.day.zone == day.zone &&
                    it.day.end <= now && Duration.between(it.day.end, now) < HEALTH_LIFETIME
            }
            val retained = valid?.values?.filterKeys { it in access.fields }.orEmpty()
            mutableState.value = current.copy(
                health = valid?.copy(values = retained)?.takeIf { retained.isNotEmpty() },
                healthAccess = access,
            )
        }
        val values = if (access.available && access.fields.isNotEmpty() && now > day.start) {
            source.readHealth(day, access.fields).filterKeys { it in access.fields }
        } else {
            emptyMap()
        }
        val currentAccess = if (values.isEmpty()) access else source.healthAccess()
        synchronized(lock) {
            if (revision != healthRevision) return
            val checkedAt = clock.instant()
            val currentZone = currentZone()
            val allowed = values.filterKeys { it in currentAccess.fields }
            mutableState.value = mutableState.value.copy(
                healthAccess = currentAccess,
                health = HealthReading(day, allowed).takeIf {
                    currentAccess.available && allowed.isNotEmpty() && currentZone == day.zone &&
                        checkedAt.atZone(currentZone).toLocalDate() == day.date
                },
            )
        }
    }

    suspend fun requestFacts(beforeDispatch: suspend () -> Boolean = { true }): String? {
        val healthRefreshed = withTimeoutOrNull(2_000) {
            refreshHealth()
            true
        } == true
        val snapshot = synchronized(lock) {
            clearExpiredCity()
            mutableState.value
        }
        if (snapshot.city == null && (!healthRefreshed || snapshot.health == null)) return null
        if (!beforeDispatch()) return null
        val verifiedAccess = if (snapshot.health != null && healthRefreshed) {
            withTimeoutOrNull(700) { source.healthAccess() }
        } else {
            null
        }
        return synchronized(lock) {
            clearExpiredCity()
            val current = mutableState.value
            val now = clock.instant()
            val zone = currentZone()
            val health = current.health?.takeIf {
                verifiedAccess?.available == true && it.day.zone == zone && it.day.date == now.atZone(zone).toLocalDate() &&
                    it.day.end <= now && Duration.between(it.day.end, now) < HEALTH_LIFETIME
            }?.let { reading ->
                val allowed = reading.values.filterKeys { it in verifiedAccess?.fields.orEmpty() }
                reading.copy(values = allowed).takeIf { allowed.isNotEmpty() }
            }
            if (current.health == snapshot.health && healthRefreshed && snapshot.health != null) {
                mutableState.value = current.copy(health = health, healthAccess = verifiedAccess)
            }
            buildFacts(current, health, zone)
        }
    }

    private fun buildFacts(current: DeviceContextState, health: HealthReading?, zone: ZoneId): String? = buildList {
        current.city?.takeIf { current.cityEnabled }?.let { add("${it.updatedAt.atZone(zone).toLocalDate()} city: ${it.name}") }
        health?.let { reading ->
            reading.values.forEach { (field, value) ->
                val measurement = when (field) {
                    HealthField.STEPS -> "steps: ${value.amount} steps"
                    HealthField.ACTIVE_ENERGY -> "active energy: ${value.amount} kcal"
                    HealthField.SLEEP -> "sleep session duration: ${value.amount} min"
                    HealthField.RESTING_HEART_RATE -> "latest resting heart rate: ${value.amount} bpm"
                }
                add("${reading.day.date} (${reading.day.zone}) $measurement")
            }
        }
    }.takeIf { it.isNotEmpty() }?.joinToString("\n")

    private companion object {
        val CITY_LIFETIME: Duration = Duration.ofHours(24)
        val CITY_AUTO_REFRESH_INTERVAL: Duration = Duration.ofMinutes(30)
        val HEALTH_LIFETIME: Duration = Duration.ofMinutes(15)
    }
}

internal fun cityName(raw: String): String? = raw.trim().takeIf {
    it.isNotEmpty() && it.length <= 64 && it.any(Char::isLetter) &&
        it.all { char -> char.isLetter() || char in " -'’." }
}
