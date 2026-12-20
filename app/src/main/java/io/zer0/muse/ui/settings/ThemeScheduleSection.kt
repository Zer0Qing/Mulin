package io.zer0.muse.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.ThemeScheduleConfig
import io.zer0.muse.data.ThemeSolarCondition
import io.zer0.muse.data.ThemeSolarUnavailableReason
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTimeControls
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.LocalEffectiveThemeDecision
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.ThemeAutoPolicy
import io.zer0.muse.ui.theme.ThemeDecisionFallback
import io.zer0.muse.ui.theme.ThemeReconcileReason
import io.zer0.muse.ui.theme.ThemeScheduler
import io.zer0.muse.ui.theme.rememberEffectiveThemeDecision
import io.zer0.muse.util.launchSafely
import org.koin.compose.koinInject
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.time.format.FormatStyle
import io.zer0.muse.data.primaryLocale

private enum class ThemeTimeBoundary { LIGHT, DARK }

@Composable
internal fun ThemeScheduleSection(settings: SettingsRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scheduler = koinInject<ThemeScheduler>()
    val load = rememberSettingsLoad()
    val schedule = load.observe(settings.themeScheduleFlow)
    if (schedule == null || load.failed) {
        load.Pending()
        return
    }
    val diagnostic by settings.themeScheduleDiagnosticFlow.collectAsStateWithLifecycle(initialValue = null)
    val decision = LocalEffectiveThemeDecision.current ?: rememberEffectiveThemeDecision(settings, isSystemInDarkTheme())
    val saveFailure = stringResource(R.string.settings_appearance_save_failed)
    var editing by rememberSaveable { mutableStateOf<ThemeTimeBoundary?>(null) }
    var lightDraftHour by rememberSaveable { mutableStateOf<Int?>(null) }
    var lightDraftMinute by rememberSaveable { mutableStateOf<Int?>(null) }
    var darkDraftHour by rememberSaveable { mutableStateOf<Int?>(null) }
    var darkDraftMinute by rememberSaveable { mutableStateOf<Int?>(null) }
    var requestedLocation by rememberSaveable { mutableStateOf(false) }
    val permission = Manifest.permission.ACCESS_COARSE_LOCATION
    fun isGranted() = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    var locationAllowed by remember { mutableStateOf(isGranted()) }
    var refreshingLocation by remember { mutableStateOf(false) }
    fun refreshLocation() {
        if (refreshingLocation) return
        refreshingLocation = true
        persistAppearanceChoice(scope, saveFailure, onSettled = { refreshingLocation = false }) {
            scheduler.reconcile(ThemeReconcileReason.SETTINGS_CHANGED, refreshLocation = true)
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        locationAllowed = granted
        refreshLocation()
    }
    LifecycleResumeEffect(Unit) {
        val wasAllowed = locationAllowed
        locationAllowed = isGranted()
        if (wasAllowed != locationAllowed && schedule.autoPolicy == ThemeAutoPolicy.SUNRISE_SUNSET) refreshLocation()
        onPauseOrDispose {}
    }

    val locale = LocalConfiguration.current.primaryLocale()
    val is24Hour = DateFormat.is24HourFormat(context)
    val timeFormatter = remember(locale, is24Hour) {
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (is24Hour) "Hm" else "hm"), locale)
            .withDecimalStyle(DecimalStyle.of(locale))
    }
    val dateFormatter = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val zone = ZoneId.systemDefault()
    val lightLabel = stringResource(R.string.settings_theme_light)
    val darkLabel = stringResource(R.string.settings_theme_dark)
    val current = if (decision.isDark) darkLabel else lightLabel
    val detail = if (diagnostic != null) {
        stringResource(R.string.settings_theme_schedule_parse_error)
    } else {
        decision.nextChangeAt?.let { at ->
            val next = Instant.ofEpochMilli(at).atZone(zone)
            stringResource(
                R.string.settings_theme_next_switch,
                if (decision.isDark) lightLabel else darkLabel,
                dateFormatter.format(next),
                timeFormatter.format(next),
            )
        }
    }
    val lightTime = validThemeTime(schedule.wakeUpHour, schedule.wakeUpMinute)
    val darkTime = validThemeTime(schedule.sleepHour, schedule.sleepMinute)
    LaunchedEffect(schedule.autoPolicy) {
        if (schedule.autoPolicy != ThemeAutoPolicy.CUSTOM_TIME) {
            editing = null
            lightDraftHour = null
            lightDraftMinute = null
            darkDraftHour = null
            darkDraftMinute = null
        }
    }
    fun closeEditor() {
        when (editing) {
            ThemeTimeBoundary.LIGHT -> {
                lightDraftHour = null
                lightDraftMinute = null
            }
            ThemeTimeBoundary.DARK -> {
                darkDraftHour = null
                darkDraftMinute = null
            }
            null -> Unit
        }
        editing = null
    }
    BackHandler(enabled = editing != null, onBack = ::closeEditor)
    CardGroup(title = { Text(stringResource(R.string.settings_theme_schedule)) }) {
        content(key = "schedule_policy_choices") {
            Column(
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ScheduledTheme)
                    .padding(MusePaddings.cardInner).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                ThemeAutoPolicy.entries.forEach { policy ->
                    val label = when (policy) {
                        ThemeAutoPolicy.OFF -> R.string.settings_theme_policy_off
                        ThemeAutoPolicy.CUSTOM_TIME -> R.string.settings_theme_policy_custom_time
                        ThemeAutoPolicy.SUNRISE_SUNSET -> R.string.settings_theme_policy_sunrise_sunset
                    }
                    AppearanceChoiceRow(stringResource(label), selected = schedule.autoPolicy == policy) {
                        persistAppearanceChoice(scope, saveFailure) {
                            settings.appearance.updateThemeSchedule { current ->
                                if (policy != current.autoPolicy || diagnostic != null) {
                                    current.copy(autoPolicy = policy, solarUnavailableReason = null)
                                } else {
                                    current
                                }
                            }
                        }
                    }
                }
            }
        }
        if (schedule.autoPolicy != ThemeAutoPolicy.OFF || diagnostic != null) {
            item(
                headlineContent = { Text(stringResource(R.string.settings_theme_current_appearance, current)) },
                supportingContent = detail?.let { message ->
                    {
                        Text(
                            message,
                            color = if (diagnostic != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            )
        }
        if (schedule.autoPolicy == ThemeAutoPolicy.CUSTOM_TIME) {
            navigationItem(
                key = "schedule_light",
                title = stringResource(R.string.settings_theme_wake_time_title),
                value = lightTime?.format(timeFormatter) ?: "—",
                expanded = editing == ThemeTimeBoundary.LIGHT,
                onClick = {
                    val open = editing != ThemeTimeBoundary.LIGHT
                    closeEditor()
                    if (open) editing = ThemeTimeBoundary.LIGHT
                },
            )
            continuation(key = "schedule_light_picker") {
                val hour = lightDraftHour ?: schedule.wakeUpHour.coerceIn(0, 23)
                val minute = lightDraftMinute ?: schedule.wakeUpMinute.coerceIn(0, 59)
                ThemeTimeEditor(
                    visible = editing == ThemeTimeBoundary.LIGHT,
                    hour = hour,
                    minute = minute,
                    onHourChange = { lightDraftHour = it },
                    onMinuteChange = { lightDraftMinute = it },
                    onCancel = ::closeEditor,
                    onSave = {
                        closeEditor()
                        persistAppearanceChoice(scope, saveFailure) {
                            settings.appearance.updateThemeSchedule { it.copy(wakeUpHour = hour, wakeUpMinute = minute) }
                        }
                    },
                )
            }
            navigationItem(
                key = "schedule_dark",
                title = stringResource(R.string.settings_theme_sleep_time_title),
                value = darkTime?.format(timeFormatter) ?: "—",
                expanded = editing == ThemeTimeBoundary.DARK,
                onClick = {
                    val open = editing != ThemeTimeBoundary.DARK
                    closeEditor()
                    if (open) editing = ThemeTimeBoundary.DARK
                },
            )
            continuation(key = "schedule_dark_picker") {
                val hour = darkDraftHour ?: schedule.sleepHour.coerceIn(0, 23)
                val minute = darkDraftMinute ?: schedule.sleepMinute.coerceIn(0, 59)
                ThemeTimeEditor(
                    visible = editing == ThemeTimeBoundary.DARK,
                    hour = hour,
                    minute = minute,
                    onHourChange = { darkDraftHour = it },
                    onMinuteChange = { darkDraftMinute = it },
                    onCancel = ::closeEditor,
                    onSave = {
                        closeEditor()
                        persistAppearanceChoice(scope, saveFailure) {
                            settings.appearance.updateThemeSchedule { it.copy(sleepHour = hour, sleepMinute = minute) }
                        }
                    },
                )
            }
            val explanation = when {
                lightTime == null || darkTime == null -> R.string.settings_theme_invalid_times
                lightTime == darkTime -> R.string.settings_theme_same_time
                lightTime > darkTime -> R.string.settings_theme_cross_midnight
                else -> null
            }
            if (explanation != null) item(headlineContent = { Text(stringResource(explanation)) })
        }
        if (schedule.autoPolicy == ThemeAutoPolicy.SUNRISE_SUNSET) {
            content(key = "schedule_solar") {
                val solar = schedule.solarCache
                val sunrise = solar?.sunriseAt
                val sunset = solar?.sunsetAt
                val status = when {
                    schedule.solarUnavailableReason == ThemeSolarUnavailableReason.LOCATION_PERMISSION_REQUIRED ->
                        stringResource(R.string.settings_theme_solar_permission_required)
                    schedule.solarUnavailableReason == ThemeSolarUnavailableReason.LOCATION_UNAVAILABLE ->
                        stringResource(R.string.settings_theme_solar_location_unavailable)
                    schedule.solarUnavailableReason == ThemeSolarUnavailableReason.SOLAR_EVENTS_UNAVAILABLE ->
                        stringResource(R.string.settings_theme_solar_events_unavailable)
                    decision.fallback == ThemeDecisionFallback.SOLAR_CACHE_STALE || solar == null ->
                        stringResource(R.string.settings_theme_solar_cache_unavailable)
                    solar.condition == ThemeSolarCondition.POLAR_DAY -> stringResource(R.string.settings_theme_solar_polar_day)
                    solar.condition == ThemeSolarCondition.POLAR_NIGHT -> stringResource(R.string.settings_theme_solar_polar_night)
                    sunrise != null && sunset != null -> stringResource(
                        R.string.settings_theme_solar_times,
                        timeFormatter.format(Instant.ofEpochMilli(sunrise).atZone(zone)),
                        timeFormatter.format(Instant.ofEpochMilli(sunset).atZone(zone)),
                    )
                    else -> stringResource(R.string.settings_theme_solar_cache_unavailable)
                }
                Column(
                    modifier = Modifier.padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    schedule.locationCache?.let { location ->
                        val updated = Instant.ofEpochMilli(location.updatedAt).atZone(zone)
                        Text(
                            stringResource(
                                R.string.settings_theme_solar_location_updated,
                                "${dateFormatter.format(updated)} ${timeFormatter.format(updated)}",
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val action = when {
                        locationAllowed -> R.string.settings_theme_refresh_location
                        requestedLocation -> R.string.settings_theme_open_permissions
                        else -> R.string.settings_theme_allow_location
                    }
                    MuseCapsuleButton(
                        text = stringResource(action),
                        fillWidth = false,
                        variant = IosCapsuleButtonVariant.Secondary,
                        enabled = !refreshingLocation,
                        loading = refreshingLocation,
                        onClick = {
                            when {
                                locationAllowed -> refreshLocation()
                                requestedLocation -> {
                                    val intent =
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null),
                                        )
                                    try {
                                        context.startActivity(intent)
                                    } catch (error: ActivityNotFoundException) {
                                        Logger.w("ThemeSchedule", "Could not open app permissions", error)
                                        MuseToast.show(saveFailure)
                                    }
                                }
                                else -> requestedLocation = permissionLauncher.launchSafely(permission, context)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ThemeTimeEditor(
    visible: Boolean,
    hour: Int,
    minute: Int,
    onHourChange: (Int) -> Unit,
    onMinuteChange: (Int) -> Unit,
    onCancel: () -> Unit,
    onSave: () -> Unit,
) {
    val content: @Composable () -> Unit = {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            MuseTimeControls(hour, minute, onHourChange, onMinuteChange)
            MuseCapsuleButton(text = stringResource(R.string.common_confirm), onClick = onSave)
            MuseCapsuleButton(text = stringResource(R.string.common_cancel), onClick = onCancel, variant = IosCapsuleButtonVariant.Text)
        }
    }
    if (MuseMotion.isReducedMotion()) {
        if (visible) content()
    } else {
        AnimatedVisibility(visible, enter = MuseMotion.expandFadeEnter(), exit = MuseMotion.expandFadeExit()) { content() }
    }
}

private fun validThemeTime(hour: Int, minute: Int): LocalTime? = if (hour in 0..23 && minute in 0..59) LocalTime.of(hour, minute) else null
