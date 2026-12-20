package io.zer0.muse.automation.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.automation.AutomationRuntime
import io.zer0.muse.automation.appcontrol.AndroidAppController
import io.zer0.muse.automation.appcontrol.InstalledAppInfo
import io.zer0.muse.automation.capability.AutomationReadiness
import io.zer0.muse.automation.capability.accessibilityReadiness
import io.zer0.muse.automation.capability.readiness
import io.zer0.muse.automation.capability.shellReadiness
import io.zer0.muse.automation.capability.virtualDisplayReadiness
import io.zer0.muse.automation.core.AutomationManager
import io.zer0.muse.automation.core.AutonomousAccessibilityGrant
import io.zer0.muse.automation.vdisplay.VirtualDisplayBinderRegistry
import io.zer0.muse.automation.vdisplay.VirtualDisplayHandoffRegistry
import io.zer0.muse.data.AutomationSettingsStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.permission.PermissionCoordinator
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.settings.SettingsLoadAttempt
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.settings.SettingsSubPageTransition
import io.zer0.muse.ui.settings.VerifiedSettingWrite
import io.zer0.muse.ui.settings.rememberSettingsLoad
import io.zer0.muse.ui.settings.rememberVerifiedSettingWrite
import io.zer0.muse.ui.settings.settingFailure
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.titleMediumStrong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent

/**
 * UI 自动化设置页。
 *
 * 收敛为「总览（能力仪表盘 + 总闸 + 三大入口）+ 三个专注子页」，
 * 避免子页继续重复渲染总览横幅和主开关，并在回到前台时自动刷新无障碍与服务状态。
 */
