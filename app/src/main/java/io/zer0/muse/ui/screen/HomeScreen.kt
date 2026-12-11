package io.zer0.muse.ui.screen

import io.zer0.muse.ui.chat.ChatMoreMenuButton
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.theme.recordGlassBackdrop
import io.zer0.muse.ui.theme.rememberGlassBackdrop
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.HomeLayoutMode
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.agentbot.AgentWorkbenchTab
import io.zer0.muse.ui.agentbot.AgentProfileDestination
import io.zer0.muse.ui.assistant.ModelSwitchSheet
import io.zer0.muse.ui.chat.ChatListScreen
import io.zer0.muse.ui.chat.ChatScreen
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.CommandPalette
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
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.groupchat.GroupChatListScreen
import io.zer0.muse.ui.theme.LocalLayerBackdrop
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.update.UpdateChecker
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import org.koin.compose.koinInject

// M-CS7: tabs 列表提为文件级 val,避免每次 recomposition 重新创建(原在 Composable 内 listOf)
// 存资源 id(Int) 与页面序号,UI 层统一用 stringResource 解析。
internal val HomeTabs = listOf(R.string.home_drawer_navigation_title, R.string.home_tab_agent, R.string.home_tab_group_chat)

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
    /** 打开离线资源 / 运行环境设置页。 */
    onOpenRuntimeInstall: () -> Unit = {},
    onOpenAgentProfileDestination: (AgentProfileDestination, String) -> Unit = { _, _ -> },
    // v1.131: ChatViewModel 在 AppKoinModule 中以 `single { }` 注册(见 v1.92 注释),
    // 全应用共享同一实例,故用 koinInject() 直接取单例即可。
    // koinViewModel() 对 single 注册也会返回同一实例,但语义上 koinInject 更准确。
    viewModel: ChatViewModel = koinInject(),
    onOpenDrawerDestination: ((DrawerDestination) -> Unit)? = null,
) {
    val settings: SettingsRepository = koinInject()
    val launchPreferences by settings.appearance.homeLaunchPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    // Starting in a provisional layout would briefly mount its content and could change Agent mode.
    val preferences = launchPreferences ?: return
    if (preferences.layout == HomeLayoutMode.DRAWER) {
        DrawerHomeScreen(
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
            onOpenRuntimeInstall = onOpenRuntimeInstall,
            onOpenAgentProfileDestination = onOpenAgentProfileDestination,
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
            onOpenRuntimeInstall = onOpenRuntimeInstall,
            onOpenAgentProfileDestination = onOpenAgentProfileDestination,
            viewModel = viewModel,
            settings = settings,
            defaultPage = preferences.defaultPage,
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
    onOpenRuntimeInstall: () -> Unit = {},
    onOpenAgentProfileDestination: (AgentProfileDestination, String) -> Unit = { _, _ -> },
    viewModel: ChatViewModel,
    settings: SettingsRepository,
    defaultPage: Int,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val briefings by settings.dailyBriefingsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val latestBriefingDate = briefings.firstOrNull()?.date
    val briefingUnread = briefings.any { !it.read }
    // P2-13: 桌面端快捷键总开关(Expanded 窗口 + 物理键盘)
    val desktopShortcutsEnabled = rememberDesktopShortcutsEnabled()
    // v1.133: 订阅缓存的 ReleaseInfo,有值则渲染 Banner
    val releaseJson by settings.latestReleaseInfoFlow.collectAsStateWithLifecycle(initialValue = null)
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
    // v1.136 T8: 首页右下快捷工具栏展开/收起状态(长按 Plus 切换)
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var taskSelection by remember { mutableStateOf<Job?>(null) }
    fun selectTask(id: String, onOpened: () -> Unit = {}) {
        taskSelection?.cancel()
        taskSelection = scope.launch {
            if (viewModel.openTaskConversation(id)) onOpened() else {
                io.zer0.muse.ui.common.feedback.MuseToast.show(localizedResources.getString(R.string.chat_open_session_failed))
            }
        }
    }
    // v1.137 B3: 区分用户拖拽和点击动画 — 点击时设 clickAnimating=true,
    // isScrollInProgress 结束后清除,使 MuseCapsuleTab 在拖拽时用连续跟踪、点击时用 tween。
    var clickAnimating by remember { mutableStateOf(false) }
    val reducedMotion = MuseMotion.isReducedMotion()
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
        if (target != 1) agentProfileOpen = false
        pagerState.scrollToPage(target.coerceIn(HomeTabs.indices))
        viewModel.consumePendingHomeTab()
    }
    LaunchedEffect(pagerState.isScrollInProgress) {
        if (!pagerState.isScrollInProgress) clickAnimating = false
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
    val botModelRoutesState by (
        botViewModel?.modelRoutes ?: kotlinx.coroutines.flow.flowOf(
            AgentModelRouter.Snapshot(),
        )
        ).collectAsStateWithLifecycle(initialValue = AgentModelRouter.Snapshot())
    val foregroundModel = botModelRoutesState.foreground
    val effectiveAgentProviderId = foregroundModel.providerId.ifBlank {
        state.currentAssistant?.providerId?.takeIf { it.isNotBlank() } ?: state.activeProviderId
    }
    val effectiveAgentModelId = foregroundModel.modelId.ifBlank {
        state.currentAssistant?.modelId?.takeIf { it.isNotBlank() } ?: state.selectedModelId
    }
    val openSearch = { onOpenSearch("") }
    val commands = ChatMoreRow.Action("commands", MuseIcons.terminal, stringResource(R.string.command_palette_commands)) {
        showCommandPalette = true
    }
    val provider = ChatMoreRow.Action("provider", MuseIcons.sliders, stringResource(R.string.agent_screen_provider_settings), onClick = onOpenProviderSettings)
    val resources = ChatMoreRow.Action("resources", MuseIcons.stack, stringResource(R.string.home_drawer_hub_title)) {
        showTools = true
    }
    val knowledge = ChatMoreRow.Action("knowledge", MuseIcons.bookOpen, stringResource(R.string.home_drawer_hub_knowledge), onClick = onOpenKnowledgeBase)
    val recentlyDeleted = ChatMoreRow.Action("recently_deleted", MuseIcons.trash, stringResource(R.string.recently_deleted_title), onClick = onOpenRecentlyDeleted)
    val conversationRows = listOf(
        ChatMoreRow.Action("edit_list", MuseIcons.edit, stringResource(R.string.common_edit)) {
            pendingListAction = "edit"
        },
        ChatMoreRow.Action("new_folder", MuseIcons.folderPlus, stringResource(R.string.chat_list_new_folder)) {
            pendingListAction = "create_folder"
        },
        ChatMoreRow.Action("archived", MuseIcons.archive, stringResource(R.string.chat_list_archived_entry, state.archivedSessions.size), onClick = onOpenArchivedChats),
        recentlyDeleted,
    )
    val groupRows = listOf(
        ChatMoreRow.Action("archived_group_chats", MuseIcons.archive, stringResource(R.string.groupchat_archived_title), onClick = onOpenArchivedGroupChats),
    )
    val homeTools = listOf(resources, knowledge, provider, commands)
    val agentActions = buildList {
        add(ChatQuickAction("model", MuseIcons.memoryChip, stringResource(R.string.model_switch_title)) { showModelSheet = true })
        if (botViewModel != null) {
            add(ChatQuickAction("switch_assistant", MuseIcons.robot, stringResource(R.string.agent_hub_switch_bot)) {
                requestedWorkbenchTab = AgentWorkbenchTab.SQUAD
            })
        }
    }
    val agentRows = buildList {
        if (botViewModel != null) {
            if (state.isAgentMode && !state.isSwitchingSession) {
                add(ChatMoreRow.Action("agent_history", MuseIcons.history, stringResource(R.string.agent_chat_history_title)) {
                    showAgentChatHistory = true
                })
            }
            add(ChatMoreRow.Action("teach", MuseIcons.handFinger, stringResource(R.string.agent_hub_quick_teach)) {
                botViewModel.startTeachRecording()
                requestedWorkbenchTab = AgentWorkbenchTab.ROUTINES
            })
        }
    }
    val agentHeaderHost = remember { io.zer0.muse.ui.agentbot.AgentHeaderHost() }
    val settingsIcon = ImageVector.vectorResource(R.drawable.ic_shortcut_settings)
    val floatingTopBar: @Composable () -> Unit = {
        val page = pagerState.currentPage
        ClassicHomeHeaderLayout(
            leading = {
                DrawerFloatingCircleButton(
                    icon = settingsIcon,
                    contentDescription = stringResource(R.string.home_settings_cd),
                    onClick = onOpenSettings,
                )
            },
            center = {
                Box(Modifier.heightIn(min = MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) {
                    ClassicHomeWordmark(Modifier.testTag(CLASSIC_HOME_WORDMARK_TAG))
                }
            },
            trailing = {
                ChatMoreMenuButton(
                    quickActions = agentActions.takeIf { page == 1 }.orEmpty(),
                    sessionRows = when (page) {
                        1 -> agentRows
                        2 -> groupRows
                        else -> conversationRows
                    },
                    toolRows = homeTools,
                    onSearch = openSearch,
                )
            },
            modifier = Modifier.padding(bottom = MuseSpacing.xs),
        )
    }

    Box(Modifier.fillMaxSize()) {
        androidx.compose.runtime.CompositionLocalProvider(
            LocalLayerBackdrop provides (homeChromeBackdrop ?: LocalLayerBackdrop.current),
        ) {
            val imeVisible = WindowInsets.isImeVisible
            val tabLabels = HomeTabs.mapIndexed { index, title ->
                stringResource(if (index == 1) R.string.home_classic_tab_bot else title)
            }
            val showBottomTabs = !editingTaskList && !imeVisible && !agentProfileOpen
            MusePageScaffold(
                modifier = if (showTools) Modifier.semantics { hideFromAccessibility() } else Modifier,
                topBarHandlesInsets = true,
                enableAutoBackdrop = false,
                floatingActionButton = {},
                bottomBar = {
                    if (showBottomTabs) {
                        ClassicHomeBottomBar(
                            tabs = tabLabels,
                            selectedIndex = pagerState.currentPage,
                            onSelect = { page ->
                                clickAnimating = true
                                scope.launch {
                                    if (reducedMotion) {
                                        pagerState.scrollToPage(page)
                                    } else {
                                        pagerState.animateScrollToPage(page)
                                    }
                                }
                            },
                            createLabel = when (pagerState.currentPage) {
                                1 -> if (botViewModel != null) stringResource(R.string.classic_home_new_agent_task) else null
                                2 -> stringResource(R.string.groupchat_create_cd)
                                else -> stringResource(R.string.chat_new_session)
                            },
                            onCreate = {
                                when (pagerState.currentPage) {
                                    1 -> composeAgentRequested = true
                                    2 -> createGroupRequested = true
                                    else -> onCreateNewTask()
                                }
                            },
                            pageOffset = pagerState.currentPageOffsetFraction,
                            isDragging = pagerState.isScrollInProgress && !clickAnimating,
                            glassConfig = glassConfig,
                        )
                    }
                },
                topBar = {},
                containerColor = MaterialTheme.colorScheme.background,
            ) { contentPadding ->
                BackHandler(enabled = pagerState.currentPage != 0 && !agentProfileOpen) {
                    scope.launch { pagerState.animateScrollToPage(0) }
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
                                            .padding(top = homeTopBarHeightDp)
                                            .consumeWindowInsets(consumeBottomBar),
                                    ) {
                                        if (release != null && !editingTaskList) {
                                            val openDownloadPage: () -> Unit = {
                                                val intent = UpdateNotifier.buildOfficialDownloadIntent()
                                                runCatching {
                                                    ShareIntentHelper.startChooserSafely(context, intent)
                                                }.onFailure { Logger.w("HomeScreen", "startActivity failed: ${it.message}") }
                                            }
                                            UpdateAvailableBanner(
                                                release = release,
                                                onClose = {
                                                    bannerDismissed = true
                                                    scope.launch { settings.saveIgnoredUpdateVersion(release.tagName) }
                                                },
                                                onOpenDownloadPage = openDownloadPage,
                                            )
                                        }
                                        if (isWideTasks) {
                                            Row(modifier = Modifier.fillMaxSize()) {
                                                ChatListScreen(
                                                    sessions = state.sessions,
                                                    folders = state.folders,
                                                    currentSessionId = state.currentSessionId,
                                                    onSelect = { id -> selectTask(id) },
                                                    onCreate = {
                                                        viewModel.createNewSession()
                                                    },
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
                                                    classic = true,
                                                    floatingDockClearance = bottomBarInset,
                                                    onOpenBriefing = onOpenBriefing,
                                                    latestBriefingDate = latestBriefingDate,
                                                    briefingUnread = briefingUnread,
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
                                                    // v2.x: 伙伴横排 — 以指定助手开新聊天(宽屏双栏就地切新会话)
                                                    onOpenAssistantChat = { id ->
                                                        viewModel.createNewSession(assistantIdOverride = id)
                                                    },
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
                                                    onOpenWorkspace = onOpenWorkspace,
                                                    onOpenMediaStudio = onOpenMediaStudio,
                                                    isAgentMode = false,
                                                    onHtmlPreview = onHtmlPreview,
                                                    onOpenSkills = onOpenSkills,
                                                    onOpenPromptTemplateManager = onOpenPromptTemplateManager,
                                                    modifier = Modifier.weight(1f).fillMaxHeight().padding(bottom = bottomBarInset),
                                                )
                                            }
                                        } else {
                                            ChatListScreen(
                                                sessions = state.sessions,
                                                folders = state.folders,
                                                currentSessionId = state.currentSessionId,
                                                onSelect = { id -> selectTask(id, onOpenChat) },
                                                onCreate = {
                                                    // v0.27: 新任务 → 创建会话 + push 到聊天详情页
                                                    viewModel.createNewSession(onReady = onOpenChat)
                                                },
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
                                                classic = true,
                                                floatingDockClearance = bottomBarInset,
                                                    onOpenBriefing = onOpenBriefing,
                                                    latestBriefingDate = latestBriefingDate,
                                                    briefingUnread = briefingUnread,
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
                                                // v2.x: 伙伴横排 — 以指定助手开新聊天并进入聊天页
                                                onOpenAssistantChat = { id ->
                                                    viewModel.createNewSession(onReady = onOpenChat, assistantIdOverride = id)
                                                },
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
                                        LaunchedEffect(state.currentAssistant?.id, state.agentSessionId, state.isAgentMode, pendingAgentTask) {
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
                                            onOpenGroupChats = {
                                                scope.launch { pagerState.animateScrollToPage(2) }
                                            },
                                            leadingIcon = settingsIcon,
                                            leadingLabel = stringResource(R.string.home_settings_cd),
                                            onLeadingClick = onOpenSettings,
                                            onOpenSearch = openSearch,
                                            headerHost = agentHeaderHost,
                                            headerQuickActions = agentActions,
                                            headerRows = agentRows,
                                            headerToolRows = homeTools,
                                            profileOpen = agentProfileOpen,
                                            onProfileOpenChange = { agentProfileOpen = it },
                                            onOpenProfileDestination = onOpenAgentProfileDestination,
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
                                            onOpenWorkspace = onOpenWorkspace,
                                            onOpenMediaStudio = onOpenMediaStudio,
                                            isAgentMode = true,
                                            onHtmlPreview = onHtmlPreview,
                                            onOpenSkills = onOpenSkills,
                                            onOpenPromptTemplateManager = onOpenPromptTemplateManager,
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
                                            .padding(top = homeTopBarHeightDp)
                                            .consumeWindowInsets(consumeBottomBar),
                                    ) {
                                        GroupChatListScreen(
                                            onOpenChat = onOpenGroupChat,
                                            createRequested = createGroupRequested,
                                            onCreateRequestConsumed = { createGroupRequested = false },
                                            floatingDockClearance = bottomBarInset,
                                            classicHeader = {
                                                ClassicHomePageTitle(
                                                    stringResource(R.string.home_tab_group_chat),
                                                    modifier = Modifier.padding(
                                                        horizontal = MuseSpacing.xxl,
                                                        vertical = MuseSpacing.sm,
                                                    ),
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 顶部镂空三岛悬浮层：叠在 HorizontalPager 上方，Agent 页消息可直接滑到三颗按钮两侧镂空区
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .onSizeChanged { if (it.height > 0) homeTopBarHeightPx = it.height },
                    ) {
                        val isAgentTab = pagerState.currentPage == 1
                        if (!isAgentTab || botViewModel == null || !agentProfileOpen) {
                            Box(Modifier.statusBarsPadding().padding(top = MuseSpacing.xs)) {
                                val agentHeader = agentHeaderHost.content
                                if (isAgentTab && agentHeader != null) {
                                    Box(Modifier.onSizeChanged { agentHeaderHost.height = with(density) { it.height.toDp() } }) {
                                        agentHeader()
                                    }
                                } else {
                                    floatingTopBar()
                                }
                            }
                        }
                    }
                }

                // v1.41: 模型切换面板（在 Agent Tab 时同时同步 Agent 前台模型路由）
                if (showModelSheet) {
                    val isAgentTab = pagerState.currentPage == 1 && botViewModel != null
                    val sheetProviderId = if (isAgentTab) effectiveAgentProviderId else state.activeProviderId
                    val sheetModelId = if (isAgentTab) effectiveAgentModelId else state.selectedModelId
                    ModelSwitchSheet(
                        providers = state.providers,
                        activeProviderId = sheetProviderId,
                        selectedModelId = sheetModelId,
                        onPickProvider = { pid ->
                            viewModel.setActiveProvider(pid)
                            if (isAgentTab && botViewModel != null) {
                                val firstModel = state.providers.firstOrNull { it.id == pid }?.models?.firstOrNull()?.id
                                if (!firstModel.isNullOrBlank()) {
                                    botViewModel.setModelRoute(AgentModelRouter.Role.FOREGROUND, pid, firstModel)
                                } else {
                                    botViewModel.clearModelRoute(AgentModelRouter.Role.FOREGROUND)
                                }
                            }
                        },
                        onPickModel = { mid ->
                            viewModel.setSelectedModel(mid)
                            if (isAgentTab && botViewModel != null) {
                                val ownerProviderId = mid?.let { target ->
                                    state.providers.firstOrNull { it.id == sheetProviderId && it.models.any { m -> m.id == target } }?.id
                                        ?: state.providers.firstOrNull { it.models.any { m -> m.id == target } }?.id
                                } ?: sheetProviderId
                                if (!mid.isNullOrBlank() && !ownerProviderId.isNullOrBlank()) {
                                    botViewModel.setModelRoute(AgentModelRouter.Role.FOREGROUND, ownerProviderId, mid)
                                } else {
                                    botViewModel.clearModelRoute(AgentModelRouter.Role.FOREGROUND)
                                }
                            }
                        },
                        onRefreshModels = viewModel::refreshModels,
                        isFetchingModels = state.isFetchingModels,
                        fetchModelsError = state.fetchModelsError,
                        onDismiss = { showModelSheet = false },
                    )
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
}

@Composable
internal fun UpdateAvailableBanner(
    release: UpdateChecker.ReleaseInfo,
    onClose: () -> Unit,
    onOpenDownloadPage: () -> Unit,
) {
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
