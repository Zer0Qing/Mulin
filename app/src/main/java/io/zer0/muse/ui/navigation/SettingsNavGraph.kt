package io.zer0.muse.ui.navigation

import io.zer0.muse.ui.settings.SettingsSearchFocus
import androidx.compose.runtime.LaunchedEffect
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.backup.BackupService
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.license.LicensesScreen
import io.zer0.muse.ui.account.AccountScreen
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.debug.DebugScreen
import io.zer0.muse.ui.dev.ComponentGalleryScreen
import io.zer0.muse.ui.knowledge.KnowledgeScreen
import io.zer0.muse.ui.memory.MemoryScreen
import io.zer0.muse.ui.screen.WorkspaceScreen
import io.zer0.muse.ui.settings.AgentDirectivesPage
import io.zer0.muse.ui.settings.AgentSettingsPage
import io.zer0.muse.ui.settings.AppearanceSection
import io.zer0.muse.ui.settings.AuditLogPage
import io.zer0.muse.ui.settings.AuthorSupportPage
import io.zer0.muse.ui.settings.FeedbackPage
import io.zer0.muse.feedback.FeedbackType
import io.zer0.muse.ui.settings.BrowserSettingsPage
import io.zer0.muse.ui.settings.ChatSettingsPage
import io.zer0.muse.ui.settings.CloudBackupPage
import io.zer0.muse.ui.settings.DesktopPetPage
import io.zer0.muse.ui.settings.DesktopPetSection
import io.zer0.muse.ui.settings.DeviceBackupAccessPage
import io.zer0.muse.ui.settings.DeviceContextPage
import io.zer0.muse.ui.settings.ExperimentsSettingsPage
import io.zer0.muse.ui.settings.McpMarketPage
import io.zer0.muse.ui.settings.MediaSettingsPage
import io.zer0.muse.ui.settings.MemorySettingsPage
import io.zer0.muse.ui.settings.MultiAgentSettingsPage
import io.zer0.muse.ui.settings.PermissionWizardScreen
import io.zer0.muse.ui.settings.PluginManagePage
import io.zer0.muse.ui.settings.ProactiveMessageSettingsPage
import io.zer0.muse.ui.settings.ProxySettingsPage
import io.zer0.muse.ui.settings.QuickActionsSettingsPage
import io.zer0.muse.ui.settings.RagSettingsPage
import io.zer0.muse.ui.settings.RuntimeSettingsPage
import io.zer0.muse.ui.settings.SecuritySettingsPage
import io.zer0.muse.ui.settings.SettingsAboutPage
import io.zer0.muse.ui.settings.SettingsAppearancePage
import io.zer0.muse.ui.settings.SettingsAppearanceSectionPage
import io.zer0.muse.ui.settings.SettingsAsrPage
import io.zer0.muse.ui.settings.SettingsAssistantResourcesPage
import io.zer0.muse.ui.settings.SettingsDataImportPage
import io.zer0.muse.ui.settings.SettingsDataPage
import io.zer0.muse.ui.settings.SettingsDiagnosticsPage
import io.zer0.muse.ui.settings.SettingsDirectory
import io.zer0.muse.ui.settings.SettingsEntryAction
import io.zer0.muse.ui.settings.SettingsGroupPage
import io.zer0.muse.ui.settings.SettingsLiquidGlassPage
import io.zer0.muse.ui.settings.SettingsMcpPage
import io.zer0.muse.ui.settings.SettingsMediaGenPage
import io.zer0.muse.ui.settings.SettingsModelPage
import io.zer0.muse.ui.settings.SettingsNewProviderPage
import io.zer0.muse.ui.settings.SettingsProviderPickerPage
import io.zer0.muse.ui.settings.SettingsScreen
import io.zer0.muse.ui.settings.SettingsSearchLanding
import io.zer0.muse.ui.settings.SettingsSearchPage
import io.zer0.muse.ui.settings.SettingsSessionTermsPage
import io.zer0.muse.ui.settings.SettingsTutorialPage
import io.zer0.muse.ui.settings.SettingsTutorialTopicPage
import io.zer0.muse.ui.settings.SettingsWebSearchPage
import io.zer0.muse.ui.settings.SettingsWebSearchProviderDetailPage
import io.zer0.muse.ui.settings.SettingsWebSearchProviderListPage
import io.zer0.muse.ui.settings.TaskRoutingSettingsPage
import io.zer0.muse.ui.settings.ToolsSettingsPage
import io.zer0.muse.ui.settings.TutorialDestination
import io.zer0.muse.ui.settings.TutorialTopic
import io.zer0.muse.ui.settings.UserPreferencePage
import io.zer0.muse.ui.settings.UserProfileEditPage
import io.zer0.muse.ui.settings.VisionSettingsPage
import io.zer0.muse.ui.settings.WebAccessPage
import io.zer0.muse.ui.settings.openSettingsResult
import io.zer0.muse.ui.settings.searchTarget
import io.zer0.muse.ui.terminal.TerminalScreen
import org.koin.compose.koinInject