@Suppress("LongMethod", "FunctionNaming")
@Composable
fun AutomationSettingsPage(
    manager: AutomationManager,
    onBack: () -> Unit = {},
    /** v1.xxx: F-24 编排入口 — 跳到定时任务页编排自动化动作。 */
    onOpenScheduledTasks: () -> Unit = {},
    /** v2.x: 权限配置向导入口。 */
    onOpenPermissionWizard: () -> Unit = {},
    /** Tasker/外部自动化开关；可选以保持 Robolectric 页面测试不依赖 Koin。 */
    settings: SettingsRepository? = null,
    permissionCoordinator: PermissionCoordinator? = null,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val resolvedCoordinator = remember(permissionCoordinator) {
        permissionCoordinator ?: runCatching {
            KoinJavaComponent.getOrNull<PermissionCoordinator>(PermissionCoordinator::class.java)
        }.getOrNull()
    }
    val chatViewModel: ChatViewModel? = remember {
        runCatching { KoinJavaComponent.getOrNull<ChatViewModel>(ChatViewModel::class.java) }.getOrNull()
    }

    val taskerLoad = rememberSettingsLoad()
    val masterLoad = rememberSettingsLoad()
    val taskerEnabled = settings?.let { taskerLoad.observe(it.taskerTriggerEnabledFlow) }
    val automationEnabled = settings?.let { masterLoad.observe(it.automationEnabledFlow) }
    val masterWrite = rememberVerifiedSettingWrite()
    val taskerWrite = rememberVerifiedSettingWrite()
    val activeProviderId = settings?.activeProviderIdFlow?.collectAsStateWithLifecycle(initialValue = null)?.value
    val selectedModelId = settings?.selectedModelIdFlow?.collectAsStateWithLifecycle(initialValue = null)?.value
    val providers = settings?.providersFlow?.collectAsStateWithLifecycle(initialValue = emptyList())?.value.orEmpty()
    val router = remember { KoinJavaComponent.getOrNull<AgentModelRouter>(AgentModelRouter::class.java) }
    val routes = router?.snapshot?.collectAsStateWithLifecycle()?.value ?: AgentModelRouter.Snapshot()
    val visionBinding = AgentModelRouter.deviceVisionBinding(routes, providers, activeProviderId, selectedModelId)
    val visionRoute = AgentModelRouter.inspect(AgentModelRouter.Role.VISION, visionBinding, providers)
    val visionModelId = (visionRoute as? AgentModelRouter.Route.Selected)?.model?.name

    var handoffExpanded by remember { mutableStateOf<VirtualDisplayHandoffRegistry.Handoff?>(null) }
    val permissionState by manager.permissionState.collectAsStateWithLifecycle()
    val coordSnapshotState = resolvedCoordinator?.snapshot?.collectAsStateWithLifecycle()
    val a11yDead = coordSnapshotState?.value?.accessibilityServiceDead == true
    val handoffs by VirtualDisplayHandoffRegistry.handoffsFlow.collectAsStateWithLifecycle()

    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<FourPointSelfTestResult?>(null) }
    val automationSettingsStore = remember { AutomationSettingsStore(context.applicationContext) }
    var autonomousDraft by remember { mutableStateOf(AutonomousAccessibilityDraftState()) }
    var packageEditor by remember { mutableStateOf(AutonomousAccessibilityDraftState().allowedPackages.joinToString("\n")) }
    var autonomousLoaded by remember { mutableStateOf(false) }
    var taskPreview by remember { mutableStateOf<ChatViewModel.AutonomousAccessibilityTaskPreview?>(null) }
    val taskGrant by automationSettingsStore.autonomousAccessibilityGrantFlow.collectAsStateWithLifecycle(initialValue = null)
    val savedWindow by automationSettingsStore.autonomousAccessibilityWindowFlow.collectAsStateWithLifecycle(initialValue = null)
    val ledger by automationSettingsStore.autonomousAccessibilityLedgerFlow.collectAsStateWithLifecycle(initialValue = null)
    var refreshId by remember { mutableStateOf(0) }
    var installedApps by remember { mutableStateOf<List<InstalledAppInfo>>(emptyList()) }

    var subPage by rememberSaveable { mutableStateOf(AutomationSubPage.LANDING) }
    BackHandler(enabled = subPage != AutomationSubPage.LANDING) { subPage = AutomationSubPage.LANDING }

    DisposableEffect(lifecycleOwner, manager, resolvedCoordinator) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshId++
                scope.launch {
                    try {
                        manager.refreshPermissions()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Logger.w("AutomationSettings", "Unable to refresh permissions", error)
                    }
                    testResult = null
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(automationSettingsStore, chatViewModel) {
        autonomousDraft =
            AutonomousAccessibilityDraftState.fromWindow(
                automationSettingsStore.autonomousAccessibilityWindowFlow.first(),
            )
        packageEditor = autonomousDraft.allowedPackages.joinToString("\n")
        autonomousLoaded = true
    }

    LaunchedEffect(refreshId, subPage, chatViewModel) {
        if (subPage == AutomationSubPage.AUTONOMOUS) {
            taskPreview = null
            taskPreview = try {
                chatViewModel?.autonomousAccessibilityTaskPreview()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("AutomationSettings", "Cannot load task preview", error)
                null
            }
        }
    }

    LaunchedEffect(subPage, manager) {
        if (subPage == AutomationSubPage.AUTONOMOUS && installedApps.isEmpty()) {
            installedApps = AndroidAppController(context.applicationContext, manager).listLaunchableApps()
        }
    }

    SettingsSubPageTransition(subPage, AutomationSubPage.LANDING) { page ->
        SettingsSubPageScaffold(
            title = stringResource(automationSubPageTitleRes(page)),
            onBack = {
                if (page != AutomationSubPage.LANDING) subPage = AutomationSubPage.LANDING else onBack()
            },
        ) {
            when (page) {
                AutomationSubPage.LANDING -> {
                    landingSubPage(
                        manager = manager,
                        settings = settings,
                        automationEnabled = automationEnabled,
                        taskerEnabled = taskerEnabled,
                        permissionState = permissionState,
                        a11yDead = a11yDead,
                        visionModelId = visionModelId,
                        masterLoad = masterLoad,
                        taskerLoad = taskerLoad,
                        masterWrite = masterWrite,
                        taskerWrite = taskerWrite,
                        openAccessibility = {
                            if (!manager.openSystemSettings(AutomationManager.SystemSettingsTarget.ACCESSIBILITY)) {
                                MuseToast.show(context.getString(R.string.automation_guard_settings_failed))
                            }
                        },
                        onOpenPermissionWizard = onOpenPermissionWizard,
                        onNavigate = { subPage = it },
                    )
                    item(key = "home-assistant-scenes") { HomeAssistantScenesSection() }
                }

                AutomationSubPage.ACCESS -> {
                    item(key = "permissions-entry") {
                        CardGroup {
                            navigationItem(
                                key = "permission_wizard",
                                title = stringResource(R.string.permission_wizard_title),
                                subtitle = stringResource(R.string.permission_wizard_desc),
                                onClick = onOpenPermissionWizard,
                                leadingContent = { SettingsRowIcon(MuseIcons.shieldCheck) },
                            )
                        }
                    }
                    val liveHandoffs = handoffs.filter { !it.isExpired(System.currentTimeMillis()) }
                    if (liveHandoffs.isNotEmpty()) {
                        item(key = "vdisplay-handoff") {
                            VirtualDisplayHandoffSection(
                                handoffs = liveHandoffs,
                                selected = handoffExpanded,
                                onExpand = { handoffExpanded = it },
                                onClose = { display ->
                                    handoffExpanded = null
                                    scope.launch {
                                        val removed = VirtualDisplayHandoffRegistry.takeMatching(display, System.currentTimeMillis())
                                        if (removed != null) AutomationRuntime.destroy(removed.displayId)
                                    }
                                },
                            )
                        }
                    }
                }

                AutomationSubPage.AUTONOMOUS -> {
                    item(key = "autonomous-accessibility") {
                        AutonomousAccessibilityItem(
                            loaded = autonomousLoaded,
                            draft = autonomousDraft,
                            packageEditor = packageEditor,
                            taskPreview = taskPreview,
                            grant = taskGrant,
                            installedApps = installedApps,
                            store = automationSettingsStore,
                            onDraftChange = { autonomousDraft = it },
                            onPackageEditorChange = { packageEditor = it },
                            savedWindow = savedWindow,
                            ledgerUnavailable = ledger?.unavailable != false,
                            readPreview = { chatViewModel?.autonomousAccessibilityTaskPreview() },
                            onRefresh = { refreshId++ },
                        )
                    }
                }

                AutomationSubPage.LOCAL_DEBUG -> {
                    item(key = "local-wireless-debugging") { LocalWirelessDebuggingSettings() }
                }

                AutomationSubPage.ORCHESTRATION -> {
                    item(key = "workflow-recovery") { DeviceWorkflowRecoverySection() }
                    orchestrationSubPage(
                        testing = testing,
                        testResult = testResult,
                        onRunTest = {
                            scope.launch {
                                testing = true
                                testResult = null
                                try {
                                    testResult = runFourPointSelfTest(manager, context, a11yDead)
                                } finally {
                                    testing = false
                                }
                            }
                        },
                        onOpenScheduledTasks = onOpenScheduledTasks,
                    )
                }
            }
        }
    }
}

