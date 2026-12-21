package io.zer0.muse.ui.screen

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Transition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.HomeLaunchPreferences
import io.zer0.muse.data.PageDisplaySettings
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantOpeningOwner
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.feature.FeatureFlags
import io.zer0.muse.ui.agentbot.AgentBotScreen
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.agentbot.AgentChatHistoryDialog
import io.zer0.muse.ui.agentbot.AgentProfileDestination
import io.zer0.muse.ui.agentbot.AgentForegroundModelPicker
import io.zer0.muse.ui.agentbot.AgentWorkbenchTab
import io.zer0.muse.ui.chat.ChatConversationMenuState
import io.zer0.muse.ui.chat.ChatMoreMenuButton
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.chat.ChatScreen
import io.zer0.muse.ui.chat.ChatSurface
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.CommandPalette
import io.zer0.muse.ui.chat.ConversationModelPicker
import io.zer0.muse.ui.chat.WorkspaceQuickPickDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.DesktopShortcuts
import io.zer0.muse.ui.common.media.rememberDesktopShortcutsEnabled
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.groupchat.GroupChatListScreen
import io.zer0.muse.ui.theme.GlassIsland
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LocalLayerBackdrop
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseDrawerSizes
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseFloatingIslandSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.update.AppUpdateDownloadState
import io.zer0.muse.update.AppUpdateManager
import io.zer0.muse.update.AppUpdateSelector
import io.zer0.muse.update.UpdateChecker
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.ui.update.HomeAppUpdateCard
import io.zer0.muse.ui.update.InAppUpdateSheetDialog
import io.zer0.muse.ui.update.rememberInstallPermissionGuide
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

internal enum class DrawerHomeCanvas {
    AGENT,
    TASK,
    GROUP_CHATS,
}

@Composable
private fun DrawerHomeUpdateBanner(release: UpdateChecker.ReleaseInfo, context: Context, onClose: () -> Unit) {
    val openDownloadPage: () -> Unit = {
        val intent = UpdateNotifier.buildOfficialDownloadIntent()
        runCatching {
            ShareIntentHelper.startChooserSafely(context, intent)
        }.onFailure { Logger.w("DrawerHomeScreen", "startActivity failed: ${it.message}") }
    }
    UpdateAvailableBanner(
        release = release,
        onClose = onClose,
        onOpenDownloadPage = openDownloadPage,
    )
}

private data class DrawerHomeCanvasState(
    val activeCanvas: DrawerHomeCanvas,
    val botViewModel: AgentBotViewModel?,
    val assistantName: String,
    val avatarUri: String?,
    val providers: List<io.zer0.ai.core.ProviderConfig>,
    val externalWorkbenchTab: AgentWorkbenchTab?,
    val chatViewModel: ChatViewModel,
)

private data class DrawerHomeAgentActions(
    val onOpenModel: () -> Unit,
    val onOpenProviderSettings: () -> Unit,
    val onOpenRuntimeInstall: () -> Unit,
    val profileOpen: Boolean,
    val onProfileOpenChange: (Boolean) -> Unit,
    val onOpenProfileDestination: (AgentProfileDestination, String) -> Unit,
    val onOpenAssistantChannels: ((String, Long) -> Unit)?,
    val onOpenDrawer: () -> Unit,
    val briefingUnread: Boolean,
    val briefingUnreadCount: Int = 0,
    val latestBriefingDate: String? = null,
    val onOpenBriefing: () -> Unit = {},
    val homeTranscriptActive: Boolean,
    val onOpenWorkspace: () -> Unit,
    val onOpenSearch: () -> Unit,
    val headerQuickActions: List<ChatQuickAction>,
    val headerRows: List<ChatMoreRow>,
    val headerToolRows: List<ChatMoreRow>,
    val onOpenMcpConnections: (() -> Unit)?,
    val onOpenArtifactCenter: (() -> Unit)?,
    val onSwitchAssistant: (String) -> Unit,
    val onOpenGroupChats: () -> Unit,
    val onOpenCollaboration: ((teamId: String?) -> Unit)?,
    val onOpenAgentInbox: (() -> Unit)?,
    val onOpenGroupChat: (String) -> Unit,
    val onExternalWorkbenchTabConsumed: () -> Unit,
)

private data class DrawerHomeChatActions(
    val onOpenAssistants: () -> Unit,
    val onOpenProviderSettings: () -> Unit,
    val onOpenMcpSettings: ((String?) -> Unit)?,
    val onOpenAgentHandoff: ((String) -> Unit)?,
    val onHtmlPreview: (String) -> Unit,
    val onOpenSkills: () -> Unit,
    val onOpenWorkspace: (String?) -> Unit,
    val onOpenPromptTemplateManager: () -> Unit,
    val onOpenMediaStudio: () -> Unit,
)

