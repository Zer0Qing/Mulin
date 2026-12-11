package io.zer0.muse.devicecontext

import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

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
    private val mutableState = MutableStateFlow(DeviceContextState(consent.cityEnabled, consent.healthEnabled))
    val state = mutableState.asStateFlow()

    fun disableCity() = synchronized(lock) {
        cityRevision++
        consent.saveCityEnabled(false)
        mutableState.value = mutableState.value.copy(cityEnabled = false, city = null)
    }

    fun chooseCity(name: String): Boolean {
        val city = cityName(name) ?: return false
        synchronized(lock) {
            cityRevision++
            consent.saveCityEnabled(true)
            mutableState.value = mutableState.value.copy(
                cityEnabled = true,
                city = CityReading(city, CitySource.MANUAL, clock.instant()),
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
            consent.saveCityEnabled(true)
            mutableState.value = mutableState.value.copy(
                cityEnabled = true,
                city = CityReading(city, CitySource.APPROXIMATE_LOCATION, clock.instant()),
            )
            true
        }
    }

    fun setHealthEnabled(enabled: Boolean) = synchronized(lock) {
        healthRevision++
        consent.saveHealthEnabled(enabled)
        mutableState.value = mutableState.value.copy(healthEnabled = enabled, health = null, healthAccess = null)
    }

    fun clearExpiredCity() = synchronized(lock) {
        val current = mutableState.value
        val city = current.city ?: return@synchronized
        val age = Duration.between(city.updatedAt, clock.instant())
        if (age.isNegative || age >= CITY_LIFETIME ||
            (city.source == CitySource.APPROXIMATE_LOCATION && !source.canUseLocation())
        ) {
            cityRevision++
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
            buildList {
                current.city?.let { add("${it.updatedAt.atZone(zone).toLocalDate()} city: ${it.name}") }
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
        }
    }

    private companion object {
        val CITY_LIFETIME: Duration = Duration.ofHours(24)
        val HEALTH_LIFETIME: Duration = Duration.ofMinutes(15)
    }
}

internal fun cityName(raw: String): String? = raw.trim().takeIf {
    it.isNotEmpty() && it.length <= 64 && it.any(Char::isLetter) &&
        it.all { char -> char.isLetter() || char in " -'’." }
}
