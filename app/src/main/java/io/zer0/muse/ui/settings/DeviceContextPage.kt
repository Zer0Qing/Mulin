package io.zer0.muse.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.muse.R
import io.zer0.muse.devicecontext.CitySource
import io.zer0.muse.devicecontext.DeviceContextStore
import io.zer0.muse.devicecontext.HealthField
import io.zer0.muse.devicecontext.cityName
import io.zer0.muse.devicecontext.deviceHealthPermissions
import io.zer0.muse.devicecontext.reserveLocationForCity
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseSpacing
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.delay
import org.koin.compose.koinInject

private enum class DeviceContextDialog { CITY, HEALTH, SYSTEM_SETTINGS }

@Composable
internal fun DeviceContextPage(onBack: () -> Unit, store: DeviceContextStore = koinInject()) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val owner = LocalLifecycleOwner.current
    val state by store.state.collectAsStateWithLifecycle()
    var dialog by remember { mutableStateOf<DeviceContextDialog?>(null) }
    var error by remember { mutableStateOf<Int?>(null) }
    var locate by remember { mutableStateOf(false) }
    var cityDraft by remember { mutableStateOf("") }
    val locationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        locate = granted
        if (!granted) error = R.string.device_context_city_denied
    }
    val healthContract = remember { PermissionController.createRequestPermissionResultContract() }
    val healthPermission = rememberLauncherForActivityResult(healthContract) { granted ->
        if (granted.any { it in deviceHealthPermissions.values }) {
            store.setHealthEnabled(true)
        } else {
            error = R.string.device_context_health_denied
        }
    }
    LaunchedEffect(owner, store, state.healthEnabled) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                store.clearExpiredCity()
                store.refreshHealth()
                delay(60_000)
            }
        }
    }
    LaunchedEffect(owner, locate) {
        if (locate) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val found = store.locateCity()
            locate = false
            if (!found) error = R.string.device_context_city_unavailable
        }
    }

    fun editCity() {
        error = null
        cityDraft = state.city?.name.orEmpty()
        dialog = DeviceContextDialog.CITY
    }

    fun openSystem(intent: Intent) {
        dialog = null
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            error = R.string.device_context_settings_unavailable
        } catch (_: SecurityException) {
            error = R.string.device_context_settings_unavailable
        }
    }

    SettingsSubPageScaffold(title = stringResource(R.string.device_context_title), onBack = onBack) {
        item {
            val city = state.city
            val access = state.healthAccess
            val healthSubtitle = when {
                !state.healthEnabled -> stringResource(R.string.device_context_health_hint)
                access == null -> stringResource(R.string.device_context_checking)
                !access.available -> stringResource(R.string.device_context_health_unavailable)
                access.fields.isEmpty() -> stringResource(R.string.device_context_health_denied)
                state.health == null -> stringResource(R.string.device_context_no_records)
                else -> stringResource(R.string.device_context_health_source)
            }
            CardGroup {
                switchItem(
                    title = stringResource(R.string.device_context_city),
                    subtitle = city?.let {
                        stringResource(
                            if (it.source == CitySource.MANUAL) R.string.device_context_city_manual
                            else R.string.device_context_city_approximate,
                            it.name,
                        )
                    } ?: stringResource(
                        when {
                            locate -> R.string.device_context_city_locating
                            state.cityEnabled -> R.string.device_context_no_city
                            else -> R.string.device_context_city_hint
                        },
                    ),
                    checked = state.cityEnabled,
                    onCheckedChange = { enabled ->
                        if (enabled) editCity() else {
                            locate = false
                            store.disableCity()
                        }
                    },
                    icon = MuseIcons.globe,
                )
                if (state.cityEnabled) {
                    navigationItem(stringResource(R.string.device_context_change_city), onClick = ::editCity)
                }
                switchItem(
                    title = stringResource(R.string.device_context_health),
                    subtitle = healthSubtitle,
                    checked = state.healthEnabled,
                    onCheckedChange = { enabled ->
                        error = null
                        if (enabled) dialog = DeviceContextDialog.HEALTH else store.setHealthEnabled(false)
                    },
                    icon = MuseIcons.activity,
                )
                if (state.healthEnabled && access?.available == true && access.fields.size < HealthField.entries.size) {
                    navigationItem(stringResource(R.string.device_context_health_permissions), onClick = {
                        error = null
                        dialog = DeviceContextDialog.HEALTH
                    })
                }
            }
        }
        state.health?.let { health ->
            item {
                CardGroup {
                    health.values.forEach { (field, value) ->
                        val origins = value.sources.map { source -> appLabel(context, source) }.distinct().joinToString()
                        item(
                            headlineContent = { Text(stringResource(field.label, value.amount)) },
                            supportingContent = {
                                Text(
                                    if (origins.isEmpty()) stringResource(R.string.device_context_health_source)
                                    else stringResource(R.string.device_context_health_origin, origins),
                                )
                            },
                        )
                    }
                    item(headlineContent = { Text(stringResource(R.string.device_context_health_method)) })
                }
            }
        }
        item {
            val times = listOfNotNull(
                state.city?.let { resources.getString(R.string.device_context_updated_city, formatTime(context, it.updatedAt)) },
                state.health?.let { resources.getString(R.string.device_context_updated_health, formatTime(context, it.day.end)) },
            )
            CardGroup {
                item(
                    leadingContent = { MuseSettingsIcon(MuseIcons.clock) },
                    headlineContent = { Text(stringResource(R.string.device_context_updated)) },
                    supportingContent = {
                        Text(times.joinToString("\n").ifBlank { stringResource(R.string.device_context_not_updated) })
                    },
                )
                navigationItem(
                    title = stringResource(R.string.device_context_system_settings),
                    icon = MuseIcons.info,
                    onClick = { dialog = DeviceContextDialog.SYSTEM_SETTINGS },
                )
                error?.let { message ->
                    item(headlineContent = { Text(stringResource(message)) })
                }
            }
        }
        item {
            CardGroup {
                item(
                    leadingContent = { MuseSettingsIcon(MuseIcons.shieldCheck) },
                    headlineContent = { Text(stringResource(R.string.device_context_privacy)) },
                    supportingContent = { Text(stringResource(R.string.device_context_privacy_body)) },
                )
            }
        }
    }

    val dismiss = { dialog = null }
    when (dialog) {
        DeviceContextDialog.CITY -> MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.device_context_city),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(stringResource(R.string.device_context_city_consent))
                    MuseTextField(
                        value = cityDraft,
                        onValueChange = { cityDraft = it },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.device_context_city_name)) },
                        singleLine = true,
                    )
                    io.zer0.muse.ui.common.form.MuseTextAction(
                        text = stringResource(R.string.device_context_locate),
                        onClick = {
                            dialog = null
                            reserveLocationForCity(context)
                            locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                        },
                    )
                }
            },
            confirmText = stringResource(R.string.common_save),
            confirmEnabled = cityName(cityDraft) != null,
            onConfirm = { if (store.chooseCity(cityDraft)) dialog = null },
            dismissText = stringResource(R.string.device_context_later),
        )
        DeviceContextDialog.HEALTH -> MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.device_context_health),
            content = { Text(stringResource(R.string.device_context_health_consent)) },
            confirmText = stringResource(R.string.device_context_continue),
            onConfirm = {
                dialog = null
                if (HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE) {
                    try {
                        healthPermission.launch(deviceHealthPermissions.values.toSet())
                    } catch (_: ActivityNotFoundException) {
                        error = R.string.device_context_health_unavailable
                    }
                } else {
                    error = R.string.device_context_health_unavailable
                }
            },
            dismissText = stringResource(R.string.device_context_later),
        )
        DeviceContextDialog.SYSTEM_SETTINGS -> MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.device_context_system_settings),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    io.zer0.muse.ui.common.form.MuseTextAction(
                        text = stringResource(R.string.device_context_location_settings),
                        onClick = {
                            openSystem(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                        },
                    )
                    io.zer0.muse.ui.common.form.MuseTextAction(
                        text = stringResource(R.string.device_context_health_source),
                        onClick = {
                            openSystem(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS))
                        },
                    )
                }
            },
            dismissText = stringResource(android.R.string.cancel),
        )
        null -> Unit
    }
}

private val HealthField.label: Int
    get() = when (this) {
        HealthField.STEPS -> R.string.device_context_steps_value
        HealthField.ACTIVE_ENERGY -> R.string.device_context_energy_value
        HealthField.SLEEP -> R.string.device_context_sleep_value
        HealthField.RESTING_HEART_RATE -> R.string.device_context_heart_rate_value
    }

@Suppress("DEPRECATION")
private fun appLabel(context: Context, packageName: String): String = try {
    context.packageManager.getApplicationInfo(packageName, 0).loadLabel(context.packageManager).toString()
} catch (_: PackageManager.NameNotFoundException) {
    packageName
}

private fun formatTime(context: Context, instant: Instant): String {
    val value = Date.from(instant)
    return DateFormat.getDateFormat(context).format(value) + " " + DateFormat.getTimeFormat(context).format(value)
}