private fun LazyListScope.landingSubPage(
    manager: AutomationManager,
    settings: SettingsRepository?,
    automationEnabled: Boolean?,
    taskerEnabled: Boolean?,
    permissionState: AutomationManager.PermissionState,
    a11yDead: Boolean,
    visionModelId: String?,
    masterLoad: SettingsLoadAttempt,
    taskerLoad: SettingsLoadAttempt,
    masterWrite: VerifiedSettingWrite,
    taskerWrite: VerifiedSettingWrite,
    onOpenPermissionWizard: () -> Unit,
    openAccessibility: () -> Unit,
    onNavigate: (AutomationSubPage) -> Unit,
) {
    // 横幅与总闸共享列表锚点，首次读数到达时不会把新提示插到视口上方。
    item(key = "automation-master") {
        if (settings != null && (automationEnabled == null || masterLoad.failed)) {
            masterLoad.Pending()
            return@item
        }
        val bannerKind = automationLandingBanner(
            hasRepository = settings != null,
            enabled = automationEnabled,
            unresolved = masterLoad.failed || masterWrite.pending || masterWrite.message == R.string.motion_setting_unknown,
            accessibilityReady = permissionState.accessibilityEnabled && !a11yDead,
        )
        Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
            if (bannerKind == AutomationBannerKind.MASTER_OFF) {
                AutomationNoticeCard(
                    icon = MuseIcons.shield,
                    text = stringResource(R.string.automation_master_off_banner),
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = MuseAlpha.mutedSurface),
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    iconTint = MaterialTheme.colorScheme.error,
                )
            } else if (bannerKind == AutomationBannerKind.A11Y_OFF) {
                AutomationNoticeCard(
                    icon = MuseIcons.shield,
                    text = stringResource(
                        if (a11yDead) R.string.automation_a11y_dead_banner else R.string.automation_a11y_off_banner,
                    ),
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = MuseAlpha.mutedSurface),
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    iconTint = MaterialTheme.colorScheme.onTertiaryContainer,
                    action = {
                        TextButton(onClick = {
                            openAccessibility()
                        }) { Text(stringResource(R.string.automation_a11y_off_action)) }
                    },
                )
            }
            CardGroup {
                switchItem(
                    key = "automation_master",
                    title = stringResource(R.string.automation_master_title),
                    titleMaxLines = Int.MAX_VALUE,
                    modifier = Modifier.settingFailure(masterWrite.message),
                    subtitle = stringResource(masterWrite.message ?: R.string.automation_master_desc),
                    checked = automationEnabled == true,
                    onCheckedChange = { enabled ->
                        settings?.let { repository ->
                            masterWrite.submit(enabled, write = { repository.saveAutomationEnabled(enabled) }) {
                                repository.automationEnabledFlow.first()
                            }
                        }
                    },
                    enabled = settings != null && !masterWrite.pending,
                    leadingContent = { SettingsRowIcon(MuseIcons.switch) },
                )
            }
        }
    }

    item(key = "readiness-dashboard") {
        CapabilityReadinessDashboard(
            permissionState = permissionState,
            a11yDead = a11yDead,
            visionModelId = visionModelId,
            onOpenAccessibility = {
                openAccessibility()
            },
            onOpenPermissionWizard = onOpenPermissionWizard,
        )
    }

    item(key = "automation-tasker") {
        if (settings != null && (taskerEnabled == null || taskerLoad.failed)) {
            taskerLoad.Pending()
            return@item
        }
        CardGroup {
            switchItem(
                key = "automation_tasker",
                title = stringResource(R.string.automation_tasker_title),
                modifier = Modifier.settingFailure(taskerWrite.message),
                subtitle = stringResource(taskerWrite.message ?: R.string.automation_tasker_desc),
                checked = taskerEnabled == true,
                onCheckedChange = { enabled ->
                    settings?.let { repository ->
                        taskerWrite.submit(enabled, write = { repository.saveTaskerTriggerEnabled(enabled) }) {
                            repository.taskerTriggerEnabledFlow.first()
                        }
                    }
                },
                enabled = settings != null && !taskerWrite.pending,
                leadingContent = { SettingsRowIcon(MuseIcons.link) },
            )
            if (settings != null && taskerEnabled == true && !taskerWrite.pending && taskerWrite.message == null) {
                TaskerTestItem(settings)
            }
        }
    }

    item(key = "sub-menu") {
        CardGroup {
            navigationItem(
                key = "sub_access",
                title = stringResource(R.string.automation_sub_access),
                subtitle = stringResource(R.string.automation_sub_access_desc),
                onClick = { onNavigate(AutomationSubPage.ACCESS) },
                leadingContent = { SettingsRowIcon(MuseIcons.shieldCheck) },
            )
            navigationItem(
                key = "sub_autonomous",
                title = stringResource(R.string.automation_sub_autonomous),
                subtitle = stringResource(R.string.automation_sub_autonomous_desc),
                onClick = { onNavigate(AutomationSubPage.AUTONOMOUS) },
                leadingContent = { SettingsRowIcon(MuseIcons.computer) },
            )
            if (io.zer0.muse.automation.localadb.LocalWirelessDebugging.supported) {
                navigationItem(
                    key = "sub_local_debug",
                    title = stringResource(R.string.local_adb_title),
                    onClick = { onNavigate(AutomationSubPage.LOCAL_DEBUG) },
                    leadingContent = { SettingsRowIcon(MuseIcons.link) },
                )
            }
            navigationItem(
                key = "sub_orchestration",
                title = stringResource(R.string.automation_sub_orchestration),
                subtitle = stringResource(R.string.automation_sub_orchestration_desc),
                onClick = { onNavigate(AutomationSubPage.ORCHESTRATION) },
                leadingContent = { SettingsRowIcon(MuseIcons.clock) },
            )
        }
    }
}

