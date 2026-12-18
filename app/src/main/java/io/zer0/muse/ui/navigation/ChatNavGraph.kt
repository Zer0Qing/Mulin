package io.zer0.muse.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.toRoute
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.feature.FeatureFlags
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.session.folderDisplayPath
import io.zer0.muse.ui.agentbot.AgentProfileDestination
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.agentbot.AgentMessageHandoffRouteHost
import io.zer0.muse.ui.chat.ChatListScreen
import io.zer0.muse.ui.chat.ChatScreen
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.effectiveChatSessionId
import io.zer0.muse.ui.chat.homeShortcutCommands
import io.zer0.muse.ui.common.animation.LocalMuseAnimatedVisibilityScope
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.media.WindowWidthClass
import io.zer0.muse.ui.common.media.rememberWindowWidthClass
import io.zer0.muse.ui.groupchat.ArchivedGroupChatsScreen
import io.zer0.muse.ui.groupchat.GroupChatViewModel
import io.zer0.muse.ui.quicknotes.QuickNotesScreen
import io.zer0.muse.ui.quicknotes.QuickNotesViewModel
import io.zer0.muse.ui.screen.ArchivedChatsScreen
import io.zer0.muse.ui.screen.DrawerDestination
import io.zer0.muse.ui.screen.FolderDetailScreen
import io.zer0.muse.ui.screen.HomeScreen
import io.zer0.muse.ui.screen.RecentlyDeletedScreen
import io.zer0.muse.ui.screen.SearchScreen
import io.zer0.muse.ui.settings.AppearanceSection
import io.zer0.muse.ui.settings.LanguageChoiceDialog
import io.zer0.muse.ui.settings.PromptTemplateManagerPage
import io.zer0.muse.ui.settings.SettingsDirectory
import io.zer0.muse.ui.settings.SettingsEntryAction
import io.zer0.muse.ui.settings.openSettingsResult
import io.zer0.muse.ui.settings.rememberSettingsActionHost
import io.zer0.muse.ui.theme.accentColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

/**
 * 聊天域 NavGraph — 包含首页、搜索、聊天详情、群聊详情、最近删除、快速记录、
 * 定时任务、Agent 私信、里程碑、表情包、翻译、HTML 预览共 12 个 composable。
 *
 * 从 MainActivity 抽取以解决后者过载问题(原 1804 行 → 目标 ≤ 800 行)。
 * 首页与所有二级页统一沿水平轴 push/pop，避免首页纵向退出与子页横向进入冲突。
 */
