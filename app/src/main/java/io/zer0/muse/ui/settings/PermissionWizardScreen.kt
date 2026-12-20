package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Box
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.automation.AutomationInitializer
import io.zer0.muse.automation.executors.RootRequestFailure
import io.zer0.muse.permission.PermissionCoordinator
import io.zer0.muse.tools.system.AccessibilityProviderInstaller
import io.zer0.muse.tools.system.AndroidPermissionLevel
import io.zer0.muse.tools.system.RootAuthorizer
import io.zer0.muse.tools.system.ShizukuAuthorizer
import io.zer0.muse.tools.system.ShizukuInstaller
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.statusColors
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import io.zer0.muse.accessibility.R as AccessibilityR

@Composable
fun PermissionWizardScreen(onBack: () -> Unit) {
    var wirelessOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    androidx.activity.compose.BackHandler { if (wirelessOpen) wirelessOpen = false else onBack() }
    if (wirelessOpen) {
        val registry: io.zer0.muse.tools.ToolRegistry = koinInject()
        val closeWireless = { wirelessOpen = false }
        io.zer0.muse.automation.ui.AutomationReadyContent(registry, closeWireless) {
            SettingsSubPageScaffold(title = stringResource(R.string.local_adb_title), onBack = closeWireless) {
                item { io.zer0.muse.automation.ui.LocalWirelessDebuggingSettings() }
            }
        }
        return
    }
    val a11yInstaller: AccessibilityProviderInstaller = koinInject()
    val shizukuInstaller: ShizukuInstaller = koinInject()
    val shizukuAuthorizer: ShizukuAuthorizer = koinInject()
    // 权限体系重设计: 向导以协调层快照为单一事实源（与工具预检/管理器同源），
    // 不再自带一套阻塞探针；刷新走协调层被动探测（off-main、零副作用）。
    val coordinator: PermissionCoordinator = koinInject()
    val snapshot by coordinator.snapshot.collectAsStateWithLifecycle()
    // v2.x: Root 授权请求(自「UI 自动化」页迁移 — 该页权限卡已收敛到本向导)
    // managerOrNull：初始化未完成时为 null，不抛——下面 requestRoot 前判空并给可读提示。
    val automationManager = AutomationInitializer.managerOrNull
    val wirelessDebugging = AutomationInitializer.localWirelessDebugging
    val wirelessStatus = wirelessDebugging?.status?.collectAsStateWithLifecycle()?.value

    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)
    val lifecycleOwner = LocalLifecycleOwner.current
    var sendAllowed by remember { mutableStateOf(false) }
    var readAllowed by remember { mutableStateOf(false) }
    var overlayAllowed by remember { mutableStateOf(false) }
    var systemChecked by remember { mutableStateOf(false) }
    val systemError = stringResource(R.string.settings_fix_external_failed)

    fun checkSystemAccess() {
        sendAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
        readAllowed = io.zer0.muse.notification.MuseNotificationListenerService.hasListenerAccess(context)
        overlayAllowed = Settings.canDrawOverlays(context)
        systemChecked = true
    }

    fun openShizuku(appHint: Int) {
        val hint = when (shizukuInstaller.openDestination()) {
            ShizukuInstaller.Destination.APP -> appHint
            ShizukuInstaller.Destination.DOWNLOAD -> R.string.automation_guard_shizuku_download
            ShizukuInstaller.Destination.FAILED -> R.string.automation_guard_shizuku_failed
        }
        MuseToast.show(localizedResources.getString(hint), 5000)
    }

    // 主通道状态全部派生自协调层快照。
    val shizukuInstalled = snapshot.shizukuInstalled
    val shizukuAvailable = snapshot.shizukuState in setOf(
        ShizukuAuthorizer.ShizukuState.NOT_AUTHORIZED,
        ShizukuAuthorizer.ShizukuState.USER_SERVICE_UNAVAILABLE,
        ShizukuAuthorizer.ShizukuState.READY,
    )
    val shizukuAuthorized = snapshot.shizukuState == ShizukuAuthorizer.ShizukuState.READY
    val shizukuVersionTooOld = snapshot.shizukuState == ShizukuAuthorizer.ShizukuState.VERSION_TOO_OLD
    val rootAvailable = snapshot.rootEnabled
    val rootManager = snapshot.rootManager
    // 有 root 方案但没装管理器：KernelSU/APatch 无管理器时 su 静默拒绝，需定向指引。
    val rootManagerMissing = snapshot.rootGrantState != RootAuthorizer.GrantState.NoRoot && rootManager == null
    val providerInstalled = snapshot.providerInstalled
    val providerBundled = snapshot.providerBundled
    val termuxInstalled = snapshot.termuxAvailability != io.zer0.muse.terminal.TermuxChannel.Availability.NotInstalled
    val termuxOutdated = snapshot.termuxAvailability is io.zer0.muse.terminal.TermuxChannel.Availability.OutdatedVersion

    var rootRequesting by remember { mutableStateOf(false) }

    // v2.2.1: Termux 扩展通道(可选;不参与"三通道权限等级"判定)
    val termuxChannel = remember { io.zer0.muse.terminal.TermuxChannel.get(context) }
    val refreshOwner = remember(scope) {
        PermissionWizardRefresh<Boolean, TermuxWizardStatus>(scope) { stage, error ->
            Logger.w("PermissionWizard", "读取权限状态失败 ($stage)", error)
        }
    }
    val refreshState by refreshOwner.state.collectAsStateWithLifecycle()
    val primary = refreshState.primary
    val suiAvailable = (primary as? PermissionWizardCheck.Confirmed)?.value == true

    fun refreshAsync(forceTermuxProbe: Boolean = true) {
        checkSystemAccess()
        refreshOwner.request(
            checkPrimary = {
                if (forceTermuxProbe) shizukuAuthorizer.resetBindBackoff()
                coordinator.refresh()
                shizukuAuthorizer.isSuiBackendAvailable()
            },
            checkTermux = {
                val permitted = termuxChannel.hasPermission()
                val probeable = termuxChannel.isInstalled() && permitted &&
                    termuxChannel.availability() is io.zer0.muse.terminal.TermuxChannel.Availability.Ready
                if (probeable) {
                    val ready = termuxChannel.probe(forceRefresh = forceTermuxProbe) is
                        io.zer0.muse.terminal.TermuxChannel.Availability.Ready
                    TermuxWizardStatus(permitted, ready, termuxChannel.lastError)
                } else {
                    TermuxWizardStatus(permitted, probeOk = null, detail = null)
                }
            },
        )
    }
    // v2.6.7 修复: Termux 的 RUN_COMMAND 是 dangerous 运行时权限，
    // 必须由系统弹框授予（设置页里没有这个开关）。
    val termuxPermissionLauncher =
        androidx.activity.compose.rememberLauncherForActivityResult(
            contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
        ) { granted ->
            if (!granted) {
                MuseToast.show(context.getString(R.string.permission_termux_grant_denied_hint), 3500)
            }
            refreshAsync(forceTermuxProbe = false)
        }

    // Root 与 Termux 属于可选升级通道：初始跟随「是否已配置」展开，
    // 但用户手动折叠后必须真的能收起（此前用 `showAdvanced || advancedReady` 恒展开）。
    var showAdvanced by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf<Boolean?>(null) }
    var showActionHelp by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(lifecycleOwner, refreshOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            refreshAsync(forceTermuxProbe = false)
            try {
                awaitCancellation()
            } finally {
                refreshOwner.cancel()
            }
        }
    }

    val currentLevel =
        AndroidPermissionLevel.highestOf(
            AndroidPermissionLevel.ACCESSIBILITY to (snapshot.accessibilityEnabled && !snapshot.accessibilityServiceDead),
            AndroidPermissionLevel.SHIZUKU to (shizukuAvailable && shizukuAuthorized),
            AndroidPermissionLevel.ROOT to (rootAvailable || suiAvailable),
        )

    val scroll = rememberScrollState()
    SettingsSubPageScaffold(
        title = stringResource(R.string.permission_wizard_title),
        bodyInteractions = scroll.interactionSource,
        onBack = onBack,
        headerActions = {
            MuseTactileButton(
                icon = MuseIcons.refresh,
                onClick = { refreshAsync() },
                contentDescription = stringResource(R.string.permission_refresh),
                enabled = primary != PermissionWizardCheck.Checking,
            )
        },
        body = {
            Column(
                modifier = Modifier.fillMaxSize()
                    .verticalScroll(scroll)
                    .padding(horizontal = MusePaddings.screen)
                    .padding(bottom = MusePaddings.screen),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.cardGap),
            ) {
                if (primary !is PermissionWizardCheck.Confirmed) {
                    PermissionWizardCheckPanel(
                        title = stringResource(R.string.permission_current_level),
                        checking = primary == PermissionWizardCheck.Checking,
                        onRetry = { refreshAsync() },
                    )
                } else {
                    val levelRes = when (currentLevel) {
                        AndroidPermissionLevel.NONE -> R.string.permission_level_none
                        AndroidPermissionLevel.ACCESSIBILITY -> R.string.permission_level_accessibility
                        AndroidPermissionLevel.SHIZUKU -> R.string.permission_level_shizuku
                        AndroidPermissionLevel.ROOT -> R.string.permission_level_root
                    }
                    PermissionWizardPrivacyStatus(stringResource(levelRes))
                }

                if (primary is PermissionWizardCheck.Confirmed) {
                    Ui106PermissionsHeading(stringResource(R.string.ui106_permissions_automation))
                    Text(
                        stringResource(R.string.tool_access_phone_scope),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    AccessibilityAuthorizationCard(snapshot) {
                        if (!a11yInstaller.openSettings()) {
                            MuseToast.show(context.getString(R.string.automation_guard_settings_failed))
                        }
                    }
                }

                Ui106PermissionsHeading(stringResource(R.string.ui106_permissions_system_access))
                CardGroup {
                    val appUri = Uri.fromParts("package", context.packageName, null)
                    content(key = "send_notifications") {
                        Box(Modifier.settingsSearchTarget(SettingsSearchFocus.SystemNotifications, ready = systemChecked)) {
                            Ui106PermissionsSystemRow(
                                title = stringResource(R.string.ui106_permissions_send),
                                detail = stringResource(R.string.ui106_permissions_send_use),
                                granted = sendAllowed.takeIf { systemChecked },
                                onClick = {
                                    ui106OpenPermissionsSettings(
                                        context,
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                        systemError,
                                    )
                                },
                            )
                        }
                    }
                    content(key = "read_notifications") {
                        Ui106PermissionsSystemRow(
                            title = stringResource(R.string.ui106_permissions_read),
                            detail = stringResource(R.string.ui106_permissions_read_use),
                            granted = readAllowed.takeIf { systemChecked },
                            onClick = {
                                ui106OpenPermissionsSettings(
                                    context,
                                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    systemError,
                                )
                            },
                        )
                    }
                    content(key = "overlay") {
                        Ui106PermissionsSystemRow(
                            title = stringResource(R.string.ui106_permissions_overlay),
                            detail = stringResource(R.string.ui106_permissions_overlay_use),
                            granted = overlayAllowed.takeIf { systemChecked },
                            onClick = {
                                ui106OpenPermissionsSettings(context, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, appUri), systemError)
                            },
                        )
                    }
                }

                if (io.zer0.muse.automation.localadb.LocalWirelessDebugging.supported) {
                    CardGroup {
                        navigationItem(
                            title = stringResource(R.string.local_adb_title),
                            subtitle = stringResource(
                                when (wirelessStatus) {
                                    null -> R.string.local_adb_unavailable
                                    io.zer0.muse.automation.localadb.LocalWirelessDebugging.Status.CONNECTED -> R.string.local_adb_connected
                                    else -> R.string.local_adb_disconnected
                                },
                        ),
                            titleMaxLines = Int.MAX_VALUE,
                            onClick = { wirelessOpen = true },
                        )
                    }
                }

                if (primary !is PermissionWizardCheck.Confirmed) return@Column

                // 通道 1.5(v2.2.1): 无障碍独立 Provider — 可选增强:主应用更新不打断无障碍授权
                if (providerBundled || providerInstalled) {
                    A11yProviderCard(
                        installed = providerInstalled,
                        bundled = providerBundled,
                        installedServiceLabel = snapshot.providerServiceLabel,
                        needsBrandUpdate = snapshot.providerNeedsBrandUpdate,
                        needsAbortUpdate = snapshot.providerNeedsAbortUpdate,
                        onInstall = {
                            val launched = a11yInstaller.installProvider()
                            if (!launched) {
                                MuseToast.show(context.getString(R.string.permission_a11y_provider_install_failed))
                            }
                            refreshAsync()
                        },
                    )
                }

                // 通道 2: Shizuku
                ShizukuChannelCard(
                    installed = shizukuInstalled,
                    available = shizukuAvailable,
                    authorized = shizukuAuthorized,
                    permissionGranted = snapshot.shizukuPermissionGranted,
                    versionTooOld = shizukuVersionTooOld,
                    onInstall = {
                        if (!shizukuInstaller.openDownloadPage()) {
                            MuseToast.show(context.getString(R.string.automation_guard_shizuku_failed))
                        }
                    },
                    onAuthorize = {
                        // 先给一次即时反馈：授权弹窗由 Shizuku 应用弹出，没弹出来时用户也得知道点到了。
                        MuseToast.show(context.getString(R.string.permission_shizuku_request_sent_hint), 4000)
                        scope.launch {
                            when (shizukuAuthorizer.requestPermission()) {
                                ShizukuAuthorizer.PermissionRequestResult.Granted -> Unit
                                ShizukuAuthorizer.PermissionRequestResult.PermanentlyDenied -> {
                                    // 系统弹窗已被「不再询问」封死：直开 Shizuku 应用内授权页手动允许。
                                    openShizuku(R.string.permission_shizuku_manual_grant_hint)
                                }
                                ShizukuAuthorizer.PermissionRequestResult.Denied ->
                                    MuseToast.show(localizedResources.getString(R.string.permission_shizuku_denied_toast))
                                ShizukuAuthorizer.PermissionRequestResult.Timeout -> {
                                    // 超时多半是弹窗没起来（后台启动限制/管理器不在当前用户）：
                                    // 直开 Shizuku，让用户手动确认，而不是只弹一句「超时」。
                                    openShizuku(R.string.permission_shizuku_manual_grant_hint)
                                }
                                ShizukuAuthorizer.PermissionRequestResult.Unavailable ->
                                    MuseToast.show(localizedResources.getString(R.string.permission_shizuku_unavailable_toast))
                            }
                            // 授权状态刚变化过：清掉旧退避，让这次刷新真正尝试绑定 Shell 服务。
                            shizukuAuthorizer.resetBindBackoff()
                            refreshAsync(forceTermuxProbe = false)
                        }
                    },
                    onStartService = {
                        // 直开已安装的 Shizuku(启动服务要在它里面点),不再错误地跳下载页。
                        openShizuku(R.string.permission_shizuku_opened_toast)
                    },
                )

                // 五张卡并列时最靠前的是没开通的 Root/Termux，等于同时飘三张红；
                // 收进一个折叠，已经装上或已授权的机器直接展开，不让现有配置看起来消失了。
                val advancedReady = rootAvailable || suiAvailable || termuxInstalled
                val advancedExpanded = showAdvanced ?: advancedReady
                CardGroup {
                    navigationItem(
                        title = stringResource(R.string.permission_advanced_channels),
                        onClick = { showAdvanced = !advancedExpanded },
                        expanded = advancedExpanded,
                        titleMaxLines = Int.MAX_VALUE,
                    )
                }
                if (advancedExpanded) {
                    // 通道 3: Root — 未授权时主行为是发起 su 授权请求(Magisk/KernelSU 弹窗)
                    ChannelCard(
                        title = stringResource(R.string.root_section_title),
                        optional = true,
                        actionBusy = rootRequesting,
                        enabled = rootAvailable,
                        enabledText = stringResource(R.string.root_status_available),
                        disabledText = stringResource(R.string.root_status_unavailable),
                        actionText = if (!rootAvailable) stringResource(R.string.automation_root_action_request) else "",
                        onAction = {
                            if (!rootRequesting) {
                                scope.launch {
                                    val manager = automationManager
                                    if (manager == null) {
                                        MuseToast.show(localizedResources.getString(R.string.automation_root_failed))
                                        return@launch
                                    }
                                    rootRequesting = true
                                    val result = try {
                                        manager.requestRoot()
                                    } finally {
                                        rootRequesting = false
                                    }
                                    if (result.granted) {
                                        MuseToast.show(localizedResources.getString(R.string.automation_root_granted))
                                    } else {
                                        val failure = result.failure ?: RootRequestFailure.ERROR
                                        val msgRes =
                                            when (failure) {
                                                RootRequestFailure.NO_SU_BINARY -> R.string.automation_root_no_su
                                                RootRequestFailure.TIMEOUT -> R.string.automation_root_timeout
                                                RootRequestFailure.DENIED -> R.string.automation_root_denied
                                                RootRequestFailure.ERROR -> R.string.automation_root_failed
                                            }
                                        MuseToast.show(localizedResources.getString(msgRes))
                                    }
                                    refreshAsync(forceTermuxProbe = false)
                                }
                            }
                        },
                    )

                    // 有 root 方案却没装管理器：su 会被静默拒绝，告诉用户去装哪个，而不是笼统报「未授权」。
                    if (rootManagerMissing) {
                        Text(
                            text = stringResource(R.string.permission_root_manager_missing),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    // Termux 版本过旧（Play 商店版停更）拿不到结果回传，先于授权提示给出更新指引。
                    if (termuxOutdated) {
                        Text(
                            text = stringResource(R.string.permission_termux_outdated),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    // 通道 4(v2.2.1): Termux 扩展通道 — 完整 Linux 环境命令执行(可选)
                    val termux = refreshState.termux
                    if (termux is PermissionWizardCheck.Confirmed) {
                        TermuxChannelCard(
                            installed = termuxInstalled,
                            permitted = termux.value.permitted,
                            probeOk = termux.value.probeOk,
                            detail = termux.value.detail,
                            onGet = {
                                runCatching {
                                    context.startActivity(
                                        android.content.Intent(
                                            android.content.Intent.ACTION_VIEW,
                                            android.net.Uri.parse("https://f-droid.org/packages/com.termux/"),
                                        ),
                                    )
                                }.onFailure {
                                    MuseToast.show(localizedResources.getString(R.string.automation_guard_termux_get))
                                }
                            },
                            onGrant = {
                                // v2.6.7 修复（用户反馈：Termux 永远授不上权限）:
                                // `com.termux.permission.RUN_COMMAND` 是 Termux 自己声明的
                                // `dangerous` 运行时权限（Termux 官方安全公告原文:
                                // "a `dangerous` runtime permission, to be granted to the calling app"）。
                                //
                                // 这类权限只能由系统弹框授予，或 `adb shell pm grant`，
                                // **不会**出现在设置页的权限列表里。旧实现只跳
                                // ACTION_APPLICATION_DETAILS_SETTINGS，于是:
                                //   跳过去 → 那里没有这个开关 → 回来 hasPermission() 仍 false → 永远卡住。
                                // 多数 ROM 都没有「附加权限」二级页，文案里的入口实际不存在。
                                //
                                // 正确做法:直接在 Muse 侧发起运行时请求，让系统弹授权框。
                                // Termux 未安装 / 未声明该权限时，系统会直接回调拒绝，
                                // 此时再回落成 adb 引导（下面 tryStart 那段保留）。
                                val activity = context.findActivity()
                                // launcher 始终已注册（Compose 组合期创建），有 Activity 就发请求。
                                // 未装 Termux 时系统会直接回调拒绝，由 denied 提示引导用户先装。
                                if (activity != null) {
                                    termuxPermissionLauncher.launchSafely(
                                        io.zer0.muse.terminal.TermuxChannel.PERMISSION,
                                        context,
                                    )
                                    return@TermuxChannelCard
                                }
                                // 回落: 无法发起运行时请求时，给可自查的 adb 命令而不是指错路。
                                val pkg = io.zer0.muse.terminal.TermuxChannel.PKG
                                val pkgUri = android.net.Uri.fromParts("package", pkg, null)

                                // ① 部分 ROM(ColorOS/MIUI/EMUI)支持直接开应用详情并定位到权限页
                                fun tryStart(action: String, uri: android.net.Uri?): Boolean = runCatching {
                                    val i = if (uri != null) {
                                        android.content.Intent(action, uri)
                                    } else {
                                        android.content.Intent(action)
                                    }
                                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    context.startActivity(i)
                                }.isSuccess

                                val ok = tryStart(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri) ||
                                    tryStart(android.provider.Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS, null)

                                if (!ok) {
                                    MuseToast.show(localizedResources.getString(R.string.permission_termux_grant_manual_hint), 3500)
                                } else {
                                    // 跳转成功也要给逐步指引 —— 应用信息首屏看不到这个开关。
                                    MuseToast.show(localizedResources.getString(R.string.permission_termux_grant_toast), 3500)
                                }
                            },
                            onOpenApp = {
                                runCatching {
                                    context.packageManager.getLaunchIntentForPackage(io.zer0.muse.terminal.TermuxChannel.PKG)
                                        ?.let { context.startActivity(it) }
                                        ?: MuseToast.show(localizedResources.getString(R.string.automation_guard_termux_open))
                                }.onFailure {
                                    MuseToast.show(localizedResources.getString(R.string.automation_guard_termux_open))
                                }
                            },
                        )
                    } else {
                        PermissionWizardCheckPanel(
                            title = stringResource(R.string.permission_termux_title),
                            checking = termux == PermissionWizardCheck.Checking,
                            onRetry = { refreshAsync() },
                        )
                    }
                }

                // Sui 后端兼容提示
                if (suiAvailable) {
                    PermissionPanel {
                        Row(
                            modifier = Modifier.padding(MuseSpacing.lg),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = MuseIcons.circleCheck,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.icon),
                            )
                            Spacer(Modifier.width(MuseSpacing.md))
                            Text(
                                text = stringResource(R.string.permission_sui_detected),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }

                CardGroup {
                    navigationItem(
                        title = stringResource(R.string.permission_global_action_title),
                        onClick = { showActionHelp = !showActionHelp },
                        expanded = showActionHelp,
                        titleMaxLines = Int.MAX_VALUE,
                    )
                    if (showActionHelp) {
                        item(
                            headlineContent = {
                                Text(
                                    text = stringResource(R.string.permission_action_id_help),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            },
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun PermissionPanel(panelContent: @Composable () -> Unit) {
    CardGroup { content { panelContent() } }
}

private data class TermuxWizardStatus(val permitted: Boolean, val probeOk: Boolean?, val detail: String?)

@Composable
private fun PermissionWizardCheckPanel(title: String, checking: Boolean, onRetry: () -> Unit) {
    PermissionPanel {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = stringResource(
                    if (checking) R.string.permission_check_in_progress else R.string.permission_check_unavailable,
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (!checking) {
                MuseCapsuleButton(
                    text = stringResource(R.string.permission_refresh_status),
                    onClick = onRetry,
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    labelMaxLines = Int.MAX_VALUE,
                )
            }
        }
    }
}

@Composable
internal fun PermissionWizardPrivacyStatus(title: String) {
    Ui106PermissionsStatus(
        title = title,
        detail = stringResource(
            R.string.permission_privacy_notice_body,
            stringResource(AccessibilityR.string.device_automation_cloud_vision_disclosure),
        ),
    )
}

@Composable
internal fun AccessibilityAuthorizationCard(
    snapshot: PermissionCoordinator.PermissionSnapshot,
    onOpenSettings: () -> Unit,
) {
    val builtInLabel = stringResource(R.string.automation_permission_a11y)
    val standaloneLabel = snapshot.providerServiceLabel ?: stringResource(R.string.permission_a11y_provider_title)
    ChannelCard(
        title = stringResource(R.string.accessibility_section_title),
        enabled = snapshot.accessibilityEnabled && !snapshot.accessibilityServiceDead,
        enabledText = stringResource(R.string.accessibility_status_enabled),
        disabledText = stringResource(
            if (snapshot.accessibilityServiceDead) R.string.ui106_permissions_screen_unavailable
            else R.string.permission_accessibility_builtin_off,
        ),
        actionText = stringResource(R.string.permission_accessibility_open_system_settings),
        onAction = onOpenSettings,
        details = listOfNotNull(
            stringResource(R.string.permission_accessibility_builtin_system_label, builtInLabel),
            if (snapshot.providerInstalled) {
                stringResource(R.string.permission_accessibility_standalone_system_label, standaloneLabel)
            } else {
                null
            },
        ),
    )
}

@Composable
private fun ChannelCard(
    title: String,
    enabled: Boolean,
    enabledText: String,
    disabledText: String,
    actionText: String,
    onAction: () -> Unit,
    // 可选通道没开通不是故障，不该和主通道一起飘红。
    optional: Boolean = false,
    actionBusy: Boolean = false,
    details: List<String> = emptyList(),
) {
    PermissionPanel {
        Column(modifier = Modifier.padding(MuseSpacing.lg)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(
                    imageVector = if (enabled) {
                        MuseIcons.circleCheck
                    } else if (optional) {
                        MuseIcons.lock
                    } else {
                        MuseIcons.alertTriangle
                    },
                    contentDescription = null,
                    tint = when {
                        enabled -> MaterialTheme.statusColors.success
                        optional -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.error
                    },
                    modifier = Modifier.size(MuseIconSizes.icon),
                )
            }
            Spacer(Modifier.height(MuseSpacing.sm))
            Text(
                text = if (enabled) enabledText else disabledText,
                style = MaterialTheme.typography.bodyMedium,
                color = if (enabled || optional) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
            details.forEach { message ->
                Spacer(Modifier.height(MuseSpacing.xs))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (actionText.isNotBlank()) {
                Spacer(Modifier.height(MuseSpacing.md))
                // ST-08b: M3 Button → MuseCapsuleButton(主样式)
                Ui106PermissionsAction(
                    title = if (actionBusy) stringResource(R.string.permission_check_in_progress) else actionText,
                    icon = MuseIcons.chevronRight,
                    onClick = onAction.takeUnless { actionBusy },
                )
            }
            Spacer(Modifier.height(MuseSpacing.sm))
        }
    }
}

@Composable
private fun ShizukuChannelCard(
    installed: Boolean,
    available: Boolean,
    authorized: Boolean,
    permissionGranted: Boolean,
    versionTooOld: Boolean,
    onInstall: () -> Unit,
    onAuthorize: () -> Unit,
    onStartService: () -> Unit,
) {
    PermissionPanel {
        Column(modifier = Modifier.padding(MuseSpacing.lg)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.shizuku_section_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val ready = installed && available && authorized
                Icon(
                    imageVector = if (ready) MuseIcons.circleCheck else MuseIcons.lock,
                    contentDescription = null,
                    tint = if (ready) MaterialTheme.statusColors.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.icon),
                )
            }
            Spacer(Modifier.height(MuseSpacing.sm))
            // 分步状态展示
            StatusLine(
                done = installed,
                text = if (installed) {
                    stringResource(R.string.shizuku_apk_installed)
                } else {
                    stringResource(R.string.shizuku_apk_not_installed)
                },
            )
            StatusLine(
                done = available,
                text = when {
                    versionTooOld -> stringResource(R.string.permission_shizuku_version_old)
                    available -> stringResource(R.string.shizuku_service_running)
                    else -> stringResource(R.string.shizuku_service_not_running)
                },
            )
            // 服务未运行时给出可操作的激活路径(重启后必掉是非 root 设备的常态,不是故障)。
            // 版本过旧不是「未激活」，别给无线调试指引误导用户。
            if (installed && !available && !versionTooOld) {
                Spacer(Modifier.height(MuseSpacing.smTight))
                Text(
                    text = stringResource(R.string.permission_shizuku_activation_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            StatusLine(
                done = permissionGranted,
                text = if (permissionGranted) {
                    stringResource(R.string.shizuku_status_authorized)
                } else {
                    stringResource(R.string.shizuku_status_unauthorized_long)
                },
            )
            if (permissionGranted && !authorized) {
                Spacer(Modifier.height(MuseSpacing.smTight))
                Text(
                    text = stringResource(R.string.permission_shizuku_service_not_ready),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(MuseSpacing.md))
            Column {
                // ST-08b: 三个动作按钮 M3 Button → MuseCapsuleButton(fillWidth = false 保持并排)
                if (!installed) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.shizuku_install_btn),
                        onClick = onInstall,
                        fillWidth = false,
                        labelMaxLines = Int.MAX_VALUE,
                    )
                } else if (!available) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.permission_open_shizuku_service),
                        onClick = onStartService,
                        fillWidth = false,
                        labelMaxLines = Int.MAX_VALUE,
                    )
                } else if (!authorized && !permissionGranted) {
                    // 已授权但 Shell 服务没绑上时不再给「授权」按钮：再点只会拿到「已授权」，
                    // 用户看到的就是「点了什么也没发生」。用刷新重试绑定。
                    MuseCapsuleButton(
                        text = stringResource(R.string.shizuku_authorize_btn),
                        onClick = onAuthorize,
                        fillWidth = false,
                        labelMaxLines = Int.MAX_VALUE,
                    )
                }
            }
        }
    }
}

@Composable
private fun TermuxChannelCard(
    installed: Boolean,
    permitted: Boolean,
    probeOk: Boolean?,
    detail: String?,
    onGet: () -> Unit,
    onGrant: () -> Unit,
    onOpenApp: () -> Unit,
) {
    PermissionPanel {
        Column(modifier = Modifier.padding(MuseSpacing.lg)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.permission_termux_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val ready = installed && permitted && probeOk == true
                Icon(
                    imageVector = if (ready) MuseIcons.circleCheck else MuseIcons.lock,
                    contentDescription = null,
                    tint = if (ready) MaterialTheme.statusColors.success else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.icon),
                )
            }
            Spacer(Modifier.height(MuseSpacing.sm))
            StatusLine(
                done = installed,
                text =
                if (installed) {
                    stringResource(R.string.permission_termux_apk_installed)
                } else {
                    stringResource(R.string.permission_termux_apk_not_installed)
                },
            )
            StatusLine(
                done = permitted,
                text =
                if (permitted) {
                    stringResource(R.string.permission_termux_permission_ok)
                } else {
                    stringResource(R.string.permission_termux_permission_missing)
                },
            )
            StatusLine(
                done = probeOk == true,
                text =
                when (probeOk) {
                    true -> stringResource(R.string.permission_termux_probe_ok)
                    false -> stringResource(R.string.permission_termux_probe_failed)
                    null -> stringResource(R.string.permission_termux_probe_unchecked)
                },
            )
            // 探测失败时把通道自己报的原因摊开：三条回传路径全空、服务起不来、配置没生效
            // 是三种完全不同的修法，只给一句「探测失败」用户无从下手。
            if (probeOk == false && !detail.isNullOrBlank()) {
                Spacer(Modifier.height(MuseSpacing.smTight))
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (installed && permitted && probeOk != true) {
                Spacer(Modifier.height(MuseSpacing.sm))
                // issue #3.4: 用户反映「手册里追加的允许外部调用指令也无效」。
                // 根因是只写 termux.properties 不会生效,必须 termux-reload-settings
                // (旧文案只写了「重启 Termux」,部分 ROM/后台场景下重启不生效)。
                // 这里给出完整两步命令,并支持点一下复制,避免手敲出错。
                val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                val termuxCmd = "echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings"
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stringResource(R.string.permission_termux_config_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(MuseSpacing.smTight))
                    // lint LocalContextGetResourceValueCall: 资源取值必须在组合期完成,
                    // 不能在点击回调里调 getString。这里文案无占位符,用无参 stringResource。
                    val copyDoneText = stringResource(R.string.permission_termux_copy_cmd_done)
                    MuseCapsuleButton(
                        text = stringResource(R.string.permission_termux_copy_cmd),
                        onClick = {
                            clipboard.setText(androidx.compose.ui.text.AnnotatedString(termuxCmd))
                            MuseToast.show(copyDoneText)
                        },
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        labelMaxLines = Int.MAX_VALUE,
                    )
                }
            }
            Spacer(Modifier.height(MuseSpacing.md))
            Column {
                when {
                    !installed -> {
                        MuseCapsuleButton(
                            text = stringResource(R.string.permission_termux_get_btn),
                            onClick = onGet,
                            fillWidth = false,
                            labelMaxLines = Int.MAX_VALUE,
                        )
                    }

                    !permitted -> {
                        MuseCapsuleButton(
                            text = stringResource(R.string.permission_termux_grant_btn),
                            onClick = onGrant,
                            fillWidth = false,
                            labelMaxLines = Int.MAX_VALUE,
                        )
                    }

                    probeOk != true -> {
                        MuseCapsuleButton(
                            text = stringResource(R.string.permission_termux_open_btn),
                            onClick = onOpenApp,
                            fillWidth = false,
                            labelMaxLines = Int.MAX_VALUE,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun A11yProviderCard(
    installed: Boolean,
    bundled: Boolean,
    installedServiceLabel: String?,
    needsBrandUpdate: Boolean,
    needsAbortUpdate: Boolean,
    onInstall: () -> Unit,
) {
    PermissionPanel {
        Column(modifier = Modifier.padding(MuseSpacing.lg)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = installedServiceLabel ?: stringResource(R.string.permission_a11y_provider_title),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                // 可选增强:未安装时用中性色,避免与"未授权的必需通道"混淆
                Icon(
                    imageVector = if (installed) MuseIcons.circleCheck else MuseIcons.alertTriangle,
                    contentDescription = null,
                    tint =
                    if (installed) {
                        MaterialTheme.statusColors.success
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(MuseIconSizes.icon),
                )
            }
            Spacer(Modifier.height(MuseSpacing.sm))
            Text(
                text = stringResource(
                    if (installed) R.string.permission_a11y_provider_installed
                    else R.string.permission_a11y_provider_not_installed,
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(MuseSpacing.sm))
            Text(
                text = stringResource(R.string.permission_a11y_provider_desc),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(MuseSpacing.md))
            if (needsAbortUpdate) {
                Text(
                    text = stringResource(R.string.automation_guard_provider_update),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(MuseSpacing.sm))
            }
            Column {
                if (bundled && (!installed || needsBrandUpdate || needsAbortUpdate)) {
                    MuseCapsuleButton(
                        text = stringResource(
                            if (installed) {
                                R.string.permission_a11y_provider_update_btn
                            } else {
                                R.string.permission_a11y_provider_install_btn
                            },
                        ),
                        onClick = onInstall,
                        fillWidth = false,
                        labelMaxLines = Int.MAX_VALUE,
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusLine(done: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = MuseSpacing.xxs)) {
        Icon(
            imageVector = if (done) MuseIcons.circleCheck else MuseIcons.lock,
            contentDescription = null,
            // 步骤没完成只是"还没开通"，这些通道本身是可选的，报错误色等于同时喊五张卡。
            tint = if (done) MaterialTheme.statusColors.success else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(MuseIconSizes.iconSmall),
        )
        Spacer(Modifier.width(MuseSpacing.sm))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

