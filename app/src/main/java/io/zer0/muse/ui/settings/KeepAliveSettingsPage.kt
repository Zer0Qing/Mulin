package io.zer0.muse.ui.settings

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.schedule.KeepAliveService
import io.zer0.muse.schedule.KeepAliveStatus
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
fun KeepAliveSettingsPage(onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val resources = LocalResources.current
    val saved by settings.keepAlivePolicyFlow.collectAsStateWithLifecycle(initialValue = null)
    val enabled = saved?.enabled == true
    val status by KeepAliveService.status.collectAsStateWithLifecycle()
    var updating by remember { mutableStateOf(false) }
    val retryNeeded = when (status) {
        KeepAliveStatus.StartFailed, KeepAliveStatus.Stopped -> enabled
        KeepAliveStatus.StopFailed -> !enabled
        KeepAliveStatus.Starting, KeepAliveStatus.Running -> false
    }
    val serviceMessage = stringResource(
        when {
            saved == null -> R.string.permission_check_in_progress
            updating -> R.string.ui106_permissions_working
            status == KeepAliveStatus.StartFailed -> R.string.perf_keep_alive_failed
            status == KeepAliveStatus.StopFailed -> R.string.perf_keep_alive_stop_failed
            status == KeepAliveStatus.Starting -> R.string.perf_keep_alive_starting
            status == KeepAliveStatus.Running -> R.string.ui106_permissions_background_running
            else -> R.string.perf_keep_alive_stopped
        },
    )
    val wakeLock = saved?.wakeLock == true
    val scheduleWorkEnabled by settings.scheduleWorkEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val keepAwake by settings.keepAwakeFlow.collectAsStateWithLifecycle(initialValue = null)
    val autoLaunch by settings.autoLaunchFlow.collectAsStateWithLifecycle(initialValue = null)
    val keepAliveTitle = saved?.title.orEmpty()
    val keepAliveText = saved?.text.orEmpty()
    var showGuide by rememberSaveable { mutableStateOf(false) }
    var showNotificationEditor by rememberSaveable { mutableStateOf(false) }
    var notificationSaving by remember { mutableStateOf(false) }
    val powerManager = remember(context) { context.getSystemService(Context.POWER_SERVICE) as? PowerManager }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var exempt by remember(context) { mutableStateOf(powerManager?.isIgnoringBatteryOptimizations(context.packageName)) }
    DisposableEffect(lifecycle, powerManager, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                exempt = powerManager?.isIgnoringBatteryOptimizations(context.packageName)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val openFailed = stringResource(R.string.settings_fix_external_failed)

    fun applyEnabled(value: Boolean) {
        if (updating) return
        updating = true
        scope.launch {
            try {
                // Keep the requested service state in sync with the saved setting when the user leaves this page.
                withContext(NonCancellable) {
                    resultOf<Unit> {
                        settings.saveKeepAliveEnabled(value)
                        if (value) KeepAliveService.start(context) else KeepAliveService.stop(context)
                    }.onError { _, error ->
                        Logger.w("KeepAliveSettings", "Could not save foreground service preference", error)
                        MuseToast.show(resources.getString(R.string.settings_preference_save_failed))
                    }
                }
            } finally {
                updating = false
            }
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.ui106_permissions_background),
        onBack = onBack,
    ) {
        item(key = "keep_alive_status") {
            Ui106PermissionsStatus(
                title = serviceMessage,
                detail = if (enabled) stringResource(R.string.ui106_permissions_background_notification) else null,
                hasError = !updating && (status == KeepAliveStatus.StartFailed || status == KeepAliveStatus.StopFailed),
            )
        }

        item(key = "keep_alive_switches") {
            CardGroup {
                switchItem(
                    key = "keep_alive_enabled",
                    title = stringResource(R.string.settings_keep_alive_title),
                    checked = enabled,
                    enabled = saved != null && !updating && status != KeepAliveStatus.Starting,
                    onCheckedChange = ::applyEnabled,
                    titleMaxLines = Int.MAX_VALUE,
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.deviceMobile,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                if (saved != null && retryNeeded) {
                    actionItem(
                        title = stringResource(R.string.common_retry),
                        enabled = !updating,
                        onClick = { applyEnabled(enabled) },
                    )
                }
                if (enabled) {
                    switchItem(
                        key = "keep_alive_wakelock",
                        title = stringResource(R.string.settings_keep_alive_wakelock_title),
                        checked = wakeLock,
                        titleMaxLines = Int.MAX_VALUE,
                        onCheckedChange = { v ->
                            scope.launch {
                                ui106SaveBackgroundPreference(resources) { settings.saveKeepAliveWakeLock(v) }
                            }
                        },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.clock,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                    )
                    navigationItem(
                        key = "keep_alive_notification",
                        title = stringResource(R.string.settings_keep_alive_notification_custom_title),
                        subtitle = keepAliveTitle.takeIf { it.isNotBlank() },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.edit,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                        onClick = { showNotificationEditor = true },
                    )
                }
            }
        }

        item(key = "keep_alive_background_policies") {
            CardGroup(title = { Text(stringResource(R.string.settings_agent_group_background)) }) {
                switchItem(
                    key = "schedule_work",
                    title = stringResource(R.string.settings_agent_schedule_work_title),
                    checked = scheduleWorkEnabled,
                    titleMaxLines = Int.MAX_VALUE,
                    onCheckedChange = { v -> scope.launch { ui106SaveBackgroundPreference(resources) { settings.saveScheduleWorkEnabled(v) } } },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.switch,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                switchItem(
                    key = "keep_awake",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.KeepAwake, ready = keepAwake != null),
                    title = stringResource(R.string.settings_memory_keep_awake),
                    checked = keepAwake == true,
                    enabled = keepAwake != null,
                    titleMaxLines = Int.MAX_VALUE,
                    onCheckedChange = { v -> scope.launch { ui106SaveBackgroundPreference(resources) { settings.saveKeepAwake(v) } } },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.bolt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                switchItem(
                    key = "auto_launch",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.AutoLaunch, ready = autoLaunch != null),
                    title = stringResource(R.string.settings_memory_auto_launch),
                    checked = autoLaunch == true,
                    enabled = autoLaunch != null,
                    titleMaxLines = Int.MAX_VALUE,
                    onCheckedChange = { v -> scope.launch { ui106SaveBackgroundPreference(resources) { settings.saveAutoLaunch(v) } } },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.power,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
            }
        }

        item(key = "keep_alive_guides") {
            CardGroup(title = { Ui106PermissionsHeading(stringResource(R.string.ui106_permissions_system_access)) }) {
                navigationItem(
                    title = stringResource(R.string.ui106_permissions_battery),
                    subtitle = stringResource(
                        when (exempt) {
                            true -> R.string.ui106_permissions_battery_exempt
                            false -> R.string.ui106_permissions_battery_managed
                            null -> R.string.permission_check_unavailable
                        },
                    ),
                    icon = MuseIcons.battery,
                    onClick = {
                        ui106OpenPermissionsSettings(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), openFailed)
                    },
                )
                navigationItem(
                    key = "keep_alive_guide",
                    title = stringResource(R.string.settings_keep_alive_rom_title),
                    titleMaxLines = Int.MAX_VALUE,
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.lifebuoy,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    onClick = { showGuide = true },
                )
            }
        }
    }

    if (showGuide) {
        KeepAliveGuideDialog(onDismiss = { showGuide = false })
    }

    if (showNotificationEditor) {
        Ui106KeepAliveNotificationEditor(
            currentTitle = keepAliveTitle,
            currentText = keepAliveText,
            saving = notificationSaving,
            onDismiss = { if (!notificationSaving) showNotificationEditor = false },
            onSave = { title, text ->
                if (!notificationSaving) {
                    notificationSaving = true
                    scope.launch {
                        try {
                            resultOf { settings.saveKeepAliveNotification(title, text) }
                                .onSuccess { showNotificationEditor = false }
                                .onError { _, error ->
                                    Logger.w("KeepAliveSettings", "Could not save notification text", error)
                                    MuseToast.show(resources.getString(R.string.settings_preference_save_failed))
                                }
                        } finally {
                            notificationSaving = false
                        }
                    }
                }
            },
        )
    }
}

private suspend fun ui106SaveBackgroundPreference(resources: android.content.res.Resources, save: suspend () -> Unit) {
    resultOf { save() }.onError { _, error ->
        Logger.w("KeepAliveSettings", "Could not save background preference", error)
        MuseToast.show(resources.getString(R.string.settings_preference_save_failed))
    }
}

@Composable
private fun Ui106KeepAliveNotificationEditor(
    currentTitle: String,
    currentText: String,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (String, String) -> Unit,
) {
    var title by rememberSaveable { mutableStateOf(currentTitle) }
    var text by rememberSaveable { mutableStateOf(currentText) }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_keep_alive_notification_custom_title),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.settings_keep_alive_notification_custom_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MuseTextField(
                    value = title,
                    onValueChange = { title = it },
                    enabled = !saving,
                    label = { Text(stringResource(R.string.ui106_permissions_notification_title)) },
                    placeholder = {
                        Text(stringResource(R.string.settings_keep_alive_notification_title_placeholder))
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = text,
                    onValueChange = { text = it },
                    enabled = !saving,
                    label = { Text(stringResource(R.string.ui106_permissions_notification_body)) },
                    placeholder = {
                        Text(stringResource(R.string.settings_keep_alive_notification_text_placeholder))
                    },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (saving) Text(stringResource(R.string.ui106_permissions_working), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmText = stringResource(R.string.common_save),
        confirmEnabled = !saving,
        onConfirm = { onSave(title, text) },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}