@Composable
private fun DrawerHomeCanvas(
    state: DrawerHomeCanvasState,
    agentActions: DrawerHomeAgentActions,
    chatActions: DrawerHomeChatActions,
    conversationMenu: ChatConversationMenuState?,
) {
    when (state.activeCanvas) {
        DrawerHomeCanvas.AGENT -> {
            if (state.botViewModel != null) {
                AgentBotScreen(
                    viewModel = state.botViewModel,
                    assistantName = state.assistantName,
                    avatarUri = state.avatarUri,
                    providers = state.providers,
                    onOpenModel = agentActions.onOpenModel,
                    onOpenProviderSettings = agentActions.onOpenProviderSettings,
                    onOpenRuntimeInstall = agentActions.onOpenRuntimeInstall,
                    onOpenMcpConnections = agentActions.onOpenMcpConnections,
                    onOpenArtifactCenter = agentActions.onOpenArtifactCenter,
                    onSwitchAssistant = agentActions.onSwitchAssistant,
                    onOpenGroupChats = agentActions.onOpenGroupChats,
                    onOpenCollaboration = agentActions.onOpenCollaboration,
                    onOpenAgentInbox = agentActions.onOpenAgentInbox,
                    onOpenBriefing = agentActions.onOpenBriefing,
                    briefingUnreadCount = agentActions.briefingUnreadCount,
                    latestBriefingDate = agentActions.latestBriefingDate,
                    leadingIcon = MuseIcons.menu,
                    leadingLabel = stringResource(
                        if (agentActions.briefingUnread) R.string.daily_briefing_open_drawer_unread else R.string.home_drawer_open_cd,
                    ),
                    leadingUnread = agentActions.briefingUnread,
                    homeTranscriptActive = agentActions.homeTranscriptActive,
                    onLeadingClick = agentActions.onOpenDrawer,
                    onOpenSearch = agentActions.onOpenSearch,
                    headerQuickActions = agentActions.headerQuickActions,
                    headerRows = agentActions.headerRows,
                    headerToolRows = agentActions.headerToolRows,
                    profileOpen = agentActions.profileOpen,
                    onProfileOpenChange = agentActions.onProfileOpenChange,
                    onOpenProfileDestination = agentActions.onOpenProfileDestination,
                    onOpenAssistantChannels = agentActions.onOpenAssistantChannels,
                    onOpenWorkspace = agentActions.onOpenWorkspace,
                    externalWorkbenchTab = state.externalWorkbenchTab,
                    onExternalWorkbenchTabConsumed = agentActions.onExternalWorkbenchTabConsumed,
                )
            } else {
                DrawerHomeChatCanvas(
                    surface = ChatSurface.AGENT,
                    state = state,
                    actions = chatActions,
                )
            }
        }
        DrawerHomeCanvas.TASK -> DrawerHomeChatCanvas(
            surface = ChatSurface.HOME_DRAWER_TASK,
            state = state,
            actions = chatActions,
            conversationMenu = conversationMenu,
        )
        DrawerHomeCanvas.GROUP_CHATS -> GroupChatListScreen(onOpenChat = agentActions.onOpenGroupChat)
    }
}

@Composable
private fun DrawerHomeChatCanvas(
    surface: ChatSurface,
    state: DrawerHomeCanvasState,
    actions: DrawerHomeChatActions,
    conversationMenu: ChatConversationMenuState? = null,
) {
    ChatScreen(
        onOpenAssistants = actions.onOpenAssistants,
        onOpenProviderSettings = actions.onOpenProviderSettings,
        onOpenMcpSettings = actions.onOpenMcpSettings,
        onOpenAgentHandoff = actions.onOpenAgentHandoff,
        surface = surface,
        externalConversationMenu = conversationMenu,
        viewModel = state.chatViewModel,
        onHtmlPreview = actions.onHtmlPreview,
        onOpenSkills = actions.onOpenSkills,
        onOpenWorkspace = actions.onOpenWorkspace,
        openWorkspaceDirectly = true,
        onOpenPromptTemplateManager = actions.onOpenPromptTemplateManager,
        onOpenMediaStudio = actions.onOpenMediaStudio,
        modifier = Modifier.fillMaxSize(),
    )
}

private val DrawerMaxWidth = 336.dp

internal fun Modifier.drawerHomeCanvasShift(
    motion: DrawerResumeMotion,
    direction: LayoutDirection,
    reducedMotion: Boolean,
): Modifier = graphicsLayer {
    val fraction = if (reducedMotion) 0f else motion.openness.value
    // Keep the settled opener center inside its hit area even while the drawer is leaving.
    val sign = if (direction == LayoutDirection.Ltr) 1f else -1f
    translationX = MuseSpacing.md.toPx() * fraction * sign
    val corner = MuseSpacing.xxl * fraction
    if (corner > MuseElevation.none) {
        shape = RoundedCornerShape(corner)
        clip = true
        shadowElevation = MuseElevation.high.toPx()
    } else {
        clip = false
        shadowElevation = 0f
    }
}

/**
 * 极简抽屉首页（打开即开聊 + 左侧滑抽屉中枢）。
 *
 * 与经典三页布局共享全部业务数据、导航回调与 Agent 能力，只在交互骨架上收敛为：
 * 顶栏提供当前对话和模型的上下文，抽屉优先展示会话与文件夹。
 */