fun NavGraphBuilder.chatNavGraph(navController: NavHostController, sharedViewModel: ChatViewModel) {
    // 首页继承 NavHost 统一的水平 push/pop 转场，进入子页与返回首页保持同一轴向。
    composable<HomeRoute> { backStackEntry ->
        CompositionLocalProvider(LocalMuseAnimatedVisibilityScope provides this) {
            val openRecent = remember(backStackEntry) {
                backStackEntry.savedStateHandle.remove<Boolean>(OPEN_RECENT_SESSIONS) == true
            }
            HomeScreen(
                openRecentSessions = openRecent,
                onOpenBriefing = { navController.navigateSingleTop(DailyBriefingRoute) },
                onOpenDrawerDestination = navController::openDrawerDestination,
                onOpenSettings = { navController.navigateSingleTop(SettingsRoute) },
                onOpenAssistants = { navController.navigateSingleTop(AssistantsRoute) },
                onOpenScheduledTasks = { navController.navigateSingleTop(ScheduledTasksRoute) },
                onOpenQuickNotes = { navController.navigateSingleTop(QuickNotesRoute) },
                onOpenQuickTranslate = { navController.navigateSingleTop(TranslateRoute) },
                onOpenKnowledgeBase = { navController.navigateSingleTop(KnowledgeRoute) },
                onOpenMemory = { navController.navigateSingleTop(MemoryRoute) },
                onOpenMediaStudio = { navController.navigateSingleTop(MediaStudioRoute) },
                onOpenMiniPhone = { navController.navigateSingleTop(MiniPhoneRoute) },
                // v0.27: 点击任务项 / 新建任务 → push 到独立聊天详情页(右滑入场,滑动式 push 过渡)
                onOpenChat = {
                    if (navController.currentBackStackEntry == backStackEntry) navController.navigateSingleTop(ChatDetailRoute)
                },
                onOpenSearch = { query ->
                    sharedViewModel.switchSearchTab(0)
                    sharedViewModel.updateSearchQuery(query.trim())
                    navController.navigateSingleTop(SearchRoute)
                },
                onOpenWorkspace = { path -> navController.navigateSingleTop(WorkspaceRoute(path)) },
                onOpenArtifactCenter = { navController.navigateSingleTop(ArtifactCenterRoute) },
                // v1.30: 群聊卡片点击 → 群聊详情页(右滑入场)
                onOpenCollaboration = { teamId -> navController.navigateSingleTop(SettingsMultiAgentRoute(teamId)) },
                onOpenAgentInbox = { navController.navigateSingleTop(UserInboxRoute) },
                onOpenGroupChat = { chatId ->
                    navController.navigateSingleTop(GroupChatDetailRoute(chatId))
                },
                onOpenRecentlyDeleted = { navController.navigateSingleTop(RecentlyDeletedRoute) },
                onOpenArchivedChats = { navController.navigateSingleTop(ArchivedChatsRoute) },
                onOpenArchivedGroupChats = { navController.navigateSingleTop(ArchivedGroupChatsRoute) },
                onOpenFolder = { id -> navController.navigateSingleTop(FolderDetailRoute(id)) },
                // HTML/SVG 代码块全屏预览:通过 HtmlPreviewStore 中转 ID 跳转，避免 SavedState 超限
                onHtmlPreview = { html ->
                    navController.navigateSingleTop(
                        HtmlPreviewRoute(io.zer0.muse.ui.screen.HtmlPreviewStore.put(navController.context, html)),
                    )
                },
                onOpenSkills = { navController.navigateSingleTop(SkillsRoute) },
                onOpenPromptTemplateManager = { navController.navigateSingleTop(PromptTemplateManagerRoute) },
                // 首页与 Agent Tab 的「未配置模型」横幅要靠它给出可点的自救出口。
                onOpenProviderSettings = { navController.navigateSingleTop(SettingsModelRoute) },
                onOpenMcpSettings = { navController.openMcpSettings(it) },
                onOpenAgentHandoff = { assistantId ->
                    navController.navigateSingleTop(AgentMessageHandoffRoute(assistantId))
                },
                onOpenRuntimeInstall = { navController.navigateSingleTop(SettingsRuntimeRoute) },
                onOpenAgentProfileDestination = navController::openAgentProfileDestination,
            )
        } // 关闭共享元素作用域注入（目的地级 AnimatedVisibilityScope，见 F2 基建）
    }
    // v0.45: 独立全局搜索页(从首页右上角搜索按钮进入)
    composable<SearchRoute> { backStackEntry ->
        val settingsActionHost = rememberSettingsActionHost()
        var choosingLanguage by rememberSaveable { mutableStateOf(false) }
        val shortcuts = homeShortcutCommands(
            onNewChat = {
                sharedViewModel.createNewSession(onReady = {
                    if (navController.currentBackStackEntry == backStackEntry) navController.navigateSingleTop(ChatDetailRoute)
                })
            },
            onOpenSettings = { navController.navigateSingleTop(SettingsRoute) },
            onOpenSearch = {
                sharedViewModel.clearSearch()
                sharedViewModel.switchSearchTab(0)
            },
        )
        SearchScreen(
            includeLibraryInAll = true,
            onOpenGroupChat = { id -> navController.navigateSingleTop(GroupChatDetailRoute(id)) },
            onOpenGroupMessage = { id, messageId, query ->
                if (navController.currentBackStackEntry === backStackEntry) {
                    navController.navigateSingleTop(GroupChatDetailRoute(id, messageId, query))
                }
            },
            onOpenFavorite = { id ->
                if (navController.currentBackStackEntry === backStackEntry) {
                    navController.navigateSingleTop(FavoriteDetailRoute(id))
                }
            },
            onBack = { navController.popBackStackSafe() },
            onOpenSession = { sessionId -> sharedViewModel.openSearchResult(sessionId) },
            onOpenMessage = { sessionId, messageId, query -> sharedViewModel.openSearchResult(sessionId, messageId, query) },
            onConversationOpened = {
                if (navController.currentBackStackEntry == backStackEntry) navController.navigateSingleTop(ChatDetailRoute)
            },
            onOpenKnowledge = { documentId, query ->
                navController.navigateSingleTop(KnowledgeSearchMatchRoute(documentId, query))
            },
            onOpenPlugin = { navController.navigateSingleTop(it) },
            onOpenTask = { navController.navigateSingleTop(ScheduledTaskRoute(it)) },
            onOpenMcp = { navController.navigateSingleTop(McpServerSettingsRoute(it)) },
            viewModel = sharedViewModel,
            shortcuts = shortcuts,
            onOpenSetting = { record ->
                when (val action = record.action) {
                    is SettingsEntryAction.Navigate -> {
                        if (action.route == SettingsAppearanceSectionRoute(AppearanceSection.LANGUAGE.name)) {
                            choosingLanguage = true
                        } else {
                            navController.openSettingsResult(action, record.titleRes)
                        }
                    }
                    is SettingsEntryAction.Toggle -> navController.navigateSingleTop(SettingsDirectory.route(record.group, record.entryId))
                    is SettingsEntryAction.Action -> settingsActionHost.run(action.id)
                }
            },
        )
        if (choosingLanguage) {
            val settings: SettingsRepository = koinInject()
            val language by settings.languageFlow.collectAsStateWithLifecycle(initialValue = settings.getLanguageSync())
            LanguageChoiceDialog(settings, language, onClose = { choosingLanguage = false })
        }
    }
    composable<DailyBriefingRoute> { entry ->
        io.zer0.muse.ui.common.DailyBriefingScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenMemorySettings = {
                if (navController.currentBackStackEntry === entry) {
                    navController.navigateSingleTop(SettingsMemoryConfigRoute)
                }
            },
            onOpenScheduleSettings = {
                if (navController.currentBackStackEntry === entry) {
                    navController.navigateSingleTop(KeepAliveSettingsRoute)
                }
            },
            onOpenConversation = { sessionId, messageId, continuation, canOpen ->
                val opened = navController.currentBackStackEntry == entry && canOpen() &&
                    navController.currentBackStackEntry == entry && sharedViewModel.openSearchResult(sessionId, messageId)
                val authorized = opened && canOpen() && navController.currentBackStackEntry == entry
                if (authorized && continuation != null) {
                    sharedViewModel.prefillBriefingDraft(continuation, sessionId) {
                        navController.currentBackStackEntry == entry
                    }
                }
                val ready = authorized && navController.currentBackStackEntry == entry
                if (ready) navController.navigateSingleTop(ChatDetailRoute)
                if (opened && !ready && messageId != null) sharedViewModel.cancelMessageLocation()
                ready
            },
            onOpenDiscussion = discussion@{ sessionId, draft, canOpen ->
                val generation = ProcessWriteGate.generation
                fun routeIsCurrent() = navController.currentBackStackEntry === entry &&
                    !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
                if (draft.isBlank() || !routeIsCurrent() || !canOpen() || !routeIsCurrent() ||
                    !sharedViewModel.openSearchResult(sessionId)
                ) return@discussion false
                val owner = sharedViewModel.composerRecipient() ?: return@discussion false
                if (!routeIsCurrent() || !canOpen() || !routeIsCurrent() ||
                    sharedViewModel.composerRecipient() != owner
                ) return@discussion false
                val state = sharedViewModel.state.value
                if (effectiveChatSessionId(state) != sessionId || state.isSessionLocked) return@discussion false
                if (!state.hasDraft && state.input.isEmpty() && state.inputHistoryDraft == null &&
                    state.pendingDocuments.isEmpty() && state.pendingImages.isEmpty() &&
                    state.replyingTo == null && state.replyQuoteOverride == null && !state.isStreaming
                ) {
                    if (!sharedViewModel.applyChatDraft(draft, sessionId, state.isAgentMode, replaceInput = "")) {
                        return@discussion false
                    }
                }
                navController.navigateSingleTop(ChatDetailRoute)
                true
            },
        )
    }
    // v2.6.9: 常驻后台设置页
    composable<KeepAliveSettingsRoute> {
        io.zer0.muse.ui.settings.KeepAliveSettingsPage(
            onBack = { navController.popBackStackSafe() },
        )
    }

    if (io.zer0.muse.feature.FeatureFlags.MINI_PHONE || io.zer0.muse.feature.FeatureFlags.MINI_PHONE_PROFILE_ENTRY) {
        // 小手机入口：整页由 :miniphone 模块自绘，主 App 只提供路由。
        composable<MiniPhoneRoute> {
            io.zer0.muse.miniphone.ui.MiniPhoneRoot(
                darkTheme = io.zer0.muse.ui.theme.LocalIsDarkTheme.current,
                switchAccent = androidx.compose.material3.MaterialTheme.accentColors.accent,
            )
        }

        // 小手机聊天沿返回栈回到进入会话的页面。
        composable<MiniPhoneChatRoute> {
            ChatScreen(
                onOpenProviderSettings = { navController.navigateSingleTop(io.zer0.muse.ui.navigation.SettingsModelRoute) },
                onOpenMcpSettings = { navController.openMcpSettings(it) },
                onBack = { navController.popBackStackSafe() },
                surface = io.zer0.muse.ui.chat.ChatSurface.MINI_PHONE,
                viewModel = sharedViewModel,
                onHtmlPreview = { html ->
                    navController.navigateSingleTop(
                        HtmlPreviewRoute(io.zer0.muse.ui.screen.HtmlPreviewStore.put(navController.context, html)),
                    )
                },
            )
        }
    }
    // 归档聊天列表 — 从首页归档入口进入
    composable<ArchivedChatsRoute> {
        val state by sharedViewModel.state.collectAsStateWithLifecycle()
        ArchivedChatsScreen(
            sessions = state.archivedSessions,
            onBack = { navController.popBackStackSafe() },
            onChangeArchived = sharedViewModel::setSessionArchived,
            onOpenSession = sharedViewModel::openArchivedConversation,
            onSessionOpened = { navController.navigateSingleTop(ChatDetailRoute) },
            loading = state.isArchivedSessionsLoading,
            // ST-01: 归档会话加载失败错误态 + 重试
            error = state.archivedSessionsError,
            onRetry = { sharedViewModel.retryLoadArchivedSessions() },
        )
    }

    // 已归档群聊列表 — 2026-11-20 补齐(群聊归档后此前无任何恢复入口)
    composable<ArchivedGroupChatsRoute> {
        val groupChatViewModel: GroupChatViewModel = koinViewModel()
        val groupList by groupChatViewModel.archivedList.collectAsStateWithLifecycle()
        ArchivedGroupChatsScreen(
            list = groupList,
            onRetry = { groupChatViewModel.retryGroupList(archived = true) },
            onBack = { navController.popBackStackSafe() },
            onSetArchived = groupChatViewModel::setArchived,
            onDelete = groupChatViewModel::deleteChat,
            onOpenChat = { id -> navController.navigateSingleTop(GroupChatDetailRoute(id)) },
        )
    }

    // 文件夹独立详情页：点文件夹进来就是里面的对话（新建到此文件夹 / 添加已有对话 / 移出）。
    composable<FolderDetailRoute> { backStackEntry ->
        val folderId = backStackEntry.toRoute<FolderDetailRoute>().folderId
        val state by sharedViewModel.state.collectAsStateWithLifecycle()
        val folders = state.folders
        val foldersById = remember(folders) { folders.associateBy { it.id } }
        val folder = foldersById[folderId]
        val childFolders = remember(foldersById, folderId) {
            val ancestors = mutableSetOf<String>()
            var ancestorId: String? = folderId
            while (ancestorId != null && ancestors.add(ancestorId)) {
                ancestorId = foldersById[ancestorId]?.parentId
            }
            folders.filter { it.parentId == folderId && it.id !in ancestors }
        }
        val taskSessions = remember(state.sessions) { state.sessions.filterNot { it.externalA2aSession || it.isMiniPhone } }
        var createJob by remember { mutableStateOf<Job?>(null) }
        LaunchedEffect(createJob) {
            createJob?.join()
            createJob = null
        }
        FolderDetailScreen(
            folderName = folder?.name,
            parentPath = remember(folder?.parentId, foldersById) { folderDisplayPath(folder?.parentId, foldersById) },
            childFolders = childFolders,
            sessions = remember(taskSessions, folderId) { taskSessions.filter { it.folderId == folderId } },
            ungroupedSessions = remember(taskSessions) { taskSessions.filter { it.folderId.isNullOrEmpty() } },
            creatingSession = createJob != null,
            onBack = { navController.popBackStackSafe() },
            onOpenFolder = { childId ->
                if (navController.currentBackStackEntry == backStackEntry) navController.navigate(FolderDetailRoute(childId))
            },
            onOpenSession = { id -> sharedViewModel.openFolderConversation(id, folderId) },
            onSessionOpened = {
                if (navController.currentBackStackEntry == backStackEntry) navController.navigateSingleTop(ChatDetailRoute)
            },
            onCreateInFolder = {
                if (createJob == null) {
                    createJob = sharedViewModel.createNewSession(
                        folderId = folderId,
                        onReady = {
                            if (navController.currentBackStackEntry == backStackEntry) {
                                navController.navigateSingleTop(ChatDetailRoute)
                            }
                        },
                    )
                }
            },
            onAddSession = { id -> sharedViewModel.moveSessionToFolder(id, sourceFolderId = "", destinationFolderId = folderId) },
            onRemoveSession = { id -> sharedViewModel.moveSessionToFolder(id, sourceFolderId = folderId, destinationFolderId = null) },
        )
    }

    composable<AgentMessageHandoffRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<AgentMessageHandoffRoute>()
        val botViewModel: AgentBotViewModel? = if (FeatureFlags.AGENT_BOT) koinViewModel(viewModelStoreOwner = backStackEntry) else null
        AgentMessageHandoffRouteHost(
            entry = backStackEntry,
            targetAssistantId = route.assistantId,
            sharedViewModel = sharedViewModel,
            botViewModel = botViewModel,
            onBack = { navController.currentBackStackEntry === backStackEntry && navController.popBackStackSafe() },
            onHome = {
                if (navController.currentBackStackEntry !== backStackEntry) {
                    false
                } else {
                    sharedViewModel.leaveHandoffForHome()
                    navController.navigate(HomeRoute) {
                        popUpTo(navController.graph.id)
                        launchSingleTop = true
                    }
                    true
                }
            },
            onOpenSearch = { navController.navigateSingleTop(SearchRoute) },
            onOpenProfileDestination = { destination, assistantId ->
                if (navController.currentBackStackEntry == backStackEntry) {
                    navController.openAgentProfileDestination(destination, assistantId)
                }
            },
        )
    }
    // v0.27: 聊天详情页 — 从首页 push 进入,右滑入场 + 左滑返回(滑动式 push 过渡)
    // P1-4 平板适配:Expanded 模式下双列布局(左 ChatListScreen 40% + 右 ChatScreen 60%),
    //               Compact/Medium 保持单列 push/pop
    composable<ChatDetailRoute> {
        CompositionLocalProvider(LocalMuseAnimatedVisibilityScope provides this) {
            val state by sharedViewModel.state.collectAsStateWithLifecycle()
            val widthClass = rememberWindowWidthClass()
            if (widthClass == WindowWidthClass.Expanded) {
                val scope = rememberCoroutineScope()
                var selectedTask by remember { mutableStateOf<Job?>(null) }
                // P1-4: Expanded 双列布局 — 左列任务列表(40%) + 右列聊天(60%)
                Row(modifier = Modifier.fillMaxSize()) {
                    // 左列:任务列表(与 HomeScreen Tab 0 同源,共享 sharedViewModel.state)
                    Box(modifier = Modifier.weight(0.4f).fillMaxSize()) {
                        ChatListScreen(
                            sessions = state.sessions,
                            folders = state.folders,
                            currentSessionId = state.currentSessionId,
                            onSelect = { id ->
                                selectedTask?.cancel()
                                selectedTask = scope.launch {
                                    if (!sharedViewModel.openTaskConversation(id)) {
                                        MuseToast.show(navController.context.getString(R.string.chat_open_session_failed))
                                    }
                                }
                            },
                            onCreate = { sharedViewModel.createNewSession() },
                            actions = sharedViewModel.conversationListActions,
                            onCreateFolder = sharedViewModel::createFolder,
                            onRenameFolder = sharedViewModel::renameFolder,
                            onDeleteFolder = sharedViewModel::deleteFolder,
                            onMoveFolder = sharedViewModel::moveFolder,
                            onToggleFolderExpanded = sharedViewModel::toggleFolderExpanded,
                            onOpenFolder = { id -> navController.navigateSingleTop(FolderDetailRoute(id)) },
                            assistants = state.assistants,
                            onOpenAssistantChat = { id -> sharedViewModel.createNewSession(assistantIdOverride = id) },
                            currentAssistant = state.currentAssistant,
                            archivedSessions = state.archivedSessions,
                            onEditTaskSessions = sharedViewModel::editTaskSessions,
                            onOpenArchivedChats = { navController.navigateSingleTop(ArchivedChatsRoute) },
                            onOpenScheduledTasks = { navController.navigateSingleTop(ScheduledTasksRoute) },
                            onOpenQuickNotes = { navController.navigateSingleTop(QuickNotesRoute) },
                            onOpenQuickTranslate = { navController.navigateSingleTop(TranslateRoute) },
                            onOpenKnowledgeBase = { navController.navigateSingleTop(KnowledgeRoute) },
                            onOpenRecentlyDeleted = { navController.navigateSingleTop(RecentlyDeletedRoute) },
                            onOpenAssistants = { navController.navigateSingleTop(AssistantsRoute) },
                            isSessionsLoading = state.isSessionsLoading,
                            sessionsError = state.sessionsError,
                            onRetryLoadSessions = sharedViewModel::retryLoadSessions,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    // 右列:聊天页(onBack=null,列表常驻无需返回按钮)
                    Box(modifier = Modifier.weight(0.6f).fillMaxSize()) {
                        ChatScreen(
                            onOpenProviderSettings = { navController.navigateSingleTop(io.zer0.muse.ui.navigation.SettingsModelRoute) },
                            onOpenMcpSettings = { navController.openMcpSettings(it) },
                            onOpenAgentHandoff = { assistantId ->
                                navController.navigateSingleTop(AgentMessageHandoffRoute(assistantId))
                            },
                            onOpenAssistants = { navController.navigateSingleTop(AssistantsRoute) },
                            onBack = null,
                            isAgentMode = state.isAgentMode,
                            viewModel = sharedViewModel,
                            onHtmlPreview = { html ->
                                navController.navigateSingleTop(
                                    HtmlPreviewRoute(io.zer0.muse.ui.screen.HtmlPreviewStore.put(navController.context, html)),
                                )
                            },
                            onOpenSkills = { navController.navigateSingleTop(SkillsRoute) },
                            onOpenWorkspace = { path -> navController.navigateSingleTop(WorkspaceRoute(path)) },
                            onOpenPromptTemplateManager = { navController.navigateSingleTop(PromptTemplateManagerRoute) },
                            onOpenMediaStudio = { navController.navigateSingleTop(MediaStudioRoute) },
                        )
                    }
                }
            } else {
                ChatScreen(
                    onOpenProviderSettings = { navController.navigateSingleTop(io.zer0.muse.ui.navigation.SettingsModelRoute) },
                    onOpenMcpSettings = { navController.openMcpSettings(it) },
                    onOpenAgentHandoff = { assistantId ->
                        navController.navigateSingleTop(AgentMessageHandoffRoute(assistantId))
                    },
                    onOpenAssistants = { navController.navigateSingleTop(AssistantsRoute) },
                    onBack = {
                        // 退出对话时触发 AI 摘要命名(仅当标题仍为默认值且有至少一轮完整对话)
                        val currentSessionId = sharedViewModel.state.value.currentSessionId
                        if (!sharedViewModel.state.value.isAgentMode && currentSessionId != null) {
                            sharedViewModel.autoTitleOnExit(currentSessionId)
                        }
                        if (sharedViewModel.state.value.isAgentMode) {
                            sharedViewModel.setAgentMode(false)
                        }
                        navController.popBackStackSafe()
                    },
                    isAgentMode = state.isAgentMode,
                    // HTML/SVG 代码块全屏预览:通过 HtmlPreviewStore 中转 ID 跳转，避免 SavedState 超限
                    onHtmlPreview = { html ->
                        navController.navigateSingleTop(
                            HtmlPreviewRoute(io.zer0.muse.ui.screen.HtmlPreviewStore.put(navController.context, html)),
                        )
                    },
                    onOpenSkills = { navController.navigateSingleTop(SkillsRoute) },
                    onOpenWorkspace = { path -> navController.navigateSingleTop(WorkspaceRoute(path)) },
                    onOpenPromptTemplateManager = { navController.navigateSingleTop(PromptTemplateManagerRoute) },
                    onOpenMediaStudio = { navController.navigateSingleTop(MediaStudioRoute) },
                )
            }
        } // 关闭共享元素作用域注入
    }
    // v1.30: 群聊详情页 — 从群聊列表 push 进入,右滑入场 + 左滑返回
    // B0-07: 提示词模板管理页(从聊天/群聊模板弹窗进入)
    composable<PromptTemplateManagerRoute> {
        PromptTemplateManagerPage(
            onBack = { navController.popBackStackSafe() },
        )
    }
    composable<GroupChatDetailRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<GroupChatDetailRoute>()
        io.zer0.muse.ui.groupchat.GroupChatDetailScreen(
            chatId = route.chatId,
            initialMessageId = route.messageId,
            initialSearchQuery = route.query,
            onBack = { navController.popBackStackSafe() },
            // HTML/SVG 代码块全屏预览:通过 HtmlPreviewStore 中转 ID 跳转，避免 SavedState 超限
            onHtmlPreview = { html ->
                navController.navigateSingleTop(
                    HtmlPreviewRoute(io.zer0.muse.ui.screen.HtmlPreviewStore.put(navController.context, html)),
                )
            },
            onOpenPromptTemplateManager = { navController.navigateSingleTop(PromptTemplateManagerRoute) },
            onOpenKnowledgeDocument = { documentId -> navController.navigateSingleTop(KnowledgeDocumentRoute(documentId)) },
            onOpenKnowledgeLibrary = { navController.navigateSingleTop(KnowledgeRoute) },
            onOpenSkills = { navController.navigateSingleTop(SkillsRoute) },
            // v1.0.72: 编辑助手供应商 → 模型与服务设置页
            onEditAssistantProvider = { navController.navigateSingleTop(io.zer0.muse.ui.navigation.SettingsModelRoute) },
        )
    }
    // 定时任务(首页大方块入口)
    composable<ScheduledTasksRoute> {
        io.zer0.muse.ui.schedule.ScheduledTasksScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenModels = { navController.navigateSingleTop(SettingsModelRoute) },
            onOpenReminderHistory = { navController.navigateSingleTop(ReminderHistoryRoute()) },
        )
    }
    composable<ReminderHistoryRoute> { entry ->
        io.zer0.muse.ui.schedule.ReminderHistoryScreen(
            selectedId = entry.toRoute<ReminderHistoryRoute>().selectedId,
            onBack = { navController.popBackStackSafe() },
        )
    }
    composable<ScheduledTaskRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<ScheduledTaskRoute>()
        io.zer0.muse.ui.schedule.ScheduledTasksScreen(
            onBack = { navController.popBackStackSafe() },
            initialTaskId = route.taskId,
            initialExecutionId = route.executionId,
            onOpenModels = { navController.navigateSingleTop(SettingsModelRoute) },
        )
    }
    // v1.136: 快速记录(首页大方块入口替代原知识库)
    // v1.0.17: 改用 QuickNotesViewModel(Room 持久化 + 回收站),替代 QuickNoteStore
    composable<QuickNotesRoute> { backStackEntry ->
        val quickNotesViewModel: QuickNotesViewModel = koinViewModel()
        QuickNotesScreen(
            onBack = { navController.popBackStackSafe() },
            viewModel = quickNotesViewModel,
            onOpenScheduledTask = { id -> navController.navigateSingleTop(ScheduledTaskRoute(id)) },
            chatActions = navController.rememberSendQuickNote(backStackEntry, sharedViewModel),
        )
    }
    // 通知点击:打开指定快速记录并展开正文。
    composable<QuickNoteRoute> { backStackEntry ->
        val route = backStackEntry.toRoute<QuickNoteRoute>()
        val quickNotesViewModel: QuickNotesViewModel = koinViewModel()
        QuickNotesScreen(
            onBack = { navController.popBackStackSafe() },
            viewModel = quickNotesViewModel,
            initialNoteId = route.noteId,
            onOpenScheduledTask = { id -> navController.navigateSingleTop(ScheduledTaskRoute(id)) },
            chatActions = navController.rememberSendQuickNote(backStackEntry, sharedViewModel),
        )
    }
    composable<UserInboxRoute> {
        io.zer0.muse.ui.agentdm.UserInboxScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenMessage = { navController.navigateSingleTop(UserInboxMessageRoute(it)) },
        )
    }
    composable<UserInboxMessageRoute> { entry ->
        val message = entry.toRoute<UserInboxMessageRoute>()
        io.zer0.muse.ui.agentdm.UserInboxMessageScreen(
            id = message.id,
            onBack = { navController.popBackStackSafe() },
            onOpenConversation = { sessionId, messageId ->
                val opened = navController.currentBackStackEntry == entry && sharedViewModel.openSearchResult(sessionId, messageId)
                if (opened && navController.currentBackStackEntry == entry) navController.navigateSingleTop(ChatDetailRoute)
                opened
            },
            onOpenScheduledExecution = { taskId, executionId ->
                navController.navigateSingleTop(ScheduledTaskRoute(taskId, executionId))
            },
            onOpenTask = { taskId, originSessionId ->
                val opened = navController.currentBackStackEntry == entry && sharedViewModel.openAgentTaskFromInbox(originSessionId, taskId)
                if (opened && navController.currentBackStackEntry == entry && !navController.popBackStack(HomeRoute, inclusive = false)) {
                    navController.navigateSingleTop(HomeRoute)
                }
                opened
            },
        )
    }

    // v1.126: Agent 私信收件箱(从 Agent 设置页进入)
    composable<AgentDmRoute> { entry ->
        io.zer0.muse.ui.agentdm.AgentDmScreen(
            onBack = { navController.popBackStackSafe() },
            onOpenTask = { taskId, originSessionId ->
                val opened = navController.currentBackStackEntry == entry && sharedViewModel.openAgentTaskFromInbox(originSessionId, taskId)
                if (opened && navController.currentBackStackEntry == entry && !navController.popBackStack(HomeRoute, inclusive = false)) {
                    navController.navigateSingleTop(HomeRoute)
                }
                opened
            },
        )
    }
    // v1.127: 表情包管理页
    // v1.97 gap8: 独立翻译页(设置 → 工具 → AI 翻译)
    composable<TranslateRoute> { backStackEntry ->
        var openDraftJob by remember { mutableStateOf<Job?>(null) }
        LaunchedEffect(openDraftJob) {
            openDraftJob?.join()
            openDraftJob = null
        }
        io.zer0.muse.ui.translate.TranslateScreen(
            onBack = { navController.popBackStackSafe() },
            openingChat = openDraftJob != null,
            onSendToNewChat = { text ->
                if (openDraftJob == null) {
                    openDraftJob = sharedViewModel.createChatDraft(text) {
                        if (navController.currentBackStackEntry == backStackEntry) {
                            navController.navigateSingleTop(ChatDetailRoute)
                        }
                    }
                }
            },
        )
    }
    // v2.0: 最近删除页(从 ChatListScreen 进入)
    composable<RecentlyDeletedRoute> {
        RecentlyDeletedScreen(
            onBack = { navController.popBackStackSafe() },
        )
    }
    // HTML 全屏预览页 — 从消息气泡内 HTML/SVG 代码块入口进入
    // 类型安全路由直接传递原始 HTML，无需 URL 编码
    composable<HtmlPreviewRoute> { backStackEntry ->
        val previewId = backStackEntry.toRoute<HtmlPreviewRoute>().previewId
        io.zer0.muse.ui.screen.HtmlPreviewByIdScreen(
            previewId = previewId,
            onBack = { navController.popBackStackSafe() },
        )
    }
}

