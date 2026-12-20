package io.zer0.muse.ui.screen

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.PageDisplaySettings
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.agentbot.AgentProfileDestination
import io.zer0.muse.ui.agentbot.AgentForegroundModelPicker
import io.zer0.muse.ui.agentbot.AgentWorkbenchTab
import io.zer0.muse.ui.agentbot.LocalAgentHomeNavigation
import io.zer0.muse.ui.chat.ChatListScreen
import io.zer0.muse.ui.chat.ChatMoreMenuButton
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.chat.ChatScreen
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.CommandPalette
import io.zer0.muse.ui.chat.ConversationModelPicker
import io.zer0.muse.ui.chat.WorkspaceQuickPickDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.horizontalGestureExclusion
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.DesktopShortcuts
import io.zer0.muse.ui.common.media.WindowWidthClass
import io.zer0.muse.ui.common.media.rememberDesktopShortcutsEnabled
import io.zer0.muse.ui.common.media.rememberWindowWidthClass
import io.zer0.muse.ui.common.navigation.MuseTopBarIconButton
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.groupchat.GroupChatListScreen
import io.zer0.muse.ui.theme.LocalLayerBackdrop
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.recordGlassBackdrop
import io.zer0.muse.ui.theme.rememberGlassBackdrop
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.update.AppUpdateManager
import io.zer0.muse.update.AppUpdateSelector
import io.zer0.muse.update.UpdateChecker
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.ui.update.HomeAppUpdateCard
import io.zer0.muse.ui.update.InAppUpdateSheetDialog
import io.zer0.muse.ui.update.rememberInstallPermissionGuide
import io.zer0.muse.util.ShareIntentHelper
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