@Composable
internal fun DrawerHomeScreen(
    launch: DrawerHomeLaunch,
    preferences: HomeLaunchPreferences,
    onOpenDrawerDestination: ((DrawerDestination) -> Unit)?,
    onOpenSettings: () -> Unit,
    onOpenAssistants: () -> Unit,
    onOpenScheduledTasks: () -> Unit,
    onOpenQuickNotes: () -> Unit,
    onOpenFolder: (String) -> Unit,
    onOpenQuickTranslate: () -> Unit,
    onOpenKnowledgeBase: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenMediaStudio: () -> Unit,
    onOpenSearch: (String) -> Unit,
    onOpenBriefing: () -> Unit = {},
    onOpenWorkspace: (String?) -> Unit,
    onOpenArtifactCenter: (() -> Unit)? = null,
    onOpenGroupChat: (String) -> Unit,
    onOpenCollaboration: ((teamId: String?) -> Unit)? = null,
    onOpenAgentInbox: (() -> Unit)? = null,
    onOpenArchivedChats: () -> Unit,
    onOpenRecentlyDeleted: () -> Unit,
    onOpenArchivedGroupChats: () -> Unit,
    onOpenMiniPhone: () -> Unit,
    onHtmlPreview: (String) -> Unit,
    onOpenSkills: () -> Unit,
    onOpenPromptTemplateManager: () -> Unit,
    onOpenProviderSettings: () -> Unit,
    onOpenMcpSettings: ((String?) -> Unit)? = null,
    onOpenAgentHandoff: ((String) -> Unit)? = null,
    onOpenRuntimeInstall: () -> Unit,
    onOpenAgentProfileDestination: (AgentProfileDestination, String) -> Unit = { _, _ -> },
    onOpenAssistantChannels: ((String, Long) -> Unit)? = null,
    viewModel: ChatViewModel,
    settings: SettingsRepository,
    openRecentSessions: Boolean = false,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val briefings by settings.dailyBriefingsForHomeFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val showBriefingMarkers by settings.appearance.pageDisplay.briefingUnreadMarkers
        .collectAsStateWithLifecycle(initialValue = PageDisplaySettings.DEFAULT_VISIBLE)
    val showDrawerModel by settings.appearance.pageDisplay.drawerTitleModelName
        .collectAsStateWithLifecycle(initialValue = PageDisplaySettings.Option.DRAWER_TITLE_MODEL_NAME.defaultVisible)
    val briefingUnread = showBriefingMarkers && briefings.any { !it.read }
    val desktopShortcutsEnabled = rememberDesktopShortcutsEnabled()
    val releaseJson by settings.latestReleaseInfoFlow.collectAsStateWithLifecycle(initialValue = null)
    val ignoredUpdateVersion by settings.ignoredUpdateVersionFlow.collectAsStateWithLifecycle(initialValue = null)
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
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val reducedMotion = MuseMotion.isReducedMotion()

    val botViewModel: AgentBotViewModel? = if (FeatureFlags.AGENT_BOT) {
        koinInject()
    } else {
        null
    }

    val pendingHomeTab by viewModel.pendingHomeTab.collectAsStateWithLifecycle()
    var selectedCanvas by launch.canvas
    val activeCanvas = pendingHomeTab?.let { drawerTarget(it, selectedCanvas) } ?: selectedCanvas
    val conversationMenu = remember(activeCanvas, state.currentSessionId) {
        if (activeCanvas == DrawerHomeCanvas.TASK) ChatConversationMenuState() else null
    }
    var agentProfileOpen by rememberSaveable { mutableStateOf(false) }
    var drawerOpen by rememberSaveable { mutableStateOf(openRecentSessions) }
    val drawerOpener = remember { FocusRequester() }
    var drawerOpenerCanvas by remember { mutableStateOf<DrawerHomeCanvas?>(null) }
    var restoreDrawerOpener by remember { mutableStateOf(false) }
    var resumedSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var drawerCanvasReturn by rememberSaveable { mutableStateOf(false) }
    var returnToDrawerArmed by rememberSaveable { mutableStateOf(false) }
    var taskSelection by remember { mutableStateOf<Job?>(null) }
    var drawerSearchQuery by rememberSaveable { mutableStateOf("") }
    var showModelSheet by remember { mutableStateOf(false) }
    var bannerDismissed by remember { mutableStateOf(false) }
    var showResources by rememberSaveable { mutableStateOf(false) }
    var showCommandPalette by rememberSaveable { mutableStateOf(false) }
    val historyAssistantId = state.currentAssistant?.id ?: "default"
    var showAgentChatHistory by remember(historyAssistantId, activeCanvas) { mutableStateOf(false) }
    var showWorkspacePick by rememberSaveable { mutableStateOf(false) }
    var requestedWorkbenchTab by rememberSaveable { mutableStateOf<AgentWorkbenchTab?>(null) }

    val pendingAgentTask by viewModel.pendingAgentTask.collectAsStateWithLifecycle()
    LaunchedEffect(pendingHomeTab) {
        val target = pendingHomeTab ?: return@LaunchedEffect
        taskSelection?.cancel()
        selectedCanvas = activeCanvas
        showResources = false
        showCommandPalette = false
        showModelSheet = false
        agentProfileOpen = false
        drawerOpen = target == ChatViewModel.RECENT_CONVERSATIONS
        if (drawerOpen) drawerSearchQuery = ""
        drawerCanvasReturn = false
        returnToDrawerArmed = false
        viewModel.consumePendingHomeTab()
    }

    LaunchedEffect(activeCanvas, pendingHomeTab) {
        if (pendingHomeTab == null && viewModel.pendingHomeTab.value == null) {
            viewModel.setAgentMode(activeCanvas == DrawerHomeCanvas.AGENT)
        }
    }

    val visibleRoom = if (state.isAgentMode) state.agentSessionId else state.currentSessionId
    val roomSpace = rememberSaveable(visibleRoom, state.isAgentMode) { preferences.spaceId }
    if (!drawerOpen && pendingHomeTab == null && roomSpace == preferences.spaceId &&
        activeCanvas != DrawerHomeCanvas.GROUP_CHATS && state.isAgentMode == (activeCanvas == DrawerHomeCanvas.AGENT)
    ) {
        RecordDrawerConversation(state, settings, roomSpace)
    }

    LaunchedEffect(drawerOpen) {
        if (!drawerOpen) {
            taskSelection?.cancel()
        }
    }
    LaunchedEffect(taskSelection) {
        val task = taskSelection ?: return@LaunchedEffect
        task.join()
        if (taskSelection === task) taskSelection = null
    }

    val enabledBot = state.currentAssistant?.takeIf { it.enabled }?.id
    LaunchedEffect(enabledBot, state.agentSessionId, state.isAgentMode, activeCanvas, pendingAgentTask) {
        if (botViewModel != null && activeCanvas == DrawerHomeCanvas.AGENT && state.isAgentMode) {
            botViewModel.bind(
                botId = enabledBot ?: return@LaunchedEffect,
                originSessionId = state.agentSessionId ?: return@LaunchedEffect,
                preserveBinding = true,
            )
            val target = pendingAgentTask
            if (activeCanvas == DrawerHomeCanvas.AGENT && target != null && target.sessionId == state.agentSessionId) {
                botViewModel.openTaskDetailsInSession(target.taskId, target.sessionId, target.decisionOnly)
                viewModel.consumePendingAgentTask(target)
            }
        }
    }

    val displayedModel = viewModel.modelPickerSelection(state).current
    val displayedModelName = remember(state.providers, displayedModel) {
        state.providers.firstOrNull { it.id == displayedModel?.providerId }
            ?.models?.firstOrNull { it.id == displayedModel?.modelId }?.name
            ?.takeIf(String::isNotBlank) ?: displayedModel?.modelId.orEmpty()
    }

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

    fun selectDrawerCanvas(canvas: DrawerHomeCanvas) {
        showResources = false
        selectedCanvas = canvas
        drawerOpen = false
        drawerCanvasReturn = true
        returnToDrawerArmed = false
    }

    val showTaskCanvas: () -> Unit = {
        taskSelection = null
        drawerOpen = false
        selectedCanvas = DrawerHomeCanvas.TASK
    }
    val openNewTaskCanvas: () -> Unit = {
        if (taskSelection?.isActive != true) {
            taskSelection = viewModel.createNewSession(onReady = {
                drawerCanvasReturn = drawerOpen
                resumedSessionId = null
                returnToDrawerArmed = false
                showTaskCanvas()
            })
        }
    }

    val openSessionInCanvas: (String) -> Unit = { sessionId ->
        taskSelection?.cancel()
        taskSelection = scope.launch {
            if (viewModel.openTaskConversation(sessionId)) {
                drawerCanvasReturn = false
                resumedSessionId = sessionId
                returnToDrawerArmed = true
                showTaskCanvas()
            } else {
                taskSelection = null
                MuseToast.show(localizedResources.getString(R.string.chat_open_session_failed))
            }
        }
    }

    val assistantRepository: AssistantRepository = koinInject()
    val restoreRevision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val generation = remember(restoreRevision) { ProcessWriteGate.generation }
    val assistantScope = key(preferences.spaceId, restoreRevision) { rememberCoroutineScope() }
    val activeAssistant = state.currentAssistant?.openingOwner.takeIf {
        state.isAgentMode && activeCanvas == DrawerHomeCanvas.AGENT && roomSpace == preferences.spaceId
    }
    fun openAssistantRoom(owner: AssistantOpeningOwner) {
        if (!drawerOpen || botViewModel == null || ProcessWriteGate.restoring || generation != ProcessWriteGate.generation) return
        taskSelection?.cancel()
        taskSelection = assistantScope.launch {
            val current = assistantRepository.canOpenDrawerAssistant(owner, settings, preferences.spaceId, generation)
            if (current && viewModel.openDrawerAssistant(owner.id)) {
                agentProfileOpen = false
                requestedWorkbenchTab = null
                selectDrawerCanvas(DrawerHomeCanvas.AGENT)
            } else {
                MuseToast.show(localizedResources.getString(R.string.chat_open_session_failed))
            }
        }
    }

    val resumedTitleId = resumedSessionId?.takeIf { activeCanvas == DrawerHomeCanvas.TASK && it == state.currentSessionId }
    val canReturnToDrawer = drawerCanvasReturn || (returnToDrawerArmed && resumedTitleId != null)
    BackHandler(enabled = !drawerOpen && !canReturnToDrawer && activeCanvas != DrawerHomeCanvas.AGENT && botViewModel != null) {
        selectedCanvas = DrawerHomeCanvas.AGENT
    }
    val drawerMotion = rememberDrawerResumeMotion(drawerOpen, canReturnToDrawer) {
        returnToDrawerArmed = false
        drawerCanvasReturn = false
        drawerOpen = true
    }
    val entries = key(restoreRevision) {
        rememberDrawerAssistants(
            assistantRepository, settings, preferences, activeAssistant, generation,
            showing = drawerOpen || drawerMotion.isShowing,
        )
    }

    // 退出帧只参与绘制。点击已经交还画布时，编辑器也必须能在首触获得焦点。
    val drawerForeground = drawerOpen || drawerMotion.isTracking
    LaunchedEffect(drawerForeground, restoreDrawerOpener, activeCanvas, showResources) {
        if (!drawerForeground) {
            if (restoreDrawerOpener && drawerOpenerCanvas == activeCanvas && !showResources) {
                drawerOpener.requestFocus()
            }
            drawerOpenerCanvas = null
            restoreDrawerOpener = false
        }
    }
    val tools = drawerTools(
        activeCanvas = activeCanvas,
        onSelectAgent = if (botViewModel != null) ({ selectDrawerCanvas(DrawerHomeCanvas.AGENT) }) else null,
        onSwitchAssistant = if (botViewModel != null) {
            (
                {
                    selectDrawerCanvas(DrawerHomeCanvas.AGENT)
                    requestedWorkbenchTab = AgentWorkbenchTab.SQUAD
                }
                )
        } else {
            null
        },
        onSelectGroupChats = { selectDrawerCanvas(DrawerHomeCanvas.GROUP_CHATS) },
        onOpenAssistants = onOpenAssistants,
        onOpenAgentInbox = onOpenAgentInbox,
        onOpenCollaboration = onOpenCollaboration,
        onOpenScheduledTasks = onOpenScheduledTasks,
        onOpenKnowledgeBase = onOpenKnowledgeBase,
        onOpenMemory = onOpenMemory,
        onOpenQuickNotes = onOpenQuickNotes,
        onOpenArtifactCenter = onOpenArtifactCenter,
        onOpenWorkspace = { onOpenWorkspace(null) },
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

    androidx.compose.runtime.CompositionLocalProvider(
        LocalLayerBackdrop provides null,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .onKeyEvent { event ->
                    if (!desktopShortcutsEnabled || event.type != KeyEventType.KeyDown) return@onKeyEvent false
                    when {
                        event.key == DesktopShortcuts.FOCUS_SEARCH && event.isCtrlPressed -> {
                            showCommandPalette = true
                            true
                        }
                        event.key == DesktopShortcuts.NEW_CHAT && event.isCtrlPressed -> {
                            openNewTaskCanvas()
                            true
                        }
                        else -> false
                    }
                },
        ) {
            val drawerWidth = minOf(DrawerMaxWidth, maxWidth * MuseDrawerSizes.widthFraction)
            MusePageScaffold(
                modifier = Modifier.drawerHomeCanvasShift(drawerMotion, LocalLayoutDirection.current, reducedMotion)
                    .focusProperties { onEnter = { if (drawerForeground) cancelFocusChange() } }
                    .focusGroup()
                    .then(if (drawerForeground || showResources) Modifier.semantics { hideFromAccessibility() } else Modifier),
                topBarHandlesInsets = true,
                enableAutoBackdrop = activeCanvas == DrawerHomeCanvas.GROUP_CHATS,
                topBar = {
                    if (activeCanvas != DrawerHomeCanvas.AGENT || botViewModel == null) {
                        DrawerHomeTopBar(
                            drawerTransition = drawerMotion.transition,
                            resumedTitleId = resumedTitleId,
                            activeCanvas = activeCanvas,
                            currentAssistant = state.currentAssistant,
                            currentSessionTitle = resolveActiveSessionTitle(
                                sessions = state.sessions,
                                currentSessionId = state.currentSessionId,
                                fallback = stringResource(R.string.chat_new_session),
                            ),
                            modelLabel = displayedModelName,
                            showDrawerModel = showDrawerModel,
                            onOpenDrawer = {
                                drawerOpenerCanvas = activeCanvas
                                restoreDrawerOpener = false
                                drawerOpen = true
                            },
                            drawerOpener = drawerOpener,
                            briefingUnread = briefingUnread && !drawerOpen,
                            onOpenModelSheet = { showModelSheet = true },
                            conversationMenu = conversationMenu,
                            onOpenSearch = { onOpenSearch("") },
                            onOpenCommands = { showCommandPalette = true },
                            onOpenWorkspace = { onOpenWorkspace(null) },
                            onOpenArchivedChats = onOpenArchivedChats,
                            onOpenArchivedGroupChats = onOpenArchivedGroupChats,
                            onOpenMiniPhone = onOpenMiniPhone,
                            archivedChatsCount = state.archivedSessions.size,
                        )
                    }
                },
                containerColor = MaterialTheme.colorScheme.background,
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (release != null || appUpdateState !is AppUpdateDownloadState.Idle) {
                        LaunchedEffect(release?.tagName) {
                            release?.let { appUpdateManager.restoreCachedReadyApk(it) }
                        }
                        val openOfficialDownloadPage: () -> Unit = {
                            val intent = UpdateNotifier.buildOfficialDownloadIntent()
                            runCatching {
                                ShareIntentHelper.startChooserSafely(context, intent)
                            }.onFailure { Logger.w("DrawerHomeScreen", "startActivity failed: ${it.message}") }
                        }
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

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        val modelLabel = stringResource(R.string.model_switch_title)
                        val switchLabel = stringResource(R.string.agent_hub_switch_bot)
                        val historyLabel = stringResource(R.string.agent_chat_history_title)
                        val newChatLabel = stringResource(R.string.chat_new_session)
                        val agentQuickActions = listOf(
                            ChatQuickAction("model", MuseIcons.memoryChip, modelLabel) { showModelSheet = true },
                            ChatQuickAction("switch", MuseIcons.robot, switchLabel) {
                                requestedWorkbenchTab = AgentWorkbenchTab.SQUAD
                            },
                            ChatQuickAction("new_chat", MuseIcons.plus, newChatLabel, onClick = openNewTaskCanvas),
                        )
                        val agentRows = if (state.isAgentMode && !state.isSwitchingSession) {
                            listOf(ChatMoreRow.Action("history", MuseIcons.history, historyLabel) { showAgentChatHistory = true })
                        } else {
                            emptyList()
                        }
                        val agentTools = listOf(
                            ChatMoreRow.Action("resources", MuseIcons.stack, stringResource(R.string.home_drawer_hub_title)) {
                                showResources = true
                            },
                            ChatMoreRow.Action("workspace", MuseIcons.folderOpen, stringResource(R.string.home_drawer_hub_workspace)) {
                                onOpenWorkspace(null)
                            },
                            ChatMoreRow.Action(
                                "knowledge",
                                MuseIcons.bookOpen,
                                stringResource(R.string.home_drawer_hub_knowledge),
                                onClick = onOpenKnowledgeBase,
                            ),
                            ChatMoreRow.Action(
                                "provider",
                                MuseIcons.sliders,
                                stringResource(R.string.agent_screen_provider_settings),
                                onClick = onOpenProviderSettings,
                            ),
                            ChatMoreRow.Action(
                                "commands",
                                MuseIcons.terminal,
                                stringResource(R.string.command_palette_commands),
                            ) { showCommandPalette = true },
                        )
                        DrawerHomeCanvas(
                            conversationMenu = conversationMenu,
                            state = DrawerHomeCanvasState(
                                activeCanvas = activeCanvas,
                                botViewModel = botViewModel,
                                assistantName = state.currentAssistant?.name.orEmpty(),
                                avatarUri = state.currentAssistant?.avatarImageUrl?.takeIf { it.isNotBlank() },
                                providers = state.providers,
                                externalWorkbenchTab = requestedWorkbenchTab,
                                chatViewModel = viewModel,
                            ),
                            agentActions = DrawerHomeAgentActions(
                                onOpenModel = { showModelSheet = true },
                                onOpenProviderSettings = onOpenProviderSettings,
                                onOpenRuntimeInstall = onOpenRuntimeInstall,
                                profileOpen = agentProfileOpen,
                                onProfileOpenChange = { agentProfileOpen = it },
                                onOpenProfileDestination = onOpenAgentProfileDestination,
                                onOpenAssistantChannels = onOpenAssistantChannels,
                                onOpenDrawer = { drawerOpen = true },
                                briefingUnread = briefingUnread && !drawerOpen,
                                briefingUnreadCount = if (showBriefingMarkers && !drawerOpen) briefings.count { !it.read } else 0,
                                latestBriefingDate = briefings.firstOrNull()?.date,
                                onOpenBriefing = onOpenBriefing,
                                homeTranscriptActive = !drawerForeground && !showResources && !showAgentChatHistory &&
                                    !showModelSheet && !showCommandPalette && !showWorkspacePick,
                                onOpenWorkspace = { showWorkspacePick = true },
                                onOpenSearch = { onOpenSearch("") },
                                headerQuickActions = agentQuickActions,
                                headerRows = agentRows,
                                headerToolRows = agentTools,
                                onOpenMcpConnections = onOpenMcpSettings?.let { open -> { open(null) } },
                                onOpenArtifactCenter = onOpenArtifactCenter,
                                onSwitchAssistant = viewModel::switchAgentAssistant,
                                onOpenGroupChats = { selectedCanvas = DrawerHomeCanvas.GROUP_CHATS },
                                onOpenCollaboration = onOpenCollaboration,
                                onOpenAgentInbox = onOpenAgentInbox,
                                onOpenGroupChat = onOpenGroupChat,
                                onExternalWorkbenchTabConsumed = { requestedWorkbenchTab = null },
                            ),
                            chatActions = DrawerHomeChatActions(
                                onOpenAssistants = onOpenAssistants,
                                onOpenProviderSettings = onOpenProviderSettings,
                                onOpenMcpSettings = onOpenMcpSettings,
                                onOpenAgentHandoff = onOpenAgentHandoff,
                                onHtmlPreview = onHtmlPreview,
                                onOpenSkills = onOpenSkills,
                                onOpenWorkspace = onOpenWorkspace,
                                onOpenPromptTemplateManager = onOpenPromptTemplateManager,
                                onOpenMediaStudio = onOpenMediaStudio,
                            ),
                        )
                    }
                }
            }

            DrawerHomeNavigationOverlay(
                latestBriefingDate = briefings.firstOrNull()?.date,
                briefingUnread = briefingUnread,
                onOpenBriefing = {
                    drawerOpen = false
                    onOpenBriefing()
                },
                assistants = entries.visible,
                primaryAssistant = entries.primary,
                unreadAssistantIds = entries.unread,
                activeAssistantId = entries.visible.firstOrNull { it.openingOwner == activeAssistant }?.id,
                onOpenPrimary = entries.primary?.takeIf { botViewModel != null }?.let { owner -> { openAssistantRoom(owner) } },
                onOpenAssistant = { assistant ->
                    if (!assistant.enabled || botViewModel == null) {
                        onOpenAgentProfileDestination(AgentProfileDestination.ASSISTANT_SETTINGS, assistant.id)
                    } else {
                        openAssistantRoom(assistant.openingOwner)
                    }
                },
                drawerMotion = drawerMotion,
                resumedTitleId = resumedTitleId,
                visible = drawerOpen,
                drawerWidth = drawerWidth,
                activeCanvas = activeCanvas,
                currentSessionId = state.currentSessionId,
                openingConversation = taskSelection != null,
                sessionsLoading = state.isSessionsLoading,
                sessionsError = state.sessionsError,
                onRetrySessions = viewModel::retryLoadSessions,
                sessions = state.sessions,
                folders = state.folders,
                searchQuery = drawerSearchQuery,
                onSearchQueryChange = { drawerSearchQuery = it },
                onClose = {
                    taskSelection?.cancel()
                    restoreDrawerOpener = drawerOpenerCanvas != null
                    drawerOpen = false
                },
                onCreateNewTask = openNewTaskCanvas,
                onOpenGlobalSearch = { onOpenSearch(drawerSearchQuery) },
                onOpenFolder = onOpenFolder,
                tools = { tools },
                onCreateFolder = viewModel::createFolder,
                onRenameFolder = viewModel::renameFolder,
                onMoveFolder = viewModel::moveFolder,
                onDeleteFolder = viewModel::deleteFolder,
                conversationActions = viewModel.conversationListActions,
                onOpenSession = openSessionInCanvas,
                onOpenSettings = onOpenSettings,
            )
        }

        if (showResources) {
            PaperHomeResources(tools, onBack = { showResources = false })
        }
        if (showAgentChatHistory && state.isAgentMode && !state.isSwitchingSession) {
            AgentChatHistoryDialog(historyAssistantId, state.agentSessionId) { showAgentChatHistory = false }
        }
        if (showModelSheet) {
            val openedCanvas = remember { activeCanvas }
            val dismissPicker = { showModelSheet = false }
            if (activeCanvas != openedCanvas) {
                LaunchedEffect(openedCanvas) { dismissPicker() }
            } else if (openedCanvas == DrawerHomeCanvas.AGENT && botViewModel != null) {
                AgentForegroundModelPicker(viewModel, botViewModel, state, dismissPicker)
            } else {
                ConversationModelPicker(viewModel, state, dismissPicker)
            }
        }

        if (showWorkspacePick) {
            WorkspaceQuickPickDialog(
                onOpen = { pickPath ->
                    showWorkspacePick = false
                    onOpenWorkspace(pickPath)
                },
                onDismiss = { showWorkspacePick = false },
            )
        }

        if (showCommandPalette) {
            CommandPalette(
                onDismiss = { showCommandPalette = false },
                onNewChat = openNewTaskCanvas,
                onOpenSettings = onOpenSettings,
                onOpenSearch = { onOpenSearch("") },
                onOpenChat = {
                    selectedCanvas = if (viewModel.state.value.isAgentMode) DrawerHomeCanvas.AGENT else DrawerHomeCanvas.TASK
                },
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
}

@Composable
private fun DrawerHomeTopBar(
    drawerTransition: Transition<Boolean>,
    resumedTitleId: String?,
    activeCanvas: DrawerHomeCanvas,
    currentAssistant: AssistantEntity?,
    currentSessionTitle: String,
    modelLabel: String,
    showDrawerModel: Boolean,
    onOpenDrawer: () -> Unit,
    drawerOpener: FocusRequester,
    briefingUnread: Boolean = false,
    onOpenModelSheet: () -> Unit,
    conversationMenu: ChatConversationMenuState?,
    onOpenSearch: () -> Unit,
    onOpenCommands: () -> Unit,
    onOpenWorkspace: () -> Unit,
    onOpenArchivedChats: () -> Unit,
    onOpenArchivedGroupChats: () -> Unit,
    onOpenMiniPhone: () -> Unit,
    archivedChatsCount: Int,
) {
    val drawerButton: @Composable () -> Unit = {
        DrawerFocusableMenuButton(
            icon = MuseIcons.menu,
            contentDescription = stringResource(
                if (briefingUnread) R.string.daily_briefing_open_drawer_unread else R.string.home_drawer_open_cd,
            ),
            onClick = onOpenDrawer,
            buttonModifier = Modifier.focusRequester(drawerOpener).focusProperties { canFocus = true },
            showDot = briefingUnread,
        )
    }
    if (conversationMenu != null) {
        DrawerConversationTopBar(
            drawerButton = drawerButton,
            drawerTransition = drawerTransition,
            resumedTitleId = resumedTitleId,
            title = currentSessionTitle,
            modelLabel = modelLabel,
            showModelName = showDrawerModel,
            onOpenModelSheet = onOpenModelSheet,
            menu = conversationMenu,
            onOpenSearch = onOpenSearch,
        )
        return
    }

    val glassConfig = LocalLiquidGlass.current
    val colors = MaterialTheme.colorScheme
    val defaultAssistantName = stringResource(R.string.agent_screen_title)
    val groupChatTitle = stringResource(R.string.home_tab_group_chat)
    val centerTitle = when (activeCanvas) {
        DrawerHomeCanvas.AGENT -> currentAssistant?.name?.takeIf { it.isNotBlank() } ?: defaultAssistantName
        DrawerHomeCanvas.TASK -> currentSessionTitle
        DrawerHomeCanvas.GROUP_CHATS -> groupChatTitle
    }
    val switchModelCd = stringResource(R.string.home_drawer_switch_model_cd)
    val showMiniPhone = FeatureFlags.MINI_PHONE_ENTRY
    val searchLabel = stringResource(R.string.home_drawer_global_search)
    val shortcutsLabel = stringResource(R.string.command_palette_commands)
    val workspaceLabel = stringResource(R.string.workspace_title)
    val archivedLabel = stringResource(R.string.chat_list_archived_entry, archivedChatsCount)
    val archivedGroupsLabel = stringResource(R.string.groupchat_archived_title)
    val miniPhoneLabel = stringResource(R.string.home_miniphone_cd)
    val menuItems = buildList {
        add(ChatMoreRow.Action("commands", MuseIcons.terminal, shortcutsLabel, onClick = onOpenCommands))
        add(ChatMoreRow.Action("workspace", MuseIcons.folderOpen, workspaceLabel, onClick = onOpenWorkspace))
        if (showMiniPhone) {
            add(ChatMoreRow.Action("miniphone", MuseIcons.deviceMobile, miniPhoneLabel, onClick = onOpenMiniPhone))
        }
        if (activeCanvas == DrawerHomeCanvas.GROUP_CHATS) {
            add(ChatMoreRow.Action("archived_groups", MuseIcons.archive, archivedGroupsLabel, onClick = onOpenArchivedGroupChats))
        } else {
            add(ChatMoreRow.Action("archived_chats", MuseIcons.archive, archivedLabel, onClick = onOpenArchivedChats))
        }
    }

    val canSwitchModel = activeCanvas != DrawerHomeCanvas.GROUP_CHATS
    // 独立悬浮圆形/胶囊岛布局：取消整行包裹底板与底部分隔线，消除顶栏阴影被裁切形成的横缝。
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .statusBarsPadding()
            .padding(horizontal = MusePaddings.screen, vertical = MuseSpacing.sm),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        ) {
            drawerButton()

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                ) {
                    val capsuleContent: @Composable () -> Unit = {
                        Row(
                            modifier = Modifier
                                .clip(MuseShapes.pill)
                                .then(
                                    if (canSwitchModel) {
                                        Modifier.clickable(
                                            role = Role.Button,
                                            onClickLabel = switchModelCd,
                                            onClick = onOpenModelSheet,
                                        )
                                    } else {
                                        Modifier
                                    },
                                )
                                .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.smTight),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            DrawerCanvasTitle(centerTitle, Modifier.weight(1f, fill = false))
                            if (canSwitchModel) {
                                Icon(
                                    imageVector = MuseIcons.chevronRight,
                                    contentDescription = null,
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                                )
                            }
                        }
                    }

                    if (glassConfig.enabled) {
                        GlassIsland(
                            config = glassConfig,
                            shape = MuseShapes.pill,
                            solidColor = colors.surfaceContainerLowest,
                            role = GlassRole.NAVIGATION,
                            contentPadding = PaddingValues(),
                        ) {
                            capsuleContent()
                        }
                    } else {
                        Surface(
                            shape = MuseShapes.pill,
                            color = colors.surfaceContainerLowest,
                            shadowElevation = MuseElevation.low,
                            border = BorderStroke(
                                MuseBorderWidth.hairline,
                                colors.outlineVariant.copy(alpha = MuseAlpha.subtleBorder),
                            ),
                        ) {
                            capsuleContent()
                        }
                    }

                    if (canSwitchModel && modelLabel.isNotBlank()) {
                        Text(
                            text = modelLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .clip(MuseShapes.pill)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = switchModelCd,
                                    onClick = onOpenModelSheet,
                                )
                                .padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
                        )
                    }
                }
            }

            when {
                activeCanvas == DrawerHomeCanvas.GROUP_CHATS -> ChatMoreMenuButton(
                    quickActions = emptyList(),
                    sessionRows = menuItems,
                    toolRows = emptyList(),
                    onSearch = onOpenSearch,
                )
                else -> DrawerFloatingCircleButton(
                    icon = MuseIcons.search,
                    contentDescription = searchLabel,
                    onClick = onOpenSearch,
                )
            }
        }
    }
}

