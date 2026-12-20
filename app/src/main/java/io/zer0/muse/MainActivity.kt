@file:Suppress("FunctionNaming", "LongMethod", "CyclomaticComplexMethod")

package io.zer0.muse

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.flow.first
import androidx.compose.ui.window.DialogProperties
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavDestination.Companion.hasRoute
import io.zer0.muse.ui.navigation.rememberConversationNavigation
import io.zer0.common.Logger
import io.zer0.muse.crash.MuseCrashHandler
import io.zer0.muse.data.AppearanceSettingsStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantCardImportBridge
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.diagnostics.WorkflowCode
import io.zer0.muse.diagnostics.WorkflowLaunchMetric
import io.zer0.muse.intent.LaunchRequests
import io.zer0.muse.intent.ShareIntentHandler
import io.zer0.muse.live.LiveCallService
import io.zer0.muse.live.LiveCalls
import io.zer0.muse.live.LiveConversationPage
import io.zer0.muse.ui.agentbot.RoutineWorkflowNotificationDialog
import io.zer0.muse.ui.assist.AssistScreenPreview
import io.zer0.muse.ui.assist.AssistTaskInsertResult
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.animation.MuseFluidSharedHost
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToastHost
import io.zer0.muse.ui.common.media.DesktopShortcuts
import io.zer0.muse.ui.common.media.rememberDesktopShortcutsEnabled
import io.zer0.muse.ui.markdown.card.clearCardFocusOutside
import io.zer0.muse.ui.navigation.AssistantsRoute
import io.zer0.muse.ui.navigation.ChatDetailRoute
import io.zer0.muse.ui.navigation.DailyBriefingRoute
import io.zer0.muse.ui.navigation.HomeRoute
import io.zer0.muse.ui.navigation.KnowledgeBaseManageRoute
import io.zer0.muse.ui.navigation.KnowledgeRoute
import io.zer0.muse.ui.navigation.MuseNavHost
import io.zer0.muse.ui.navigation.NativeChatNavigationHost
import io.zer0.muse.ui.navigation.QuickNoteRoute
import io.zer0.muse.ui.navigation.QuickNotesRoute
import io.zer0.muse.ui.navigation.ScheduledTaskRoute
import io.zer0.muse.ui.navigation.ScheduledTasksRoute
import io.zer0.muse.ui.navigation.SearchRoute
import io.zer0.muse.ui.navigation.SettingsAboutRoute
import io.zer0.muse.ui.navigation.SettingsAgentRoute
import io.zer0.muse.ui.navigation.SettingsAutomationRoute
import io.zer0.muse.ui.navigation.SettingsCloudBackupRoute
import io.zer0.muse.ui.navigation.SettingsDataRoute
import io.zer0.muse.ui.navigation.SettingsMcpRoute
import io.zer0.muse.ui.navigation.SettingsMemoryRoute
import io.zer0.muse.ui.navigation.SettingsModelRoute
import io.zer0.muse.ui.navigation.SettingsRoute
import io.zer0.muse.ui.navigation.SettingsWebAccessRoute
import io.zer0.muse.ui.navigation.SettingsWebSearchRoute
import io.zer0.muse.ui.navigation.TranslateRoute
import io.zer0.muse.ui.navigation.UserInboxMessageRoute
import io.zer0.muse.ui.navigation.UserInboxRoute
import io.zer0.muse.ui.navigation.WorkspaceRoute
import io.zer0.muse.ui.navigation.assistantNavGraph
import io.zer0.muse.ui.navigation.chatNavGraph
import io.zer0.muse.ui.navigation.settingsNavGraph
import io.zer0.muse.ui.navigation.toolsNavGraph
import io.zer0.muse.ui.onboarding.OnboardingTransition
import io.zer0.muse.ui.quicknotes.QuickCaptureEdgeOverlay
import io.zer0.muse.ui.quicknotes.QuickCaptureOverlayService
import io.zer0.muse.ui.quicknotes.QuickNotesViewModel
import io.zer0.muse.ui.runtime.RuntimeStartupUpdate
import io.zer0.muse.ui.screen.MuseRoutes
import io.zer0.muse.ui.screen.SkillLinkReview
import io.zer0.muse.ui.settings.SafeModeScreen
import io.zer0.muse.ui.speech.rememberShortcutVoiceInput
import io.zer0.muse.ui.startup.InitialSettings
import io.zer0.muse.ui.startup.MigrationProgressOverlay
import io.zer0.muse.ui.startup.SetupNavigation
import io.zer0.muse.ui.startup.readInitialSettings
import io.zer0.muse.ui.startup.migrationFailureHint
import io.zer0.muse.ui.theme.MuseTheme
import io.zer0.muse.ui.theme.rememberAppFontFamily
import io.zer0.muse.util.AppLocales
import io.zer0.muse.util.RuntimeLocaleProvider
import io.zer0.muse.util.launchSafely
import io.zer0.muse.util.withAppLanguage
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.koin.compose.koinInject
import org.koin.core.context.GlobalContext

/**
 * 应用唯一 Activity。
 *
 * 职责:
 *  - 安装 SplashScreen(warm-paper 背景 + muse logo)
 *  - 申请运行时权限(POST_NOTIFICATIONS / 录音 / 存储)
 *  - 注册 NavHost,装配所有页面路由(见 [io.zer0.muse.ui.MuseRoutes])
 *  - 处理分享/Deep Link Intent(把外部文本/图片投递到 ChatViewModel)
 *  - 监听主题/字号变更,应用到 MuseTheme
 *
 * 页面过渡动画:首页 Tab 之间用 fade,详情页用右滑入/左滑出(滑动式 push 过渡)。
 */

/** M5b：运行环境升级提示只弹一次的 SharedPreferences key。 */
private const val RUNTIME_NOTICE_KEY = "runtime_upgrade_notice_shown"

class MainActivity : ComponentActivity() {

    private val themeScheduler: io.zer0.muse.ui.theme.ThemeScheduler by inject()

    /** Phase 8.10: 分享/Deep Link 处理器(SAF 解析需 Context)。 */
    private val shareIntentHandler: ShareIntentHandler by lazy {
        ShareIntentHandler(applicationContext)
    }