private fun NavHostController.openAgentProfileDestination(destination: AgentProfileDestination, assistantId: String) {
    when (destination) {
        AgentProfileDestination.CHANNELS -> navigateSingleTop(ChannelSettingsRoute)
        AgentProfileDestination.MINI_PHONE -> navigateSingleTop(MiniPhoneRoute)
        AgentProfileDestination.MCP -> openMcpSettings(null)
        AgentProfileDestination.EXTENSIONS -> navigateSingleTop(AssistantExtensionsRoute(assistantId))
        AgentProfileDestination.MEMORY -> navigateSingleTop(AssistantMemoryRoute(assistantId))
        AgentProfileDestination.KNOWLEDGE -> navigateSingleTop(KnowledgeRoute)
        AgentProfileDestination.PLUGINS -> navigateSingleTop(PluginManageRoute)
        AgentProfileDestination.APPROVALS -> navigateSingleTop(ToolsSettingsRoute)
        AgentProfileDestination.PERMISSIONS -> navigateSingleTop(SettingsPermissionWizardRoute)
        AgentProfileDestination.ASSISTANT_SETTINGS -> navigateSingleTop(AssistantDetailRoute(assistantId))
    }
}

private fun androidx.navigation.NavHostController.openMcpSettings(serverId: String?) {
    if (serverId == null) {
        navigateSingleTop(SettingsMcpRoute)
    } else {
        navigateSingleTop(McpServerSettingsRoute(serverId))
    }
}

