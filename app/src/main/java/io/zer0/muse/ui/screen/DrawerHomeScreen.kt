package io.zer0.muse.ui.screen

import io.zer0.muse.ui.chat.ChatMoreMenuButton
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.ChatQuickAction
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import kotlinx.coroutines.flow.flowOf
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Transition
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.displaySessionTitle
import io.zer0.muse.feature.FeatureFlags
import io.zer0.muse.ui.agentbot.AgentBotScreen
import io.zer0.muse.ui.agentbot.AgentProfileDestination
import io.zer0.muse.ui.agentbot.AgentChatHistoryDialog
import io.zer0.muse.ui.agentbot.AgentBotViewModel
import io.zer0.muse.ui.agentbot.AgentWorkbenchTab
import io.zer0.muse.ui.assistant.ModelSwitchSheet
import io.zer0.muse.ui.chat.ChatConversationMenuState
import io.zer0.muse.ui.chat.ChatScreen
import io.zer0.muse.ui.chat.ChatSurface
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.CommandPalette
import io.zer0.muse.ui.chat.WorkspaceQuickPickDialog
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.theme.MuseDrawerSizes
import io.zer0.muse.ui.theme.MuseFloatingIslandSizes
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.DesktopShortcuts
import io.zer0.muse.ui.common.media.rememberDesktopShortcutsEnabled
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.groupchat.GroupChatListScreen
import io.zer0.muse.ui.theme.GlassIsland
import io.zer0.muse.ui.theme.GlassRole
import io.zer0.muse.ui.theme.LocalLiquidGlass
import io.zer0.muse.ui.theme.LocalLayerBackdrop
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.titleSmallStrong
import io.zer0.muse.update.UpdateChecker
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import org.koin.compose.koinInject

internal enum class DrawerHomeCanvas {
    AGENT,
    TASK,
    GROUP_CHATS,
}

@Composable
private fun DrawerHomeUpdateBanner(
    release: UpdateChecker.ReleaseInfo,
    context: Context,
    onClose: () -> Unit,
) {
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
    val onOpenDrawer: () -> Unit,
    val briefingUnread: Boolean,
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
    val onHtmlPreview: (String) -> Unit,
    val onOpenSkills: () -> Unit,
    val onOpenWorkspace: (String?) -> Unit,
    val onOpenPromptTemplateManager: () -> Unit,
    val onOpenMediaStudio: () -> Unit,
)