    private val requests by viewModels<LaunchRequests>()

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("pending_external_request", requests.head != null)
        super.onSaveInstanceState(outState)
    }

    private fun enqueueIntent(intent: Intent) {
        val immediate = shortcutActionResult(intent) ?: widgetActionResult(intent)
        if (immediate != null || intent.data != null || (intent.action != null && intent.action != Intent.ACTION_MAIN)) {
            requests.onExternalLaunch()
        }
        if (handleLiveCallIntent(intent)) return
        if (handleAppUpdateIntent(intent)) return
        val handler = shareIntentHandler
        requests.enqueue { immediate ?: handler.handle(intent) }
    }

    /** 通知权限申请 launcher(Android 13+ 必需 POST_NOTIFICATIONS 运行时权限)。 */
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Logger.i("MainActivity", "POST_NOTIFICATIONS granted=$granted")
        }

    override fun attachBaseContext(newBase: android.content.Context) {
        val settings = GlobalContext.getOrNull()?.get<SettingsRepository>()
        val language = settings?.getLanguageSync() ?: AppLocales.SYSTEM
        super.attachBaseContext(newBase.withAppLanguage(language))
    }

    // Use the system mode for scheduling even when the interface uses an explicit locale.
    private val systemDarkState by lazy {
        androidx.compose.runtime.mutableStateOf(isSystemNightMode(this))
    }

    // v2.6.2 fix: uiMode 变化（系统深浅色/夜间模式）时刷新状态。
    // Manifest 的 configChanges 含 uiMode，Activity 不重建，必须手动通知 Compose。
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        systemDarkState.value =
            (newConfig.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        if (GlobalContext.getOrNull() != null) {
            lifecycleScope.launch {
                try {
                    themeScheduler.reconcile(io.zer0.muse.ui.theme.ThemeReconcileReason.TIME_CHANGED)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w("MainActivity", "主题系统模式刷新失败: ${error.message}", error)
                }
            }
        }
    }

    // Activity 启动初始化(系统栏/安全模式/通知权限/字体/主题等)为屏幕级固有聚合结构,
    // 行数恰超 detekt LongMethod 阈值 1,拆分反损可读性
    @Suppress("LongMethod")
    override fun onCreate(savedInstanceState: Bundle?) {
        val activityStartedAt = WorkflowLaunchMetric.now()
        // v1.7: 必须在 super.onCreate 之前安装系统 SplashScreen
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        var startupCode = WorkflowCode.OK
        WorkflowLaunchMetric.track(this, activityStartedAt) { startupCode }

        // 全局关闭系统自动填充：聊天输入岛会被 autofill 误判为可填充字段，
        // 于是系统在输入区上方画一排填充建议，并弹出气泡遮挡消息正文。
        // 本应用没有任何账号/密码/地址表单语义，关闭后无功能损失。
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            window.decorView.importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }

        // 通知权限不在启动第一帧就要:那只会换来条件反射的拒绝。
        // 改为"真的投递通知时被系统拦下"之后再提 —— 那时用户已经知道少了什么。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            lifecycleScope.launch {
                io.zer0.muse.notification.NotificationPermissionBus.needed.collect { needed ->
                    // 取走信号:同一次被拦只提一次,用户拒绝后不反复骚扰。
                    if (!io.zer0.muse.notification.NotificationPermissionBus.consume()) return@collect
                    if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                    ) {
                        notificationPermissionLauncher.launchSafely(
                            android.Manifest.permission.POST_NOTIFICATIONS,
                            this@MainActivity,
                        )
                    }
                }
            }
        }
        // 插件跳转（app.navigate）：在 Activity 作用域订阅，复用同一条深链处理链。
        lifecycleScope.launch {
            io.zer0.muse.data.plugin.AppNavigationBus.requests.collect { uri ->
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri))
                    .setPackage(packageName)
                enqueueIntent(intent)
            }
        }

        // Phase 8.10: 处理 Safe Mode(上次崩溃)→ 跳过完整启动,仅显示崩溃提示
        if (MuseCrashHandler.checkSafeMode(applicationContext)) {
            Logger.w("MainActivity", "Safe mode active — last crash detected")
            startupCode = WorkflowCode.SAFE_MODE
            setContent {
                MuseTheme(darkTheme = isSystemInDarkTheme()) {
                    SafeModeScreen()
                }
            }
            return
        }
        if (savedInstanceState == null) {
            intent?.let(::enqueueIntent)
        } else if (savedInstanceState.getBoolean("pending_external_request") && requests.head == null) {
            io.zer0.muse.ui.common.feedback.MuseToast.show(getString(R.string.files_share_interrupted))
        }
        // v1.91-hotfix: 防御性检查 — Koin 可能因进程未重启(例如 SafeModeScreen 清除 flag
        // 后仅 finishAffinity 未杀进程,或 startKoin 本身失败)而未初始化。
        // 此时 by inject() 会触发 SynchronizedLazyImpl.getValue → GlobalContext.get()
        // → 崩溃 "KoinApplication has not been started"。
        // 检测到 Koin 未启动时走 Safe Mode 路径,避免崩溃并引导用户恢复。
        if (GlobalContext.getOrNull() == null) {
            Logger.e("MainActivity", "Koin not started — showing SafeModeScreen (process not restarted or startKoin failed)")
            startupCode = WorkflowCode.SAFE_MODE
            setContent {
                MuseTheme(darkTheme = isSystemInDarkTheme()) {
                    SafeModeScreen()
                }
            }
            return
        }
        val settings: SettingsRepository by inject()
        // v1.102: locale 应用由 attachBaseContext + wrapWithLanguage 处理(覆盖所有 Android 版本),
        // 不再在 onCreate 里调用 applyLanguage(setApplicationLocales 在 ComponentActivity 上
        // Android 12 及以下 backport 不生效)。

        setContent {
            val startupReady by (application as MuseApp).startupReady.collectAsStateWithLifecycle()
            if (!startupReady) {
                MuseTheme(darkTheme = isSystemInDarkTheme()) {
                    MigrationProgressOverlay(onRetry = null)
                }
            } else {
                val restoreState by (application as MuseApp).restoreStartupState.collectAsStateWithLifecycle()
                val restoreBlocked = restoreState is io.zer0.muse.backup.RestoreStartupCoordinator.StartupState.RestoreIsolated ||
                    restoreState is io.zer0.muse.backup.RestoreStartupCoordinator.StartupState.RestoreGateTimeout
                // I4: 语言热切换 — 收集语言流,经 RuntimeLocaleProvider 覆盖 Compose 资源,
                // 切换语言仅重组 UI,不重建 Activity(冷启动初始语言仍由 attachBaseContext 保证)。
                val language by settings.languageFlow.collectAsStateWithLifecycle(initialValue = settings.getLanguageSync())
                RuntimeLocaleProvider(lang = language) {
                    val systemDark = systemDarkState.value
                    val themeDecision = io.zer0.muse.ui.theme.rememberEffectiveThemeDecision(settings, systemDark)
                    // 修复:initialValue 改为 "mono" 与 SettingsRepository.themeIdFlow 默认值一致,
                    // 避免冷启动时首帧渲染 warm_paper 主题、随后切换到 mono 造成主题闪烁。
                    val themeId by settings.themeIdFlow.collectAsStateWithLifecycle(initialValue = AppearanceSettingsStore.DEFAULT_THEME_ID)
                    // v1.0.92: 深色模式独立主题已下线 — 固定空串(跟随亮色主题的暗色版),不再读存量值
                    // v1.65: 动态取色开关(Android 12+,代码早已就绪,此前未传参导致永远不可用)
                    val dynamicColor by settings.dynamicColorFlow.collectAsStateWithLifecycle(initialValue = false)
                    val fontSizeScale by settings.fontSizeScaleFlow.collectAsStateWithLifecycle(initialValue = "medium")
                    // v1.97 gap7: 用户自定义主题列表 — 基于种子色生成 ColorScheme,
                    // 在 MuseTheme 中作为动态色与预设主题之间的回退层
                    val customThemes by settings.customThemesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
                    val bodyFontFamily = rememberAppFontFamily(settings)
                    // I4: 语言热切换后 Compose 资源已由 RuntimeLocaleProvider 覆盖,
                    // 不再需要 recreate;冷启动初始语言仍由 attachBaseContext 保证。
                    val glassConfig by settings.liquidGlassFlow.collectAsStateWithLifecycle(
                        initialValue = io.zer0.muse.ui.theme.LiquidGlassConfig(),
                    )
                    // v2.6: 玻璃背景源下放到各页面内部(见 ChatScreen 只包背景图/渐变),
                    // 全局只下发配置。若全局层包住整个 NavGraph,会与内部玻璃组件形成
                    // 渲染递归 → RenderThread 栈溢出(SIGSEGV)。
                    androidx.compose.runtime.CompositionLocalProvider(
                        io.zer0.muse.ui.theme.LocalEffectiveThemeDecision provides themeDecision,
                        io.zer0.muse.ui.theme.LocalLiquidGlass provides glassConfig,
                        io.zer0.muse.ui.theme.LocalLayerBackdrop provides null,
                    ) {
                        MuseTheme(
                            darkTheme = themeDecision.isDark,
                            themeId = themeId,
                            darkThemeId = "",
                            fontSizeScale = fontSizeScale,
                            dynamicColor = dynamicColor,
                            customThemes = customThemes,
                            bodyFontFamily = bodyFontFamily,
                            highContrast = glassConfig.highContrast,
                        ) {
                            // v1.56: Compose 渲染异常由 MuseCrashHandler(Thread.UncaughtExceptionHandler)兜底,
                            // logComposeException 方法已就绪,待未来 Compose 版本提供 RuntimeExceptionHandler API 后接入。
                            Box(modifier = Modifier.fillMaxSize().clearCardFocusOutside()) {
                                // v2.6: 玻璃背景层已下放到各页面内部(如 ChatScreen 只包背景图/渐变),
                                // 全局层不再注册 backdrop。
                                // 原因:若全局层包住整个 NavGraph,会与内部玻璃组件形成渲染递归 → 栈溢出。
                                var databaseReady by remember { mutableStateOf(false) }
                                var databaseFailureHint by remember { mutableStateOf<Int?>(null) }
                                var databaseAttempt by remember { mutableStateOf(0) }
                                LaunchedEffect(restoreBlocked, databaseAttempt) {
                                    if (restoreBlocked || databaseReady) return@LaunchedEffect
                                    try {
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            MuseDb.get(applicationContext).openHelper.writableDatabase
                                        }
                                        databaseReady = true
                                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                        throw cancelled
                                    } catch (failure: Exception) {
                                        Logger.w("MainActivity", "Could not open the database during startup", failure)
                                        databaseFailureHint = migrationFailureHint(failure)
                                    }
                                }
                                if (restoreBlocked) {
                                    RestoreIsolationDialog(onExit = {
                                        finishAndRemoveTask()
                                        android.os.Process.killProcess(android.os.Process.myPid())
                                    })
                                } else if (databaseReady) {
                                    MuseNavGraph(requests)
                                    io.zer0.muse.ui.plugin.ToolPkgSettingsApproval.Host(this@MainActivity)
                                    io.zer0.muse.ui.plugin.ToolPkgApplicationLayer(koinInject(), this@MainActivity)
                                } else {
                                    MigrationProgressOverlay(
                                        failureHint = databaseFailureHint,
                                        retrying = databaseAttempt > 0 && databaseFailureHint == null,
                                        onRetry = {
                                            databaseFailureHint = null
                                            databaseAttempt += 1
                                        },
                                    )
                                }
                                MuseToastHost()
                            }
                        }
                    } // CompositionLocalProvider(液态玻璃开关)
                } // RuntimeLocaleProvider
            }
        }
    }

    override fun onResume() {
        super.onResume()
        LiveCalls.resumed()
        io.zer0.muse.desktoppet.DesktopPetService.restoreIfEnabled(this)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) LiveCalls.stopped()
    }

    override fun onDestroy() {
        if (isFinishing) LiveCalls.call.value?.hangUp()
        super.onDestroy()
        if (!isChangingConfigurations) io.zer0.muse.ui.plugin.ToolPkgPanels.launch = null
    }

    private fun handleLiveCallIntent(intent: Intent?): Boolean {
        if (intent?.action != LiveCallService.ACTION_OPEN) return false
        LiveCalls.forId(intent.getStringExtra(LiveCallService.EXTRA_CALL))?.expand()
        return true
    }

    private fun handleAppUpdateIntent(intent: Intent?): Boolean {
        if (intent?.getBooleanExtra(io.zer0.muse.update.AppUpdateDownloadService.EXTRA_OPEN_APP_UPDATE, false) != true) {
            return false
        }
        intent.removeExtra(io.zer0.muse.update.AppUpdateDownloadService.EXTRA_OPEN_APP_UPDATE)
        val koin = GlobalContext.getOrNull() ?: return true
        val manager = koin.getOrNull<io.zer0.muse.update.AppUpdateManager>() ?: return true
        val stateRelease = when (val st = manager.state.value) {
            is io.zer0.muse.update.AppUpdateDownloadState.Downloading -> st.release
            is io.zer0.muse.update.AppUpdateDownloadState.Verifying -> st.release
            is io.zer0.muse.update.AppUpdateDownloadState.ReadyToInstall -> st.release
            is io.zer0.muse.update.AppUpdateDownloadState.Failed -> st.release
            io.zer0.muse.update.AppUpdateDownloadState.Idle -> null
        }
        if (stateRelease != null) {
            manager.requestOpenDialog(stateRelease)
        } else {
            lifecycleScope.launch {
                val settings = koin.getOrNull<SettingsRepository>() ?: return@launch
                val raw = settings.latestReleaseInfoFlow.first()
                io.zer0.muse.ui.screen.parseReleaseInfo(raw)?.let(manager::requestOpenDialog)
            }
        }
        return true
    }

    /** Phase 8.10: 处理 onNewIntent(应用已在后台,新分享/Deep Link 到达)。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // P2-10（审计报告）: 旧实现未调 setIntent()，导致 getIntent() 永远返回启动时的旧 intent。
        // 深链进入页面后「点添加 Provider 无响应」就是这个原因 —— 后续读 intent 拿到的是旧数据。
        setIntent(intent)
        enqueueIntent(intent)
    }

    /**
     * Launcher 长按快捷方式:根据 Intent.action 判断是否来自 shortcuts.xml。
     *
     * shortcuts.xml 中的静态快捷方式点击后,系统会用 intent 中声明的 action 启动 MainActivity。
     * 这里把 action 映射到 [ShareIntentHandler.ShareResult],复用启动请求队列,
     * 由 MuseNavGraph 中的 LaunchedEffect 消费并导航到对应页面。
     */
    private fun shortcutActionResult(intent: Intent?): ShareIntentHandler.ShareResult? {
        val action = intent?.action ?: return null
        return when (action) {
            io.zer0.muse.desktoppet.ACTION_PET_CHAT -> ShareIntentHandler.ShareResult.NewSession(
                assistantId = io.zer0.muse.data.assistant.AssistantRepository.BUILT_IN_ASSISTANT_ID,
                desktopPet = true,
            )
            io.zer0.muse.desktoppet.ACTION_PET_DEFAULT_CHAT -> ShareIntentHandler.ShareResult.NewSession(desktopPet = true)
            io.zer0.muse.desktoppet.ACTION_PET_INBOX -> ShareIntentHandler.ShareResult.OpenUserInbox
            io.zer0.muse.desktoppet.ACTION_PET_BRIEFING -> ShareIntentHandler.ShareResult.OpenDailyBriefing
            io.zer0.muse.desktoppet.ACTION_PET_SEARCH -> ShareIntentHandler.ShareResult.OpenGlobalSearch
            io.zer0.muse.desktoppet.ACTION_PET_WORKSPACE -> ShareIntentHandler.ShareResult.OpenWorkspace
            io.zer0.muse.desktoppet.ACTION_PET_SCHEDULED_TASKS -> ShareIntentHandler.ShareResult.OpenScheduledTasks
            ShareIntentHandler.ACTION_NEW_CHAT -> ShareIntentHandler.ShareResult.NewSession()
            ShareIntentHandler.ACTION_TRANSLATE -> ShareIntentHandler.ShareResult.OpenTranslate
            ShareIntentHandler.ACTION_VOICE_INPUT -> ShareIntentHandler.ShareResult.NewSession(startVoice = true)
            ShareIntentHandler.ACTION_SETTINGS -> ShareIntentHandler.ShareResult.OpenSettings
            // v1.0.18: 快速记录快捷方式
            ShareIntentHandler.ACTION_QUICK_NOTES -> ShareIntentHandler.ShareResult.OpenQuickNotes
            else -> null
        }
    }

    /** Phase 12: 桌面小部件快捷启动 — 检查 widget_action extra。 */
    private fun widgetActionResult(intent: Intent?): ShareIntentHandler.ShareResult? =
        io.zer0.muse.widget.WidgetChatRequest.parse(intent)?.let { ShareIntentHandler.ShareResult.OpenWidgetChat(it) }
            ?: ShareIntentHandler.parseWidgetAction(intent)
}

