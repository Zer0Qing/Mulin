package io.zer0.muse.devicecontext

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.aggregate.AggregateMetric
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.ActiveCaloriesBurnedRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.AggregateRequest
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToLong

internal val deviceHealthPermissions = mapOf(
    HealthField.STEPS to HealthPermission.getReadPermission(StepsRecord::class),
    HealthField.ACTIVE_ENERGY to HealthPermission.getReadPermission(ActiveCaloriesBurnedRecord::class),
    HealthField.SLEEP to HealthPermission.getReadPermission(SleepSessionRecord::class),
    HealthField.RESTING_HEART_RATE to HealthPermission.getReadPermission(RestingHeartRateRecord::class),
)

internal class AndroidDeviceContextConsent(private val preferences: SharedPreferences) : DeviceContextConsent {
    override val cityEnabled: Boolean get() = preferences.getBoolean("city", false)
    override val healthEnabled: Boolean get() = preferences.getBoolean("health", false)

    override fun saveCityEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("city", enabled).apply()
    }

    override fun saveHealthEnabled(enabled: Boolean) {
        preferences.edit().putBoolean("health", enabled).apply()
    }
}

internal const val DEVICE_CONTEXT_PREFERENCES = "device_context_consent"
private const val COARSE_LOCATION_RESERVED = "coarse_location_reserved"

internal fun setLocationReservedForCity(context: Context, reserved: Boolean) {
    context.getSharedPreferences(DEVICE_CONTEXT_PREFERENCES, Context.MODE_PRIVATE)
        .edit().putBoolean(COARSE_LOCATION_RESERVED, reserved).apply()
}

internal fun isLocationReservedForCity(context: Context): Boolean =
    context.getSharedPreferences(DEVICE_CONTEXT_PREFERENCES, Context.MODE_PRIVATE)
        .getBoolean(COARSE_LOCATION_RESERVED, false)

internal fun isDeviceContextReply(context: Context, messageId: String): Boolean =
    context.getSharedPreferences(DEVICE_CONTEXT_PREFERENCES, Context.MODE_PRIVATE)
        .getBoolean("private_reply_$messageId", false)

internal suspend fun markDeviceContextReply(context: Context, messageId: String): Boolean = withContext(Dispatchers.IO) {
    isDeviceContextReply(context, messageId) || context.getSharedPreferences(DEVICE_CONTEXT_PREFERENCES, Context.MODE_PRIVATE)
        .edit().putBoolean("private_reply_$messageId", true).commit()
}

internal class AndroidDeviceContextSource(private val context: Context) : DeviceContextSource {
    override fun canUseLocation(): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

    override suspend fun locateCity(): String? = withTimeoutOrNull(12_000) {
        readSafely("Approximate city lookup unavailable") {
            val location = currentLocation() ?: return@readSafely null
            if (!Geocoder.isPresent()) return@readSafely null
            val geocoder = Geocoder(context)
            if (Build.VERSION.SDK_INT >= 33) {
                suspendCancellableCoroutine { continuation ->
                    geocoder.getFromLocation(
                        location.latitude,
                        location.longitude,
                        1,
                        object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<android.location.Address>) {
                                continuation.resume(addresses.firstNotNullOfOrNull { it.locality?.let(::cityName) })
                            }

                            override fun onError(errorMessage: String?) {
                                continuation.resume(null)
                            }
                        },
                    )
                }
            } else {
                withContext(Dispatchers.IO) {
                    @Suppress("DEPRECATION")
                    geocoder.getFromLocation(location.latitude, location.longitude, 1)
                        ?.firstNotNullOfOrNull { it.locality?.let(::cityName) }
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun currentLocation(): Location? {
        if (!canUseLocation()) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val provider = LocationManager.NETWORK_PROVIDER
        if (!manager.isProviderEnabled(provider)) return null
        return suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            LocationManagerCompat.getCurrentLocation(
                manager,
                provider,
                signal,
                ContextCompat.getMainExecutor(context),
            ) { continuation.resume(it) }
        }
    }

    override suspend fun healthAccess(): HealthAccess = readSafely("Health Connect access unavailable") {
        val client = healthClient() ?: return@readSafely HealthAccess(false)
        val granted = client.permissionController.getGrantedPermissions()
        HealthAccess(true, deviceHealthPermissions.filterValues { it in granted }.keys)
    } ?: HealthAccess(false)

    override suspend fun readHealth(day: LocalHealthDay, fields: Set<HealthField>): Map<HealthField, HealthValue> {
        val client = readSafely("Health Connect service unavailable") { healthClient() } ?: return emptyMap()
        val range = TimeRangeFilter.between(day.start, day.end)
        return buildMap {
            fields.forEach { field ->
                val measurement = readSafely("Health Connect field unavailable") {
                    when (field) {
                        HealthField.STEPS -> client.total(range, StepsRecord.COUNT_TOTAL) { it }
                        HealthField.ACTIVE_ENERGY -> client.total(range, ActiveCaloriesBurnedRecord.ACTIVE_CALORIES_TOTAL) {
                            it.inKilocalories.roundToLong()
                        }
                        HealthField.SLEEP -> client.total(range, SleepSessionRecord.SLEEP_DURATION_TOTAL) { it.toMinutes() }
                        HealthField.RESTING_HEART_RATE -> client.readRecords(
                            ReadRecordsRequest(
                                RestingHeartRateRecord::class,
                                timeRangeFilter = range,
                                ascendingOrder = false,
                                pageSize = 1,
                            ),
                        ).records.firstOrNull()?.let {
                            HealthValue(it.beatsPerMinute, setOf(it.metadata.dataOrigin.packageName))
                        }
                    }
                }
                if (measurement != null) put(field, measurement)
            }
        }
    }

    private fun healthClient(): HealthConnectClient? = if (HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE) {
        HealthConnectClient.getOrCreate(context)
    } else {
        null
    }

    private suspend fun <T : Any> HealthConnectClient.total(
        range: TimeRangeFilter,
        metric: AggregateMetric<T>,
        convert: (T) -> Long,
    ): HealthValue? {
        val result = aggregate(AggregateRequest(setOf(metric), range))
        return result[metric]?.let { value ->
            HealthValue(convert(value), result.dataOrigins.mapTo(linkedSetOf()) { it.packageName })
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> readSafely(message: String, read: suspend () -> T): T? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("DeviceContext", message)
        null
    }
}