// M-CS7: tabs 列表提为文件级 val,避免每次 recomposition 重新创建(原在 Composable 内 listOf)
// 存资源 id(Int) 与页面序号,UI 层统一用 stringResource 解析。
internal val HomeTabs = listOf(R.string.home_drawer_navigation_title, R.string.home_classic_tab_bot, R.string.home_tab_group_chat)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    onOpenSettings: () -> Unit,
    onOpenAssistants: () -> Unit = {},
    onOpenScheduledTasks: () -> Unit = {},
    onOpenQuickNotes: () -> Unit = {},
    /** 文件夹独立详情页：点文件夹进该页（由 HomeRoute 接导航）。 */
    onOpenFolder: (String) -> Unit = {},
    /** v1.0.27: 打开快速翻译页。 */
    onOpenQuickTranslate: () -> Unit = {},
    /** v1.0.27: 打开知识库页。 */
    onOpenKnowledgeBase: () -> Unit = {},
    onOpenMemory: () -> Unit = {},
    onOpenMediaStudio: () -> Unit = {},
    /** v0.27: 点击任务项 / 新建任务时 push 到独立聊天详情页。 */
    onOpenChat: () -> Unit = {},
    /** v0.45: 打开独立全局搜索页。 */
    onOpenSearch: (String) -> Unit = {},
    onOpenBriefing: () -> Unit = {},
    /**
     * 打开工作区到指定相对目录（顶栏「更多 → 工作区」用）。
     *
     * 为什么首页也要这一项：Agent 标签页模式下 `ChatScreen` 自带顶栏是隐藏的
     * （`isAgentMode` / `ChatSurface.AGENT`），三点菜单由本文件提供 ——
     * 只做在聊天页里，这个模式就完全点不到。
     */
    onOpenWorkspace: (String?) -> Unit = {},
    onOpenArtifactCenter: (() -> Unit)? = null,
    /** v1.30: 群聊 Tab 中点击群聊卡片 → 跳转群聊详情页(参数为 chatId)。 */
    onOpenGroupChat: (String) -> Unit = {},
    onOpenCollaboration: ((teamId: String?) -> Unit)? = null,
    onOpenAgentInbox: (() -> Unit)? = null,
    /** v2.0: 打开最近删除页。 */
    onOpenRecentlyDeleted: () -> Unit = {},
    /** v0.45: 打开归档聊天列表页。 */
    onOpenArchivedChats: () -> Unit = {},
    /** 2026-11-20: 打开已归档群聊列表页（群聊归档后此前没有任何恢复入口）。 */
    onOpenArchivedGroupChats: () -> Unit = {},
    /** v1.0.72: 打开小手机 + AI 朋友圈沉浸页。 */
    onOpenMiniPhone: () -> Unit = {},
    /** HTML/SVG 代码块全屏预览回调(由 Tab 1 ChatScreen 触发)。 */
    onHtmlPreview: (String) -> Unit = {},
    /** 加号菜单 → 技能入口。 */
    onOpenSkills: () -> Unit = {},
    /** B0-07: 打开提示词模板管理页。 */
    onOpenPromptTemplateManager: () -> Unit = {},
    /**
     * 打开供应商设置页。
     *
     * 首页与 Agent Tab 的 ChatScreen 都靠这个回调提供"去配置模型"的出口；
     * 此前 ChatScreen 的该参数默认是空 lambda 且这两处都没传，
     * 于是「未配置模型」横幅上唯一的自救按钮点了没有任何反应。
     */
    onOpenProviderSettings: () -> Unit = {},
    onOpenMcpSettings: ((String?) -> Unit)? = null,
    onOpenAgentHandoff: ((String) -> Unit)? = null,
    /** 打开离线资源 / 运行环境设置页。 */
    onOpenRuntimeInstall: () -> Unit = {},
    onOpenAgentProfileDestination: (AgentProfileDestination, String) -> Unit = { _, _ -> },
    // v1.131: ChatViewModel 在 AppKoinModule 中以 `single { }` 注册(见 v1.92 注释),
    // 全应用共享同一实例,故用 koinInject() 直接取单例即可。
    // koinViewModel() 对 single 注册也会返回同一实例,但语义上 koinInject 更准确。
    viewModel: ChatViewModel = koinInject(),
    onOpenDrawerDestination: ((DrawerDestination) -> Unit)? = null,
    openRecentSessions: Boolean = false,
    onOpenAssistantChannels: ((String, Long) -> Unit)? = null,
) {
    val settings: SettingsRepository = koinInject()
    val launchPreferences by settings.appearance.homeLaunchPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    // Starting in a provisional layout would briefly mount its content and could change Agent mode.
    val preferences = launchPreferences ?: return
    val requests = homeLaunchRequests()
    var mounted by rememberSaveable { mutableStateOf(false) }
    if (!mounted) {
        if (requests?.head != null || LocalLifecycleOwner.current.lifecycle.currentStateAsState().value != Lifecycle.State.RESUMED) return
        SideEffect { mounted = true }
    }
    io.zer0.muse.ui.common.HomeBriefingCatchUp(settings)
    if (preferences.layout == HomeLayoutMode.DRAWER) {
        val launch = rememberDrawerHomeLaunch(preferences, viewModel, settings, openRecentSessions, requests)
        if (!launch.ready) return
        DrawerHomeScreen(
            launch = launch,
            preferences = preferences,
            openRecentSessions = openRecentSessions,
            onOpenDrawerDestination = onOpenDrawerDestination,
            onOpenSettings = onOpenSettings,
            onOpenAssistants = onOpenAssistants,
            onOpenScheduledTasks = onOpenScheduledTasks,
            onOpenQuickNotes = onOpenQuickNotes,
            onOpenFolder = onOpenFolder,
            onOpenQuickTranslate = onOpenQuickTranslate,
            onOpenKnowledgeBase = onOpenKnowledgeBase,
            onOpenMemory = onOpenMemory,
            onOpenMediaStudio = onOpenMediaStudio,
            onOpenSearch = onOpenSearch,
            onOpenBriefing = onOpenBriefing,
            onOpenWorkspace = onOpenWorkspace,
            onOpenArtifactCenter = onOpenArtifactCenter,
            onOpenGroupChat = onOpenGroupChat,
            onOpenCollaboration = onOpenCollaboration,
            onOpenAgentInbox = onOpenAgentInbox,
            onOpenArchivedChats = onOpenArchivedChats,
            onOpenRecentlyDeleted = onOpenRecentlyDeleted,
            onOpenArchivedGroupChats = onOpenArchivedGroupChats,
            onOpenMiniPhone = onOpenMiniPhone,
            onHtmlPreview = onHtmlPreview,
            onOpenSkills = onOpenSkills,
            onOpenPromptTemplateManager = onOpenPromptTemplateManager,
            onOpenProviderSettings = onOpenProviderSettings,
            onOpenMcpSettings = onOpenMcpSettings,
            onOpenAgentHandoff = onOpenAgentHandoff,
            onOpenRuntimeInstall = onOpenRuntimeInstall,
            onOpenAgentProfileDestination = onOpenAgentProfileDestination,
            onOpenAssistantChannels = onOpenAssistantChannels,
            viewModel = viewModel,
            settings = settings,
        )
    } else {
        ClassicHomeScreen(
            onOpenSettings = onOpenSettings,
            onOpenAssistants = onOpenAssistants,
            onOpenScheduledTasks = onOpenScheduledTasks,
            onOpenQuickNotes = onOpenQuickNotes,
            onOpenFolder = onOpenFolder,
            onOpenQuickTranslate = onOpenQuickTranslate,
            onOpenKnowledgeBase = onOpenKnowledgeBase,
            onOpenMemory = onOpenMemory,
            onOpenDrawerDestination = onOpenDrawerDestination,
            onOpenMediaStudio = onOpenMediaStudio,
            onOpenChat = onOpenChat,
            onOpenSearch = onOpenSearch,
            onOpenBriefing = onOpenBriefing,
            onOpenWorkspace = onOpenWorkspace,
            onOpenArtifactCenter = onOpenArtifactCenter,
            onOpenGroupChat = onOpenGroupChat,
            onOpenCollaboration = onOpenCollaboration,
            onOpenAgentInbox = onOpenAgentInbox,
            onOpenRecentlyDeleted = onOpenRecentlyDeleted,
            onOpenArchivedChats = onOpenArchivedChats,
            onOpenArchivedGroupChats = onOpenArchivedGroupChats,
            onOpenMiniPhone = onOpenMiniPhone,
            onHtmlPreview = onHtmlPreview,
            onOpenSkills = onOpenSkills,
            onOpenPromptTemplateManager = onOpenPromptTemplateManager,
            onOpenProviderSettings = onOpenProviderSettings,
            onOpenMcpSettings = onOpenMcpSettings,
            onOpenAgentHandoff = onOpenAgentHandoff,
            onOpenRuntimeInstall = onOpenRuntimeInstall,
            onOpenAgentProfileDestination = onOpenAgentProfileDestination,
            onOpenAssistantChannels = onOpenAssistantChannels,
            viewModel = viewModel,
            settings = settings,
            defaultPage = if (openRecentSessions) 0 else preferences.defaultPage,
            museClassic = preferences.layout == HomeLayoutMode.MUSE_CLASSIC,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ClassicHomeScreen(
    onOpenSettings: () -> Unit,
    onOpenAssistants: () -> Unit = {},
    onOpenScheduledTasks: () -> Unit = {},
    onOpenQuickNotes: () -> Unit = {},
    onOpenFolder: (String) -> Unit = {},
    onOpenQuickTranslate: () -> Unit = {},
    onOpenKnowledgeBase: () -> Unit = {},
    onOpenMemory: () -> Unit,
    onOpenDrawerDestination: ((DrawerDestination) -> Unit)?,
    onOpenMediaStudio: () -> Unit,
    onOpenChat: () -> Unit = {},
    onOpenSearch: (String) -> Unit = {},
    onOpenBriefing: () -> Unit = {},
    onOpenWorkspace: (String?) -> Unit = {},
    onOpenArtifactCenter: (() -> Unit)? = null,
    onOpenGroupChat: (String) -> Unit = {},
    onOpenCollaboration: ((teamId: String?) -> Unit)? = null,
    onOpenAgentInbox: (() -> Unit)? = null,
    onOpenRecentlyDeleted: () -> Unit = {},
    onOpenArchivedChats: () -> Unit = {},
    onOpenArchivedGroupChats: () -> Unit = {},
    onOpenMiniPhone: () -> Unit = {},
    onHtmlPreview: (String) -> Unit = {},
    onOpenSkills: () -> Unit = {},
    onOpenPromptTemplateManager: () -> Unit = {},
    onOpenProviderSettings: () -> Unit = {},
    onOpenMcpSettings: ((String?) -> Unit)? = null,
    onOpenAgentHandoff: ((String) -> Unit)? = null,
    onOpenRuntimeInstall: () -> Unit = {},
    onOpenAgentProfileDestination: (AgentProfileDestination, String) -> Unit = { _, _ -> },
    onOpenAssistantChannels: ((String, Long) -> Unit)? = null,
    viewModel: ChatViewModel,
    settings: SettingsRepository,
    defaultPage: Int,
    museClassic: Boolean,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val homeAssistantEntries = io.zer0.muse.ui.common.rememberHomeAssistantEntries(
        state.assistants,
        if (museClassic) HomeLayoutMode.MUSE_CLASSIC else HomeLayoutMode.CLASSIC,
    )
    val briefings by settings.dailyBriefingsForHomeFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val latestBriefingDate = briefings.firstOrNull()?.date
    val showBriefingMarkers by settings.appearance.pageDisplay.briefingUnreadMarkers
        .collectAsStateWithLifecycle(initialValue = PageDisplaySettings.DEFAULT_VISIBLE)
    val briefingUnread = showBriefingMarkers && briefings.any { !it.read }
    // P2-13: 桌面端快捷键总开关(Expanded 窗口 + 物理键盘)
    val desktopShortcutsEnabled = rememberDesktopShortcutsEnabled()
    // v1.133: 订阅缓存的 ReleaseInfo,有值则渲染 Banner
    val releaseJson by settings.latestReleaseInfoFlow.collectAsStateWithLifecycle(initialValue = null)
    val appUpdateManager: AppUpdateManager = koinInject()
    val appUpdateState by appUpdateManager.state.collectAsStateWithLifecycle()
    val openUpdateRequest by appUpdateManager.openDialogRequest.collectAsStateWithLifecycle()
    val installPermissionGuide = rememberInstallPermissionGuide(appUpdateManager)
    var activeUpdateDialogRelease by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }
    LaunchedEffect(openUpdateRequest) {
        val req = openUpdateRequest ?: return@LaunchedEffect
        activeUpdateDialogRelease = req
        appUpdateManager.consumeOpenDialogRequest()
    }
    val pagerState = rememberPagerState(
        initialPage = viewModel.pendingHomeTab.value?.coerceIn(HomeTabs.indices) ?: defaultPage,
        pageCount = { HomeTabs.size },
    )
    // 01①: 更多菜单触发任务列表的编辑/新建文件夹，ChatListScreen 消费后回执清零。
    var pendingListAction by remember { mutableStateOf<String?>(null) }
    var editingTaskList by remember { mutableStateOf(false) }
    var showTools by rememberSaveable { mutableStateOf(false) }
    var createGroupRequested by rememberSaveable { mutableStateOf(false) }
    var composeAgentRequested by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // v1.41: Agent Tab 模型切换面板展开状态
    var showModelSheet by remember { mutableStateOf(false) }
    // v1.133: 用户主动关闭 Banner 后,本次会话不再展示(下次冷启动恢复)
    var bannerDismissed by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var taskSelection by remember { mutableStateOf<Job?>(null) }
    fun selectTask(id: String, onOpened: () -> Unit = {}) {
        taskSelection?.cancel()
        taskSelection = scope.launch {
            if (viewModel.openTaskConversation(id)) {
                onOpened()
            } else {
                io.zer0.muse.ui.common.feedback.MuseToast.show(localizedResources.getString(R.string.chat_open_session_failed))
            }
        }
    }
    val reducedMotion = MuseMotion.isReducedMotion()
    val homePageTween = MuseMotion.tween<Float>(MuseAnimation.NORMAL_MS)
    var homePageSelection by remember { mutableStateOf<Job?>(null) }
    // C1: 全局命令面板可见性(搜索按钮 / Ctrl+K 唤起)
    var showCommandPalette by rememberSaveable { mutableStateOf(false) }
    val historyAssistantId = state.currentAssistant?.id ?: "default"
    var showAgentChatHistory by remember(historyAssistantId, pagerState.currentPage) { mutableStateOf(false) }
    var showWorkspacePick by rememberSaveable { mutableStateOf(false) }
    // C4: 宽屏自适应双栏 — Expanded(≥840dp) 时任务 tab 会话列表+消息同屏,
    // 窄屏保持原单栏 + push 详情页交互
    val widthClass = rememberWindowWidthClass()
    val isWideTasks = widthClass == WindowWidthClass.Expanded
    var agentProfileOpen by rememberSaveable { mutableStateOf(false) }
    val pendingHomeTab by viewModel.pendingHomeTab.collectAsStateWithLifecycle()
    val pendingAgentTask by viewModel.pendingAgentTask.collectAsStateWithLifecycle()
    LaunchedEffect(pendingHomeTab) {
        val target = pendingHomeTab ?: return@LaunchedEffect
        showTools = false
        showModelSheet = false
        showCommandPalette = false
        agentProfileOpen = false
        homePageSelection?.cancel()
        pagerState.scrollToPage(target.coerceIn(HomeTabs.indices))
        viewModel.consumePendingHomeTab()
    }

    // v1.28: 进入/离开 Agent Tab 时切换 Agent 模式(独立会话,不依赖任务)
    // v1.104: 用 settledPage 替代 currentPage,只在 ViewPager 完全停稳后触发,
    // 避免从 page 0→2 滑过 page 1 中间态时误触发 setAgentMode(会重载消息、停 TTS/ASR)
    LaunchedEffect(pagerState.settledPage) {
        if (pagerState.settledPage != 0) {
            taskSelection?.cancel()
        }
        if (pagerState.settledPage != 1) composeAgentRequested = false
        if (viewModel.pendingHomeTab.value == null) {
            viewModel.setAgentMode(pagerState.settledPage == 1)
        }
    }

    // v1.0.16: 新建任务/新会话统一入口 — 被 tab 下方卡片和右下角悬浮胶囊复用
    // C4: 宽屏双栏时只创建会话(右栏 ChatScreen 跟随 currentSessionId 就地显示),不 push 详情页
    val onCreateNewTask: () -> Unit = {
        if (isWideTasks) {
            viewModel.createNewSession()
        } else {
            viewModel.createNewSession(onReady = onOpenChat)
        }
    }

    val density = androidx.compose.ui.platform.LocalDensity.current
    var homeTopBarHeightPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val homeTopBarHeightDp = with(density) { homeTopBarHeightPx.toDp() }
    var standardTopBarHeightPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val standardTopBarHeightDp = with(density) {
        (standardTopBarHeightPx.takeIf { it > 0 } ?: homeTopBarHeightPx).toDp()
    }
    val glassConfig = LocalLiquidGlass.current
    val botViewModel: AgentBotViewModel? = if (io.zer0.muse.feature.FeatureFlags.AGENT_BOT) {
        koinInject()
    } else {
        null
    }
    val agentOwnsHomeBackdrop = pagerState.currentPage == 1 && botViewModel != null
    val conversationOwnsBackdrop = (pagerState.currentPage == 0 && isWideTasks) ||
        (pagerState.currentPage == 1 && botViewModel == null)
    // Changing the recording host needs a fresh layer so the previous host cannot clear the new capture.
    val homeChromeBackdrop = key(agentOwnsHomeBackdrop) {
        if (conversationOwnsBackdrop) null else rememberGlassBackdrop(glassConfig)
    }
    val homeLayerBackdrop = homeChromeBackdrop.takeUnless { agentOwnsHomeBackdrop }
    var requestedWorkbenchTab by rememberSaveable { mutableStateOf<AgentWorkbenchTab?>(null) }
    val openSearch = { onOpenSearch("") }
    val commands = ChatMoreRow.Action("commands", MuseIcons.terminal, stringResource(R.string.command_palette_commands)) {
        showCommandPalette = true
    }
    val provider = ChatMoreRow.Action(
        "provider",
        MuseIcons.sliders,
        stringResource(R.string.agent_screen_provider_settings),
        onClick = onOpenProviderSettings,
    )
    val resources = ChatMoreRow.Action("resources", MuseIcons.stack, stringResource(R.string.home_drawer_hub_title)) {
        showTools = true
    }
    val knowledge = ChatMoreRow.Action(
        "knowledge",
        MuseIcons.bookOpen,
        stringResource(R.string.home_drawer_hub_knowledge),
        onClick = onOpenKnowledgeBase,
    )
    val recentlyDeleted = ChatMoreRow.Action(
        "recently_deleted",
        MuseIcons.trash,
        stringResource(R.string.recently_deleted_title),
        onClick = onOpenRecentlyDeleted,
    )
    val conversationRows = listOf(
        ChatMoreRow.Action("edit_list", MuseIcons.edit, stringResource(R.string.common_edit)) {
            pendingListAction = "edit"
        },
        ChatMoreRow.Action("new_folder", MuseIcons.folderPlus, stringResource(R.string.chat_list_new_folder)) {
            pendingListAction = "create_folder"
        },
        ChatMoreRow.Action(
            "archived",
            MuseIcons.archive,
            stringResource(R.string.chat_list_archived_entry, state.archivedSessions.size),
            onClick = onOpenArchivedChats,
        ),
        recentlyDeleted,
    )
    val groupRows = listOf(
        ChatMoreRow.Action(
            "archived_group_chats",
            MuseIcons.archive,
            stringResource(R.string.groupchat_archived_title),
            onClick = onOpenArchivedGroupChats,
        ),
    )
    val homeTools = buildList {
        add(resources)
        add(knowledge)
        favoritesDrawerTool(onOpenDrawerDestination)?.let { favorites ->
            add(ChatMoreRow.Action("favorites", favorites.icon, stringResource(favorites.title), onClick = favorites.onClick))
        }
        add(
            ChatMoreRow.Action(
                "scheduled_tasks",
                MuseIcons.calendarTime,
                stringResource(if (museClassic) R.string.chat_list_scheduled_tasks else R.string.home_drawer_hub_schedules),
                onClick = onOpenScheduledTasks,
            ),
        )
        if (museClassic) {
            add(ChatMoreRow.Action("workspace", MuseIcons.folderOpen, stringResource(R.string.workspace_title)) {
                showWorkspacePick = true
            })
            if (io.zer0.muse.feature.FeatureFlags.MINI_PHONE_ENTRY) {
                add(
                    ChatMoreRow.Action(
                        "miniphone",
                        MuseIcons.deviceMobile,
                        stringResource(R.string.home_miniphone_cd),
                        onClick = onOpenMiniPhone,
                    ),
                )
            }
        }
        add(provider)
        add(commands)
    }
    val modelAction = ChatQuickAction("model", MuseIcons.memoryChip, stringResource(R.string.model_switch_title)) {
        showModelSheet = true
    }
    val agentActions = buildList {
        add(modelAction)
        if (botViewModel != null) {
            add(
                ChatQuickAction("switch_assistant", MuseIcons.robot, stringResource(R.string.agent_hub_switch_bot)) {
                    requestedWorkbenchTab = AgentWorkbenchTab.SQUAD
                },
            )
        }
    }
    val agentRows = buildList {
        if (botViewModel != null) {
            if (state.isAgentMode && !state.isSwitchingSession) {
                add(
                    ChatMoreRow.Action("agent_history", MuseIcons.history, stringResource(R.string.agent_chat_history_title)) {
                        showAgentChatHistory = true
                    },
                )
            }
            add(
                ChatMoreRow.Action("teach", MuseIcons.handFinger, stringResource(R.string.agent_hub_quick_teach)) {
                    botViewModel.startTeachRecording()
                    requestedWorkbenchTab = AgentWorkbenchTab.ROUTINES
                },
            )
        }
    }
    var museQuickActionsExpanded by rememberSaveable { mutableStateOf(true) }
    val agentHeaderHost = remember { io.zer0.muse.ui.agentbot.AgentHeaderHost() }
    val settingsIcon = ImageVector.vectorResource(R.drawable.ic_shortcut_settings)
    val onSelectHomePage: (Int) -> Unit = { page ->
        homePageSelection?.cancel()
        homePageSelection = scope.launch {
            if (reducedMotion) {
                pagerState.scrollToPage(page)
            } else {
                pagerState.animateScrollToPage(page, animationSpec = homePageTween)
            }
        }
    }
    var openingAssistant by remember { mutableStateOf<Job?>(null) }
    val openHomeAssistant: (String) -> Unit = { id ->
        if (botViewModel != null) {
            openingAssistant?.cancel()
            openingAssistant = scope.launch {
                if (viewModel.openDrawerAssistant(id)) {
                    onSelectHomePage(1)
                } else {
                    MuseToast.show(localizedResources.getString(R.string.chat_open_session_failed))
                }
            }
        } else {
            viewModel.createNewSession(onReady = onOpenChat.takeUnless { isWideTasks }, assistantIdOverride = id)
        }
    }
    val classicTabs: @Composable () -> Unit = {
        MuseClassicHomeTabs(
            page = pagerState.currentPage,
            onSelect = onSelectHomePage,
            pageOffset = pagerState.currentPageOffsetFraction,
            dragging = pagerState.isScrollInProgress && homePageSelection?.isActive != true && !reducedMotion,
            glassConfig = glassConfig,
        )
    }
    val museNavigation: @Composable (@Composable () -> Unit) -> Unit = { menu ->
        val workbenchAvailable = pagerState.currentPage == 1 && botViewModel != null
        MuseClassicHomeNavigation(
            leading = {
                MuseTopBarIconButton(
                    icon = MuseIcons.user,
                    contentDescription = stringResource(R.string.home_settings_cd),
                    onClick = onOpenSettings,
                    glassActive = glassConfig.enabled,
                    glassConfig = glassConfig,
                )
            },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (workbenchAvailable) {
                        MuseTopBarIconButton(
                            icon = MuseIcons.computer,
                            contentDescription = stringResource(R.string.agent_hub_open_workbench),
                            onClick = { requestedWorkbenchTab = AgentWorkbenchTab.FOLLOW_UP },
                            glassActive = glassConfig.enabled,
                            glassConfig = glassConfig,
                        )
                    }
                    menu()
                }
            },
            trailingButtons = if (workbenchAvailable) 2 else 1,
            tabs = classicTabs,
        )
    }
    val museSearch = if (museClassic) {
        ChatMoreRow.Action(
            "search",
            MuseIcons.search,
            stringResource(R.string.home_drawer_global_search),
            onClick = openSearch,
        )
    } else {
        null
    }
    val homeLeading: @Composable () -> Unit = {
        DrawerFloatingCircleButton(
            icon = settingsIcon,
            contentDescription = stringResource(R.string.home_settings_cd),
            onClick = onOpenSettings,
        )
    }
    val homeTrailing: @Composable () -> Unit = {
        val page = pagerState.currentPage
        ChatMoreMenuButton(
            quickActions = when {
                page == 1 -> agentActions
                museClassic && page == 0 -> buildList {
                    add(modelAction.copy(onClick = {
                        if (state.isAgentMode || viewModel.modelPickerOrigin(state) == null) {
                            onOpenProviderSettings()
                        } else {
                            showModelSheet = true
                        }
                    }))
                    if (isWideTasks) {
                        add(
                            ChatQuickAction(
                                "new",
                                MuseIcons.plus,
                                stringResource(R.string.chat_list_new_task),
                                onClick = onCreateNewTask,
                            ),
                        )
                    }
                }
                else -> emptyList()
            },
            sessionRows = when (page) {
                1 -> agentRows
                2 -> groupRows
                else -> conversationRows
            },
            toolRows = listOfNotNull(museSearch) + homeTools,
            onSearch = openSearch.takeUnless { museClassic },
        )
    }
    val floatingTopBar: @Composable () -> Unit = {
        if (museClassic) {
            museNavigation(homeTrailing)
        } else {
            ClassicHomeHeaderLayout(
                leading = homeLeading,
                center = {
                    Box(Modifier.heightIn(min = MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) {
                        ClassicHomeWordmark(Modifier.testTag(CLASSIC_HOME_WORDMARK_TAG))
                    }
                },
                trailing = homeTrailing,
                modifier = Modifier.padding(bottom = MuseSpacing.xs),
            )
        }
    }

    Box(Modifier.fillMaxSize()) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalLayerBackdrop provides (homeChromeBackdrop ?: LocalLayerBackdrop.current),
        ) {
            val imeVisible = WindowInsets.isImeVisible
            val tabLabels = HomeTabs.map { stringResource(it) }
            val showBottomTabs = !editingTaskList && !imeVisible && !agentProfileOpen
            val showConversationDockCreate = showBottomTabs && pagerState.currentPage == 0 && (!museClassic || !isWideTasks)
            MusePageScaffold(
                modifier = if (showTools) Modifier.semantics { hideFromAccessibility() } else Modifier,
                topBarHandlesInsets = true,
                enableAutoBackdrop = false,
                floatingActionButton = {},
                bottomBar = {
                    if (museClassic) {
                        if (showConversationDockCreate) {
                            MuseClassicHomeActions(
                                onOpenScheduledTasks = onOpenScheduledTasks,
                                onOpenQuickNotes = onOpenQuickNotes,
                                onOpenQuickTranslate = onOpenQuickTranslate,
                                onCreate = onCreateNewTask,
                                expanded = museQuickActionsExpanded,
                                onToggleExpanded = { museQuickActionsExpanded = !museQuickActionsExpanded },
                                glassConfig = glassConfig,
                            )
                        }
                    } else if (showBottomTabs) {
                        val createPage = pagerState.currentPage
                        ClassicHomeBottomBar(
                            tabs = tabLabels,
                            selectedIndex = createPage,
                            onSelect = onSelectHomePage,
                            createLabel = when (createPage) {
                                1 -> if (botViewModel != null) stringResource(R.string.classic_home_compose_agent_message) else null
                                2 -> stringResource(R.string.groupchat_create_cd)
                                else -> stringResource(R.string.chat_new_session)
                            },
                            onCreate = create@{
                                if (pagerState.currentPage != createPage) return@create
                                when (createPage) {
                                    1 -> composeAgentRequested = true
                                    2 -> createGroupRequested = true
                                    else -> onCreateNewTask()
                                }
                            },
                            pageOffset = { if (reducedMotion) 0f else pagerState.currentPageOffsetFraction },
                            glassConfig = glassConfig,
                        )
                    }
                },
                topBar = {},
                containerColor = MaterialTheme.colorScheme.background,
            ) { contentPadding ->
                BackHandler(enabled = pagerState.currentPage != 0 && !agentProfileOpen) {
                    onSelectHomePage(0)
                }
                val newChatAction: () -> Unit = {
                    viewModel.createNewSession(onReady = onOpenChat)
                }
                val ignoredUpdateVersion by settings.ignoredUpdateVersionFlow.collectAsStateWithLifecycle(initialValue = null)
                val currentVersionName = remember { UpdateNotifier.getCurrentVersionName(context) }
                val release = remember(releaseJson, bannerDismissed, ignoredUpdateVersion, currentVersionName) {
                    if (bannerDismissed || releaseJson.isNullOrBlank()) {
                        null
                    } else {
                        parseReleaseInfo(releaseJson)?.takeIf { info ->
                            info.tagName != ignoredUpdateVersion &&
                                UpdateNotifier.compareVersions(currentVersionName, info.tagName) < 0
                        }
                    }
                }
                LaunchedEffect(release?.tagName) {
                    release?.let { appUpdateManager.restoreCachedReadyApk(it) }
                }
                val openOfficialDownloadPage: () -> Unit = {
                    val intent = UpdateNotifier.buildOfficialDownloadIntent()
                    runCatching {
                        ShareIntentHelper.startChooserSafely(context, intent)
                    }.onFailure { Logger.w("HomeScreen", "startActivity failed: ${it.message}") }
                }
                val homeUpdateSlot: (@Composable () -> Unit)? = if (!editingTaskList && (release != null || appUpdateState !is io.zer0.muse.update.AppUpdateDownloadState.Idle)) {
                    {
                        HomeAppUpdateCard(
                            release = release,
                            downloadState = appUpdateState,
                            onOpenDialog = { activeUpdateDialogRelease = it },
                            onIgnoreRelease = { tag ->
                                bannerDismissed = true
                                scope.launch { settings.saveIgnoredUpdateVersion(tag) }
                            },
                            onCancelDownload = { appUpdateManager.cancelDownload(context) },
                            onRetryDownload = { target -> appUpdateManager.startDownload(context, target) },
                            onInstallReady = { installPermissionGuide.launchInstall() },
                            onDismissFailed = { appUpdateManager.dismissFailed() },
                            onOpenOfficialPage = openOfficialDownloadPage,
                        )
                    }
                } else {
                    null
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .onKeyEvent { event ->
                            if (!desktopShortcutsEnabled) return@onKeyEvent false
                            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                            when {
                                event.key == DesktopShortcuts.FOCUS_SEARCH && event.isCtrlPressed -> {
                                    showCommandPalette = true
                                    true
                                }
                                event.key == DesktopShortcuts.NEW_CHAT && event.isCtrlPressed &&
                                    pagerState.currentPage == 0 -> {
                                    newChatAction()
                                    true
                                }
                                else -> false
                            }
                        },
                ) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxSize()
                            .horizontalGestureExclusion()
                            .recordGlassBackdrop(homeLayerBackdrop).background(MaterialTheme.colorScheme.background),
                        userScrollEnabled = !editingTaskList && !agentProfileOpen,
                    ) { page ->
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalLayerBackdrop provides null,
                            io.zer0.muse.ui.theme.LocalInsideBackdropRecorder provides
                                (homeLayerBackdrop != null || io.zer0.muse.ui.theme.LocalInsideBackdropRecorder.current),
                        ) {
                            val bottomBarInset = contentPadding.calculateBottomPadding()
                            // Lists reserve this as scrollable clearance so their viewport extends behind the dock.
                            val consumeBottomBar = PaddingValues(bottom = bottomBarInset)
                            when (page) {
                                0 -> {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(top = standardTopBarHeightDp)
                                            .consumeWindowInsets(consumeBottomBar),
                                    ) {
                                        if (isWideTasks) {
                                            Row(modifier = Modifier.fillMaxSize()) {
                                                ChatListScreen(
                                                    sessions = state.sessions,
                                                    folders = state.folders,
                                                    currentSessionId = state.currentSessionId,
                                                    onSelect = { id -> selectTask(id) },
                                                    onCreate = onCreateNewTask,
                                                    hasVisibleCreateAction = showConversationDockCreate,
                                                    actions = viewModel.conversationListActions,
                                                    onCreateFolder = viewModel::createFolder,
                                                    onRenameFolder = viewModel::renameFolder,
                                                    onDeleteFolder = viewModel::deleteFolder,
                                                    onMoveFolder = viewModel::moveFolder,
                                                    onToggleFolderExpanded = viewModel::toggleFolderExpanded,
                                                    onOpenFolder = onOpenFolder,
                                                    assistants = state.assistants,
                                                    currentAssistant = state.currentAssistant,
                                                    showListToolbar = false,
                                                    classic = !museClassic,
                                                    museClassicGreeting = museClassic,
                                                    floatingDockClearance = bottomBarInset,
                                                    onOpenBriefing = onOpenBriefing,
                                                    latestBriefingDate = latestBriefingDate,
                                                    briefingUnread = briefingUnread,
                                                    updateHeader = homeUpdateSlot,
                                                    listAction = pendingListAction,
                                                    onListActionConsumed = { pendingListAction = null },
                                                    onEditTaskSessions = viewModel::editTaskSessions,
                                                    onEditModeChanged = { editingTaskList = it },
                                                    onOpenScheduledTasks = onOpenScheduledTasks,
                                                    onOpenQuickNotes = onOpenQuickNotes,
                                                    onOpenQuickTranslate = onOpenQuickTranslate,
                                                    onOpenKnowledgeBase = onOpenKnowledgeBase,
                                                    onOpenRecentlyDeleted = onOpenRecentlyDeleted,
                                                    onOpenAssistants = onOpenAssistants,
                                                    onOpenAssistantChat = openHomeAssistant,
                                                    homeAssistantEntries = homeAssistantEntries,
                                                    isSessionsLoading = state.isSessionsLoading,
                                                    sessionsError = state.sessionsError,
                                                    onRetryLoadSessions = viewModel::retryLoadSessions,
                                                    // 2026-11-21:fillMaxSize 先撑满宽度,后面的 width(400.dp) 不生效,
                                                    // 右栏 weight(1f) 只能得到 0 宽。改为先定宽再撑高。
                                                    modifier = Modifier.width(400.dp).fillMaxHeight(),
                                                    isActive = pagerState.currentPage == 0,
                                                )
                                                VerticalDivider(
                                                    modifier = Modifier.fillMaxHeight().width(1.dp),
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                                )
                                                // C4: 右栏消息 — onBack=null 不显示返回按钮,复用共享 ChatViewModel 单例
                                                ChatScreen(
                                                    onOpenAssistants = onOpenAssistants,
                                                    onOpenProviderSettings = onOpenProviderSettings,
                                                    onOpenMcpSettings = onOpenMcpSettings,
                                                    onOpenAgentHandoff = onOpenAgentHandoff,
                                                    onOpenWorkspace = onOpenWorkspace,
                                                    onOpenMediaStudio = onOpenMediaStudio,
                                                    isAgentMode = false,
                                                    onHtmlPreview = onHtmlPreview,
                                                    onOpenSkills = onOpenSkills,
                                                    onOpenPromptTemplateManager = onOpenPromptTemplateManager,
                                                    modifier = Modifier.weight(1f).fillMaxHeight().padding(bottom = bottomBarInset),
                                                    approvalSurfaceActive = pagerState.currentPage == 0 && !pagerState.isScrollInProgress,
                                                )
                                            }
                                        } else {
                                            ChatListScreen(
                                                sessions = state.sessions,
                                                folders = state.folders,
                                                currentSessionId = state.currentSessionId,
                                                onSelect = { id -> selectTask(id, onOpenChat) },
                                                onCreate = onCreateNewTask,
                                                hasVisibleCreateAction = showConversationDockCreate,
                                                actions = viewModel.conversationListActions,
                                                onCreateFolder = viewModel::createFolder,
                                                onRenameFolder = viewModel::renameFolder,
                                                onDeleteFolder = viewModel::deleteFolder,
                                                onMoveFolder = viewModel::moveFolder,
                                                onToggleFolderExpanded = viewModel::toggleFolderExpanded,
                                                onOpenFolder = onOpenFolder,
                                                assistants = state.assistants,
                                                currentAssistant = state.currentAssistant,
                                                showListToolbar = false,
                                                classic = !museClassic,
                                                museClassicGreeting = museClassic,
                                                floatingDockClearance = bottomBarInset,
                                                onOpenBriefing = onOpenBriefing,
                                                latestBriefingDate = latestBriefingDate,
                                                briefingUnread = briefingUnread,
                                                updateHeader = homeUpdateSlot,
                                                listAction = pendingListAction,
                                                onListActionConsumed = { pendingListAction = null },
                                                onEditTaskSessions = viewModel::editTaskSessions,
                                                onEditModeChanged = { editingTaskList = it },
                                                onOpenScheduledTasks = onOpenScheduledTasks,
                                                onOpenQuickNotes = onOpenQuickNotes,
                                                onOpenQuickTranslate = onOpenQuickTranslate,
                                                onOpenKnowledgeBase = onOpenKnowledgeBase,
                                                onOpenRecentlyDeleted = onOpenRecentlyDeleted,
                                                onOpenAssistants = onOpenAssistants,
                                                onOpenAssistantChat = openHomeAssistant,
                                                homeAssistantEntries = homeAssistantEntries,
                                                isSessionsLoading = state.isSessionsLoading,
                                                sessionsError = state.sessionsError,
                                                onRetryLoadSessions = viewModel::retryLoadSessions,
                                                modifier = Modifier.fillMaxSize(),
                                                isActive = pagerState.currentPage == 0,
                                            )
                                        }
                                    }
                                }
                                // Tab 1 "Agent": 长效日常聊天搭子
                                1 -> {
                                    if (io.zer0.muse.feature.FeatureFlags.AGENT_BOT && botViewModel != null) {
                                        LaunchedEffect(
                                            state.currentAssistant?.id,
                                            state.agentSessionId,
                                            state.isAgentMode,
                                            pendingAgentTask,
                                        ) {
                                            if (!state.isAgentMode) return@LaunchedEffect
                                            botViewModel.bind(
                                                botId = state.currentAssistant?.id ?: "default",
                                                originSessionId = state.agentSessionId.orEmpty(),
                                                preserveBinding = true,
                                            )
                                            val target = pendingAgentTask
                                            if (target != null && target.sessionId == state.agentSessionId) {
                                                botViewModel.openTaskDetailsInSession(target.taskId, target.sessionId, target.decisionOnly)
                                                viewModel.consumePendingAgentTask(target)
                                            }
                                        }
                                        io.zer0.muse.ui.agentbot.AgentBotScreen(
                                            viewModel = botViewModel,
                                            modifier = Modifier
                                                .padding(bottom = bottomBarInset)
                                                .consumeWindowInsets(consumeBottomBar),
                                            assistantName = state.currentAssistant?.name.orEmpty(),
                                            avatarUri = state.currentAssistant?.avatarImageUrl?.takeIf { it.isNotBlank() },
                                            providers = state.providers,
                                            onOpenModel = { showModelSheet = true },
                                            onOpenProviderSettings = onOpenProviderSettings,
                                            onOpenRuntimeInstall = onOpenRuntimeInstall,
                                            onOpenMcpConnections = onOpenMcpSettings?.let { open -> { open(null) } },
                                            onOpenArtifactCenter = onOpenArtifactCenter,
                                            onSwitchAssistant = { assistantId ->
                                                viewModel.switchAgentAssistant(assistantId)
                                            },
                                            onOpenCollaboration = onOpenCollaboration,
                                            onOpenAgentInbox = onOpenAgentInbox,
                                            onOpenBriefing = onOpenBriefing,
                                            briefingUnreadCount = if (showBriefingMarkers) briefings.count { !it.read } else 0,
                                            latestBriefingDate = latestBriefingDate,
                                            onOpenGroupChats = {
                                                onSelectHomePage(2)
                                            },
                                            leadingIcon = settingsIcon,
                                            leadingLabel = stringResource(R.string.home_settings_cd),
                                            onLeadingClick = onOpenSettings,
                                            onOpenSearch = openSearch,
                                            headerHost = agentHeaderHost,
                                            homeTranscriptActive = pagerState.settledPage == 1 && !pagerState.isScrollInProgress &&
                                                !showTools && !showModelSheet && !showCommandPalette && !showAgentChatHistory && !showWorkspacePick,
                                            headerQuickActions = agentActions,
                                            headerRows = agentRows,
                                            headerToolRows = listOfNotNull(museSearch) + homeTools,
                                            profileOpen = agentProfileOpen,
                                            onProfileOpenChange = { agentProfileOpen = it },
                                            onOpenProfileDestination = onOpenAgentProfileDestination,
                                            onOpenAssistantChannels = onOpenAssistantChannels,
                                            onOpenWorkspace = { showWorkspacePick = true },
                                            sharedPageBackdrop = homeChromeBackdrop.takeIf { agentOwnsHomeBackdrop },
                                            externalWorkbenchTab = requestedWorkbenchTab,
                                            onExternalWorkbenchTabConsumed = { requestedWorkbenchTab = null },
                                            requestComposerFocus = composeAgentRequested,
                                            onComposerFocusConsumed = { composeAgentRequested = false },
                                        )
                                    } else {
                                        ChatScreen(
                                            onOpenAssistants = onOpenAssistants,
                                            onOpenProviderSettings = onOpenProviderSettings,
                                            onOpenMcpSettings = onOpenMcpSettings,
                                            onOpenAgentHandoff = onOpenAgentHandoff,
                                            onOpenWorkspace = onOpenWorkspace,
                                            onOpenMediaStudio = onOpenMediaStudio,
                                            isAgentMode = true,
                                            onHtmlPreview = onHtmlPreview,
                                            onOpenSkills = onOpenSkills,
                                            onOpenPromptTemplateManager = onOpenPromptTemplateManager,
                                            approvalSurfaceActive = pagerState.currentPage == 1 && !pagerState.isScrollInProgress,
                                            modifier = Modifier
                                                .padding(top = homeTopBarHeightDp, bottom = bottomBarInset)
                                                .consumeWindowInsets(consumeBottomBar),
                                        )
                                    }
                                }
                                // Tab 2 "群聊": 多 Agent 群聊列表
                                2 -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(top = standardTopBarHeightDp)
                                            .consumeWindowInsets(consumeBottomBar),
                                    ) {
                                        GroupChatListScreen(
                                            onOpenChat = onOpenGroupChat,
                                            createRequested = createGroupRequested,
                                            onCreateRequestConsumed = { createGroupRequested = false },
                                            floatingDockClearance = bottomBarInset,
                                            classicHeader = if (museClassic) {
                                                null
                                            } else {
                                                {
                                                    ClassicHomePageTitle(
                                                        stringResource(R.string.home_tab_group_chat),
                                                        modifier = Modifier.padding(
                                                            horizontal = MuseSpacing.xxl,
                                                            vertical = MuseSpacing.sm,
                                                        ),
                                                    )
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 顶栏独立于分页移动，滑动换页时仍能操作导航。
                    val isAgentTab = pagerState.currentPage == 1
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .zIndex(if (isAgentTab && agentProfileOpen) -1f else 0f)
                            .fillMaxWidth()
                            .onSizeChanged {
                                if (it.height > 0) {
                                    homeTopBarHeightPx = it.height
                                    if (!isAgentTab) standardTopBarHeightPx = it.height
                                }
                            },
                    ) {
                        if (!isAgentTab || botViewModel == null || !agentProfileOpen || agentHeaderHost.content != null) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                                    .then(if (museClassic) Modifier else Modifier.padding(top = MuseSpacing.xs)),
                            ) {
                                val agentHeader = agentHeaderHost.content
                                if (isAgentTab && (agentHeader != null || museClassic && botViewModel != null)) {
                                    Column(Modifier.onSizeChanged { agentHeaderHost.height = with(density) { it.height.toDp() } }) {
                                        if (agentHeader == null) {
                                            floatingTopBar()
                                        } else if (museClassic) {
                                            androidx.compose.runtime.CompositionLocalProvider(
                                                LocalAgentHomeNavigation provides museNavigation,
                                            ) { agentHeader() }
                                        } else {
                                            agentHeader()
                                        }
                                    }
                                } else {
                                    floatingTopBar()
                                }
                            }
                        }
                    }
                }

                if (showModelSheet) {
                    val openedPage = remember { pagerState.currentPage }
                    val dismissPicker = { showModelSheet = false }
                    if (pagerState.currentPage != openedPage) {
                        LaunchedEffect(openedPage) { dismissPicker() }
                    } else if (openedPage == 1 && botViewModel != null) {
                        AgentForegroundModelPicker(viewModel, botViewModel, state, dismissPicker)
                    } else {
                        ConversationModelPicker(viewModel, state, dismissPicker)
                    }
                }
            } // 关闭 CompositionLocalProvider
        }
        if (showAgentChatHistory && state.isAgentMode && !state.isSwitchingSession) {
            io.zer0.muse.ui.agentbot.AgentChatHistoryDialog(historyAssistantId, state.agentSessionId) { showAgentChatHistory = false }
        }
        if (showTools) {
            val tools = drawerTools(
                activeCanvas = DrawerHomeCanvas.TASK,
                onSelectAgent = null,
                onSwitchAssistant = null,
                onSelectGroupChats = null,
                onOpenAssistants = onOpenAssistants,
                onOpenAgentInbox = onOpenAgentInbox,
                onOpenCollaboration = onOpenCollaboration,
                onOpenScheduledTasks = onOpenScheduledTasks,
                onOpenKnowledgeBase = onOpenKnowledgeBase,
                onOpenMemory = onOpenMemory,
                onOpenQuickNotes = onOpenQuickNotes,
                onOpenArtifactCenter = onOpenArtifactCenter,
                onOpenWorkspace = { showWorkspacePick = true },
                onOpenMediaStudio = onOpenMediaStudio,
                onOpenQuickTranslate = onOpenQuickTranslate,
                onOpenSkills = onOpenSkills,
                onOpenPromptTemplateManager = onOpenPromptTemplateManager,
                onOpenMiniPhone = onOpenMiniPhone,
                onOpenArchivedChats = onOpenArchivedChats,
                onOpenArchivedGroupChats = onOpenArchivedGroupChats,
                onOpenRecentlyDeleted = onOpenRecentlyDeleted,
                onOpenDrawerDestination = onOpenDrawerDestination,
            )
            PaperHomeResources(tools, onBack = { showTools = false })
        }
    }
    if (showWorkspacePick) {
        WorkspaceQuickPickDialog(
            onOpen = { path ->
                showWorkspacePick = false
                onOpenWorkspace(path)
            },
            onDismiss = { showWorkspacePick = false },
        )
    }
    // C1: 全局命令面板(独立 Dialog 窗口,覆盖任意 Tab)
    if (showCommandPalette) {
        CommandPalette(
            onDismiss = { showCommandPalette = false },
            onNewChat = {
                viewModel.createNewSession(onReady = onOpenChat)
            },
            onOpenSettings = onOpenSettings,
            onOpenSearch = { onOpenSearch("") },
            onOpenChat = onOpenChat,
        )
    }
    activeUpdateDialogRelease?.let { dialogRelease ->
        val matched = remember(dialogRelease) {
            AppUpdateSelector.selectApkAssetForDevice(dialogRelease.apkAssets)
        }
        if (matched != null) {
            InAppUpdateSheetDialog(
                release = dialogRelease,
                matchedAsset = matched.first,
                matchedArch = matched.second,
                onDismiss = { activeUpdateDialogRelease = null },
                onIgnoreRelease = {
                    bannerDismissed = true
                    scope.launch { settings.saveIgnoredUpdateVersion(dialogRelease.tagName) }
                },
                appUpdateManager = appUpdateManager,
            )
        } else {
            io.zer0.muse.ui.settings.UpdateDownloadDialog(dialogRelease) {
                activeUpdateDialogRelease = null
            }
        }
    }
}