@Composable
private fun RestoreIsolationDialog(onExit: () -> Unit) {
    // Recovery owns the saved checkpoint and retries it on a fresh application process.
    MuseDialog(
        onDismissRequest = onExit,
        title = stringResource(R.string.restore_isolation_title),
        content = { Text(stringResource(R.string.restore_isolation_message)) },
        confirmText = stringResource(R.string.workspace_location_restart),
        onConfirm = onExit,
        dismissText = null,
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    )
}

/**
 * v0.22 重写: 主导航 — 顶部 Tab 架构。
 *
 * 架构变更:
 *  - 移除 Drawer(侧边栏全是 bug)
 *  - 首页改为 [HomeScreen](startDestination = HOME)
 *  - HomeScreen 顶部胶囊 Tab: 会话 / Agent
 *  - 左上角头像 → 设置中心
 *  - 设置/助手/记忆等通过路由跳转(slide-in 动画,滑动式 push 过渡)
 *
 * 路由列表:
 *  - HOME (首页): 顶部 Tab 导航(会话列表 + Agent 聊天)
 *  - CHAT_DETAIL: 聊天详情页(保留,可通过路由直接访问)
 *  - SETTINGS: 设置页
 *  - ASSISTANTS: 助手管理
 *  - MEMORY: 记忆系统
 *  - FAVORITES / LOREBOOKS / QUICK_MESSAGES / PROMPT_INJECTIONS / SKILLS: 子页面
 */