@Composable
private fun CapabilityReadinessDashboard(
    permissionState: AutomationManager.PermissionState,
    a11yDead: Boolean,
    visionModelId: String?,
    onOpenAccessibility: () -> Unit,
    onOpenPermissionWizard: () -> Unit,
) {
    val a11yStatus = accessibilityReadiness(permissionState, a11yDead)
    val shellStatus = shellReadiness(permissionState)
    val vdStatus = virtualDisplayReadiness(permissionState, AutomationRuntime.isReady, VirtualDisplayBinderRegistry.current() != null)
    val visionStatus = if (!visionModelId.isNullOrBlank()) CheckState.PASS else CheckState.WARN

    CardGroup(title = { Text(stringResource(R.string.automation_readiness_title)) }) {
        item(
            key = "ready_a11y",
            onClick = onOpenAccessibility,
            leadingContent = { SettingsRowIcon(MuseIcons.shieldCheck) },
            headlineContent = {
                Text(
                    stringResource(R.string.automation_readiness_accessibility),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = { ReadinessPill(a11yStatus) },
        )
        item(
            key = "ready_shell",
            onClick = onOpenPermissionWizard,
            leadingContent = { SettingsRowIcon(MuseIcons.bolt) },
            headlineContent = { Text(stringResource(R.string.automation_readiness_shell), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            trailingContent = { ReadinessPill(shellStatus) },
        )
        item(
            key = "ready_vdisplay",
            onClick = onOpenPermissionWizard,
            leadingContent = { SettingsRowIcon(MuseIcons.deviceMobile) },
            headlineContent = {
                Text(
                    stringResource(R.string.automation_readiness_vdisplay),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = { ReadinessPill(vdStatus) },
        )
        item(
            key = "ready_vision",
            leadingContent = { SettingsRowIcon(MuseIcons.image) },
            headlineContent = {
                Text(
                    stringResource(R.string.automation_readiness_vision),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                Text(
                    text = when {
                        !visionModelId.isNullOrBlank() -> stringResource(R.string.automation_readiness_vision_on, visionModelId)
                        else -> stringResource(R.string.agent_route_vision_unavailable)
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            trailingContent = {
                if (visionStatus == CheckState.PASS) {
                    StatusPill(stringResource(R.string.automation_readiness_ready), visionStatus)
                } else {
                    StatusPill(stringResource(R.string.automation_vision_needs_setup), visionStatus)
                }
            },
        )
    }
}

@Composable
private fun ReadinessPill(state: AutomationReadiness) {
    StatusPill(label = stringResource(state.labelRes()), state = state.checkState())
}

private fun AutomationReadiness.labelRes(): Int = when (this) {
    AutomationReadiness.INACTIVE -> R.string.automation_readiness_off
    AutomationReadiness.DISCONNECTED -> R.string.automation_readiness_dead
    AutomationReadiness.STARTS_ON_DEMAND -> R.string.automation_readiness_can_start
    AutomationReadiness.CONNECTED -> R.string.automation_vdisplay_online
    AutomationReadiness.ACTION_READY -> R.string.automation_readiness_can_operate
    AutomationReadiness.READABLE -> R.string.automation_screen_readable
    AutomationReadiness.PARTIAL -> R.string.automation_screen_incomplete
    AutomationReadiness.PROTECTED -> R.string.automation_screen_protected
    AutomationReadiness.FAILED -> R.string.automation_selftest_fail
}

private fun AutomationReadiness.checkState(): CheckState = when (this) {
    AutomationReadiness.ACTION_READY, AutomationReadiness.CONNECTED, AutomationReadiness.READABLE -> CheckState.PASS
    AutomationReadiness.DISCONNECTED, AutomationReadiness.STARTS_ON_DEMAND, AutomationReadiness.PARTIAL,
    AutomationReadiness.PROTECTED,
    -> CheckState.WARN
    AutomationReadiness.INACTIVE, AutomationReadiness.FAILED -> CheckState.FAIL
}

@Composable
private fun StatusPill(label: String, state: CheckState) {
    val (bg, fg) = when (state) {
        CheckState.PASS -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        CheckState.WARN -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        CheckState.FAIL -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(
        shape = MuseShapes.small,
        color = bg,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = MuseSpacing.smTight, vertical = MuseSpacing.xxs),
        )
    }
}

@Composable
private fun AutomationNoticeCard(
    icon: ImageVector,
    text: String,
    containerColor: Color,
    contentColor: Color,
    iconTint: Color,
    action: (@Composable () -> Unit)? = null,
) {
    Surface(
        shape = MuseShapes.largeCard,
        color = containerColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(MusePaddings.sectionGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor,
                )
                val actionContent = action
                if (actionContent != null) {
                    actionContent()
                }
            }
        }
    }
}

@Composable
private fun SettingsRowIcon(icon: ImageVector) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.size(MuseIconSizes.icon),
    )
}

private fun LazyListScope.orchestrationSubPage(
    testing: Boolean,
    testResult: FourPointSelfTestResult?,
    onRunTest: () -> Unit,
    onOpenScheduledTasks: () -> Unit,
) {
    item(key = "orchestration") {
        CardGroup {
            content(key = "orchestration_intro") {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(MusePaddings.cardInner),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = MuseIcons.clock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                        Spacer(Modifier.width(MusePaddings.contentGap))
                        Text(
                            text = stringResource(R.string.automation_orchestration_title),
                            style = MaterialTheme.typography.titleMediumStrong,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Spacer(Modifier.height(MusePaddings.contentGap))
                    Text(
                        text = stringResource(R.string.automation_orchestration_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            actionItem(
                key = "orchestration_action",
                title = stringResource(R.string.automation_orchestration_action),
                onClick = onOpenScheduledTasks,
            )
            actionItem(
                key = "test_action",
                title = if (testing) {
                    stringResource(R.string.automation_test_running)
                } else {
                    stringResource(R.string.automation_selftest_action)
                },
                onClick = onRunTest,
                enabled = !testing,
                loading = testing,
            )
        }
    }
    testResult?.let { result ->
        item(key = "test-result") {
            FourPointSelfTestCard(result)
        }
    }
}

@Composable
private fun FourPointSelfTestCard(result: FourPointSelfTestResult) {
    CardGroup(title = { Text(stringResource(R.string.automation_selftest_title)) }) {
        result.items.forEachIndexed { index, entry ->
            item(
                key = "check_$index",
                headlineContent = { Text(entry.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(entry.detail) },
                trailingContent = {
                    val labelRes = entry.readiness?.labelRes() ?: when (entry.state) {
                        CheckState.PASS -> R.string.automation_selftest_pass
                        CheckState.WARN -> R.string.automation_selftest_warn
                        CheckState.FAIL -> R.string.automation_selftest_fail
                    }
                    StatusPill(label = stringResource(labelRes), state = entry.state)
                },
            )
        }
        result.devInfo?.let { devInfo ->
            content(key = "self_test_dev_info") {
                var showDevInfo by remember { mutableStateOf(false) }
                Column(Modifier.padding(MusePaddings.cardInner)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(MuseShapes.small)
                            .clickable { showDevInfo = !showDevInfo }
                            .padding(vertical = MuseSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.automation_developer_info),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            imageVector = if (showDevInfo) MuseIcons.chevronUp else MuseIcons.chevronDown,
                            contentDescription = null,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (showDevInfo) {
                        Text(
                            text = devInfo,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = MuseSpacing.xs),
                        )
                    }
                }
            }
        }
    }
}

private enum class AutomationSubPage { LANDING, ACCESS, AUTONOMOUS, LOCAL_DEBUG, ORCHESTRATION }

private enum class CheckState { PASS, WARN, FAIL }

private data class SelfTestItem(
    val title: String,
    val detail: String,
    val state: CheckState,
    val readiness: AutomationReadiness? = null,
)

private data class FourPointSelfTestResult(
    val items: List<SelfTestItem>,
    val devInfo: String? = null,
)

@androidx.annotation.StringRes
private fun automationSubPageTitleRes(subPage: AutomationSubPage): Int = when (subPage) {
    AutomationSubPage.LANDING -> R.string.settings_nav_screen
    AutomationSubPage.ACCESS -> R.string.automation_sub_access
    AutomationSubPage.AUTONOMOUS -> R.string.automation_sub_autonomous
    AutomationSubPage.LOCAL_DEBUG -> R.string.local_adb_title
    AutomationSubPage.ORCHESTRATION -> R.string.automation_sub_orchestration
}

private suspend fun runFourPointSelfTest(manager: AutomationManager, context: Context, a11yDead: Boolean): FourPointSelfTestResult {
    val perms = try {
        manager.refreshPermissions()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("AutomationSettings", "Unable to refresh permissions for self-test", error)
        manager.liveSnapshot()
    }
    val a11yItem = when {
        perms.accessibilityEnabled && !a11yDead -> SelfTestItem(
            title = context.getString(R.string.automation_selftest_check_a11y),
            detail = context.getString(R.string.automation_selftest_a11y_live),
            state = CheckState.PASS,
        )
        a11yDead -> SelfTestItem(
            title = context.getString(R.string.automation_selftest_check_a11y),
            detail = context.getString(R.string.automation_selftest_a11y_dead),
            state = CheckState.WARN,
        )
        else -> SelfTestItem(
            title = context.getString(R.string.automation_selftest_check_a11y),
            detail = context.getString(R.string.automation_selftest_a11y_off),
            state = CheckState.FAIL,
        )
    }

    val shellChannels = buildList {
        if (perms.shellEnabled) add("Shizuku")
        if (perms.rootEnabled) add("Root")
    }
    val shellItem = if (shellChannels.isNotEmpty()) {
        SelfTestItem(
            title = context.getString(R.string.automation_selftest_check_shell),
            detail = context.getString(R.string.automation_selftest_shell_ok, shellChannels.joinToString(" + ")),
            state = CheckState.PASS,
        )
    } else {
        SelfTestItem(
            title = context.getString(R.string.automation_selftest_check_shell),
            detail = context.getString(R.string.automation_selftest_shell_off),
            state = CheckState.FAIL,
        )
    }

    val vdReadiness = virtualDisplayReadiness(perms, AutomationRuntime.isReady, VirtualDisplayBinderRegistry.current() != null)
    val vdItem = SelfTestItem(
        title = context.getString(R.string.automation_selftest_check_vdisplay),
        detail = context.getString(
            when (vdReadiness) {
                AutomationReadiness.FAILED -> R.string.automation_vdisplay_requires_setup
                AutomationReadiness.INACTIVE, AutomationReadiness.DISCONNECTED -> R.string.automation_selftest_shell_off
                else -> vdReadiness.labelRes()
            },
        ),
        state = vdReadiness.checkState(),
        readiness = vdReadiness,
    )

    var devInfo: String? = null
    val screenItem = runCatching {
        val screen = manager.readScreen()
        val readiness = screen.readiness()
        if (readiness != AutomationReadiness.READABLE) {
            SelfTestItem(
                title = context.getString(R.string.automation_selftest_check_screen),
                detail = context.getString(
                    if (readiness == AutomationReadiness.FAILED) R.string.automation_screen_unreadable else readiness.labelRes(),
                ),
                state = readiness.checkState(),
                readiness = readiness,
            )
        } else {
            val unknown = context.getString(R.string.automation_test_unknown)
            devInfo = buildString {
                appendLine(context.getString(R.string.automation_test_current_app, screen.packageName ?: unknown))
                appendLine(context.getString(R.string.automation_test_source, screen.source))
            }.trimEnd('\n')
            SelfTestItem(
                title = context.getString(R.string.automation_selftest_check_screen),
                detail = context.getString(
                    R.string.automation_selftest_screen_ok,
                    screen.nodes.size,
                    screen.screenWidth,
                    screen.screenHeight,
                ),
                state = CheckState.PASS,
                readiness = readiness,
            )
        }
    }.getOrElse {
        if (it is CancellationException) throw it
        Logger.w("AutomationSettings", "Unable to read screen for self-test", it)
        SelfTestItem(
            title = context.getString(R.string.automation_selftest_check_screen),
            detail = context.getString(
                R.string.automation_test_failed,
                context.getString(R.string.automation_screen_unreadable),
            ),
            state = CheckState.FAIL,
        )
    }

    return FourPointSelfTestResult(
        items = listOf(a11yItem, shellItem, vdItem, screenItem),
        devInfo = devInfo,
    )
}

@Composable
internal fun VirtualDisplayHandoffSection(
    handoffs: List<VirtualDisplayHandoffRegistry.Handoff>,
    selected: VirtualDisplayHandoffRegistry.Handoff?,
    onExpand: (VirtualDisplayHandoffRegistry.Handoff?) -> Unit,
    onClose: (VirtualDisplayHandoffRegistry.Handoff) -> Unit,
) {
    if (!AutomationRuntime.isReady) return
    CardGroup {
        handoffs.forEach { display ->
            navigationItem(
                key = display.displayId,
                title = stringResource(R.string.automation_vdisplay_title_with_pkg, display.displayId, display.packageName),
                subtitle = stringResource(R.string.automation_handoff_title),
                onClick = { onExpand(display.takeUnless { it == selected }) },
                leadingContent = { SettingsRowIcon(MuseIcons.bolt) },
            )
        }
    }
    val display = selected?.takeIf { it in handoffs } ?: return
    val id = display.displayId
    fun current() = !display.isExpired(System.currentTimeMillis()) && display in VirtualDisplayHandoffRegistry.handoffsFlow.value
    androidx.compose.runtime.key(display) {
        VirtualDisplayHandoffPanel(
            displayId = id,
            packageName = display.packageName,
            screenshot = { if (current()) AutomationRuntime.screenshot(id) else null },
            tap = { x, y -> current() && AutomationRuntime.tap(id, x, y) },
            swipe = { x1, y1, x2, y2 -> current() && AutomationRuntime.swipe(id, x1, y1, x2, y2) },
            inputText = { current() && AutomationRuntime.inputText(id, it) },
            keyEvent = { current() && AutomationRuntime.keyEvent(id, it) },
            bringToMain = { current() && AutomationRuntime.launchOnMain(display.packageName) },
            onClose = { onClose(display) },
        )
    }
}

@Composable
private fun AutonomousAccessibilityItem(
    loaded: Boolean,
    draft: AutonomousAccessibilityDraftState,
    packageEditor: String,
    taskPreview: ChatViewModel.AutonomousAccessibilityTaskPreview?,
    grant: AutonomousAccessibilityGrant?,
    installedApps: List<InstalledAppInfo>,
    store: AutomationSettingsStore,
    onDraftChange: (AutonomousAccessibilityDraftState) -> Unit,
    onPackageEditorChange: (String) -> Unit,
    savedWindow: io.zer0.muse.automation.core.AutonomousAccessibilityWindow?,
    ledgerUnavailable: Boolean,
    readPreview: suspend () -> ChatViewModel.AutonomousAccessibilityTaskPreview?,
    onRefresh: () -> Unit,
) {
    if (!loaded) return
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    var busy by remember { mutableStateOf(false) }
    val window = draft.copy(allowedPackages = parseAutonomousPackages(packageEditor)).toWindow()
    fun update(block: suspend () -> Int) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                MuseToast.show(context.getString(block()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("AutomationSettings", "Cannot update autonomous settings", error)
                MuseToast.show(context.getString(R.string.automation_guard_update_failed))
            } finally {
                busy = false
            }
        }
    }

    AutonomousAccessibilitySettingsCard(
        busy = busy,
        unsaved = window != savedWindow,
        ledgerUnavailable = ledgerUnavailable,
        draft = draft,
        packageEditor = packageEditor,
        taskPreview = taskPreview,
        grant = grant,
        installedApps = installedApps,
        onDraftChange = onDraftChange,
        onPackageEditorChange = onPackageEditorChange,
        onSave = {
            update {
                store.saveAutonomousAccessibilityWindow(window)
                R.string.automation_autonomous_saved
            }
        },
        onConfirmTask = { target ->
            update {
                val preview = readPreview()
                if (preview == null || preview != taskPreview || target !in window.allowedPackages) {
                    onRefresh()
                    return@update R.string.automation_autonomous_confirm_required
                }
                val newGrant = buildAutonomousGrant(
                    sessionId = preview.sessionId,
                    latestUserMessage = preview.message,
                    packageName = target,
                    nowMillis = System.currentTimeMillis(),
                ) ?: return@update R.string.automation_autonomous_confirm_required
                if (store.confirmTask(newGrant, window, grant)) {
                    R.string.automation_autonomous_task_confirmed
                } else {
                    R.string.automation_guard_changed
                }
            }
        },
        onClearTask = {
            update {
                if (grant != null && store.clearAutonomousAccessibilityGrant(expected = grant)) {
                    R.string.automation_autonomous_task_cleared
                } else {
                    R.string.automation_guard_changed
                }
            }
        },
    )
}

/** 页面顶部该显示哪一条拦截说明。 */
internal enum class AutomationBannerKind { NONE, MASTER_OFF, A11Y_OFF }

/**
 * 总闸与无障碍权限两条横幅的**互斥判定**（纯函数，所以能被测）。
 */
internal fun automationBannerKind(automationEnabled: Boolean, accessibilityEnabled: Boolean): AutomationBannerKind = when {
    !automationEnabled -> AutomationBannerKind.MASTER_OFF
    !accessibilityEnabled -> AutomationBannerKind.A11Y_OFF
    else -> AutomationBannerKind.NONE
}

/** 无仓库的只读宿主只报告系统服务状态；有仓库时必须等总闸的有效读数。 */
internal fun automationLandingBanner(
    hasRepository: Boolean,
    enabled: Boolean?,
    unresolved: Boolean,
    accessibilityReady: Boolean,
): AutomationBannerKind = when {
    unresolved -> AutomationBannerKind.NONE
    !hasRepository -> if (accessibilityReady) AutomationBannerKind.NONE else AutomationBannerKind.A11Y_OFF
    enabled == null -> AutomationBannerKind.NONE
    else -> automationBannerKind(enabled, accessibilityReady)
}