internal fun NavHostController.openDrawerDestination(destination: DrawerDestination) {
    when (destination) {
        DrawerDestination.PROFILE -> navigateSingleTop(UserProfileEditRoute)
        DrawerDestination.FAVORITES -> navigateSingleTop(FavoritesRoute)
        DrawerDestination.ASSISTANT_RESOURCES -> navigateSingleTop(SettingsAssistantResourcesRoute)
        DrawerDestination.TOOLS -> navigateSingleTop(ToolsScreenRoute)
        DrawerDestination.EXTENSIONS -> navigateSingleTop(ConnectionCenterRoute)
        DrawerDestination.CONNECTORS -> navigateSingleTop(ConnectorSettingsRoute)
        DrawerDestination.CONNECTION_SERVICE -> navigateSingleTop(SettingsWebAccessRoute)
        DrawerDestination.DESKTOP_PET -> navigateSingleTop(SettingsDesktopPetRoute())
    }
}

internal const val OPEN_RECENT_SESSIONS = "home.open_recent_sessions"

// 只保存栈中是否含交办页，不能依据进程重启后同名会话恢复搜索详情或交办请求。
private class ConversationNavigationState : ViewModel() {
    var initialized = false
    var stackKey: String? = null
}

@androidx.compose.runtime.Composable
internal fun rememberConversationNavigation(sharedViewModel: ChatViewModel): NavHostController {
    val state = viewModel { ConversationNavigationState() }
    var activeHandoff by rememberSaveable { mutableStateOf(false) }
    var previousKey by rememberSaveable { mutableStateOf("") }
    if (!state.initialized) {
        state.initialized = true
        state.stackKey = if (activeHandoff) {
            sharedViewModel.leaveHandoffForHome()
            java.util.UUID.randomUUID().toString()
        } else previousKey
    }
    val controller = androidx.compose.runtime.key(state.stackKey) { rememberNavController() }
    androidx.compose.runtime.SideEffect { previousKey = state.stackKey.orEmpty() }
    androidx.compose.runtime.DisposableEffect(controller) {
        val listener = androidx.navigation.NavController.OnDestinationChangedListener { nav, destination, _ ->
            if (destination.hasRoute<AgentMessageHandoffRoute>()) {
                activeHandoff = true
            } else if (activeHandoff) {
                activeHandoff = try {
                    nav.getBackStackEntry<AgentMessageHandoffRoute>()
                    true
                } catch (missing: IllegalArgumentException) {
                    // 最后一张交办页出栈后，普通页面恢复原有保存行为。
                    false
                }
            }
        }
        controller.addOnDestinationChangedListener(listener)
        onDispose { controller.removeOnDestinationChangedListener(listener) }
    }
    return controller
}