/** ChatScreen owns this menu and its session-specific actions. */
@Composable
internal fun DrawerConversationActions(menu: ChatConversationMenuState, onSearch: () -> Unit) {
    val glass = LocalLiquidGlass.current
    val colors = MaterialTheme.colorScheme
    val fill = if (menu.visible.value) colors.surfaceContainer else colors.surface
    val pill = Modifier.size(MuseIconSizes.touchTarget * 2, MuseFloatingIslandSizes.pillHeight)
    Box(contentAlignment = Alignment.Center) {
        if (glass.enabled) {
            GlassIsland(
                config = glass,
                shape = MuseShapes.pill,
                solidColor = fill,
                role = GlassRole.NAVIGATION,
                modifier = pill,
                contentPadding = PaddingValues(),
            ) {}
        } else {
            Surface(
                modifier = pill,
                shape = MuseShapes.pill,
                color = fill,
                shadowElevation = MuseElevation.low,
                border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
            ) {}
        }
        Row {
            MuseTactileButton(
                icon = MuseIcons.search,
                iconSize = MuseIconSizes.iconMedium,
                contentDescription = stringResource(R.string.home_drawer_global_search),
                onClick = onSearch,
            )
            MuseTactileButton(
                icon = MuseIcons.moreHorizontal,
                iconSize = MuseIconSizes.iconMedium,
                contentDescription = stringResource(R.string.chat_top_menu_cd),
                onClick = { menu.visible.value = true },
            )
        }
    }
}