@Composable
internal fun UpdateAvailableBanner(release: UpdateChecker.ReleaseInfo, onClose: () -> Unit, onOpenDownloadPage: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
        shape = MuseShapes.extraLarge,
        color = MaterialTheme.colorScheme.surface,
        border = androidx.compose.foundation.BorderStroke(
            io.zer0.muse.ui.theme.MuseBorderWidth.hairline,
            MaterialTheme.colorScheme.outlineVariant,
        ),
        tonalElevation = MuseElevation.none,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.cardInner),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.update_banner_published, release.tagName),
                        style = MaterialTheme.typography.titleSmallStrong,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (release.name.isNotBlank()) {
                        Text(
                            text = release.name,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                MuseTactileButton(
                    icon = MuseIcons.x,
                    onClick = onClose,
                    contentDescription = stringResource(R.string.update_banner_close_cd),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            MuseCapsuleButton(
                text = stringResource(R.string.update_banner_open_download),
                onClick = onOpenDownloadPage,
                modifier = Modifier.align(Alignment.End),
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
            )
        }
    }
}

/**
 * 解析缓存的 ReleaseInfo JSON。
 * 解析失败返回 null(Banner 不展示,避免损坏数据让 UI 崩溃)。
 */
internal fun parseReleaseInfo(json: String?): UpdateChecker.ReleaseInfo? {
    if (json.isNullOrBlank()) return null
    return runCatching {
        AppJson.decodeFromString(UpdateChecker.ReleaseInfo.serializer(), json)
    }.onFailure {
        Logger.w("HomeScreen", "parseReleaseInfo failed: ${it.message}")
    }.getOrNull()
}
