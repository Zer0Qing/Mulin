package io.zer0.muse.ui.screen

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.notification.MuseNotificationListenerService
import io.zer0.muse.notification.NotificationHistoryChange
import io.zer0.muse.notification.NotificationHistoryClearPlan
import io.zer0.muse.notification.NotificationHistoryFilter
import io.zer0.muse.notification.NotificationRecord
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.settings.Ui106PermissionsAction
import io.zer0.muse.ui.settings.Ui106PermissionsChoice
import io.zer0.muse.ui.settings.Ui106PermissionsHeading
import io.zer0.muse.ui.settings.Ui106PermissionsStatus
import io.zer0.muse.ui.settings.ui106OpenPermissionsSettings
import io.zer0.muse.ui.theme.MuseDateFormats
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class Ui106NotificationPanel { FILTER, SOURCE, MANAGE, BRIDGE, SETTINGS }

@Composable
fun NotificationListenerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val settings = org.koin.compose.koinInject<io.zer0.muse.data.SettingsRepository>()

    // 先恢复持久化记录,再订阅 StateFlow;服务未启动时页面也能正常显示历史数据。
    LaunchedEffect(context) {
        MuseNotificationListenerService.initialize(context)
    }
    val notifications by MuseNotificationListenerService.recentNotifications
        .collectAsStateWithLifecycle(initialValue = emptyList())

    // 授权状态由服务回调与系统已授权列表共同判断,避免刚从系统设置返回时短暂误报未授权。
    var connected by remember(context) { mutableStateOf(MuseNotificationListenerService.hasListenerAccess(context)) }
    var query by rememberSaveable { mutableStateOf("") }
    var packageFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var unreadOnly by rememberSaveable { mutableStateOf(false) }
    var activeOnly by rememberSaveable { mutableStateOf(false) }
    var panel by rememberSaveable { mutableStateOf<Ui106NotificationPanel?>(null) }
    var sendAllowed by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }
    var selectedRecord by remember { mutableStateOf<NotificationRecord?>(null) }

    var pendingExport by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var historyBusy by remember { mutableStateOf(false) }
    var clearPlan by remember { mutableStateOf<NotificationHistoryClearPlan?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val selected = pendingExport.toSet()
        pendingExport = arrayListOf()
        if (uri != null) {
            historyBusy = true
            scope.launch {
                try {
                    val written = withContext(Dispatchers.IO) {
                        if (!MuseNotificationListenerService.canExportHistory(selected)) return@withContext false
                        val output = checkNotNull(context.contentResolver.openOutputStream(uri, "wt"))
                        output.use {
                            val json = MuseNotificationListenerService.exportHistory(selected) ?: return@withContext false
                            it.write(json.toByteArray(Charsets.UTF_8))
                            true
                        }
                    }
                    val message = if (written) {
                        localizedResources.getQuantityString(R.plurals.ux89_notify_exported, selected.size, selected.size)
                    } else {
                        localizedResources.getString(R.string.ux89_notify_selection_changed)
                    }
                    MuseToast.show(message)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w("NotificationHistory", "无法写入通知导出文件", error)
                    MuseToast.show(localizedResources.getString(R.string.ux89_notify_export_failed))
                } finally {
                    historyBusy = false
                }
            }
        }
    }

    val sources = remember(notifications) {
        notifications.associate { it.packageName to it.appLabel.ifBlank { it.packageName } }.toSortedMap()
    }
    val notifMemoryEnabled by settings.notificationMemoryEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val unlockedPkgs by MuseNotificationListenerService.unlockedPackagesFlow.collectAsStateWithLifecycle(initialValue = emptySet())
    val sensitiveSources = remember(notifications, unlockedPkgs) {
        (MuseNotificationListenerService.getSensitivePackagesPresent() + unlockedPkgs).sorted()
            .associateWith { sources[it] ?: it }
    }
    val filter = remember(query, packageFilter, unreadOnly, activeOnly) {
        NotificationHistoryFilter(query, packageFilter, unreadOnly, activeOnly)
    }
    val visibleNotifications = remember(notifications, filter) { filter.select(notifications) }
    val visibleVersions = remember(visibleNotifications) {
        visibleNotifications.mapTo(mutableSetOf()) { it.historyVersion }
    }
    val historyActionsEnabled = connected && !historyBusy && pendingExport.isEmpty()
    val hasFilters = query.isNotEmpty() || packageFilter != null || unreadOnly || activeOnly

    fun resetFilters() {
        query = ""
        packageFilter = null
        unreadOnly = false
        activeOnly = false
    }

    fun markRead(selection: Set<String>) {
        if (!historyActionsEnabled || selection.isEmpty()) return
        historyBusy = true
        scope.launch {
            try {
                when (withContext(Dispatchers.IO) { MuseNotificationListenerService.markHistoryRead(selection) }) {
                    NotificationHistoryChange.Applied -> Unit
                    NotificationHistoryChange.Changed ->
                        MuseToast.show(localizedResources.getString(R.string.ux89_notify_selection_changed))
                    NotificationHistoryChange.Failed ->
                        MuseToast.show(localizedResources.getString(R.string.ux89_notify_mark_failed))
                }
            } finally {
                historyBusy = false
            }
        }
    }

    val refreshGeneration by MuseNotificationListenerService.refreshGeneration.collectAsStateWithLifecycle()
    var request by remember { mutableStateOf(0L) }
    var refreshing by remember { mutableStateOf(false) }
    var missingHistory by remember { mutableStateOf(0) }
    var refreshResult by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(context, refreshGeneration) {
        request++
        connected = MuseNotificationListenerService.hasListenerAccess(context)
        refreshing = false
        refreshResult = null
    }

    // 从系统设置返回时(ON_RESUME)刷新授权状态 — isConnected 是 @Volatile 字段,
    // 系统绑定/解绑服务时会更新;返回页面时必须重读才能反映用户在系统设置中的操作
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_RESUME) {
                request++
                refreshing = false
                refreshResult = null
            }
            if (event == Lifecycle.Event.ON_RESUME) {
                MuseNotificationListenerService.initialize(context)
                connected = MuseNotificationListenerService.hasListenerAccess(context)
                sendAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val listenerFailure = stringResource(R.string.notif_listener_open_settings_failed)
    val systemFailure = stringResource(R.string.settings_fix_external_failed)
    val readStatus = stringResource(if (connected) R.string.notif_listener_authorized else R.string.notif_listener_unauthorized)
    val focusedSource = packageFilter?.let { sources[it] ?: it }
    val saveFailed = stringResource(R.string.common_save_failed)
    var memorySaving by remember { mutableStateOf(false) }
    var bridgeSaving by remember { mutableStateOf(false) }
    fun openPanel(next: Ui106NotificationPanel) {
        focusManager.clearFocus()
        panel = next
    }
    fun exportVisible() {
        try {
            pendingExport = ArrayList(visibleVersions)
            exportLauncher.launch("Mulin-notifications-${System.currentTimeMillis()}.json")
        } catch (error: Exception) {
            pendingExport = arrayListOf()
            Logger.w("NotificationHistory", "无法打开通知导出文件选择器", error)
            MuseToast.show(localizedResources.getString(R.string.ux89_notify_export_failed))
        }
    }
    fun prepareClear() {
        historyBusy = true
        scope.launch {
            try {
                val plan = withContext(Dispatchers.IO) { MuseNotificationListenerService.prepareHistoryClear(filter) }
                when {
                    plan == null -> MuseToast.show(localizedResources.getString(R.string.ux89_notify_clear_failed))
                    plan.totalCount == 0 -> MuseToast.show(localizedResources.getString(R.string.ux89_notify_clear_empty))
                    else -> clearPlan = plan
                }
            } finally {
                historyBusy = false
            }
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.ui106_permissions_read),
        onBack = onBack,
        itemSpacing = MuseSpacing.sm,
        headerActions = {
            MuseTactileButton(
                icon = MuseIcons.refresh,
                contentDescription = stringResource(R.string.notif_listener_refresh_cd),
                enabled = !refreshing,
                onClick = refresh@{
                    if (refreshing) return@refresh
                    val currentRequest = ++request
                    val generation = refreshGeneration
                    refreshing = true
                    refreshResult = R.string.motion_notif_reading
                    MuseNotificationListenerService.refreshWithHistory { ok, missing ->
                        scope.launch {
                            if (request != currentRequest || generation != MuseNotificationListenerService.refreshGeneration.value) {
                                return@launch
                            }
                            refreshing = false
                            connected = MuseNotificationListenerService.hasListenerAccess(context)
                            missingHistory = missing
                            refreshResult = when {
                                !connected || !MuseNotificationListenerService.isConnected() -> R.string.motion_notif_failed
                                missing > 0 -> R.string.motion_notif_partial
                                ok -> R.string.motion_notif_read
                                else -> R.string.motion_notif_failed
                            }
                        }
                    }
                    connected = MuseNotificationListenerService.hasListenerAccess(context)
                    sendAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
                },
            )
        },
    ) {
        item(key = "status") {
            Ui106PermissionsStatus(
                title = readStatus,
                detail = stringResource(
                    R.string.notif_listener_counts,
                    notifications.size,
                    notifications.count { it.isActive },
                    notifications.count { !it.isRead },
                ),
            )
        }
        refreshResult?.let { result ->
            item(key = "refresh_result") {
                Text(
                    if (result == R.string.motion_notif_partial) stringResource(result, missingHistory) else stringResource(result),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        item(key = "notification_controls") {
            CardGroup {
                navigationItem(
                    title = stringResource(R.string.settings141_scope_read_access),
                    subtitle = stringResource(R.string.ui106_permissions_read_use),
                    icon = MuseIcons.externalLink,
                    onClick = {
                        ui106OpenPermissionsSettings(
                            context,
                            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                            listenerFailure,
                        )
                    },
                )
                navigationItem(
                    title = stringResource(R.string.notif_bridge_title),
                    onClick = { openPanel(Ui106NotificationPanel.BRIDGE) },
                )
                navigationItem(
                    title = stringResource(R.string.ui106_permissions_notification_options),
                    onClick = { openPanel(Ui106NotificationPanel.SETTINGS) },
                )
            }
        }
        item(key = "recent_header") {
            Ui106PermissionsHeading(stringResource(R.string.ux89_notify_history))
        }
        item(key = "filters") {
            MuseSearchField(
                query = query,
                onQueryChange = { query = it },
                placeholder = stringResource(R.string.notif_listener_search_hint),
                onSearch = { focusManager.clearFocus() },
                modifier = Modifier.fillMaxWidth(),
            )
            val filterSummary = listOfNotNull(
                focusedSource,
                stringResource(R.string.notif_listener_unread_only).takeIf { unreadOnly },
                stringResource(R.string.notif_listener_active_only).takeIf { activeOnly },
            ).joinToString(" · ")
            CardGroup {
                navigationItem(
                    title = stringResource(R.string.ui106_permissions_filter),
                    subtitle = filterSummary.takeIf { it.isNotEmpty() },
                    onClick = { openPanel(Ui106NotificationPanel.FILTER) },
                )
                navigationItem(
                    title = stringResource(R.string.ux89_notify_manage),
                    subtitle = if (historyBusy) stringResource(R.string.ui106_permissions_working) else null,
                    enabled = historyActionsEnabled,
                    onClick = { openPanel(Ui106NotificationPanel.MANAGE) },
                )
            }
            Text(
                text = stringResource(R.string.ux89_notify_visible_count, visibleNotifications.size, notifications.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = MuseSpacing.sm),
            )
        }
        if (visibleNotifications.isEmpty()) {
            item(key = "recent_empty") {
                Text(
                    text = stringResource(
                        when {
                            notifications.isNotEmpty() -> R.string.notif_listener_filter_empty
                            connected -> R.string.ui106_permissions_no_records
                            else -> R.string.notif_listener_empty_disconnected
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = MuseSpacing.md),
                )
                if (hasFilters) {
                    Ui106PermissionsAction(stringResource(R.string.ux89_notify_reset_filters), MuseIcons.x, ::resetFilters)
                }
            }
        } else {
            items(
                count = visibleNotifications.size,
                key = { index -> MuseNotificationListenerService.keyOf(visibleNotifications[index]) },
            ) { index ->
                val record = visibleNotifications[index]
                Ui106NotificationRecordRow(record) {
                    focusManager.clearFocus()
                    selectedRecord = record
                    markRead(setOf(record.historyVersion))
                }
            }
        }
    }

    val dismissPanel = { panel = null }
    when (panel) {
        Ui106NotificationPanel.FILTER -> MuseDialog(
            title = stringResource(R.string.ui106_permissions_filter),
            onDismissRequest = dismissPanel,
            content = {
                Column(Modifier.fillMaxWidth()) {
                    Ui106PermissionsAction(
                        title = focusedSource ?: stringResource(R.string.notif_listener_all_apps),
                        icon = MuseIcons.chevronDown,
                        onClick = { panel = Ui106NotificationPanel.SOURCE },
                    )
                    SettingsSwitchRow(
                        title = stringResource(R.string.notif_listener_unread_only),
                        titleMaxLines = Int.MAX_VALUE,
                        checked = unreadOnly,
                        onCheckedChange = { unreadOnly = it },
                    )
                    SettingsSwitchRow(
                        title = stringResource(R.string.notif_listener_active_only),
                        titleMaxLines = Int.MAX_VALUE,
                        checked = activeOnly,
                        onCheckedChange = { activeOnly = it },
                    )
                    if (hasFilters) {
                        Ui106PermissionsAction(stringResource(R.string.ux89_notify_reset_filters), MuseIcons.x, ::resetFilters)
                    }
                }
            },
            dismissText = stringResource(R.string.common_close),
        )
        Ui106NotificationPanel.SOURCE -> MuseDialog(
            title = stringResource(R.string.ui106_permissions_source),
            onDismissRequest = { panel = Ui106NotificationPanel.FILTER },
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    Ui106PermissionsChoice(stringResource(R.string.notif_listener_all_apps), packageFilter == null, {
                        packageFilter = null
                        panel = Ui106NotificationPanel.FILTER
                    })
                    sources.forEach { (pkg, label) ->
                        Ui106PermissionsChoice(label, pkg == packageFilter, {
                            packageFilter = pkg
                            panel = Ui106NotificationPanel.FILTER
                        }, detail = pkg.takeIf { it != label })
                    }
                }
            },
        )
        Ui106NotificationPanel.MANAGE -> MuseDialog(
            title = stringResource(R.string.ux89_notify_manage),
            onDismissRequest = dismissPanel,
            content = {
                Column(Modifier.fillMaxWidth()) {
                    Ui106PermissionsAction(
                        title = pluralStringResource(R.plurals.ux89_notify_export_visible, visibleVersions.size, visibleVersions.size),
                        icon = MuseIcons.externalLink,
                        onClick = if (historyActionsEnabled && visibleVersions.isNotEmpty()) {
                            {
                                dismissPanel()
                                exportVisible() }
                        } else null,
                    )
                    Ui106PermissionsAction(
                        title = pluralStringResource(R.plurals.ux89_notify_mark_visible, visibleVersions.size, visibleVersions.size),
                        icon = MuseIcons.check,
                        onClick = if (historyActionsEnabled && visibleNotifications.any { !it.isRead }) {
                            {
                                dismissPanel()
                                markRead(visibleVersions) }
                        } else null,
                    )
                    Ui106PermissionsAction(
                        title = stringResource(R.string.ux89_notify_clear_confirm),
                        icon = MuseIcons.trash,
                        onClick = if (historyActionsEnabled) {
                            {
                                dismissPanel()
                                prepareClear() }
                        } else null,
                    )
                }
            },
            dismissText = stringResource(R.string.common_close),
        )
        Ui106NotificationPanel.BRIDGE -> MuseDialog(
            title = stringResource(R.string.notif_bridge_title),
            onDismissRequest = dismissPanel,
            content = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(stringResource(R.string.notif_bridge_desc), style = MaterialTheme.typography.bodyMedium)
                    if (!connected) {
                        Ui106PermissionsAction(stringResource(R.string.settings141_scope_read_access), MuseIcons.externalLink) {
                            ui106OpenPermissionsSettings(
                                context,
                                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                listenerFailure,
                            )
                        }
                    }
                    if (sensitiveSources.isEmpty()) {
                        Text(stringResource(R.string.ui106_permissions_no_sources), style = MaterialTheme.typography.bodyMedium)
                    } else {
                        Ui106SensitiveSourceSwitches(sensitiveSources, unlockedPkgs, enabled = connected && !bridgeSaving) { pkg, enabled ->
                            if (!bridgeSaving) {
                                bridgeSaving = true
                                scope.launch {
                                    try {
                                        val saved = withContext(Dispatchers.IO) {
                                            MuseNotificationListenerService.setPackageUnlocked(pkg, enabled)
                                        }
                                        if (!saved) MuseToast.show(saveFailed)
                                    } finally {
                                        bridgeSaving = false
                                    }
                                }
                            }
                        }
                    }
                }
            },
            dismissText = stringResource(R.string.common_close),
        )
        Ui106NotificationPanel.SETTINGS -> MuseDialog(
            title = stringResource(R.string.ui106_permissions_notification_options),
            onDismissRequest = dismissPanel,
            content = {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    NotificationMemoryPreference(
                        checked = notifMemoryEnabled,
                        enabled = !memorySaving,
                        onCheckedChange = { enabled ->
                            memorySaving = true
                            scope.launch {
                                try {
                                    settings.saveNotificationMemoryEnabled(enabled)
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (error: Exception) {
                                    Logger.w("NotificationHistory", "Could not save notification memory preference", error)
                                    MuseToast.show(saveFailed)
                                } finally {
                                    memorySaving = false
                                }
                            }
                        },
                    )
                    MuseListItem(
                        minHeight = MusePaddings.touchTarget,
                        headlineContent = { Text(stringResource(R.string.ui106_permissions_send)) },
                        supportingContent = {
                            Text(stringResource(if (sendAllowed) R.string.notif_permission_status_on else R.string.notif_permission_status_off))
                        },
                        trailingContent = { Icon(MuseIcons.externalLink, contentDescription = null) },
                        onClick = {
                            ui106OpenPermissionsSettings(
                                context,
                                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                systemFailure,
                            )
                        },
                    )
                }
            },
            dismissText = stringResource(R.string.common_close),
        )
        null -> Unit
    }

    clearPlan?.let { plan ->
        MuseDialog(
            onDismissRequest = { clearPlan = null },
            title = pluralStringResource(R.plurals.ux89_notify_clear_all, plan.totalCount, plan.totalCount),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap)) {
                    if (plan.outsideFilterCount > 0) {
                        Text(pluralStringResource(R.plurals.ux89_notify_clear_outside, plan.outsideFilterCount, plan.outsideFilterCount))
                    }
                    Text(stringResource(R.string.ux89_notify_clear_effect))
                }
            },
            confirmText = stringResource(R.string.ux89_notify_clear_confirm),
            destructive = true,
            onConfirm = {
                clearPlan = null
                historyBusy = true
                scope.launch {
                    try {
                        when (withContext(Dispatchers.IO) { MuseNotificationListenerService.clearHistory(plan) }) {
                            NotificationHistoryChange.Applied ->
                                MuseToast.show(
                                    localizedResources.getQuantityString(R.plurals.ux89_notify_cleared, plan.totalCount, plan.totalCount),
                                )
                            NotificationHistoryChange.Changed -> {
                                val updated = withContext(Dispatchers.IO) {
                                    MuseNotificationListenerService.prepareHistoryClear(filter)
                                }
                                clearPlan = updated?.takeIf { it.totalCount > 0 }
                                MuseToast.show(localizedResources.getString(R.string.ux89_notify_clear_changed))
                            }
                            NotificationHistoryChange.Failed ->
                                MuseToast.show(localizedResources.getString(R.string.ux89_notify_clear_failed))
                        }
                    } finally {
                        historyBusy = false
                    }
                }
            },
        )
    }

    var deletingRecord by remember { mutableStateOf(false) }
    selectedRecord?.let { selected ->
        notifications.firstOrNull { MuseNotificationListenerService.keyOf(it) == MuseNotificationListenerService.keyOf(selected) }
    }?.let { record ->
        MuseDialog(
            onDismissRequest = { selectedRecord = null },
            title = record.title.ifBlank { record.packageName },
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = record.appLabel.ifBlank { record.packageName },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (record.appLabel.isNotBlank() && record.appLabel != record.packageName) {
                        Text(
                            text = record.packageName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = stringResource(if (record.isActive) R.string.notif_listener_active_label else R.string.notif_listener_removed_label),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    record.channelId?.takeIf { it.isNotBlank() }?.let { channel ->
                        Text(
                            text = stringResource(R.string.notif_listener_channel_label, channel),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    record.category?.takeIf { it.isNotBlank() }?.let { category ->
                        Text(
                            text = stringResource(R.string.notif_listener_category_label, category),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = record.text.ifBlank {
                            stringResource(R.string.notif_listener_no_text)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = SimpleDateFormat(MuseDateFormats.DATE_TIME_FULL_SEC, Locale.getDefault())
                            .format(Date(record.timestamp)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmText = stringResource(R.string.ux89_notify_delete_local),
            confirmEnabled = connected && !deletingRecord,
            destructive = true,
            onConfirm = {
                deletingRecord = true
                scope.launch {
                    try {
                        if (withContext(Dispatchers.IO) { MuseNotificationListenerService.delete(record) }) {
                            val selectedKey = selectedRecord?.let { MuseNotificationListenerService.keyOf(it) }
                            if (selectedKey == MuseNotificationListenerService.keyOf(record)) selectedRecord = null
                        } else {
                            MuseToast.show(saveFailed)
                        }
                    } finally {
                        deletingRecord = false
                    }
                }
            },
            dismissText = stringResource(R.string.common_close),
        )
    }
}

@Composable
internal fun NotificationMemoryPreference(
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    var examplesExpanded by rememberSaveable { mutableStateOf(false) }
    val expansionState = stringResource(
        if (examplesExpanded) R.string.notif_memory_examples_expanded else R.string.notif_memory_examples_collapsed,
    )
    SettingsSwitchRow(
        title = stringResource(R.string.notif_memory_title),
        titleMaxLines = Int.MAX_VALUE,
        subtitle = stringResource(R.string.notif_memory_desc),
        checked = checked,
        enabled = enabled,
        onCheckedChange = onCheckedChange,
    )
    MuseListItem(
        onClick = { examplesExpanded = !examplesExpanded },
        modifier = Modifier.semantics { stateDescription = expansionState },
        minHeight = MusePaddings.touchTarget,
        headlineContent = { Text(stringResource(R.string.notif_memory_examples_title)) },
        trailingContent = {
            Icon(if (examplesExpanded) MuseIcons.chevronUp else MuseIcons.chevronDown, contentDescription = null)
        },
    )
    if (examplesExpanded) {
        Text(
            text = stringResource(R.string.notif_memory_examples_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = MuseSpacing.md),
        )
    }
}

@Composable
private fun Ui106NotificationRecordRow(record: NotificationRecord, onClick: () -> Unit) {
    val time = remember(record.timestamp) { MuseDateFormats.dateTimeShort().format(Date(record.timestamp)) }
    val source = record.appLabel.ifBlank { record.packageName }
    MuseListItem(
        onClick = onClick,
        minHeight = MusePaddings.touchTarget,
        headlineContent = { Text(record.title.ifBlank { source }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                if (record.title.isNotBlank()) Text(source, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (record.text.isNotBlank()) Text(record.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val state = stringResource(
                    when {
                        !record.isRead -> R.string.notif_listener_unread_label
                        record.isActive -> R.string.notif_listener_active_label
                        else -> R.string.notif_listener_removed_label
                    },
                )
                Text("$time · $state", style = MaterialTheme.typography.labelMedium)
            }
        },
        trailingContent = { Icon(MuseIcons.chevronRight, contentDescription = null) },
    )
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun SensitiveSourceSwitches(labels: Map<String, String>, unlocked: Set<String>, change: (String, Boolean) -> Unit) {
    Ui106SensitiveSourceSwitches(labels, unlocked, enabled = true, change = change)
}

@Composable
private fun Ui106SensitiveSourceSwitches(
    labels: Map<String, String>,
    unlocked: Set<String>,
    enabled: Boolean,
    change: (String, Boolean) -> Unit,
) {
    val counts = labels.values.groupingBy { it }.eachCount()
    labels.forEach { (pkg, name) ->
        val label = if (counts.getValue(name) > 1) "$name ($pkg)" else name
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = MusePaddings.itemGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            MuseSwitch(
                contentDescription = label,
                checked = pkg in unlocked,
                onCheckedChange = if (enabled) ({ checked -> change(pkg, checked) }) else null,
            )
        }
    }
}