/**
 * 设置域 NavGraph — 包含设置主页 + 31 个二级/三级设置页(账户/模型/外观/代理/多 Agent/
 * 工作流/Agent/许可/调试/审计/工作区/Provider 插件等)共 32 个 composable。
 *
 * 从 MainActivity 抽取以解决后者过载问题(原 1804 行 → 目标 ≤ 800 行)。
 */
fun NavGraphBuilder.settingsNavGraph(navController: NavHostController, sharedViewModel: ChatViewModel) {
    val openMcpDraft: (String, String) -> Unit = { assistantId, text ->
        sharedViewModel.createNewSession(
            assistantIdOverride = assistantId,
            onReady = {
                sharedViewModel.updateInput(text)
                navController.navigateSingleTop(ChatDetailRoute)
            },
        )
    }

    // 设置页(slide-in)
    composable<SettingsRoute> { entry ->
        SettingsScreen(
            onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStackSafe() },
            onOpenAccount = { navController.navigateSingleTop(AccountRoute) },
            onNavigate = { route -> navController.navigateSingleTop(route) },
            onOpenSearch = { navController.navigateSingleTop(SettingsSearchRoute) },
        )
    }
    composable<SettingsSearchRoute> { entry ->
        SettingsSearchPage(
            onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStackSafe() },
            onNavigate = { target: SettingsEntryAction.Navigate, focus: SettingsSearchFocus? ->
                if (navController.currentBackStackEntry == entry) navController.openSettingsResult(target, focus)
            },
        )
    }
    composable<DeviceContextRoute> {
        DeviceContextPage(onBack = { navController.popBackStackSafe() })
    }
    val openExecutionDetails = {
        navController.openSettingsResult(SettingsEntryAction.Navigate(SettingsAgentRoute), SettingsSearchFocus.Details)
    }
    composable<SettingsDirectoryGroupRoute> { entry ->
        val route = entry.toRoute<SettingsDirectoryGroupRoute>()
        val kind = SettingsDirectory.groupKind(route.kind)
        if (kind == null) {
            LaunchedEffect(route.kind) { navController.popBackStackSafe() }
        } else {
            SettingsGroupPage(
                kind = kind,
                focusEntry = route.focusEntry.ifBlank { null },
                onBack = { navController.popBackStackSafe() },
                onNavigate = { target -> navController.navigateSingleTop(target) },
                onOpenExecutionDetails = openExecutionDetails,
                fromDirectory = true,
                directoryKey = route.kind,
            )
        }
    }
    // Keep existing saved category links and their focused entries.
    composable<SettingsGroupRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<SettingsGroupRoute>()
        // 路由里存的是字符串 id；映射不到就回首页，不要拿一个默认分类把用户带到错地方。
        val kind = io.zer0.muse.ui.settings.SettingsGroupKind.entries
            .firstOrNull { it.name == route.kind }
        if (kind == null) {
            LaunchedEffect(route.kind) {
                navController.popBackStackSafe()
            }
        } else {
            SettingsGroupPage(
                kind = kind,
                focusEntry = route.focusEntry.ifBlank { null },
                onBack = { navController.popBackStackSafe() },
                onNavigate = { target -> navController.navigateSingleTop(target) },
                onOpenExecutionDetails = openExecutionDetails,
            )
        }
    }
    // v0.25: 账户中心(占位登录页)
    composable<AccountRoute> {
        AccountScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenUserProfile = { navController.navigateSingleTop(UserProfileEditRoute) },
            onOpenDataManagement = { navController.navigateSingleTop(DataManagementRoute) },
        )
    }
    // v0.26: 设置二级页 — 模型与服务(v1.133: 仅供应商列表,其他拆为独立二级页)
    composable<SettingsModelRoute> { entry ->
        SettingsSearchLanding(entry) {
            SettingsModelPage(
                onBack = { navController.popBackStackSafe() },
                onOpenProviderPicker = { navController.navigateSingleTop(SettingsProviderPickerRoute) },
                // v1.0.74 fix: 字符串路由已废弃且未注册,必崩;改用类型安全路由
                onOpenAsr = { navController.navigateSingleTop(SettingsAsrRoute) },
                onOpenLocalModels = { navController.navigateSingleTop(SettingsOfflineSpeechModelsRoute) },
            )
        }
    }
    composable<SettingsProviderPickerRoute> { entry ->
        SettingsProviderPickerPage(
            onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStackSafe() },
            onOpenEditor = { presetId ->
                if (navController.currentBackStackEntry == entry) navController.navigateSingleTop(SettingsNewProviderRoute(presetId))
            },
        )
    }
    composable<SettingsNewProviderRoute> { entry ->
        SettingsNewProviderPage(
            presetId = entry.toRoute<SettingsNewProviderRoute>().presetId,
            onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStackSafe() },
            onCompleted = {
                if (navController.currentBackStackEntry == entry) {
                    if (!navController.popBackStack<SettingsProviderPickerRoute>(inclusive = true)) {
                        navController.popBackStackSafe()
                    }
                }
            },
        )
    }
    // B0-04: 设置二级页 — 任务模型路由
    composable<SettingsTaskRoutingRoute> { entry ->
        SettingsSearchLanding(entry) {
            TaskRoutingSettingsPage(
                onBack = { navController.popBackStackSafe() },
                // v2.x: 辅助模型区块的视觉入口 → 视觉辅助独立页
                onOpenVision = { navController.navigateSingleTop(SettingsVisionRoute) },
            )
        }
    }
    composable<SettingsWebSearchRoute> { entry ->
        SettingsSearchLanding(entry) {
            SettingsWebSearchPage(
                onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStackSafe() },
                onOpenProviderList = {
                    if (navController.currentBackStackEntry == entry) {
                        navController.navigateSingleTop(SettingsWebSearchProviderListRoute)
                    }
                },
            )
        }
    }
    composable<SettingsWebSearchProviderListRoute> {
        SettingsWebSearchProviderListPage(
            onBack = { navController.popBackStackSafe() },
            onOpenProvider = { providerKey ->
                navController.navigateSingleTop(SettingsWebSearchProviderRoute(providerKey))
            },
        )
    }
    composable<SettingsWebSearchProviderRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<SettingsWebSearchProviderRoute>()
        SettingsSearchLanding(backStackEntry) {
            SettingsWebSearchProviderDetailPage(
                providerKey = route.providerKey,
                onBack = { navController.popBackStackSafe() },
            )
        }
    }
    // v1.133: 设置二级页 — 语音识别 ASR(从 SettingsModelPage 拆出)
    composable<SettingsAsrRoute> {
        SettingsAsrPage(
            onBack = { navController.popBackStackSafe() },
            onOpenProviderSettings = { navController.navigateSingleTop(SettingsModelRoute) },
            // 模型下载统一收在「离线资源」页：语音页不再有独立的三级下载页，
            // 避免用户为了下一个模型要记住「在语音设置里再点一层」。
            onOpenLocalModel = { navController.navigateSingleTop(SettingsOfflineSpeechModelsRoute) },
        )
    }
    // v1.133: 设置二级页 — MCP 服务器(从 SettingsModelPage 拆出)
    composable<SettingsMcpRoute> {
        SettingsMcpPage(
            onBack = { navController.popBackStackSafe() },
            onOpenRuntime = { navController.navigateSingleTop(SettingsRuntimeRoute) },
            onOpenChatDraft = openMcpDraft,
            onOpenMarket = { navController.navigateSingleTop(McpMarketRoute) },
        )
    }
    composable<McpMarketRoute> {
        McpMarketPage(
            onBack = { navController.popBackStackSafe() },
            onOpenServer = { navController.navigateSingleTop(McpServerSettingsRoute(it)) },
            onOpenRuntime = { navController.navigateSingleTop(SettingsRuntimeRoute) },
        )
    }
    composable<McpServerSettingsRoute> { entry ->
        SettingsMcpPage(
            onBack = { navController.popBackStackSafe() },
            onOpenRuntime = { navController.navigateSingleTop(SettingsRuntimeRoute) },
            onOpenChatDraft = openMcpDraft,
            focusServerId = entry.toRoute<McpServerSettingsRoute>().serverId,
            onOpenMarket = { navController.navigateSingleTop(McpMarketRoute) },
        )
    }
    // v1.133: 设置二级页 — 助手资源(从 SettingsModelPage 拆出:收藏夹/世界书/快捷消息/模式注入/Skills/记忆开关)
    composable<SettingsAssistantResourcesRoute> {
        SettingsAssistantResourcesPage(
            onBack = { navController.popBackStackSafe() },
            onOpenAssistants = { navController.navigateSingleTop(AssistantsRoute) },
            onOpenFavorites = { navController.navigateSingleTop(FavoritesRoute) },
            onOpenLorebooks = { navController.navigateSingleTop(LorebooksRoute) },
            onOpenWorldbook = { navController.navigateSingleTop(WorldbookRoute) },
            onOpenQuickMessages = { navController.navigateSingleTop(QuickMessagesRoute) },
            onOpenPromptInjections = { navController.navigateSingleTop(PromptInjectionsRoute) },
            onOpenPromptTemplates = { navController.navigateSingleTop(PromptTemplateManagerRoute) },
            onOpenSkills = { navController.navigateSingleTop(SkillsRoute) },
        )
    }
    // P3-3: 权限配置向导(无障碍 / Shizuku / Root 三通道)
    composable<SettingsPermissionWizardRoute> { entry ->
        SettingsSearchLanding(entry) {
            PermissionWizardScreen(
                onBack = { navController.popBackStackSafe() },
            )
        }
    }
    // 用户画像编辑页(年龄/城市/MBTI 等)
    composable<UserProfileEditRoute> {
        UserProfileEditPage(
            onBack = { navController.popBackStackSafe() },
            onOpenMemorySettings = { navController.navigateSingleTop(SettingsMemoryConfigRoute) },
        )
    }
    // 备份与恢复
    composable<SettingsDataRoute> { entry ->
        SettingsSearchLanding(entry) {
            SettingsDataPage(
                onBack = { navController.popBackStackSafe() },
                onOpenCloudBackup = { includeSecrets ->
                    navController.navigateSingleTop(SettingsCloudBackupRoute(includeSecrets))
                },
            )
        }
    }
    // 运行时安装与状态（数据与备份上方）
    composable<SettingsRuntimeRoute> {
        RuntimeSettingsPage(
            onBack = { navController.popBackStackSafe() },
            onOpenTerminal = { navController.navigateSingleTop(TerminalRoute) },
        )
    }
    composable<SettingsLocalModelsRoute> {
        RuntimeSettingsPage(
            initialTab = 1,
            onBack = { navController.popBackStackSafe() },
            onOpenTerminal = { navController.navigateSingleTop(TerminalRoute) },
        )
    }
    composable<SettingsOfflineSpeechModelsRoute> {
        RuntimeSettingsPage(
            initialSpeechFilter = true,
            onBack = { navController.popBackStackSafe() },
            onOpenTerminal = { navController.navigateSingleTop(TerminalRoute) },
        )
    }
    // v1.132: 设置二级页 — 云备份独立配置页(WebDAV/S3 表单 + 远端备份列表)
    composable<SettingsCloudBackupRoute> { entry ->
        val route = entry.toRoute<SettingsCloudBackupRoute>()
        CloudBackupPage(
            includeSecrets = route.includeSecrets,
            onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStackSafe() },
            onOpenDeviceBackups = {
                if (navController.currentBackStackEntry == entry) {
                    navController.navigateSingleTop(SettingsDeviceBackupRoute(route.includeSecrets))
                }
            },
        )
    }
    composable<SettingsDeviceBackupRoute> { entry ->
        DeviceBackupAccessPage(
            backupService = koinInject<BackupService>(),
            includeSecrets = entry.toRoute<SettingsDeviceBackupRoute>().includeSecrets,
            onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStackSafe() },
        )
    }
    // v0.26: 设置二级页 — 外观
    composable<SettingsAppearanceRoute> { entry ->
        SettingsSearchLanding(entry) {
            SettingsAppearancePage(
                onBack = { if (navController.currentBackStackEntry == entry) navController.popBackStackSafe() },
                onOpenSection = { navController.navigateSingleTop(SettingsAppearanceSectionRoute(it.name)) },
            )
        }
    }
    composable<SettingsAppearanceSectionRoute> { entry ->
        val route = entry.toRoute<SettingsAppearanceSectionRoute>()
        val section = AppearanceSection.entries.firstOrNull { it.name == route.section }
        val onBack: () -> Unit = {
            if (navController.currentBackStackEntry == entry) navController.popBackStackSafe()
        }
        when (section) {
            null -> LaunchedEffect(route.section) { onBack() }
            AppearanceSection.MATERIALS -> SettingsLiquidGlassPage(onBack)
            else -> SettingsSearchLanding(entry) {
                SettingsAppearanceSectionPage(
                    section = section,
                    onBack = onBack,
                    onOpenMaterials = {
                        if (navController.currentBackStackEntry == entry) navController.navigateSingleTop(SettingsLiquidGlassRoute)
                    },
                )
            }
        }
    }
    composable<SettingsLiquidGlassRoute> { entry ->
        SettingsLiquidGlassPage(onBack = {
            if (navController.currentBackStackEntry == entry) navController.popBackStackSafe()
        })
    }
    composable<SettingsDesktopPetRoute> { entry ->
        val section = DesktopPetSection.entries.getOrNull(entry.toRoute<SettingsDesktopPetRoute>().section)
        SettingsSearchLanding(entry, legacyFocus = section?.searchTarget) {
            DesktopPetPage(section = section, onBack = { navController.popBackStackSafe() })
        }
    }
    // v0.26: 设置二级页 — 关于
    composable<SettingsAboutRoute> { entry ->
        SettingsSearchLanding(entry) {
            SettingsAboutPage(
                onBack = { navController.popBackStackSafe() },
                onOpenLicenses = { navController.navigateSingleTop(LicensesRoute) },
                onOpenTutorial = { navController.navigateSingleTop(SettingsTutorialRoute) },
                onOpenAuthorSupport = { navController.navigateSingleTop(AuthorSupportRoute) },
                onOpenExperience = {
                    navController.navigateSingleTop(FeedbackRoute(FeedbackType.EXPERIENCE.wireName))
                },
                onOpenFeedbackIssue = {
                    navController.navigateSingleTop(FeedbackRoute(FeedbackType.ISSUE.wireName))
                },
                // v2.x: 崩溃上报设置页入口(此前页面存在但无任何入口)
                onOpenCrashReport = { navController.navigateSingleTop(SettingsCrashReportRoute) },
            )
        }
    }
    composable<AuthorSupportRoute> {
        AuthorSupportPage(
            onBack = { navController.popBackStackSafe() },
            onOpenFeedback = { type ->
                navController.navigateSingleTop(FeedbackRoute(type.wireName))
            },
        )
    }
    composable<FeedbackRoute> { entry ->
        val route = entry.toRoute<FeedbackRoute>()
        FeedbackPage(
            type = FeedbackType.entries.firstOrNull { it.wireName == route.type } ?: FeedbackType.EXPERIENCE,
            onBack = { navController.popBackStackSafe() },
        )
    }
    // v2.7.x(E2): 助手术语页 —「记忆」组入口 + 搜索直达
    composable<SettingsSessionTermsRoute> {
        SettingsSessionTermsPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // v2.6.23(S4): 运行诊断子页 —「关于」组入口 + 搜索直达
    composable<SettingsDiagnosticsRoute> {
        SettingsDiagnosticsPage(
            onBack = { navController.popBackStackSafe() },
            onOpenProxy = { navController.navigateSingleTop(SettingsProxyRoute) },
        )
    }
    // v2.x: 崩溃上报设置页 — 从「关于 → 反馈」进入,搜索索引同名可达
    composable<SettingsCrashReportRoute> {
        io.zer0.muse.ui.settings.CrashReportSettingsPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // v0.31: 设置二级页 — 聊天行为
    composable<SettingsChatRoute> { entry ->
        SettingsSearchLanding(entry) {
            ChatSettingsPage(
                onBack = { navController.popBackStackSafe() },
                onOpenQuickActions = { navController.navigateSingleTop(SettingsQuickActionsRoute) },
                onOpenSessionTerms = { navController.navigateSingleTop(SettingsSessionTermsRoute) },
                onOpenStickers = { navController.navigateSingleTop(StickerSettingsRoute) },
                onOpenChatAppearance = {
                    navController.navigateSingleTop(SettingsAppearanceSectionRoute(AppearanceSection.CHAT_STYLE.name))
                },
                onOpenShareTemplate = { navController.navigateSingleTop(SettingsSecurityRoute) },
                onOpenToolsSettings = { navController.navigateSingleTop(ToolsSettingsRoute) },
            )
        }
    }
    // v2.6.0: 设置三级页 — 消息快捷按钮自定义（Via 式）
    composable<SettingsQuickActionsRoute> {
        QuickActionsSettingsPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // v1.0.51: 记忆中心 — 4 Tab 查看+编辑(当下/短期/长期/事实)
    composable<SettingsMemoryRoute> { entry ->
        val openSource = navController.rememberOpenConversationSource(entry, sharedViewModel)
        MemoryScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenSettings = { navController.navigateSingleTop(SettingsMemoryConfigRoute) },
            onOpenMessage = openSource,
            onOpenSession = { sessionId -> openSource(sessionId, null) },
            onEditProfile = { navController.navigateSingleTop(UserProfileEditRoute) },
            onOpenPreferences = { navController.navigateSingleTop(SettingsPreferenceRoute) },
            onOpenKnowledge = { id -> navController.navigateSingleTop(KnowledgeDocumentRoute(id)) },
        )
    }
    // v1.0.51: 记忆参数配置页(原"记忆与通知",从记忆中心齿轮入口进入)
    composable<SettingsMemoryConfigRoute> { entry ->
        SettingsSearchLanding(entry) {
            MemorySettingsPage(
                onBack = { navController.popBackStackSafe() },
                onOpenMemorySpace = { navController.navigateSingleTop(SettingsMemorySpaceRoute) },
            )
        }
    }
    // v1.0.52 P2-2: 记忆空间管理页(Space CRUD)
    composable<SettingsMemorySpaceRoute> {
        io.zer0.muse.ui.memory.MemorySpaceManageScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenMemory = { navController.navigateSingleTop(SettingsMemoryRoute) },
        )
    }
    // v2.6.10: 表情包库独立页
    composable<StickerSettingsRoute> {
        io.zer0.muse.ui.settings.StickerSettingsPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // v0.32: 设置二级页 — 媒体
    composable<SettingsMediaRoute> { entry ->
        SettingsSearchLanding(entry) {
            MediaSettingsPage(
                onBack = { navController.popBackStackSafe() },
                onOpenVoiceCloning = { navController.navigateSingleTop(VoiceCloningRoute) },
                // 模型只在供应商里维护：候选为空时出口指回供应商列表
                onOpenProviderSettings = { navController.navigateSingleTop(SettingsModelRoute) },
            )
        }
    }
    // 生图与生视频模型配置页
    composable<SettingsMediaGenRoute> {
        SettingsMediaGenPage(
            onBack = { navController.popBackStackSafe() },
            onOpenProviders = { navController.navigateSingleTop(SettingsModelRoute) },
        )
    }
    // v0.32: 设置二级页 — 实验性
    composable<SettingsExperimentsRoute> {
        ExperimentsSettingsPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // v1.56: 设置二级页 — RAG 知识库检索配置
    composable<SettingsRagRoute> { entry ->
        SettingsSearchLanding(entry) {
            RagSettingsPage(
                onBack = { navController.popBackStackSafe() },
                onManageKbs = { navController.navigateSingleTop(KnowledgeBaseManageRoute) },
            )
        }
    }
    // v2.4.6: 三级页 — 知识库管理
    composable<KnowledgeBaseManageRoute> {
        KnowledgeScreen(
            onBack = { navController.popBackStackSafe() },
            manageOnly = true,
            onOpenCoverManager = { target ->
                navController.navigateSingleTop(
                    KnowledgeCoverPickerRoute(target.documentId, target.libraryId, target.previousFileName, target.generation),
                )
            },
            onOpenStudyTopics = { navController.navigateSingleTop(KnowledgeStudyRoute(it)) },
        )
    }
    // v1.25: 设置二级页 — 视觉辅助
    composable<SettingsVisionRoute> {
        VisionSettingsPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // v1.61: 设置二级页 — 数据导入
    composable<SettingsDataImportRoute> {
        SettingsDataImportPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    composable<SettingsTutorialRoute> {
        SettingsTutorialPage(
            onBack = { navController.popBackStackSafe() },
            onOpenTopic = { navController.navigateSingleTop(SettingsTutorialTopicRoute(it.name)) },
        )
    }
    composable<SettingsTutorialTopicRoute> { entry ->
        val onBack: () -> Unit = { navController.popBackStackSafe() }
        val topic = TutorialTopic.fromRoute(entry.toRoute<SettingsTutorialTopicRoute>().topicId)
        if (topic == null) {
            SettingsTutorialPage(
                onBack = onBack,
                onOpenTopic = { navController.navigateSingleTop(SettingsTutorialTopicRoute(it.name)) },
            )
            return@composable
        }
        SettingsTutorialTopicPage(
            topic = topic,
            onBack = onBack,
            onOpen = { destination ->
                when (destination) {
                    TutorialDestination.DEMO -> {
                        val sample = navController.context.getString(R.string.onboarding_first_run_hello)
                        sharedViewModel.createChatDraft(sample) {
                            if (navController.currentBackStackEntry == entry) {
                                navController.navigateSingleTop(ChatDetailRoute)
                            }
                        }
                    }
                    TutorialDestination.MODELS -> navController.navigateSingleTop(SettingsModelRoute)
                    TutorialDestination.ROUTING -> navController.navigateSingleTop(SettingsTaskRoutingRoute)
                    TutorialDestination.SEARCH -> navController.navigateSingleTop(SettingsWebSearchRoute)
                    TutorialDestination.MEMORY -> navController.navigateSingleTop(MemoryRoute)
                    TutorialDestination.SPEECH -> navController.navigateSingleTop(SettingsAsrRoute)
                    TutorialDestination.KNOWLEDGE -> navController.navigateSingleTop(KnowledgeRoute)
                    TutorialDestination.MEDIA -> navController.navigateSingleTop(MediaStudioRoute)
                    TutorialDestination.BACKUP -> navController.navigateSingleTop(SettingsDataRoute)
                    TutorialDestination.IMPORT -> navController.navigateSingleTop(SettingsDataImportRoute)
                    TutorialDestination.CHANNELS -> navController.navigateSingleTop(ChannelSettingsRoute)
                    TutorialDestination.CONNECTORS -> navController.navigateSingleTop(ConnectorSettingsRoute)
                    TutorialDestination.PLUGINS -> navController.navigateSingleTop(PluginManageRoute)
                    TutorialDestination.BROWSER -> navController.navigateSingleTop(SettingsBrowserRoute)
                    TutorialDestination.ASSISTANTS -> navController.navigateSingleTop(AssistantsRoute)
                    TutorialDestination.DEVICE_CONTEXT -> navController.navigateSingleTop(DeviceContextRoute)
                    TutorialDestination.BRIEFING -> navController.navigateSingleTop(DailyBriefingRoute)
                    TutorialDestination.INBOX -> navController.navigateSingleTop(UserInboxRoute)
                    TutorialDestination.SCHEDULES -> navController.navigateSingleTop(ScheduledTasksRoute)
                }
            },
        )
    }
    // v0.32: 设置二级页 — 安全与分享
    composable<SettingsSecurityRoute> {
        SecuritySettingsPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // 设置二级页 — 网络代理
    composable<SettingsProxyRoute> { entry ->
        SettingsSearchLanding(entry) {
            ProxySettingsPage(
                onBack = { navController.popBackStackSafe() },
            )
        }
    }
    // v1.25: 设置二级页 — 多 Agent 协作
    composable<SettingsMultiAgentRoute> { entry ->
        MultiAgentSettingsPage(
            onBack = { navController.popBackStackSafe() },
            initialTeamId = entry.toRoute<SettingsMultiAgentRoute>().teamId,
            onOpenAgentDm = { navController.navigateSingleTop(AgentDmRoute) },
        )
    }

    // v1.27: 设置二级页 — Agent 配置(助手选择/协作/主动消息)
    composable<SettingsProactiveRoute> { entry ->
        SettingsSearchLanding(entry) {
            ProactiveMessageSettingsPage(
                onBack = { navController.popBackStackSafe() },
                onOpenDirectives = { id ->
                    if (id == null) navController.navigateSingleTop(SettingsAgentDirectivesRoute)
                    else navController.navigateSingleTop(SettingsReminderDirectivesRoute(id))
                },
                onOpenKeepAlive = { navController.navigateSingleTop(KeepAliveSettingsRoute) },
                onOpenUserInbox = { navController.navigateSingleTop(UserInboxRoute) },
            )
        }
    }
    composable<SettingsAgentRoute> { entry ->
        SettingsSearchLanding(entry) {
            AgentSettingsPage(
                onBack = { navController.popBackStackSafe() },
                onOpenMultiAgentSettings = { navController.navigateSingleTop(SettingsMultiAgentRoute()) },
                onOpenAgentDm = { navController.navigateSingleTop(AgentDmRoute) },
                onOpenPreferences = { navController.navigateSingleTop(SettingsPreferenceRoute) },
                onOpenDirectives = { navController.navigateSingleTop(SettingsAgentDirectivesRoute) },
                onOpenProactive = { navController.navigateSingleTop(SettingsProactiveRoute) },
                onOpenKeepAlive = { navController.navigateSingleTop(KeepAliveSettingsRoute) },
                onOpenMiniPhone = if (io.zer0.muse.feature.FeatureFlags.MINI_PHONE_ENTRY) {
                    { navController.navigateSingleTop(MiniPhoneRoute) }
                } else {
                    null
                },
            )
        }
    }
    // v2.6.7 fix (AUDIT F9): 用户偏好管理页。
    composable<SettingsPreferenceRoute> {
        UserPreferencePage(onBack = { navController.popBackStackSafe() })
    }
    // v1.25: 开源许可页 — 修复 LICENSES 路由断链
    composable<LicensesRoute> {
        LicensesScreen(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // 调试日志页 — 从设置 → 关于 → 调试日志 进入,展示最近 Logger 调用
    composable<DebugRoute> {
        DebugScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenDiagnostics = { navController.navigateSingleTop(SettingsDiagnosticsRoute) },
            onOpenProxy = { navController.navigateSingleTop(SettingsProxyRoute) },
        )
    }
    // v2.x 终端一期 — 从设置 → 工具 → 终端 进入,应用沙盒内的交互式 shell
    composable<TerminalRoute> {
        TerminalScreen(
            onBack = { navController.popBackStackSafe() },
            chatTarget = sharedViewModel::captureTerminalChatTarget,
            onSendToAi = sharedViewModel::sendTerminalReceipt,
        )
    }
    // 组件画廊 — 从设置 → 关于 → 组件画廊 进入,组件库全部组件的形态验收(正式版保留)
    composable<ComponentGalleryRoute> {
        ComponentGalleryScreen(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // P2-4: 审计日志页 — 从设置 → 数据与隐私 → 审计日志 进入
    composable<AuditLogRoute> {
        AuditLogPage(
            onBack = { navController.popBackStackSafe() },
            onOpenProxy = { navController.navigateSingleTop(SettingsProxyRoute) },
        )
    }
    // P2-7: 工作区页 — 从设置 → 数据与隐私 → 工作区 进入
    composable<WorkspaceRoute> { entry ->
        val route = entry.toRoute<WorkspaceRoute>()
        WorkspaceScreen(
            initialPath = route.initialPath,
            onBack = { navController.popBackStackSafe() },
            onOpenArtifacts = { navController.navigateSingleTop(ArtifactCenterRoute) },
            onOpenSource = navController.rememberOpenConversationSource(entry, sharedViewModel),
            onOpenKnowledge = { navController.navigateSingleTop(KnowledgeRoute) },
            onOpenWorkspaceDraft = openDraft@{ draft, authorize ->
                val generation = ProcessWriteGate.generation
                fun routeIsCurrent() = navController.currentBackStackEntry === entry &&
                    !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
                if (!routeIsCurrent()) return@openDraft false
                var ready = false
                val job = sharedViewModel.createWorkspaceFileDraft(
                    draft,
                    authorize = { sessionId -> routeIsCurrent() && authorize(sessionId) && routeIsCurrent() },
                    onReady = { ready = true },
                )
                try {
                    job.join()
                } finally {
                    if (job.isActive) job.cancel()
                }
                if (ready && routeIsCurrent()) {
                    navController.navigateSingleTop(ChatDetailRoute)
                    true
                } else {
                    false
                }
            },
        )
    }
    // 产物库 — 从工作区顶栏 / 工具页 / 智能体工作台进入
    composable<ArtifactCenterRoute> { entry ->
        val openSource = navController.rememberOpenConversationSource(entry, sharedViewModel)
        io.zer0.muse.ui.artifact.ArtifactCenterScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenSession = { sessionId -> openSource(sessionId, null) },
            onOpenArtifactSource = openSource,
            onUseArtifactDraft = navController.rememberOpenArtifactDraft(entry, sharedViewModel),
            onUseChecklistDraft = checklist@{ markdown ->
                if (navController.currentBackStackEntry !== entry) return@checklist false
                var draftReady = false
                sharedViewModel.createChatDraft(markdown) { draftReady = true }.join()
                val showDraft = draftReady && navController.currentBackStackEntry === entry
                if (showDraft) navController.navigateSingleTop(ChatDetailRoute)
                showDraft
            },
            onOpenMediaStudio = { navController.navigateSingleTop(MediaStudioRoute) },
        )
    }
    // v2.0.1: 连接中心 — 从设置首页进入（连接总览）
    composable<ConnectionCenterRoute> {
        io.zer0.muse.ui.settings.ConnectionCenterScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenChannels = { navController.navigateSingleTop(ChannelSettingsRoute) },
            onOpenMcp = { navController.navigateSingleTop(SettingsMcpRoute) },
            onOpenMcpDetails = { id -> navController.navigateSingleTop(McpServerSettingsRoute(id)) },
            onOpenPlugins = { navController.navigateSingleTop(PluginManageRoute) },
            onOpenSkills = { navController.navigateSingleTop(SkillsRoute) },
            onOpenToolPermissions = { navController.navigateSingleTop(ToolsSettingsRoute) },
        )
    }
    // 渠道和 A2A 的连接配置。
    composable<SettingsWebAccessRoute> {
        WebAccessPage(onBack = { navController.popBackStackSafe() })
    }
    // 它该做与不该做的事（用户约定）— 设置 → 自动化 分组
    composable<SettingsReminderDirectivesRoute> { entry ->
        AgentDirectivesPage(
            onBack = { navController.popBackStackSafe() },
            initialAssistantId = entry.toRoute<SettingsReminderDirectivesRoute>().assistantId,
            onOpenVoiceSettings = { navController.navigateSingleTop(SettingsMediaRoute) },
        )
    }
    composable<SettingsAgentDirectivesRoute> {
        AgentDirectivesPage(
            onBack = { navController.popBackStackSafe() },
            // 音色沿用「设置 → 多媒体」那一处配置，这里只是跳过去，不另存一份
            onOpenVoiceSettings = { navController.navigateSingleTop(SettingsMediaRoute) },
        )
    }
    // 内置浏览器设置 — 地址栏搜索引擎 / Cookies 行为
    composable<SettingsBrowserRoute> { entry ->
        SettingsSearchLanding(entry) {
            BrowserSettingsPage(onBack = { navController.popBackStackSafe() })
        }
    }
    // 统一插件管理页（外部插件 + Provider 插件合并），旧入口已收敛到 PluginManageRoute
    composable<PluginManageRoute> { entry ->
        SettingsSearchLanding(entry) {
            PluginManagePage(
                onBack = { navController.popBackStackSafe() },
                onOpenSkills = { navController.navigateSingleTop(SkillsRoute) },
                onOpenMcp = { navController.navigateSingleTop(McpMarketRoute) },
                onOpenRuntime = { navController.navigateSingleTop(SettingsRuntimeRoute) },
            )
        }
    }
    composable<InstalledPluginRoute> { entry ->
        SettingsSearchLanding(entry) {
            PluginManagePage(
                onBack = { navController.popBackStackSafe() },
                onOpenSkills = { navController.navigateSingleTop(SkillsRoute) },
                onOpenMcp = { navController.navigateSingleTop(McpMarketRoute) },
                onOpenRuntime = { navController.navigateSingleTop(SettingsRuntimeRoute) },
                initialFocus = entry.toRoute<InstalledPluginRoute>(),
            )
        }
    }
    // v1.0.20: 工具批准管理页 — 从设置 → 聊天 → 工具调用批准 进入
    // 按风险等级分组展示所有工具,每个工具可设置三档策略(ALWAYS_ALLOW / ASK_EVERY_TIME / ALWAYS_DENY)
    composable<ToolsSettingsRoute> {
        ToolsSettingsPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // v1.0.80: UI 自动化权限设置(三层梯度)
    composable<SettingsAutomationRoute> {
        val settings: SettingsRepository = koinInject()
        val registry: io.zer0.muse.tools.ToolRegistry = koinInject()
        io.zer0.muse.automation.ui.AutomationSettingsRouteContent(
            registry = registry,
            settings = settings,
            onBack = { navController.popBackStackSafe() },
            // v1.xxx: F-24 一键跳到定时任务页编排自动化动作(同 NavHost,直接 navigate 跨图可达)
            onOpenScheduledTasks = { navController.navigateSingleTop(ScheduledTasksRoute) },
            // v2.x: 权限配置向导 — 三通道权限配置已收敛到向导页
            onOpenPermissionWizard = { navController.navigateSingleTop(SettingsPermissionWizardRoute) },
        )
    }
}