private data class DrawerModelSheetState(
    val activeCanvas: DrawerHomeCanvas,
    val botViewModel: AgentBotViewModel?,
    val providers: List<io.zer0.ai.core.ProviderConfig>,
    val activeAgentProviderId: String?,
    val activeAgentModelId: String?,
    val activeProviderId: String?,
    val selectedModelId: String?,
    val isFetchingModels: Boolean,
    val fetchModelsError: String?,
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
                    leadingIcon = MuseIcons.menu,
                    leadingLabel = stringResource(
                        if (agentActions.briefingUnread) R.string.daily_briefing_open_drawer_unread else R.string.home_drawer_open_cd,
                    ),
                    leadingUnread = agentActions.briefingUnread,
                    onLeadingClick = agentActions.onOpenDrawer,
                    onOpenSearch = agentActions.onOpenSearch,
                    headerQuickActions = agentActions.headerQuickActions,
                    headerRows = agentActions.headerRows,
                    headerToolRows = agentActions.headerToolRows,
                    profileOpen = agentActions.profileOpen,
                    onProfileOpenChange = agentActions.onProfileOpenChange,
                    onOpenProfileDestination = agentActions.onOpenProfileDestination,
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

@Composable
private fun DrawerHomeModelSheet(
    state: DrawerModelSheetState,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
) {
    val isAgentCanvas = state.activeCanvas == DrawerHomeCanvas.AGENT && state.botViewModel != null
    val sheetProviderId = if (isAgentCanvas) state.activeAgentProviderId else state.activeProviderId
    val sheetModelId = if (isAgentCanvas) state.activeAgentModelId else state.selectedModelId
    ModelSwitchSheet(
        providers = state.providers,
        activeProviderId = sheetProviderId,
        selectedModelId = sheetModelId,
        onPickProvider = { providerId ->
            viewModel.setActiveProvider(providerId)
            if (isAgentCanvas) {
                val firstModel = state.providers.firstOrNull { it.id == providerId }?.models?.firstOrNull()?.id
                if (!firstModel.isNullOrBlank()) {
                    state.botViewModel?.setModelRoute(
                        AgentModelRouter.Role.FOREGROUND,
                        providerId,
                        firstModel,
                    )
                } else {
                    state.botViewModel?.clearModelRoute(AgentModelRouter.Role.FOREGROUND)
                }
            }
        },
        onPickModel = { modelId ->
            viewModel.setSelectedModel(modelId)
            if (isAgentCanvas) {
                val ownerProviderId = modelId?.let { target ->
                    state.providers.firstOrNull {
                        it.id == sheetProviderId && it.models.any { model -> model.id == target }
                    }?.id ?: state.providers.firstOrNull { it.models.any { model -> model.id == target } }?.id
                } ?: sheetProviderId
                if (!modelId.isNullOrBlank() && !ownerProviderId.isNullOrBlank()) {
                    state.botViewModel?.setModelRoute(
                        AgentModelRouter.Role.FOREGROUND,
                        ownerProviderId,
                        modelId,
                    )
                } else {
                    state.botViewModel?.clearModelRoute(AgentModelRouter.Role.FOREGROUND)
                }
            }
        },
        onRefreshModels = viewModel::refreshModels,
        isFetchingModels = state.isFetchingModels,
        fetchModelsError = state.fetchModelsError,
        onDismiss = onDismiss,
    )
}

private val DrawerMaxWidth = 336.dp

/**
 * 极简抽屉首页（打开即开聊 + 左侧滑抽屉中枢）。
 *
 * 与经典三页布局共享全部业务数据、导航回调与 Agent 能力，只在交互骨架上收敛为：
 * 顶栏提供当前对话和模型的上下文，抽屉优先展示会话与文件夹。
 */
@Composable
internal fun DrawerHomeScreen(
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
    onOpenRuntimeInstall: () -> Unit,
    onOpenAgentProfileDestination: (AgentProfileDestination, String) -> Unit = { _, _ -> },
    viewModel: ChatViewModel,
    settings: SettingsRepository,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val briefings by settings.dailyBriefingsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val briefingUnread = briefings.any { !it.read }
    val desktopShortcutsEnabled = rememberDesktopShortcutsEnabled()
    val releaseJson by settings.latestReleaseInfoFlow.collectAsStateWithLifecycle(initialValue = null)
    val ignoredUpdateVersion by settings.ignoredUpdateVersionFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val reducedMotion = MuseMotion.isReducedMotion()

    val botViewModel: AgentBotViewModel? = if (FeatureFlags.AGENT_BOT) {
        koinInject()
    } else {
        null
    }

    var activeCanvas by rememberSaveable {
        mutableStateOf(if (botViewModel != null) DrawerHomeCanvas.AGENT else DrawerHomeCanvas.TASK)
    }
    val conversationMenu = remember(activeCanvas, state.currentSessionId) {
        if (activeCanvas == DrawerHomeCanvas.TASK) ChatConversationMenuState() else null
    }
    var agentProfileOpen by rememberSaveable { mutableStateOf(false) }
    var drawerOpen by rememberSaveable { mutableStateOf(false) }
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

    val pendingHomeTab by viewModel.pendingHomeTab.collectAsStateWithLifecycle()
    val pendingAgentTask by viewModel.pendingAgentTask.collectAsStateWithLifecycle()
    LaunchedEffect(pendingHomeTab) {
        val target = pendingHomeTab ?: return@LaunchedEffect
        activeCanvas = when (target.coerceIn(0, 2)) {
            0 -> DrawerHomeCanvas.TASK
            2 -> DrawerHomeCanvas.GROUP_CHATS
            else -> if (botViewModel != null) DrawerHomeCanvas.AGENT else DrawerHomeCanvas.TASK
        }
        drawerOpen = false
        drawerCanvasReturn = false
        returnToDrawerArmed = false
        viewModel.consumePendingHomeTab()
    }

    LaunchedEffect(activeCanvas) {
        if (viewModel.pendingHomeTab.value == null) {
            viewModel.setAgentMode(activeCanvas == DrawerHomeCanvas.AGENT)
        }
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

    LaunchedEffect(state.currentAssistant?.id, state.agentSessionId, state.isAgentMode, activeCanvas, pendingAgentTask) {
        if (botViewModel != null && activeCanvas == DrawerHomeCanvas.AGENT && state.isAgentMode) {
            botViewModel.bind(
                botId = state.currentAssistant?.id ?: "default",
                originSessionId = state.agentSessionId.orEmpty(),
                preserveBinding = true,
            )
            val target = pendingAgentTask
            if (activeCanvas == DrawerHomeCanvas.AGENT && target != null && target.sessionId == state.agentSessionId) {
                botViewModel.openTaskDetailsInSession(target.taskId, target.sessionId, target.decisionOnly)
                viewModel.consumePendingAgentTask(target)
            }
        }
    }


    val botModelRoutesState by (botViewModel?.modelRoutes ?: flowOf(AgentModelRouter.Snapshot()))
        .collectAsStateWithLifecycle(initialValue = AgentModelRouter.Snapshot())
    val effectiveAgentForegroundBinding = botModelRoutesState.foreground
    val effectiveAgentProviderId = effectiveAgentForegroundBinding.providerId.ifBlank {
        state.currentAssistant?.providerId?.takeIf { it.isNotBlank() } ?: state.activeProviderId
    }
    val effectiveAgentModelId = effectiveAgentForegroundBinding.modelId.ifBlank {
        state.currentAssistant?.modelId?.takeIf { it.isNotBlank() } ?: state.selectedModelId
    }
    val displayedProviderId = if (activeCanvas == DrawerHomeCanvas.AGENT) {
        effectiveAgentProviderId
    } else {
        state.activeProviderId
    }
    val displayedModelId = if (activeCanvas == DrawerHomeCanvas.AGENT) {
        effectiveAgentModelId
    } else {
        state.selectedModelId
    }
    val displayedModelName = remember(state.providers, displayedProviderId, displayedModelId) {
        state.providers.firstOrNull { it.id == displayedProviderId }
            ?.models?.firstOrNull { it.id == displayedModelId }?.name
            ?.takeIf(String::isNotBlank) ?: displayedModelId.orEmpty()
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
        activeCanvas = canvas
        drawerOpen = false
        drawerCanvasReturn = true
        returnToDrawerArmed = false
    }

    val showTaskCanvas: () -> Unit = {
        taskSelection = null
        drawerOpen = false
        activeCanvas = DrawerHomeCanvas.TASK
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

    val openDrawerAssistant: (AssistantEntity) -> Unit = { assistant ->
        if (!assistant.enabled || botViewModel == null) {
            onOpenAgentProfileDestination(AgentProfileDestination.ASSISTANT_SETTINGS, assistant.id)
        } else {
            taskSelection?.cancel()
            taskSelection = scope.launch {
                if (viewModel.openDrawerAssistant(assistant.id)) {
                    selectDrawerCanvas(DrawerHomeCanvas.AGENT)
                } else {
                    MuseToast.show(localizedResources.getString(R.string.chat_open_session_failed))
                }
            }
        }
    }

    val resumedTitleId = resumedSessionId?.takeIf { activeCanvas == DrawerHomeCanvas.TASK && it == state.currentSessionId }
    val canReturnToDrawer = drawerCanvasReturn || (returnToDrawerArmed && resumedTitleId != null)
    BackHandler(enabled = !drawerOpen && !canReturnToDrawer && activeCanvas != DrawerHomeCanvas.AGENT && botViewModel != null) {
        activeCanvas = DrawerHomeCanvas.AGENT
    }
    val drawerMotion = rememberDrawerResumeMotion(drawerOpen, canReturnToDrawer) {
        returnToDrawerArmed = false
        drawerCanvasReturn = false
        drawerOpen = true
    }

    val tools = drawerTools(
        activeCanvas = activeCanvas,
        onSelectAgent = if (botViewModel != null) ({ selectDrawerCanvas(DrawerHomeCanvas.AGENT) }) else null,
        onSwitchAssistant = if (botViewModel != null) ({
            selectDrawerCanvas(DrawerHomeCanvas.AGENT)
            requestedWorkbenchTab = AgentWorkbenchTab.SQUAD
        }) else null,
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
            val layoutDirection = LocalLayoutDirection.current
            val density = LocalDensity.current
            val canvasShiftModifier = Modifier.graphicsLayer {
                val sign = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f
                val fraction = drawerMotion.openness.value
                val canvasCorner = MuseSpacing.xxl * fraction
                translationX = if (reducedMotion) 0f else with(density) { drawerWidth.toPx() } * fraction * sign
                if (canvasCorner > MuseElevation.none) {
                    shape = RoundedCornerShape(canvasCorner)
                    clip = true
                    shadowElevation = with(density) { MuseElevation.high.toPx() }
                } else {
                    clip = false
                    shadowElevation = 0f
                }
            }
            MusePageScaffold(
                modifier = canvasShiftModifier.then(
                    if (drawerOpen || showResources) Modifier.semantics { hideFromAccessibility() } else Modifier,
                ),
                topBarHandlesInsets = true,
                enableAutoBackdrop = activeCanvas == DrawerHomeCanvas.GROUP_CHATS,
                topBar = {
                    if (activeCanvas != DrawerHomeCanvas.AGENT || botViewModel == null) DrawerHomeTopBar(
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
                        onOpenDrawer = { drawerOpen = true },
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
                },
                containerColor = MaterialTheme.colorScheme.background,
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (release != null) {
                        DrawerHomeUpdateBanner(
                            release = release,
                            context = context,
                            onClose = {
                                bannerDismissed = true
                                scope.launch { settings.saveIgnoredUpdateVersion(release.tagName) }
                            },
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
                            ChatMoreRow.Action("knowledge", MuseIcons.bookOpen, stringResource(R.string.home_drawer_hub_knowledge), onClick = onOpenKnowledgeBase),
                            ChatMoreRow.Action("provider", MuseIcons.sliders, stringResource(R.string.agent_screen_provider_settings), onClick = onOpenProviderSettings),
                            ChatMoreRow.Action("commands", MuseIcons.terminal, stringResource(R.string.command_palette_commands)) { showCommandPalette = true },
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
                                onOpenDrawer = { drawerOpen = true },
                                briefingUnread = briefingUnread && !drawerOpen,
                                onOpenWorkspace = { showWorkspacePick = true },
                                onOpenSearch = { onOpenSearch("") },
                                headerQuickActions = agentQuickActions,
                                headerRows = agentRows,
                                headerToolRows = agentTools,
                                onOpenMcpConnections = onOpenMcpSettings?.let { open -> { open(null) } },
                                onOpenArtifactCenter = onOpenArtifactCenter,
                                onSwitchAssistant = viewModel::switchAgentAssistant,
                                onOpenGroupChats = { activeCanvas = DrawerHomeCanvas.GROUP_CHATS },
                                onOpenCollaboration = onOpenCollaboration,
                                onOpenAgentInbox = onOpenAgentInbox,
                                onOpenGroupChat = onOpenGroupChat,
                                onExternalWorkbenchTabConsumed = { requestedWorkbenchTab = null },
                            ),
                            chatActions = DrawerHomeChatActions(
                                onOpenAssistants = onOpenAssistants,
                                onOpenProviderSettings = onOpenProviderSettings,
                                onOpenMcpSettings = onOpenMcpSettings,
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
                assistants = state.assistants,
                activeAssistantId = state.currentAssistant?.id.takeIf { state.isAgentMode && activeCanvas == DrawerHomeCanvas.AGENT },
                onOpenAssistant = openDrawerAssistant,
                drawerTransition = drawerMotion.transition,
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
            DrawerHomeModelSheet(
                state = DrawerModelSheetState(
                    activeCanvas = activeCanvas,
                    botViewModel = botViewModel,
                    providers = state.providers,
                    activeAgentProviderId = effectiveAgentProviderId,
                    activeAgentModelId = effectiveAgentModelId,
                    activeProviderId = state.activeProviderId,
                    selectedModelId = state.selectedModelId,
                    isFetchingModels = state.isFetchingModels,
                    fetchModelsError = state.fetchModelsError,
                ),
                viewModel = viewModel,
                onDismiss = { showModelSheet = false },
            )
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
                    activeCanvas = if (viewModel.state.value.isAgentMode) DrawerHomeCanvas.AGENT else DrawerHomeCanvas.TASK
                },
            )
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
    onOpenDrawer: () -> Unit,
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
            DrawerFloatingMenuButton(
                icon = MuseIcons.menu,
                contentDescription = stringResource(
                    if (briefingUnread) R.string.daily_briefing_open_drawer_unread else R.string.home_drawer_open_cd,
                ),
                onClick = onOpenDrawer,
                showDot = briefingUnread,
            )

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
                            if (resumedTitleId == null) {
                                DrawerCanvasTitle(centerTitle, Modifier.weight(1f, fill = false), 1)
                            } else {
                                Box(Modifier.weight(1f, fill = false)) {
                                    DrawerCanvasTitle(
                                        centerTitle,
                                        Modifier.alpha(0f).clearAndSetSemantics { hideFromAccessibility() },
                                    )
                                    drawerTransition.AnimatedVisibility(
                                        visible = { !it },
                                        enter = MuseMotion.fadeEnter(),
                                        exit = MuseMotion.fadeExit(MuseAnimation.FAST_MS),
                                    ) {
                                        DrawerCanvasTitle(centerTitle, Modifier.drawerResumeTitle(resumedTitleId, this))
                                    }
                                }
                            }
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

                    if (activeCanvas == DrawerHomeCanvas.TASK) {
                        capsuleContent()
                    } else if (glassConfig.enabled) {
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

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                DrawerFloatingCircleButton(
                    icon = MuseIcons.search,
                    contentDescription = searchLabel,
                    onClick = onOpenSearch,
                )
                if (conversationMenu != null) {
                    DrawerFloatingCircleButton(
                        icon = MuseIcons.moreHorizontal,
                        contentDescription = stringResource(R.string.chat_top_menu_cd),
                        active = conversationMenu.visible.value,
                        onClick = { conversationMenu.visible.value = true },
                    )
                } else if (activeCanvas == DrawerHomeCanvas.GROUP_CHATS) {
                    ChatMoreMenuButton(
                        quickActions = emptyList(),
                        sessionRows = menuItems,
                        toolRows = emptyList(),
                    )
                }
            }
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
            iconSize = MuseIconSizes.iconMedium,
        )
    }
}

@Composable
internal fun DrawerFloatingMenuButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    showDot: Boolean,
) {
    Box {
        DrawerFloatingCircleButton(icon, contentDescription, onClick)
        if (showDot) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(MuseSpacing.xs)
                    .size(MuseSpacing.sm).background(MaterialTheme.colorScheme.primary, CircleShape),
            )
        }
    }
}

@Composable
private fun DrawerCanvasTitle(title: String, modifier: Modifier, maxLines: Int = 1) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmallStrong,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

private fun resolveActiveSessionTitle(sessions: List<SessionEntity>, currentSessionId: String?, fallback: String): String {
    val session = currentSessionId?.let { id -> sessions.firstOrNull { it.id == id } } ?: return fallback
    return displaySessionTitle(session.title, fallback)
}