@Composable
private fun MuseNavGraph(requests: LaunchRequests) {
    val pendingRequest = requests.head
    val context = LocalContext.current
    val sharedViewModel: ChatViewModel = koinInject()
    val navController = rememberConversationNavigation(sharedViewModel)
    val quickNotesViewModel: QuickNotesViewModel = koinInject()
    val settings: SettingsRepository = koinInject()
    val scope = rememberCoroutineScope()
    var unavailablePetAssistant by rememberSaveable { mutableStateOf<String?>(null) }
    var workflowResultSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var workflowResultRunId by rememberSaveable { mutableStateOf<String?>(null) }

    val launchShortcutVoiceInput = rememberShortcutVoiceInput(sharedViewModel)

    var initial by remember(settings) { mutableStateOf<InitialSettings>(InitialSettings.Loading) }
    var attempt by remember(settings) { mutableStateOf(0) }
    LaunchedEffect(settings, attempt) { initial = readInitialSettings(settings) }
    val ready = initial as? InitialSettings.Ready
    val settingsReady = ready != null
    var enteredOnboarding by rememberSaveable { mutableStateOf(false) }
    var onboardingCompleted by rememberSaveable { mutableStateOf(false) }
    val showOnboarding = ready?.onboardingShown == false && !onboardingCompleted
    LaunchedEffect(navController, settingsReady, showOnboarding) {
        if (!settingsReady || showOnboarding) return@LaunchedEffect
        io.zer0.muse.ui.plugin.ToolPkgSettingsApproval.mcpSettingsRequests.collect { activity ->
            if (io.zer0.muse.ui.common.CurrentActivityTracker.current() === activity) {
                navController.navigate(SettingsMcpRoute) { launchSingleTop = true }
            }
        }
    }

    // M5b：老用户升级一次强提示 —— 只对「升级安装」（lastUpdateTime > firstInstallTime）
    // 且运行环境未安装的设备显示，避免新装用户刚走完引导又被弹一次。
    val runtimeNoticePrefs = remember {
        context.getSharedPreferences("muse_runtime_migration", android.content.Context.MODE_PRIVATE)
    }
    var showRuntimeUpgradeNotice by rememberSaveable { mutableStateOf(false) }
    val deferStartupPrompts = requests.deferStartupPrompts
    LaunchedEffect(settingsReady, showOnboarding, deferStartupPrompts) {
        if (deferStartupPrompts) {
            showRuntimeUpgradeNotice = false
            return@LaunchedEffect
        }
        if (showOnboarding) {
            enteredOnboarding = true
            return@LaunchedEffect
        }
        val isUpgradeInstall = runCatching {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.lastUpdateTime > info.firstInstallTime + 60_000L
        }.getOrDefault(false)
        if (
            settingsReady &&
            !enteredOnboarding &&
            isUpgradeInstall &&
            !runtimeNoticePrefs.getBoolean(RUNTIME_NOTICE_KEY, false) &&
            !io.zer0.muse.runtime.RuntimeBridge.isReady(context)
        ) {
            showRuntimeUpgradeNotice = true
        }
    }
    val quickCaptureEnabled by settings.quickCaptureEnabledFlow.collectAsStateWithLifecycle(initialValue = false)
    val quickCaptureOverlayEnabled by settings.quickCaptureOverlayEnabledFlow.collectAsStateWithLifecycle(initialValue = false)

    Box(modifier = Modifier.fillMaxSize()) {
        // P2-13: 桌面端全局快捷键 — Ctrl+, 打开设置,Esc 退出当前页(popBackStack)
        // 仅在物理键盘 + Expanded 窗口下生效;Esc 在根页(HOME)上 popBackStack 返回 false,
        // 不会退出 App,系统返回键语义一致
        val desktopShortcutsEnabled = rememberDesktopShortcutsEnabled()
        Box(
            modifier = Modifier
                .fillMaxSize()
                .onKeyEvent { event ->
                    if (!DesktopShortcuts.canNavigate(
                            desktopShortcutsEnabled,
                            settingsReady,
                            showOnboarding,
                            navController.currentBackStackEntry?.lifecycle?.currentState,
                        )
                    ) {
                        return@onKeyEvent false
                    }
                    if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when {
                        // Ctrl + 逗号打开设置。
                        event.key == DesktopShortcuts.OPEN_SETTINGS && event.isCtrlPressed -> {
                            navController.navigate(SettingsRoute) { launchSingleTop = true }
                            true
                        }
                        // Esc: 退出当前页(等价于系统返回键)
                        event.key == DesktopShortcuts.CLOSE -> {
                            navController.previousBackStackEntry != null && navController.popBackStack()
                        }
                        else -> false
                    }
                },
        ) {
            LaunchedEffect(
                settingsReady,
                showOnboarding,
                quickCaptureEnabled,
                quickCaptureOverlayEnabled,
            ) {
                val shouldRunOverlay = settingsReady &&
                    !showOnboarding &&
                    quickCaptureEnabled &&
                    quickCaptureOverlayEnabled &&
                    android.provider.Settings.canDrawOverlays(context)
                if (shouldRunOverlay) {
                    QuickCaptureOverlayService.start(context)
                } else if (!quickCaptureEnabled || !quickCaptureOverlayEnabled || showOnboarding) {
                    QuickCaptureOverlayService.stop(context)
                }
            }

            if (!settingsReady) {
                if (initial == InitialSettings.Failed) {
                    Box(Modifier.fillMaxSize(), contentAlignment = androidx.compose.ui.Alignment.Center) {
                        io.zer0.muse.ui.common.state.MuseErrorStateBox(
                            message = stringResource(R.string.common_load_failed),
                            onRetry = {
                                if (initial == InitialSettings.Failed) {
                                    initial = InitialSettings.Loading
                                    attempt++
                                }
                            },
                        )
                    }
                } else {
                    MigrationProgressOverlay(onRetry = null)
                }
            } else {
                OnboardingTransition(showOnboarding, label = "onboarding-completion") { setupVisible, _ ->
                    if (setupVisible) {
                        SetupNavigation(onComplete = { onboardingCompleted = true })
                    } else {
                        fun taskDestinationAvailable(): Boolean = navController.currentDestination?.let {
                            it.hasRoute<HomeRoute>() || it.hasRoute<ChatDetailRoute>()
                        } == true
                        AssistScreenPreview(
                            currentTask = { if (taskDestinationAvailable()) sharedViewModel.currentAssistTask() else null },
                            onInsertInTask = { draft, input ->
                                val result = if (taskDestinationAvailable()) {
                                    sharedViewModel.insertScreenContentInTask(draft, input)
                                } else {
                                    AssistTaskInsertResult.TASK_UNAVAILABLE
                                }
                                if (result == AssistTaskInsertResult.INSERTED && navController.currentDestination?.hasRoute<ChatDetailRoute>() != true) {
                                    navController.navigate(ChatDetailRoute) { launchSingleTop = true }
                                }
                                result
                            },
                            onInsertInNewChat = { input ->
                                sharedViewModel.createAssistChatDraft(input) {
                                    navController.navigate(ChatDetailRoute) {
                                        popUpTo(HomeRoute) { inclusive = false }
                                        launchSingleTop = true
                                    }
                                }
                            },
                        )
                        var pendingSkillUrl by remember(pendingRequest) { mutableStateOf<String?>(null) }
                        pendingSkillUrl?.let { url ->
                            SkillLinkReview(url, onClose = {
                                pendingSkillUrl = null
                                pendingRequest?.let { requests.consume(it) }
                            })
                        }
                        var widgetChatAssistant by rememberSaveable { mutableStateOf<String?>(null) }
                        var quickAskRecovery by remember { mutableStateOf<List<io.zer0.muse.ui.quicknotes.QuickAskDraftRecord>>(emptyList()) }
                        val quickAskDraftStore = remember(context) { io.zer0.muse.ui.quicknotes.QuickAskDraftStore(context) }
                        suspend fun openWidgetConversation(assistantId: String, sessionId: String, messageId: String?): Boolean {
                            val destination = sharedViewModel.openWidgetConversation(assistantId, sessionId, messageId)
                            when (destination) {
                                ChatViewModel.NotificationDestination.AGENT -> navController.navigate(HomeRoute) {
                                    popUpTo(HomeRoute) { inclusive = false }
                                    launchSingleTop = true
                                }
                                ChatViewModel.NotificationDestination.CHAT -> navController.navigate(ChatDetailRoute) {
                                    popUpTo(HomeRoute) { inclusive = false }
                                    launchSingleTop = true
                                }
                                ChatViewModel.NotificationDestination.MISSING,
                                ChatViewModel.NotificationDestination.EXPIRED_APPROVAL,
                                -> return false
                            }
                            return true
                        }
                        widgetChatAssistant?.let { assistantId ->
                            io.zer0.muse.widget.WidgetChatConversationList(
                                assistantId = assistantId,
                                onDismiss = { widgetChatAssistant = null },
                                onOpen = { sessionId -> openWidgetConversation(assistantId, sessionId, null) },
                            )
                        }
                        val localizedResources by rememberUpdatedState(LocalResources.current)
                        LaunchedEffect(pendingRequest) {
                            val request = pendingRequest ?: return@LaunchedEffect
                            val result = try {
                                request.parsed.await()
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                Logger.w("MainActivity", "Cannot read incoming request", failure)
                                io.zer0.muse.ui.common.feedback.MuseToast.show(
                                    localizedResources.getString(R.string.files_share_interrupted),
                                )
                                requests.consume(request)
                                return@LaunchedEffect
                            }
                            try {
                                if (result != ShareIntentHandler.ShareResult.None && navController.currentBackStackEntry == null) {
                                    navController.currentBackStackEntryFlow.first()
                                }
                                if (result != ShareIntentHandler.ShareResult.None) {
                                    workflowResultSessionId = null
                                    workflowResultRunId = null
                                }
                                when (result) {
                                    is ShareIntentHandler.ShareResult.InstallPlugin -> {
                                        pendingSkillUrl = result.url
                                        return@LaunchedEffect
                                    }
                                    ShareIntentHandler.ShareResult.InvalidSkillLink -> {
                                        io.zer0.muse.ui.common.feedback.MuseToast.show(
                                            localizedResources.getString(R.string.skill_link_invalid),
                                        )
                                    }
                                    is ShareIntentHandler.ShareResult.PrefillText,
                                    is ShareIntentHandler.ShareResult.PrefillFiles,
                                    -> {
                                        val files = result as? ShareIntentHandler.ShareResult.PrefillFiles
                                        val text = files?.text ?: (result as? ShareIntentHandler.ShareResult.PrefillText)?.text.orEmpty()
                                        val delivery = try {
                                            request.deliver { sharedViewModel.receiveExternalDraft(text, files?.uris.orEmpty()) }
                                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                            throw cancelled
                                        } catch (failure: Exception) {
                                            Logger.w("MainActivity", "Cannot create shared draft", failure)
                                            io.zer0.muse.intent.DraftDelivery(null, 0)
                                        }
                                        if (delivery.failures > 0) {
                                            io.zer0.muse.ui.common.feedback.MuseToast.show(
                                                localizedResources.getQuantityString(
                                                    R.plurals.chat_shared_attachments_failed,
                                                    delivery.failures,
                                                    delivery.failures,
                                                ),
                                            )
                                        }
                                        if (delivery.recipient != null && delivery.recipient == sharedViewModel.composerRecipient()) {
                                            navController.navigate(ChatDetailRoute) { launchSingleTop = true }
                                        } else if (delivery.failures == 0) {
                                            io.zer0.muse.ui.common.feedback.MuseToast.show(
                                                localizedResources.getString(R.string.files_share_interrupted),
                                            )
                                        }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenWidgetChat -> {
                                        widgetChatAssistant = null
                                        val target = io.zer0.muse.widget.resolveWidgetChatClick(context, result.request)
                                        if (target == null) {
                                            io.zer0.muse.ui.common.feedback.MuseToast.show(
                                                localizedResources.getString(R.string.ux89_widget_unavailable),
                                            )
                                        } else if (target.reply == null || !openWidgetConversation(
                                                target.assistantId, target.reply.sessionId, target.reply.messageId,
                                            )
                                        ) {
                                            widgetChatAssistant = target.assistantId
                                        }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenSession -> {
                                        val runId = result.routineWorkflowRunId
                                        val destination = sharedViewModel.openSessionFromNotification(
                                            result.sessionId,
                                            result.proactiveOutcomeId.takeIf { runId == null },
                                            result.agentDecisionTaskId.takeIf { runId == null },
                                            result.agentTaskId.takeIf { runId == null },
                                            result.agentTaskRunId.takeIf { runId == null },
                                            result.approvalCallId,
                                            result.liveProgressEventId,
                                            result.approvalNotice,
                                            proactiveGeneration = request.proactiveGeneration,
                                        )
                                        when (destination) {
                                            ChatViewModel.NotificationDestination.AGENT -> navController.navigate(HomeRoute) {
                                                popUpTo(HomeRoute) { inclusive = false }
                                                launchSingleTop = true
                                            }
                                            ChatViewModel.NotificationDestination.CHAT -> navController.navigate(ChatDetailRoute) {
                                                popUpTo(HomeRoute) { inclusive = false }
                                                launchSingleTop = true
                                            }
                                            ChatViewModel.NotificationDestination.MISSING -> if (runId == null) {
                                                io.zer0.muse.ui.common.feedback.MuseToast.show(
                                                    localizedResources.getString(R.string.chat_open_session_failed),
                                                )
                                            }
                                            ChatViewModel.NotificationDestination.EXPIRED_APPROVAL ->
                                                io.zer0.muse.ui.common.feedback.MuseToast.show(
                                                    localizedResources.getString(R.string.home_approval_expired),
                                                )
                                        }
                                        if (runId != null) {
                                            workflowResultSessionId = result.sessionId
                                            workflowResultRunId = runId
                                        }
                                    }
                                    is ShareIntentHandler.ShareResult.NewSession -> {
                                        val delivery = request.deliver {
                                            var recipient: String? = null
                                            var unavailable: String? = null
                                            val onUnavailable: ((String?) -> Unit)? = if (result.desktopPet) {
                                                { name -> unavailable = name.orEmpty() }
                                            } else {
                                                null
                                            }
                                            sharedViewModel.createShortcutChat(result.assistantId, onUnavailable) {
                                                recipient = sharedViewModel.composerRecipient()
                                            }.join()
                                            io.zer0.muse.intent.DraftDelivery(recipient, 0, unavailable)
                                        }
                                        unavailablePetAssistant = delivery.unavailableAssistant?.ifBlank {
                                            val fallback = if (result.assistantId == null) {
                                                R.string.assistant_default_title
                                            } else {
                                                R.string.desktop_pet_built_in_assistant
                                            }
                                            localizedResources.getString(fallback)
                                        }
                                        val readyRecipient = delivery.recipient
                                        if (readyRecipient != null && readyRecipient == sharedViewModel.composerRecipient()) {
                                            navController.navigate(ChatDetailRoute) {
                                                popUpTo(HomeRoute) { inclusive = false }
                                                launchSingleTop = true
                                            }
                                            if (result.quickAsk) {
                                                val opening = io.zer0.muse.ui.quicknotes.QuickAskDraftStore(context).opening(
                                                    nowMs = System.currentTimeMillis(),
                                                    locked = context.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked != false,
                                                )
                                                if (opening.inputText.isNotBlank()) {
                                                    val restored = sharedViewModel.restoreQuickAskDraft(
                                                        opening.inputText,
                                                        opening.targetSessionId,
                                                    )
                                                    io.zer0.muse.ui.common.feedback.MuseToast.show(
                                                        localizedResources.getString(
                                                            if (restored) R.string.quick_capture_draft_restored else R.string.quick_capture_draft_kept,
                                                        ),
                                                    )
                                                } else if (opening.recoverable.isNotEmpty()) {
                                                    io.zer0.muse.ui.common.feedback.MuseToast.show(
                                                        localizedResources.getString(R.string.quick_capture_draft_expired),
                                                    )
                                                }
                                                // 过期或已有新输入时旧稿不自动填入，改由用户显式从恢复列表找回或删除。
                                                if (opening.recoverable.isNotEmpty()) {
                                                    quickAskRecovery = opening.recoverable
                                                }
                                            }
                                            if (result.startVoice) {
                                                val chat = navController.currentBackStackEntry
                                                if (chat != null) {
                                                    val readyToRecord = combine(
                                                        chat.lifecycle.currentStateFlow,
                                                        navController.currentBackStackEntryFlow,
                                                    ) { state, entry ->
                                                        when {
                                                            entry !== chat || state == Lifecycle.State.DESTROYED -> false
                                                            state == Lifecycle.State.RESUMED -> true
                                                            else -> null // Wait while this chat is still opening.
                                                        }
                                                    }.filterNotNull().first()
                                                    if (readyToRecord) {
                                                        withFrameNanos { }
                                                        if (navController.currentBackStackEntry === chat) {
                                                            launchShortcutVoiceInput(
                                                                readyRecipient,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenAssistants -> {
                                        navController.navigate(AssistantsRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.ImportAssistantCard -> {
                                        // v2.x: 角色包导入 — URI 交给助手页的导入预览对话框消费
                                        AssistantCardImportBridge.offer(result.uri)
                                        navController.navigate(AssistantsRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenSettings -> {
                                        navController.navigate(SettingsRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenChats -> {
                                        sharedViewModel.openRecentConversations()
                                        navController.navigate(HomeRoute) {
                                            popUpTo(HomeRoute) {
                                                inclusive = true
                                            }
                                            launchSingleTop = true
                                        }
                                        navController.currentBackStackEntry?.savedStateHandle?.set(
                                            io.zer0.muse.ui.navigation.OPEN_RECENT_SESSIONS,
                                            true,
                                        )
                                    }
                                    is ShareIntentHandler.ShareResult.OpenReminder -> {
                                        val origin = io.zer0.muse.tools.reminder.ReminderStore(context)
                                            .resolveNotificationOrigin(result.id)
                                        val assistantId = origin?.assistantId
                                        if (origin == null || assistantId == null ||
                                            !openWidgetConversation(assistantId, origin.sessionId, messageId = null)
                                        ) {
                                            navController.navigate(io.zer0.muse.ui.navigation.ReminderHistoryRoute(result.id)) {
                                                launchSingleTop = true
                                            }
                                        }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenScheduledTasks -> {
                                        navController.navigate(ScheduledTasksRoute) { launchSingleTop = true }
                                    }
                                    ShareIntentHandler.ShareResult.OpenUserInbox -> {
                                        navController.navigate(UserInboxRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenProactiveInbox -> {
                                        val target = sharedViewModel.resolveProactiveInboxNotification(
                                            result.outcomeId,
                                            request.proactiveGeneration,
                                        )
                                        if (target == null) {
                                            navController.navigate(UserInboxRoute) { launchSingleTop = true }
                                        } else {
                                            navController.navigate(UserInboxMessageRoute(target.inboxMessageId)) {
                                                launchSingleTop = true
                                            }
                                            sharedViewModel.markProactiveInboxNotificationOpened(target)
                                        }
                                    }
                                    ShareIntentHandler.ShareResult.OpenDailyBriefing -> {
                                        navController.navigate(DailyBriefingRoute) { launchSingleTop = true }
                                    }
                                    ShareIntentHandler.ShareResult.OpenGlobalSearch -> {
                                        if (navController.currentBackStackEntry?.destination?.hasRoute<SearchRoute>() != true) {
                                            sharedViewModel.clearSearch()
                                            sharedViewModel.switchSearchTab(0)
                                            navController.navigate(SearchRoute) { launchSingleTop = true }
                                        }
                                    }
                                    ShareIntentHandler.ShareResult.OpenWorkspace -> {
                                        navController.navigate(WorkspaceRoute()) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenScheduledTask -> {
                                        navController.navigate(
                                            ScheduledTaskRoute(result.taskId, result.executionId),
                                        ) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenQuickNote -> {
                                        navController.navigate(QuickNoteRoute(result.noteId)) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenQuickTask -> {
                                        io.zer0.muse.quicktask.QuickTaskActivity.open(context, result.receiptId)
                                    }
                                    is ShareIntentHandler.ShareResult.OpenChat -> {
                                        navController.navigate(ChatDetailRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenHome -> {
                                        navController.navigate(HomeRoute) {
                                            popUpTo(HomeRoute) { inclusive = false }
                                            launchSingleTop = true
                                        }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenSettingsData -> {
                                        navController.navigate(SettingsDataRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenConnectionService -> {
                                        navController.navigate(SettingsWebAccessRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenCloudBackup -> {
                                        navController.navigate(SettingsCloudBackupRoute()) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenSettingsAbout -> {
                                        navController.navigate(SettingsAboutRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenSettingsAgent -> {
                                        navController.navigate(SettingsAgentRoute) { launchSingleTop = true }
                                    }
                                    ShareIntentHandler.ShareResult.OpenSettingsAutomation -> {
                                        navController.navigate(SettingsAutomationRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenSettingsModel -> {
                                        navController.navigate(SettingsModelRoute) { launchSingleTop = true }
                                    }
                                    ShareIntentHandler.ShareResult.OpenSettingsWebSearch -> {
                                        navController.navigate(SettingsWebSearchRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenMemory -> {
                                        navController.navigate(SettingsMemoryRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenKnowledge -> {
                                        navController.navigate(KnowledgeRoute) { launchSingleTop = true }
                                    }
                                    is ShareIntentHandler.ShareResult.OpenKnowledgeBases -> {
                                        navController.navigate(KnowledgeBaseManageRoute) { launchSingleTop = true }
                                    }
                                    // Launcher 快捷方式:打开翻译页
                                    is ShareIntentHandler.ShareResult.OpenTranslate -> {
                                        navController.navigate(TranslateRoute) { launchSingleTop = true }
                                    }
                                    // v1.0.18: Launcher 快捷方式:打开快速记录页
                                    is ShareIntentHandler.ShareResult.OpenQuickNotes -> {
                                        navController.navigate(QuickNotesRoute) { launchSingleTop = true }
                                    }
                                    ShareIntentHandler.ShareResult.None -> Unit
                                }
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                Logger.w("MainActivity", "Could not open incoming request", failure)
                                io.zer0.muse.ui.common.feedback.MuseToast.show(localizedResources.getString(R.string.common_load_failed))
                            }
                            requests.consume(request)
                        }

                        // v1.131: 首次启动引导已移除,直接进入主页
                        val startDestination = HomeRoute

                        // 返回交给 NavHost 自带的 Navigation Compose 回调：
                        // 子页面由导航栈回退，根页面没有可回退栈时交给 Activity 默认行为退出。
                        // 页面级 BackHandler、Dialog 和 Popup 仍按 Compose 的内层优先级先消费。
                        // 不在 NavHost 上挂载基于 visibleEntries 的全屏 Initial-pass 触摸吞噬门控：
                        // 快速导航/共享元素或重组中断过渡时 visibleEntries 可能滞留在 >1，
                        // 导致新页面所有触摸被永久锁死，只能靠系统返回键解除。
                        MuseFluidSharedHost {
                            NativeChatNavigationHost(navController, sharedViewModel) {
                                MuseNavHost(
                                    navController = navController,
                                    startDestination = startDestination,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(MaterialTheme.colorScheme.background),
                                ) {
                                    // P0-3: NavGraph 子图抽取 — 66 个 composable 拆分到 4 个域文件
                                    chatNavGraph(
                                        navController = navController,
                                        sharedViewModel = sharedViewModel,
                                    )
                                    assistantNavGraph(
                                        navController = navController,
                                        sharedViewModel = sharedViewModel,
                                    )
                                    settingsNavGraph(
                                        navController = navController,
                                        sharedViewModel = sharedViewModel,
                                    )
                                    toolsNavGraph(
                                        navController = navController,
                                        sharedViewModel = sharedViewModel,
                                    )
                                }
                            }
                        } // 关闭共享元素宿主（全应用唯一 SharedTransitionLayout）
                        val liveCall by LiveCalls.call.collectAsStateWithLifecycle()
                        liveCall?.let { call ->
                            val expanded by call.expanded.collectAsStateWithLifecycle()
                            if (expanded) {
                                LiveConversationPage(
                                    viewModel = call.viewModel,
                                    origin = call.origin,
                                    host = call,
                                    onClose = call::collapse,
                                    onOpenProviderSettings = {
                                        call.collapse()
                                        navController.navigate(SettingsModelRoute) { launchSingleTop = true }
                                    },
                                )
                            }
                        }
                        if (quickAskRecovery.isNotEmpty()) {
                            io.zer0.muse.ui.quicknotes.QuickAskDraftRecoverySheet(
                                drafts = quickAskRecovery,
                                onDismiss = { quickAskRecovery = emptyList() },
                                onRecover = { draft ->
                                    if (sharedViewModel.restoreQuickAskDraft(draft.text, draft.targetSessionId)) {
                                        quickAskDraftStore.remove(draft.id)
                                        quickAskRecovery = quickAskRecovery.filterNot { it.id == draft.id }
                                        io.zer0.muse.ui.common.feedback.MuseToast.show(
                                            localizedResources.getString(R.string.quick_capture_draft_restored),
                                        )
                                    } else {
                                        io.zer0.muse.ui.common.feedback.MuseToast.show(
                                            localizedResources.getString(R.string.quick_capture_draft_kept),
                                        )
                                    }
                                },
                                onDelete = { draft ->
                                    quickAskDraftStore.remove(draft.id)
                                    quickAskRecovery = quickAskRecovery.filterNot { it.id == draft.id }
                                },
                            )
                        }
                        unavailablePetAssistant?.let { name ->
                            MuseDialog(
                                onDismissRequest = { unavailablePetAssistant = null },
                                title = stringResource(R.string.desktop_pet_assistant_unavailable, name),
                                content = { Text(stringResource(R.string.desktop_pet_assistant_recovery)) },
                                confirmText = stringResource(R.string.settings_assistant_manage),
                                onConfirm = {
                                    unavailablePetAssistant = null
                                    navController.navigate(AssistantsRoute) { launchSingleTop = true }
                                },
                            )
                        }
                        val resultSessionId = workflowResultSessionId
                        val resultRunId = workflowResultRunId
                        if (resultSessionId != null && resultRunId != null) {
                            RoutineWorkflowNotificationDialog(resultSessionId, resultRunId, onDismiss = {
                                workflowResultSessionId = null
                                workflowResultRunId = null
                            })
                        }
                    }
                }
            }

            if (settingsReady && !showOnboarding && showRuntimeUpgradeNotice && !deferStartupPrompts) {
                io.zer0.muse.ui.common.feedback.MuseDialog(
                    onDismissRequest = {
                        runtimeNoticePrefs.edit().putBoolean(RUNTIME_NOTICE_KEY, true).apply()
                        showRuntimeUpgradeNotice = false
                    },
                    title = stringResource(R.string.runtime_upgrade_title),
                    content = {
                        Text(
                            text = stringResource(R.string.runtime_default_support),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    confirmText = stringResource(R.string.runtime_card_install),
                    onConfirm = {
                        runtimeNoticePrefs.edit().putBoolean(RUNTIME_NOTICE_KEY, true).apply()
                        showRuntimeUpgradeNotice = false
                        io.zer0.muse.runtime.RuntimeInstallService.start(context)
                    },
                    dismissText = stringResource(R.string.runtime_card_later),
                    onDismiss = {
                        runtimeNoticePrefs.edit().putBoolean(RUNTIME_NOTICE_KEY, true).apply()
                        showRuntimeUpgradeNotice = false
                    },
                )
            }

            RuntimeStartupUpdate(
                enabled = settingsReady && !showOnboarding && !enteredOnboarding && !showRuntimeUpgradeNotice,
                navController = navController,
                allowPrompt = !deferStartupPrompts && pendingRequest == null &&
                    workflowResultSessionId == null && unavailablePetAssistant == null,
            )
            // 高频入口:在 Muse 内任何页面从右侧边缘左滑,唤起快速记录侧滑面板。
            // 不申请悬浮窗权限,也不覆盖引导页,避免与系统手势冲突。
            QuickCaptureEdgeOverlay(
                enabled = settingsReady &&
                    !showOnboarding &&
                    quickCaptureEnabled &&
                    !quickCaptureOverlayEnabled,
                viewModel = quickNotesViewModel,
            )
        } // 关闭 P2-13 内层 onKeyEvent Box
    }
}

/**
 * v2.6.2: 读取当前系统是否处于夜间模式。
 *
 * 用 Application 的 resources（系统配置），不依赖 Activity 或 Compose 的
 * LocalConfiguration（后者会被语言热切换的覆盖层替换）。
 */
private fun isSystemNightMode(context: android.content.Context): Boolean {
    // v2.6.2 hotfix: 防御 applicationContext 在 Activity 极早期不可用的情况，
    // 读不到就当作浅色，绝不抛异常（否则启动即崩且看不到崩溃页）。
    val appContext = runCatching { context.applicationContext }.getOrNull() ?: context
    val uiMode = runCatching { appContext.resources.configuration.uiMode }.getOrNull()
        ?: return false
    return (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
        android.content.res.Configuration.UI_MODE_NIGHT_YES
}