@Composable
internal fun DrawerFloatingCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    allowGlass: Boolean = true,
) {
    DrawerFocusableCircleButton(icon, contentDescription, onClick, modifier, active, allowGlass)
}

@Composable
internal fun DrawerFocusableCircleButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    allowGlass: Boolean = true,
    buttonModifier: Modifier = Modifier,
) {
    val glassConfig = LocalLiquidGlass.current
    val colors = MaterialTheme.colorScheme
    val fill = if (active) colors.surfaceContainer else colors.surface
    Box(modifier = modifier.size(MuseIconSizes.touchTarget), contentAlignment = Alignment.Center) {
        val circleModifier = Modifier.size(MuseFloatingIslandSizes.circleSize)
        if (allowGlass && glassConfig.enabled) {
            GlassIsland(
                config = glassConfig,
                shape = CircleShape,
                solidColor = fill,
                role = GlassRole.NAVIGATION,
                modifier = circleModifier,
                contentPadding = PaddingValues(),
            ) {}
        } else {
            Surface(
                shape = CircleShape,
                color = fill,
                shadowElevation = MuseElevation.low,
                border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                modifier = circleModifier,
            ) {}
        }
        MuseTactileButton(
            icon = icon,
            contentDescription = contentDescription,
            onClick = onClick,
            modifier = buttonModifier,
            iconSize = MuseIconSizes.iconMedium,
        )
    }
}

@Composable
internal fun DrawerFloatingMenuButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, showDot: Boolean) {
    DrawerFocusableMenuButton(icon, contentDescription, onClick, showDot)
}

@Composable
private fun DrawerFocusableMenuButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    showDot: Boolean,
    buttonModifier: Modifier = Modifier,
) {
    Box {
        DrawerFocusableCircleButton(icon, contentDescription, onClick, buttonModifier = buttonModifier)
        if (showDot) {
            io.zer0.muse.ui.common.HomeUnreadDot(Modifier.align(Alignment.TopEnd).padding(MuseSpacing.xs))
        }
    }
}

@Composable
internal fun DrawerCanvasTitle(title: String, modifier: Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmallStrong,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

private fun resolveActiveSessionTitle(sessions: List<SessionEntity>, currentSessionId: String?, fallback: String): String {
    val session = currentSessionId?.let { id -> sessions.firstOrNull { it.id == id } } ?: return fallback
    return displaySessionTitle(session.title, fallback)
}
