@file:Suppress("LongMethod", "CyclomaticComplexMethod")

package io.zer0.muse.ui.agentbot

import io.zer0.muse.ui.common.chat.ShowTaskNote

import io.zer0.muse.ui.chat.hasDisplayableReplyBody
import androidx.compose.ui.focus.focusRequester
import io.zer0.muse.data.agentbot.agentReplyFailure

import io.zer0.muse.ui.markdown.LocalChatLinkConsent
import io.zer0.muse.ui.common.chat.LocalChatMessageCanvas
import io.zer0.muse.ui.markdown.rememberChatLinkConsent
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.ui.taskcard.ForMessage
import io.zer0.muse.ui.taskcard.rememberDelegationApprovals

import org.koin.compose.koinInject
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.LocalComposerWidthObserver
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.theme.recordGlassBackdrop
import io.zer0.muse.ui.theme.rememberGlassBackdrop
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.kyant.backdrop.backdrops.LayerBackdrop
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.ui.common.forReading
import io.zer0.muse.data.agentbot.AgentBotError
import io.zer0.muse.data.agentbot.AgentBotScopeState
import io.zer0.muse.data.agentbot.AgentDreamReport
import io.zer0.muse.data.agentbot.AgentDreamStore
import io.zer0.muse.data.agentbot.AgentSuggestion
import io.zer0.muse.data.agentbot.AgentSuggestionEngine
import io.zer0.muse.data.agentbot.AgentSuggestionInput
import io.zer0.muse.data.agentbot.AgentSuggestionKind
import io.zer0.muse.data.agentbot.ConnectorFixTarget
import io.zer0.muse.data.agentbot.connectorFixTarget
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.LiveMissionProgressBus.ActiveVirtualDisplay
import io.zer0.muse.data.agentbot.AgentWatcherEngine
import io.zer0.muse.data.agentbot.BotCardKind
import io.zer0.muse.data.agentbot.BotCardStatus
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.ReconnectActionKind
import io.zer0.muse.data.computenode.ComputeNodeMode
import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.runtime.RuntimeInstallStatus
import io.zer0.muse.ui.assistant.UserPersonaEditor
import io.zer0.muse.ui.assistant.shareAssistantJson
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.ui.navigation.LocalNativeChatLinkSource
import io.zer0.muse.ui.navigation.NativeChatLinkSource
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.JumpRailAnchor
import io.zer0.muse.ui.common.form.JumpRailAnchors
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.museJumpRail
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.PhotoSendHandoffHost
import io.zer0.muse.ui.common.media.rememberPhotoSendHandoff
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.theme.brush
import io.zer0.muse.ui.theme.ChatWallpaperImage
import io.zer0.muse.ui.theme.LocalChatWallpaperIsDark
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseBottomDockSizes
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseSpringTier
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.rememberChatWallpaper
import io.zer0.muse.ui.theme.rememberChatWallpaperIsDark
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * 沉浸式个人智能体主画布（Messaging-First + Generative UI）。
 *
 * 彻底废弃旧版上下分屏工单看板，回归单一全屏对话流：
 * - 顶部轻浮头像与胶囊名牌 + 右侧工作台按钮；
 * - 有后台任务、待拍板审批或活跃虚拟屏时自动滑出单行灵动状态条；
 * - 消息气泡支持底角压边 Emoji 反应贴纸、内联来源链接与长按快捷菜单；
 * - 对话流保留正文、需用户处理的请求与产物，执行步骤按需展开；
 * - 底部悬浮药丸输入栏永不因后台任务而阻塞。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentBotScreen(
    viewModel: AgentBotViewModel,
    modifier: Modifier = Modifier,
    assistantName: String = "",
    avatarUri: String? = null,
    providers: List<ProviderConfig> = emptyList(),
    onOpenModel: (() -> Unit)? = null,
    onOpenProviderSettings: (() -> Unit)? = null,
    onOpenRuntimeInstall: (() -> Unit)? = null,
    onOpenMcpConnections: (() -> Unit)? = null,
    onOpenTask: ((String) -> Unit)? = null,
    onOpenArtifact: ((String) -> Unit)? = null,
    onOpenArtifactCenter: (() -> Unit)? = null,
    onSwitchAssistant: ((String) -> Unit)? = null,
    onOpenGroupChats: (() -> Unit)? = null,
    onOpenCollaboration: ((teamId: String?) -> Unit)? = null,
    onOpenAgentInbox: (() -> Unit)? = null,
    onOpenBriefing: (() -> Unit)? = null,
    briefingUnreadCount: Int = 0,
    latestBriefingDate: String? = null,
    sharedPageBackdrop: LayerBackdrop? = null,
    leadingIcon: ImageVector,
    leadingLabel: String,
    onLeadingClick: () -> Unit,
    onOpenSearch: () -> Unit,
    headerHost: AgentHeaderHost? = null,
    headerQuickActions: List<ChatQuickAction> = emptyList(),
    headerRows: List<ChatMoreRow> = emptyList(),
    headerToolRows: List<ChatMoreRow> = emptyList(),
    profileOpen: Boolean,
    onProfileOpenChange: (Boolean) -> Unit,
    onOpenProfileDestination: (AgentProfileDestination, String) -> Unit = { _, _ -> },
    onOpenWorkspace: (() -> Unit)? = null,
    externalWorkbenchTab: AgentWorkbenchTab? = null,
    onExternalWorkbenchTabConsumed: () -> Unit = {},
    requestComposerFocus: Boolean = false,
    onComposerFocusConsumed: () -> Unit = {},
    leadingUnread: Boolean = false,
    homeTranscriptActive: Boolean = true,
    onOpenAssistantChannels: ((String, Long) -> Unit)? = null,
) {
    var showPermissionWizard by rememberSaveable { mutableStateOf(false) }
    if (showPermissionWizard) {
        io.zer0.muse.ui.settings.PermissionWizardScreen(onBack = { showPermissionWizard = false })
        return
    }
    val composer by viewModel.composer.collectAsStateWithLifecycle()
    val transcript by viewModel.transcript.collectAsStateWithLifecycle()
    val messageHandoff by viewModel.messageHandoff.collectAsStateWithLifecycle()
    val retrySources = remember(transcript) { agentMessageRetrySources(transcript) }
    val rawShowExecutionDetails by viewModel.showBotExecutionDetailsFlow.collectAsStateWithLifecycle(initialValue = false)
    val foregroundTurns by viewModel.foregroundPresentation.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val boundSessionId by viewModel.boundSessionId.collectAsStateWithLifecycle()
    val rawStream by viewModel.streaming.collectAsStateWithLifecycle()
    val rawApproval by viewModel.foregroundMcpApproval.collectAsStateWithLifecycle()
    val streaming = rawStream.takeIf { !it.active || viewModel.ownsForeground(it.owner, composer.botId, boundSessionId) }
        ?: AgentBotUiState.StreamingBubble()
    val foregroundMcpApproval = rawApproval?.takeIf {
        viewModel.ownsForeground(it.owner, composer.botId, boundSessionId) && viewModel.foregroundMcpApproval.value === it
    }
    val approvalFeedback by viewModel.approvalFeedback.collectAsStateWithLifecycle()
    val reconnectFeedback by viewModel.reconnectFeedback.collectAsStateWithLifecycle()
    val scopeState by viewModel.scopeState.collectAsStateWithLifecycle()
    val composerPrediction by viewModel.composerPrediction.collectAsStateWithLifecycle()
    val aboutYouProfile by viewModel.aboutYouProfile.collectAsStateWithLifecycle()
    val connectorHealth by viewModel.connectorHealth.collectAsStateWithLifecycle()
    val computeNodes by viewModel.computeNodes.collectAsStateWithLifecycle()
    val computeNodeSnapshots by viewModel.computeNodeSnapshots.collectAsStateWithLifecycle()
    val hasOlderTranscript by viewModel.hasOlderTranscript.collectAsStateWithLifecycle()
    val loadingOlderTranscript by viewModel.loadingOlderTranscript.collectAsStateWithLifecycle()
    val taskDetails by viewModel.taskDetails.collectAsStateWithLifecycle()
    val candidatePreview by viewModel.candidatePreview.collectAsStateWithLifecycle()
    val sandboxLogs by viewModel.sandboxLogs.collectAsStateWithLifecycle()
    val activeVirtualDisplays by viewModel.activeVirtualDisplays.collectAsStateWithLifecycle()
    val delegationApprovals = rememberDelegationApprovals(
        DelegationOrigin.Surface.AGENT,
        boundSessionId,
        composer.botId,
    )
    val sessionMemoryEnabled by remember(viewModel, boundSessionId) {
        viewModel.observeSessionMemoryEnabled(boundSessionId)
    }.collectAsStateWithLifecycle(initialValue = null)
    val modelRoutes by viewModel.modelRoutes.collectAsStateWithLifecycle()
    val routines by viewModel.routinesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val watchers by viewModel.watchersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val watcherFeedback by viewModel.watcherFeedback.collectAsStateWithLifecycle()
    val goals by viewModel.goalsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val spaces by viewModel.spacesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val refreshingSpaceIds by viewModel.refreshingSpaceIds.collectAsStateWithLifecycle()
    val teachState by viewModel.teachState.collectAsStateWithLifecycle()
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshTeachPresentation()
        onPauseOrDispose { }
    }
    val replyPreference by viewModel.replyPreference.collectAsStateWithLifecycle()
    val selectedChatSkill by viewModel.selectedChatSkill.collectAsStateWithLifecycle()
    val agentTextDrafts by viewModel.agentTextDrafts.collectAsStateWithLifecycle()
    val agentTextDraftSaving by viewModel.agentTextDraftSaving.collectAsStateWithLifecycle()
    val assistants by viewModel.assistantsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val channels by viewModel.channelsFlow.collectAsStateWithLifecycle()
    val squadIdentities by viewModel.squadIdentityBindings.collectAsStateWithLifecycle()
    val artifacts by viewModel.artifactsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val chatPreferencesSnapshot by viewModel.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = null)
    val chatPreferences = remember(chatPreferencesSnapshot) {
        (chatPreferencesSnapshot ?: io.zer0.muse.data.ChatPreferences(botPlanVisible = false)).forReading()
    }
    val showExecutionDetails = rawShowExecutionDetails && chatPreferences.showProcess
    val webSearchConfig by viewModel.webSearchConfigFlow.collectAsStateWithLifecycle(
        initialValue = io.zer0.muse.web.WebSearchConfig(),
    )
    val knowledgeDocs by viewModel.knowledgeDocsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val asrConfig by viewModel.asrConfig.collectAsStateWithLifecycle()
    val asrState by viewModel.asrState.collectAsStateWithLifecycle()
    val taskVoiceDraft by viewModel.taskVoiceDraft.collectAsStateWithLifecycle()
    val taskSteeringSelection by viewModel.taskSteeringSelection.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    val composerVoice = rememberAgentComposerVoice(viewModel, boundSessionId, composer.botId, profileOpen, asrConfig)
    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            MuseToast.show(localizedResources.getString(R.string.agent_connector_calendar_request_failed))
            viewModel.refreshConnectorHealth()
        }
    }

    val pickVisualMedia = io.zer0.muse.ui.chat.rememberVisualAttachmentPicker(
        currentRecipient = viewModel::composerRecipient,
        onSelected = { request, uris -> viewModel.addPendingImages(request.recipient, uris, context) },
    )
    val capturePhoto = io.zer0.muse.ui.chat.rememberCameraAttachmentCapture(
        currentRecipient = viewModel::composerRecipient,
        onSelected = { request, uri -> viewModel.addPendingImages(request.recipient, listOf(uri), context) },
    )

    val assistantId = composer.botId.ifBlank { AgentBotViewModel.DEFAULT_BOT_ID }
    val handoffLinks = rememberHandoffLinks(boundSessionId)
    io.zer0.muse.mcp.McpLoginHost(boundSessionId, assistantId)
    val receiptEmphasis = key(assistantId, boundSessionId) { rememberApprovalReceiptEmphasis(approvalFeedback.receipt) }
    val projection = when (val state = scopeState) {
        is AgentBotScopeState.Content -> state.projection
        is AgentBotScopeState.Error -> state.lastContent
        AgentBotScopeState.Empty,
        AgentBotScopeState.Loading,
        -> null
    }?.takeIf { it.assistantId == assistantId && it.sessionId == boundSessionId }
    val scopeError = scopeState is AgentBotScopeState.Error
    val isLoading = scopeState is AgentBotScopeState.Loading

    var workbenchTab by rememberSaveable { mutableStateOf<AgentWorkbenchTab?>(null) }
    var profilePanel by rememberSaveable { mutableStateOf<AgentWorkbenchProfilePanel?>(null) }
    var showPersona by rememberSaveable { mutableStateOf(false) }
    var returnToProfileTrigger by remember(assistantId) { mutableStateOf(false) }
    var profileOpenedFor by remember(assistantId) { mutableStateOf<String?>(null) }
    val profileFocusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val profileInputMode = androidx.compose.ui.platform.LocalInputModeManager.current
    BackHandler(enabled = profileOpen) { onProfileOpenChange(false) }
    var taskDisplayPreview by remember(boundSessionId) { mutableStateOf<AgentTaskDisplaySelection?>(null) }
    val setupOpen = rememberSaveable { mutableStateOf(false) }
    var showComputeNodeSetup by setupOpen
    val repairTarget = remember { mutableStateOf<RemoteComputeNodeEntity?>(null) }
    var sshRepairTarget by repairTarget
    var showKnowledgePicker by rememberSaveable { mutableStateOf(false) }
    var viewerMedia by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
    var goalPlanSelection by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    fun selectGoalPlan(plan: BotGoalPlan) {
        goalPlanSelection = arrayListOf(
            assistantId, boundSessionId, plan.sourceMessageId, plan.id, ProcessWriteGate.generation.toString(),
        )
    }
    LaunchedEffect(assistantId, boundSessionId) {
        val selection = goalPlanSelection
        if (selection != null && boundSessionId.isNotBlank() &&
            (selection.getOrNull(0) != assistantId || selection.getOrNull(1) != boundSessionId)
        ) goalPlanSelection = null
    }
    var pendingImagePreviewIndex by remember(boundSessionId, composer.botId, composer.pendingImages.isEmpty()) {
        mutableStateOf<Int?>(null)
    }

    fun openChannelSettings(closeWorkbench: Boolean = true) {
        if (closeWorkbench) workbenchTab = null
        val assistant = assistants.firstOrNull { it.id == assistantId }
        if (assistant != null && onOpenAssistantChannels != null) {
            onOpenAssistantChannels(assistant.id, assistant.createdAt)
        } else {
            onOpenProfileDestination(AgentProfileDestination.CHANNELS, assistantId)
        }
    }

    val reconnectFixActions = buildMap<ReconnectActionKind, () -> Unit> {
        onOpenProviderSettings?.let { put(ReconnectActionKind.API_KEY, it) }
        onOpenRuntimeInstall?.let { put(ReconnectActionKind.RUNTIME, it) }
        put(ReconnectActionKind.ACCESSIBILITY) { openAccessibilitySettings(context) }
        put(ReconnectActionKind.CHANNEL) { openChannelSettings() }
        if (showExecutionDetails) {
            put(ReconnectActionKind.COMPUTE_NODE) {
                profilePanel = AgentWorkbenchProfilePanel.ENVIRONMENT
                workbenchTab = AgentWorkbenchTab.SQUAD
            }
        }
    }

    LaunchedEffect(externalWorkbenchTab) {
        if (externalWorkbenchTab != null) {
            workbenchTab = externalWorkbenchTab
            onExternalWorkbenchTabConsumed()
        }
    }
    LaunchedEffect(workbenchTab, showExecutionDetails, profileOpen) {
        if (workbenchTab != null && showExecutionDetails) viewModel.refreshConnectorHealth()
        if (profileOpen || workbenchTab != null && showExecutionDetails) viewModel.refreshComputeNodes()
    }

    val selectionEpoch = viewModel.transcriptEpoch
    val transcriptFollow = key(assistantId, boundSessionId, selectionEpoch) {
        rememberAgentTranscriptFollow(
            boundSessionId,
            transcript.lastOrNull()?.messageId,
            streaming,
            foregroundMcpApproval?.requestId,
            projection?.inProgress?.size,
            busy.error,
            chatPreferences,
            isCurrentConversation = { viewModel.isCurrentStatusScope(assistantId, boundSessionId) },
        )
    }
    val transcriptListState = transcriptFollow.list
    val reducedTranscriptMotion = io.zer0.muse.ui.theme.MuseMotion.isReducedMotion()

    val lifecycleOwner = LocalLifecycleOwner.current
    val hasActiveForegroundWork by rememberUpdatedState(
        streaming.active || busy.sending || busy.typing ||
            projection?.inProgress.orEmpty().isNotEmpty() ||
            projection?.pendingApprovals.orEmpty().isNotEmpty(),
    )
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.tickScheduler()
                viewModel.runTurnOnce()
                delay(if (hasActiveForegroundWork) 3_000L else 15_000L)
            }
        }
    }

    val activeAssistant = assistants.firstOrNull { it.id == composer.botId }
    val resolvedName = activeAssistant?.name.orEmpty().ifBlank {
        assistantName.ifBlank { stringResource(R.string.assistant_repo_default_name) }
    }
    val profileAssistant = agentProfileAssistant(activeAssistant, resolvedName, avatarUri)
    val foregroundStatus by remember(viewModel, assistantId) {
        viewModel.observeForegroundStatus(assistantId)
    }.collectAsStateWithLifecycle(initialValue = AgentForegroundStatus())

    var showReasoning by remember(composer.botId, boundSessionId) { mutableStateOf(false) }
    val canChooseReasoning = boundSessionId.isNotBlank() && composer.botId == assistantId &&
        !busy.sending && !busy.typing && !streaming.active
    if (showReasoning && canChooseReasoning) {
        foregroundStatus.reasoning?.let { decision ->
            io.zer0.muse.ui.common.chat.ReasoningSelector(
                decision = decision,
                onDismiss = { showReasoning = false },
                onSelect = { viewModel.selectForegroundReasoning(composer.botId, boundSessionId, it) },
            )
        }
    }
    val planVisible = chatPreferencesSnapshot?.botPlanVisible == true
    val botLiveMenuRows = BotLiveSettingsMenuRows(viewModel, assistantId, boundSessionId, planVisible)
    val pendingApprovals = projection?.pendingApprovals.orEmpty()
    val approvedTaskIds = remember(pendingApprovals) { pendingApprovals.mapTo(hashSetOf()) { it.taskId } }
    val hiddenTaskIds = projection?.hiddenConversationTaskIds.orEmpty()
    fun requiresAttention(task: AgentBotUiState.TaskRow): Boolean =
        task.taskId in approvedTaskIds || BotTaskStatus.requiresConversationAttention(task.status)
    fun canShowTask(task: AgentBotUiState.TaskRow): Boolean =
        task.taskId !in hiddenTaskIds && (planVisible || requiresAttention(task))
    val inProgressTasks = projection?.inProgress.orEmpty().filter(::canShowTask)
    val needsActionTasks = projection?.needsAction.orEmpty().filter(::canShowTask)
    val recentTasks = projection?.recent.orEmpty().filter { task ->
        task.taskId !in hiddenTaskIds && (planVisible || task.hasVerifiedOutputs)
    }
    val allTasks = inProgressTasks + needsActionTasks + recentTasks
    val dismissTaskCard: (AgentBotUiState.TaskRow) -> Unit = { task ->
        viewModel.dismissConversationTask(assistantId, boundSessionId, task.taskId, task.revision)
    }
    val openTask = onOpenTask ?: viewModel::openTaskDetails
    val scopedTaskIds = remember(projection, boundSessionId, allTasks) {
        if (projection?.sessionId == boundSessionId) allTasks.mapTo(hashSetOf()) { it.taskId } else emptySet()
    }
    val scopedDisplays = remember(activeVirtualDisplays, scopedTaskIds) {
        liveDisplaysInTaskScope(activeVirtualDisplays.values, scopedTaskIds)
    }
    val activeVirtualDisplay = scopedDisplays.firstOrNull()
    val openLiveDisplay: (ActiveVirtualDisplay) -> Unit = { display ->
        if (display.taskId.isBlank() || display.taskId in scopedTaskIds) {
            taskDisplayPreview = viewModel.composerRecipient()?.let { AgentTaskDisplaySelection(display, it) }
        }
    }
    val candidates = projection?.candidates.orEmpty()
    val annotationsByMsg = projection?.annotationsByMessage.orEmpty()
    val hiddenCardIds = projection?.hiddenConversationCardIds.orEmpty()
    val cards = projection?.cards.orEmpty().filter { it.cardId !in hiddenCardIds }

    val missionAnchorByTaskId = remember(cards) {
        cards.filter { it.kind == BotCardKind.MISSION && it.taskId.isNotBlank() && it.anchorMessageId.isNotBlank() }
            .associate { it.taskId to it.anchorMessageId }
    }
    val collapsedResults = remember(projection, assistantId, boundSessionId, scopedTaskIds, planVisible) {
        if (planVisible) emptyList() else projection?.collapsedResults(assistantId, boundSessionId, scopedTaskIds).orEmpty()
    }
    val tasksByAnchor = remember(allTasks, collapsedResults, transcript, missionAnchorByTaskId, retrySources) {
        val messageIds = transcript.mapTo(mutableSetOf()) { it.messageId }
        (allTasks + collapsedResults.filter { it.requestMessageId in messageIds }).groupBy { task ->
            task.requestMessageId.takeIf { it in messageIds }
                ?: missionAnchorByTaskId[task.taskId]?.takeIf { it in messageIds }?.let { anchor ->
                    retrySources[anchor]?.messageId ?: anchor
                }
        }
    }
    val choiceCardsByAnchor = remember(cards, transcript) {
        val messageIds = transcript.mapTo(mutableSetOf()) { it.messageId }
        cards
            .filter { it.kind == BotCardKind.CHOICE && it.anchorMessageId in messageIds }
            .groupBy { it.anchorMessageId }
    }
    val cueCards = remember(cards) {
        cards.filter {
            it.kind == BotCardKind.CUE_BRIEFING &&
                !io.zer0.muse.data.milestone.CompanionshipMilestones.isAnnouncement(it.title)
        }
    }
    val reconnectCards = remember(cards) {
        cards.filter { it.kind == BotCardKind.RECONNECT && it.status == BotCardStatus.ACTIVE }
    }
    val failedRepliesByAnchor = remember(cards) {
        cards.filter { it.kind == BotCardKind.REPLY_FAILURE && it.status == BotCardStatus.ACTIVE }
            .associateBy { it.anchorMessageId }
    }
    val watcherConfirmCardsByAnchor = remember(cards, transcript) {
        val messageIds = transcript.mapTo(mutableSetOf()) { it.messageId }
        cards
            .filter {
                it.kind == AgentWatcherEngine.CARD_KIND_WATCHER_CONFIRM &&
                    it.status == BotCardStatus.ACTIVE &&
                    it.anchorMessageId in messageIds
            }
            .groupBy { it.anchorMessageId }
    }
    val unanchoredWatcherConfirmCards = remember(cards, watcherConfirmCardsByAnchor) {
        val anchoredIds = watcherConfirmCardsByAnchor.values.flatten().mapTo(mutableSetOf()) { it.cardId }
        cards.filter {
            it.kind == AgentWatcherEngine.CARD_KIND_WATCHER_CONFIRM &&
                it.status == BotCardStatus.ACTIVE &&
                it.cardId !in anchoredIds
        }
    }
    val unanchoredChoiceCards = remember(cards, choiceCardsByAnchor) {
        val anchoredIds = choiceCardsByAnchor.values.flatten().mapTo(mutableSetOf()) { it.cardId }
        cards.filter { it.kind == BotCardKind.CHOICE && it.cardId !in anchoredIds }
    }

    val unhandledTasks = remember(tasksByAnchor, needsActionTasks, approvedTaskIds) {
        val unanchored = tasksByAnchor[null].orEmpty().filter { it.needsConversationAction() && requiresAttention(it) }
        val seenIds = unanchored.mapTo(mutableSetOf()) { it.taskId }
        unanchored + needsActionTasks.filter { it.taskId !in seenIds && it.needsConversationAction() && requiresAttention(it) }
    }
    val activeBadgeCount = inProgressTasks.size + unhandledTasks.size + pendingApprovals.size
    val latestRequestId = transcript.lastOrNull { it.role == AgentBotUiState.Role.USER }?.messageId
    val runningTasks = inProgressTasks.filter { it.status in setOf(BotTaskStatus.QUEUED, BotTaskStatus.RUNNING, BotTaskStatus.REVIEWING) }
    val actionTaskIds = remember(needsActionTasks) { needsActionTasks.mapTo(hashSetOf()) { it.taskId } }
    val currentTaskIds = remember(inProgressTasks, actionTaskIds) {
        inProgressTasks.mapTo(actionTaskIds.toMutableSet()) { it.taskId }
    }
    val showingReply = streaming.active && foregroundMcpApproval == null
    val latestOutputs = remember(allTasks, latestRequestId) {
        allTasks.filter { it.requestMessageId == latestRequestId }
            .flatMap { task -> task.verifiedOutputs.map { task to it } }
            .distinctBy { (_, output) -> output.id }
    }
    val animatedOutputKey = rememberBotDeliveryAnimation(
        sessionId = boundSessionId,
        requestId = latestRequestId,
        workingThisRequest = showingReply || runningTasks.any { it.requestMessageId == latestRequestId },
        verifiedFileKeys = latestOutputs.map { (task, output) -> task.verifiedOutputKey(output) },
    )
    val timeline =
        remember(transcript, tasksByAnchor, choiceCardsByAnchor, watcherConfirmCardsByAnchor, currentTaskIds, showExecutionDetails) {
            BotCasualTimeline(transcript) { message ->
                tasksByAnchor[message.messageId].orEmpty().any { task ->
                    task.taskId in currentTaskIds || task.needsConversationAction() || task.hasVerifiedOutputs ||
                        BotTaskStatus.isTerminal(task.status) ||
                        (showExecutionDetails && task.steps.isNotEmpty())
                } ||
                    message.messageId in choiceCardsByAnchor || message.messageId in watcherConfirmCardsByAnchor
            }
        }
    val visibleTranscript = timeline.messages
    val selection = transcriptFollow.selection
    val selectionCopyScope = rememberCoroutineScope()
    val selectedMessage = selection.snapshot
    if (selectedMessage != null) {
        val createdAt = remember(selection, selectedMessage) { activeAssistant?.createdAt }
        val sourcePresent by remember(viewModel, selection, selectedMessage) {
            viewModel.observeSelectionSource(
                assistantId, boundSessionId, selectedMessage.messageId, createdAt, selectionEpoch,
            )
        }.collectAsStateWithLifecycle(initialValue = true)
        val changed = (createdAt != null && activeAssistant?.createdAt != createdAt) ||
            transcript.any { it.messageId == selectedMessage.messageId && it.publicationId != selectedMessage.versionId }
        if (!sourcePresent || changed || profileOpen || !viewModel.isCurrentStatusScope(assistantId, boundSessionId)) {
            SideEffect { selection.close() }
        } else {
            io.zer0.muse.ui.chat.ConversationSelectionPanel(selection) { text ->
                selectionCopyScope.launch { io.zer0.muse.ui.chat.copyChatText(context, text) }
            }
        }
    }
    val transcriptStartIndex = reconnectCards.size +
        (if (hasOlderTranscript) 1 else 0) + (if (reconnectFeedback.receipt != null) 1 else 0)
    val echoes by viewModel.inputEchoes.collectAsStateWithLifecycle()
    val pendingInputs = remember(echoes, transcript, assistantId, boundSessionId) {
        if (echoes.isEmpty()) {
            emptyList()
        } else {
            val committedIds = transcript.mapTo(hashSetOf()) { it.messageId }
            echoes.filter {
                it.id !in committedIds && it.botId == assistantId && it.sessionId == boundSessionId &&
                    viewModel.isCurrentInputEcho(it)
            }
        }
    }
    val unanchoredTaskRows = remember(tasksByAnchor, currentTaskIds, showExecutionDetails) {
        tasksByAnchor[null].orEmpty().filter { task ->
            task.taskId in currentTaskIds || task.hasVerifiedOutputs || (showExecutionDetails && task.steps.isNotEmpty())
        }
    }
    val visiblePendingInputCount = remember { mutableIntStateOf(pendingInputs.size) }
    val isCurrentStatusScope = { viewModel.isCurrentStatusScope(assistantId, boundSessionId) }
    val openScopedTask: (String) -> Unit = { taskId ->
        if (isCurrentStatusScope()) openTask(taskId)
    }
    val openApproval: (Int) -> Unit = { index ->
        if (isCurrentStatusScope()) {
            transcriptFollow.following = false
            transcriptListState.requestScrollToItem(index)
        }
    }
    val statusTurn = viewModel.currentStatusTurn(assistantId, boundSessionId)
    val replyKey = statusTurn?.let { "${it.requestId}:${it.requestRevision}" }
    val stopCheck by viewModel.foregroundStopCheck.collectAsStateWithLifecycle()
    val checkingStop = isCurrentStatusScope() && viewModel.checkingCurrentStop(stopCheck)
    val stopForegroundReply = if (streaming.active) viewModel.foregroundReplyStopAction(assistantId, boundSessionId) else null
    val scopedStatusProjection = isCurrentStatusScope() &&
        projection?.let { it.sessionId == boundSessionId && it.assistantId == assistantId } == true
    val statusConversationKey = "$assistantId:$boundSessionId"
    val conversationPlanRevision = projection?.contextRestartSequence ?: 0L
    val conversationPlans = remember(projection?.cards, projection?.hiddenConversationCardIds, conversationPlanRevision, scopedStatusProjection) {
        projection?.takeIf { scopedStatusProjection }?.taskPlans(includeHistory = true).orEmpty()
    }
    val planBarGeneration = io.zer0.common.ProcessWriteGate.generation
    val contextRestartSequence = projection?.contextRestartSequence ?: 0L
    val planBarNavigation = remember(statusConversationKey, planBarGeneration, contextRestartSequence) {
        BotPlanBarNavigation()
    }
    LaunchedEffect(profileOpen) {
        if (profileOpen) {
            planBarNavigation.request = null
            planBarNavigation.closeInlinePlan()
        }
    }
    val updateConversationPlan: (BotTaskPlanUi, Boolean) -> Unit = { plan, open ->
        planBarNavigation.changePlanVisibility(plan.dockKey, open) { result ->
            viewModel.setConversationTaskPlanOpen(assistantId, boundSessionId, plan, conversationPlanRevision, open, result)
        }
    }
    val assistantReplyReveal = io.zer0.muse.ui.chat.rememberAssistantReplyReveal(
        conversation = statusConversationKey.takeIf { boundSessionId.isNotBlank() && isCurrentStatusScope() },
        enabled = chatPreferences.showAssistantReplyBubbles,
        running = streaming.active || busy.sending,
        hasStreamingBody = chatPreferences.showAssistantReplyBubbles && streaming.active && remember(streaming.text) {
            streaming.text.hasDisplayableReplyBody()
        },
        latestReplyId = transcript.lastOrNull { it.role == AgentBotUiState.Role.BOT }?.messageId,
        turnKey = latestRequestId,
        cancelled = latestRequestId?.let(foregroundTurns::get)?.stopped == true || busy.error != null,
    )
    val statusSettings: io.zer0.muse.data.SettingsRepository = koinInject()
    val statusCoroutineScope = rememberCoroutineScope()
    val botStatus = remember(statusConversationKey, contextRestartSequence, planBarGeneration) { Ui106BotStatusState() }
    val hiddenStatusKinds = chatPreferences.hiddenConversationStatusKinds
    val goalRuns by remember(viewModel, statusConversationKey, contextRestartSequence, planBarGeneration) {
        viewModel.observeGoalPlans()
    }.collectAsStateWithLifecycle(initialValue = emptyList())
    fun currentGoalForTask(task: AgentBotUiState.TaskRow): BotGoalPlanRun? = goalRuns.firstOrNull {
        it.task.botId == assistantId && it.task.originSessionId == boundSessionId &&
            it.task.taskId == task.taskId && it.task.revision == task.revision &&
            it.dockInContext && it.dockContextSequence == contextRestartSequence
    }

    val hasPlanDraft = remember(transcript) { transcript.any { it.goalPlanDraft() != null } }
    val hasConversationPlans = scopedStatusProjection && (conversationPlans.isNotEmpty() || hasPlanDraft ||
        goalRuns.any { it.task.botId == assistantId && it.task.originSessionId == boundSessionId && it.steps.isNotEmpty() })
    val closeBottomBotPlan: () -> Unit = {
        planBarNavigation.request = null
        planBarNavigation.closeInlinePlan()
    }
    val canOpenBotStatus = {
        isCurrentStatusScope() && !ProcessWriteGate.restoring && ProcessWriteGate.generation == planBarGeneration
    }
    val openAllBotStatus: () -> Unit = {
        if (canOpenBotStatus()) {
            closeBottomBotPlan()
            botStatus.openAll()
        }
    }
    val openBotStatusItem: (Ui106BotStatusItem) -> Unit = { item ->
        if (canOpenBotStatus()) {
            closeBottomBotPlan()
            botStatus.close()
            if (profileOpen) onProfileOpenChange(false)
            item.action?.invoke()
        }
    }
    val visiblePlanTarget = planBarNavigation.visiblePlanTarget
    val matchingBottomPlan: (AgentBotUiState.TaskRow) -> Boolean = { task ->
        visiblePlanTarget?.let { it.taskId == task.taskId && it.revision == task.revision } == true
    }
    val visibleUnanchoredTaskRows = remember(
        unanchoredTaskRows,
        planVisible,
        currentTaskIds,
        visiblePlanTarget,
        actionTaskIds,
        showExecutionDetails,
    ) {
        unanchoredTaskRows.filter { task ->
            (planVisible && task.taskId in currentTaskIds && !matchingBottomPlan(task)) ||
                task.taskId in actionTaskIds ||
                task.hasVerifiedOutputs ||
                (showExecutionDetails && task.botExecutionSteps().isNotEmpty())
        }
    }
    val foregroundApprovalIndex = {
        transcriptStartIndex + visibleTranscript.size + visiblePendingInputCount.intValue + visibleUnanchoredTaskRows.size
    }
    val backgroundApprovalStart = {
        foregroundApprovalIndex() +
            (if (foregroundMcpApproval != null) 1 else 0) + (if (approvalFeedback.receipt != null) 1 else 0)
    }
    val openStatusTask: (String, Int) -> Unit = { taskId, revision ->
        val target = sequenceOf(planBarNavigation.visiblePlanTarget, planBarNavigation.action?.target)
            .filterNotNull().firstOrNull { it.taskId == taskId && it.revision == revision }
        if (target != null) {
            planBarNavigation.request = target
        } else {
            openScopedTask(taskId)
        }
    }
    val scrollToStatusMessage: (String) -> Unit = { messageId ->
        val index = visibleTranscript.indexOfFirst { it.messageId == messageId }
        if (index >= 0) openApproval(transcriptStartIndex + index)
    }
    val handoffNavigation by viewModel.handoffNavigation.collectAsStateWithLifecycle()
    LaunchedEffect(handoffNavigation, boundSessionId, assistantId) {
        val link = handoffNavigation ?: return@LaunchedEffect
        if (link.origin.targetSessionId != boundSessionId || link.origin.targetAssistantId != assistantId) return@LaunchedEffect
        val proposal = link.proposalId?.let { viewModel.loadGoalPlanPreviewSource(assistantId, boundSessionId, it) }
        val plan = proposal?.goalPlanDraft()?.plan
        if (isCurrentStatusScope() && viewModel.handoffNavigation.compareAndSet(link, null)) {
            if (plan != null) selectGoalPlan(plan) else scrollToStatusMessage(link.proposalId ?: link.origin.requestId)
        }
    }
    val statusScopeValid = canOpenBotStatus()
    val botStatusItems = botConversationStatusItems(statusScopeValid) {
        buildList {
            val approvalNote = stringResource(R.string.ui106_botstatus_confirmation)
            val verifyNote = stringResource(R.string.ui106_botstatus_verify)
            val approvalAction = stringResource(R.string.agent_status_open_approval)
            val openTaskLabel = stringResource(R.string.agent_screen_open_task)
            val taskTitle = stringResource(R.string.chat_status_collaboration)
            foregroundMcpApproval?.takeIf { statusTurn != null }?.let { request ->
                add(
                    Ui106BotStatusItem(
                        id = "foreground:${request.requestId}",
                        kind = ConversationStatusKind.ACTION,
                        title = safeBotApprovalValue(request.purpose).ifBlank { agentApprovalToolLabel(request.toolName) },
                        note = approvalNote,
                        actionLabel = approvalAction,
                        action = {
                            if (viewModel.foregroundMcpApproval.value?.requestId == request.requestId) {
                                openApproval(foregroundApprovalIndex())
                            }
                        },
                    ),
                )
            }
            if (scopedStatusProjection) {
                pendingApprovals.forEachIndexed { index, approval ->
                    add(
                        Ui106BotStatusItem(
                            id = "approval:${approval.approvalId}",
                            kind = ConversationStatusKind.ACTION,
                            title = agentApprovalToolLabel(approval.toolName),
                            note = approvalNote,
                            actionLabel = approvalAction,
                            action = { openApproval(backgroundApprovalStart() + index) },
                        ),
                    )
                }
                val rawTasks = projection?.taskRows.orEmpty().distinctBy { it.taskId }
                val attentionTasks = rawTasks.filter { task ->
                    task.taskId !in approvedTaskIds &&
                        (task.status == BotTaskStatus.WAITING_APPROVAL || task.status == BotTaskStatus.NEEDS_USER ||
                            AgentBotUiState.TaskAction.VERIFY in task.actions)
                }
                attentionTasks.forEach { task ->
                    add(
                        Ui106BotStatusItem(
                            id = "attention:${task.taskId}:${task.revision}",
                            kind = ConversationStatusKind.ACTION,
                            title = safeBotApprovalValue(task.goal).ifBlank { stringResource(R.string.chat_status_action) },
                            note = when {
                                task.status == BotTaskStatus.WAITING_APPROVAL -> approvalNote
                                AgentBotUiState.TaskAction.VERIFY in task.actions -> verifyNote
                                else -> agentStatusLabel(task.status)
                            },
                            actionLabel = openTaskLabel,
                            action = { openScopedTask(task.taskId) },
                            showInHeader = task.status == BotTaskStatus.WAITING_APPROVAL ||
                                task.status == BotTaskStatus.NEEDS_USER,
                        ),
                    )
                }
                watcherConfirmCardsByAnchor.forEach { (anchor, watcherCards) ->
                    watcherCards.forEach { card ->
                        add(
                            Ui106BotStatusItem(
                                id = "watcher:${card.cardId}",
                                kind = ConversationStatusKind.ACTION,
                                title = safeBotApprovalValue(card.title).ifBlank { stringResource(R.string.chat_status_action) },
                                note = approvalNote,
                                actionLabel = approvalAction,
                                action = { scrollToStatusMessage(anchor) },
                            ),
                        )
                    }
                }
                unanchoredWatcherConfirmCards.forEachIndexed { index, card ->
                    add(
                        Ui106BotStatusItem(
                            id = "watcher:${card.cardId}",
                            kind = ConversationStatusKind.ACTION,
                            title = safeBotApprovalValue(card.title).ifBlank { stringResource(R.string.chat_status_action) },
                            note = approvalNote,
                            actionLabel = approvalAction,
                            action = {
                                openApproval(backgroundApprovalStart() + pendingApprovals.size +
                                    candidates.size + unanchoredChoiceCards.size + index)
                            },
                        ),
                    )
                }
                val blockedTaskIds = attentionTasks.mapTo(approvedTaskIds.toMutableSet()) { it.taskId }
                val activeTaskStates = setOf(
                    BotTaskStatus.QUEUED, BotTaskStatus.RUNNING, BotTaskStatus.REVIEWING,
                    BotTaskStatus.WAITING_RESOURCE, BotTaskStatus.CANCEL_REQUESTED,
                )
                val scopedGoals = goalRuns.filter { it.task.botId == assistantId && it.task.originSessionId == boundSessionId }
                    .distinctBy { it.task.taskId }
                val allGoalTaskIds = scopedGoals.mapTo(hashSetOf()) { it.task.taskId }
                val foregroundAction = planBarNavigation.action
                val runningHeaderLabel = stringResource(R.string.chat_list_status_in_progress)
                fun isVisibleWork(taskId: String) = planVisible && taskId !in blockedTaskIds && taskId !in hiddenTaskIds
                scopedGoals.filter { run ->
                    isVisibleWork(run.task.taskId) && run.dockInContext && run.dockContextSequence == contextRestartSequence &&
                        planBarNavigation.planIsOpen(run.dockKey(), !run.dockHidden) &&
                        run.task.status in activeTaskStates && run.control == io.zer0.muse.data.agentbot.BotGoalControlState.RUNNING
                }.forEach { run ->
                    val verified = run.steps.count { it.state == io.zer0.muse.data.agentbot.BotGoalStepState.VERIFIED }
                    val currentStep = run.steps.firstOrNull {
                        it.state == io.zer0.muse.data.agentbot.BotGoalStepState.RUNNING ||
                            it.state == io.zer0.muse.data.agentbot.BotGoalStepState.REVIEWING
                    }
                    add(
                        Ui106BotStatusItem(
                            id = "task:${run.task.taskId}:${run.task.revision}",
                            kind = ConversationStatusKind.COLLABORATION,
                            title = safeBotApprovalValue(run.plan.title).ifBlank { taskTitle },
                            note = agentStatusLabel(run.task.status),
                            headerLabel = runningHeaderLabel.takeIf { run.task.status == BotTaskStatus.RUNNING },
                            actionLabel = openTaskLabel,
                            action = { openStatusTask(run.task.taskId, run.task.revision) },
                            progress = run.steps.takeIf { it.isNotEmpty() }?.let { Ui106BotStatusProgress(verified, it.size) },
                            evidence = currentStep?.title?.let(::safeBotApprovalValue)?.takeIf(String::isNotBlank),
                        ),
                    )
                }
                rawTasks.filter { it.status in activeTaskStates && it.taskId !in allGoalTaskIds && isVisibleWork(it.taskId) }
                    .forEach { task ->
                        val feedback = foregroundAction?.takeIf {
                            it.target.taskId == task.taskId && it.target.revision == task.revision
                        }
                        add(
                            Ui106BotStatusItem(
                                id = "task:${task.taskId}:${task.revision}",
                                kind = ConversationStatusKind.COLLABORATION,
                                title = safeBotApprovalValue(task.goal).ifBlank { taskTitle },
                                note = agentStatusLabel(task.status),
                                headerLabel = runningHeaderLabel.takeIf { task.status == BotTaskStatus.RUNNING },
                                actionLabel = openTaskLabel,
                                action = { openStatusTask(task.taskId, task.revision) },
                                evidence = feedback?.stepTitle?.let(::safeBotApprovalValue)?.takeIf(String::isNotBlank)
                                    ?: feedback?.let { stringResource(it.label) }
                                    ?: safeBotApprovalValue(task.note).takeIf(String::isNotBlank),
                            ),
                        )
                    }
                scopedDisplays.forEach { display ->
                    add(
                        Ui106BotStatusItem(
                            id = "display:${display.displayId}",
                            kind = ConversationStatusKind.BROWSER,
                            title = stringResource(R.string.chat_status_browser),
                            actionLabel = stringResource(R.string.chat_status_open_activity),
                            action = { openLiveDisplay(display) },
                            evidence = safeBotApprovalValue(display.action).takeIf(String::isNotBlank),
                        ),
                    )
                }
            }
            val replyNeedsVerification = latestRequestId != null && foregroundTurns[latestRequestId]?.let {
                it.needsVerification && (it.stopped || it.endedAtElapsedMs != null)
            } == true
            if (replyNeedsVerification && latestRequestId != null && visibleTranscript.any { it.messageId == latestRequestId }) {
                add(
                    Ui106BotStatusItem(
                        id = "verify-reply:$latestRequestId",
                        kind = ConversationStatusKind.ACTION,
                        title = stringResource(R.string.bot_reply_stopped),
                        note = verifyNote,
                        actionLabel = stringResource(R.string.chat_status_open_activity),
                        action = { scrollToStatusMessage(latestRequestId) },
                        showInHeader = false,
                    ),
                )
            }
            if (statusTurn != null && (showingReply || busy.sending && foregroundMcpApproval == null)) {
                val thinking = streaming.isThinkingActive && chatPreferences.agentShowThinking
                val runningStep = foregroundTurns[statusTurn.requestId]?.runningStep
                add(
                    Ui106BotStatusItem(
                        id = "reply:$replyKey",
                        kind = ConversationStatusKind.THINKING,
                        title = stringResource(if (thinking) R.string.chat_status_thinking else R.string.agent_status_replying),
                        actionLabel = stringResource(R.string.chat_status_open_activity),
                        action = { scrollToStatusMessage(statusTurn.requestId) },
                        evidence = runningStep?.let { BotForegroundStepLabel(it) },
                    ),
                )
            }
        }
    }
    val statusSheetItems = botStatus.visible(botStatusItems, hiddenStatusKinds)
    val visibleBotStatusItems = statusSheetItems.filter { it.showInHeader }
    val currentBotStatus = botStatus.current(visibleBotStatusItems)
    SideEffect { botStatus.retainWorkingSelection(visibleBotStatusItems) }
    val openCurrentBotStatus: (Ui106BotStatusItem) -> Unit = { item ->
        if (canOpenBotStatus()) {
            if (item.requiresAttention) {
                openBotStatusItem(item)
            } else {
                closeBottomBotPlan()
                botStatus.openCurrent(item)
            }
        }
    }
    val transcriptAnchors by remember(visibleTranscript, transcriptStartIndex, retrySources) {
        derivedStateOf {
            JumpRailAnchors(
                visibleTranscript.mapIndexed { index, message ->
                    JumpRailAnchor(
                        index = transcriptStartIndex + index,
                        key = message.messageId,
                        replacementKey = retrySources[message.messageId]?.messageId ?: message.messageId,
                    )
                },
            )
        }
    }

    val isWelcomeEmpty = transcript.isEmpty() && pendingInputs.isEmpty() && allTasks.isEmpty() && cueCards.isEmpty() &&
        !streaming.active && foregroundMcpApproval == null && pendingApprovals.isEmpty()
    val density = LocalDensity.current
    var topOverlayHeightPx by remember { mutableIntStateOf(0) }
    val topOverlayPadding = with(density) { topOverlayHeightPx.toDp() }
    val savedRoutineToastText = stringResource(R.string.agent_hub_mission_saved_routine)

    // 接入外观设置中的三层聊天背景与液态玻璃效果（背景层与内容层作为兄弟节点，防止采样递归）
    val settingsRepo = remember {
        runCatching {
            org.koin.mp.KoinPlatformTools.defaultContext().getOrNull()
                ?.getOrNull<io.zer0.muse.data.SettingsRepository>()
        }.getOrNull()
    }
    val museClassic = io.zer0.muse.ui.chat.useMuseClassicHeader(settingsRepo)
    val acquaintance = if (museClassic && activeAssistant != null) {
        io.zer0.muse.ui.chat.classicAcquaintanceHeader(
            io.zer0.muse.data.AcquaintanceOwner(io.zer0.muse.data.AcquaintanceOwner.Kind.ASSISTANT, activeAssistant.id),
            activeAssistant.createdAt,
        )
    } else {
        null
    }
    val backdrop = rememberBotChatBackdrop(settingsRepo, boundSessionId, assistantId)
    var confirmRestart by remember(composer.botId, boundSessionId) { mutableStateOf(false) }
    var confirmClearHistory by remember(composer.botId, boundSessionId) { mutableStateOf(false) }
    var openChatHistory by remember(assistantId, boundSessionId) { mutableStateOf(false) }
    val historyRestoreRevision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val noteSpace by viewModel.taskNoteSpace.collectAsStateWithLifecycle()
    val pendingAction by viewModel.botActionGate.pending.collectAsStateWithLifecycle()
    val taskNotes by key(boundSessionId, assistantId, noteSpace, historyRestoreRevision) {
        remember {
            viewModel.taskNotes.observe(boundSessionId, assistantId, noteSpace.orEmpty(), true, ProcessWriteGate.generation)
        }.collectAsStateWithLifecycle(initialValue = emptyMap())
    }
    var earlierQuestion by remember(assistantId, boundSessionId, historyRestoreRevision) {
        mutableStateOf<io.zer0.muse.ui.chat.ChatMessageLocation?>(null)
    }
    LaunchedEffect(earlierQuestion, timeline) {
        earlierQuestion?.let { if (it.displayId !in timeline.positions) earlierQuestion = null }
    }
    earlierQuestion?.takeIf {
        isCurrentStatusScope() && it.displayId in timeline.positions &&
            !ProcessWriteGate.restoring && it.generation == ProcessWriteGate.generation
    }?.let { location ->
        io.zer0.muse.ui.chat.ChatMessageContextDialog(
            location = location,
            onDismiss = { earlierQuestion = null },
            canReadSource = { viewModel.canReadEarlierQuestion(assistantId, location) },
        )
    }
    if (openChatHistory) {
        AgentChatHistoryDialog(assistantId, boundSessionId, onDismiss = { openChatHistory = false }, openCurrent = true)
    }
    if (confirmRestart || confirmClearHistory) {
        val clear = confirmClearHistory
        val dismiss = {
            confirmRestart = false
            confirmClearHistory = false
        }
        MuseDialog(
            title = stringResource(if (clear) R.string.ui107_bot_clear_history else R.string.chat_tool_restart_context),
            confirmText = stringResource(if (clear) R.string.common_clear else R.string.ui107_bot_restart),
            content = {
                Column {
                    Text(stringResource(if (clear) R.string.ui107_bot_clear_history_body else R.string.ui107_bot_restart_body))
                    if (!clear) {
                        androidx.compose.material3.TextButton(onClick = {
                            confirmRestart = false
                            openChatHistory = true
                        }) { Text(stringResource(R.string.agent_chat_history_title)) }
                        androidx.compose.material3.TextButton(onClick = {
                            confirmRestart = false
                            confirmClearHistory = true
                        }) { Text(stringResource(R.string.ui107_bot_clear_history), color = MaterialTheme.colorScheme.error) }
                    }
                }
            },
            destructive = clear,
            onDismissRequest = dismiss,
            onConfirm = {
                dismiss()
                viewModel.restartConversationContext(composer.botId, boundSessionId, clearHistory = clear)
            },
        )
    }
    var deleteTarget by remember(composer.botId, boundSessionId) { mutableStateOf<AgentBotUiState.PublishedMessage?>(null) }
    var showBackground by remember(boundSessionId) { mutableStateOf(false) }
    BotChatBackdropDialog(settingsRepo, boundSessionId, backdrop.selectedPath, showBackground) { showBackground = false }
    var acpNodeId by rememberSaveable { mutableStateOf<String?>(null) }
    var collaborationRoomNodeId by rememberSaveable { mutableStateOf<String?>(null) }
    var acpBotId by rememberSaveable { mutableStateOf("") }
    var acpOriginSession by rememberSaveable { mutableStateOf("") }
    var a2aDispatchOrigin by rememberSaveable { mutableStateOf<String?>(null) }
    var a2aDispatchBot by rememberSaveable { mutableStateOf("") }
    var showWorkspaceScope by remember(boundSessionId, composer.botId) { mutableStateOf(false) }
    val glassConfig = io.zer0.muse.ui.theme.LocalLiquidGlass.current
    val pageLayerBackdrop = sharedPageBackdrop ?: rememberGlassBackdrop(glassConfig)
    val liveTaskStatuses = rememberBotCasualLiveStatuses(viewModel, assistantId, boundSessionId, settingsRepo)
    val isTranscriptVisible = !profileOpen && workbenchTab == null && taskDetails == null && candidatePreview == null &&
        viewerMedia == null && pendingImagePreviewIndex == null && deleteTarget == null && !confirmRestart &&
        !confirmClearHistory && !openChatHistory && earlierQuestion == null &&
        !showKnowledgePicker && !showWorkspaceScope && !showBackground && goalPlanSelection == null &&
        taskVoiceDraft == null && taskSteeringSelection == null &&
        taskDisplayPreview == null && !showComputeNodeSetup && acpNodeId == null && a2aDispatchOrigin == null &&
        collaborationRoomNodeId == null
    val photoHandoff = rememberPhotoSendHandoff(
        conversation = "$assistantId:$boundSessionId:${composer.botId}",
        enabled = isTranscriptVisible && boundSessionId.isNotBlank(),
    )
    HomeAssistantReadEffect(
        enabled = homeTranscriptActive && isTranscriptVisible && isCurrentStatusScope() && scopedStatusProjection &&
            !planBarNavigation.openPlanList && !showPersona,
        assistantCreatedAt = assistants.firstOrNull { it.id == assistantId && it.enabled }?.createdAt,
        assistantId = assistantId,
        sessionId = boundSessionId,
        restartSequence = contextRestartSequence,
        generation = planBarGeneration,
        transcript = visibleTranscript,
        list = transcriptListState,
        scopeIsCurrent = isCurrentStatusScope,
    )
    val unreadTranscript = rememberBotCasualUnread(
        conversationId = "$statusConversationKey:${io.zer0.common.ProcessWriteGate.generation}",
        timeline = timeline,
        list = transcriptListState,
        ready = projection != null && !isLoading,
        isConversationVisible = isTranscriptVisible,
        isCurrentConversation = isCurrentStatusScope,
    )

    val profileDetail: @Composable (AgentProfileAvatarMotion?) -> Unit = { avatarMotion ->
        val runtime by RuntimeInstallStatus.state.collectAsStateWithLifecycle()
        val installing by RuntimeInstallStatus.serviceActive.collectAsStateWithLifecycle()
        val mcpConfigured by viewModel.profileMcpConfigured.collectAsStateWithLifecycle(initialValue = false)
        var runtimeChecked by remember { mutableStateOf(false) }
        LaunchedEffect(context) {
            withContext(Dispatchers.IO) { RuntimeInstallStatus.refresh(context) }
            runtimeChecked = true
        }
        val identity = squadIdentities[assistantId]
        val savedPlace = io.zer0.muse.data.computenode.ExecutionPlace.fromPersistedComputeNodeId(
            identity?.defaultComputeNodeId.orEmpty(),
        )
        val locationCatalog = io.zer0.muse.computenode.ExecutionLocationMapper.catalog(computeNodes, computeNodeSnapshots)
        val resolvedLocation = io.zer0.muse.computenode.ExecutionLocationMapper.resolve(savedPlace, locationCatalog)
        val node = when (savedPlace) {
            is io.zer0.muse.data.computenode.ExecutionPlace.PairedComputer ->
                computeNodes.firstOrNull { it.nodeId == savedPlace.nodeId }
            io.zer0.muse.data.computenode.ExecutionPlace.Phone ->
                computeNodes.firstOrNull { it.isDefault }
        }
        val nodeStatus = node?.let { computeNodeSnapshots[it.nodeId]?.status ?: ComputeNodeStatus.fromWire(it.status) }
        val profileEnvironment = agentProfileEnvironment(
            runtime.takeIf { runtimeChecked },
            installing,
            node?.name.orEmpty().ifBlank { resolvedLocation.displayName },
            nodeStatus,
            activeVirtualDisplay,
            node != null,
        )
        AgentProfileDetailScreen(
            assistant = profileAssistant,
            avatarMotion = avatarMotion,
            modelStatus = foregroundStatus.toProfileStatus(),
            environment = profileEnvironment,
            channelsConfigured = channels.any { it.assistantId == assistantId },
            mcpConfigured = mcpConfigured,
            onBack = { onProfileOpenChange(false) },
            onShare = activeAssistant?.let { assistant -> { shareAssistantJson(context, assistant) } },
            onOpenEnvironment = {
                profilePanel = AgentWorkbenchProfilePanel.ENVIRONMENT
                workbenchTab = AgentWorkbenchTab.SQUAD
            },
            onOpenLive = activeVirtualDisplay?.let { display -> { openLiveDisplay(display) } },
            onOpenRuntime = onOpenRuntimeInstall,
            onOpenWorkspace = onOpenWorkspace,
            onOpenWorkbench = { workbenchTab = AgentWorkbenchTab.FOLLOW_UP },
            onSwitchAssistant = { workbenchTab = AgentWorkbenchTab.SQUAD },
            onOpenPersona = { showPersona = true },
            onOpenModelRouting = {
                profilePanel = AgentWorkbenchProfilePanel.MODEL_ROUTING
                workbenchTab = AgentWorkbenchTab.FOLLOW_UP
            },
            pendingTaskCount = activeBadgeCount,
            onOpenStatus = openAllBotStatus,
            onNavigate = { destination ->
                if (destination == AgentProfileDestination.CHANNELS) openChannelSettings(closeWorkbench = false)
                else onOpenProfileDestination(destination, assistantId)
            },
            modifier = modifier,
        )
    }
    AgentProfilePages(profileOpen, assistantId, profileOpenedFor, planBarNavigation, profileDetail) { avatarMotion ->
        AgentConversationViewport(modifier) {
            val compact = LocalAgentCompactConversation.current
            val dockedInput = pendingInputs.lastOrNull { !it.retry }.takeUnless { compact }
            val visiblePendingInputs = remember(pendingInputs, dockedInput?.id) {
                pendingInputs.filter { it.id != dockedInput?.id }
            }
            SideEffect { visiblePendingInputCount.intValue = visiblePendingInputs.size }
            val pendingForScroll = visiblePendingInputs.lastOrNull()
            FollowPendingAgentInput(
                transcriptFollow,
                pendingForScroll?.id,
                transcriptStartIndex + visibleTranscript.size + visiblePendingInputs.lastIndex,
                chatPreferences.autoScrollToBottom,
            )
            PhotoSendHandoffHost(photoHandoff, Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .recordGlassBackdrop(pageLayerBackdrop).background(MaterialTheme.colorScheme.background),
                    ) {
                        // 内容层内部隔离 backdrop 采样源，避免滚动流内的流内玻璃胶囊（如 AgentInlineIdentityBar）
                        // 反向采样自身所属的 backdrop 导致 HWUI RenderThread 递归崩溃。
                        androidx.compose.runtime.CompositionLocalProvider(
                            LocalChatWallpaperIsDark provides backdrop.dark,
                            LocalChatLinkConsent provides rememberChatLinkConsent(boundSessionId.takeIf { it.isNotBlank() }?.let { "$assistantId:$it" }),
                            io.zer0.muse.ui.chat.LocalConversationSelection provides transcriptFollow.selection,
                            io.zer0.muse.ui.common.chat.LocalReadingCount provides transcriptFollow.readingCount,
                            LocalChatMessageCanvas provides MaterialTheme.colorScheme.background.takeIf {
                                !backdrop.custom
                            },
                            io.zer0.muse.ui.common.chat.LocalMoodCardHasCustomBackdrop provides
                                backdrop.custom,
                            io.zer0.muse.ui.theme.LocalLayerBackdrop provides null,
                            io.zer0.muse.ui.theme.LocalInsideBackdropRecorder provides
                                (
                                    pageLayerBackdrop != null ||
                                        io.zer0.muse.ui.theme.LocalInsideBackdropRecorder.current
                                    ),
                        ) {
                            if (backdrop.wallpaper != null) {
                                ChatWallpaperImage(
                                    wallpaper = backdrop.wallpaper,
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxSize(),
                                    showPlaceholder = false,
                                )
                            } else {
                                backdrop.gradient?.let { gradient -> Box(Modifier.fillMaxSize().background(gradient.brush())) }
                            }

                            if (!isWelcomeEmpty || io.zer0.muse.data.agentbot.BotLiveFeatures.enabled(assistantId)) {
                                val transcriptMargin = if (chatPreferences.bubbleFullWidth) MuseSpacing.sm else MusePaddings.screen
                                val transcriptViewportPadding = agentConversationTranscriptPadding(
                                    top = topOverlayPadding,
                                    margin = transcriptMargin,
                                    follow = transcriptFollow,
                                )
                                LazyColumn(
                                    modifier = agentConversationTranscriptBounds(transcriptFollow)
                                        .then(transcriptFollow.transcriptModifier)
                                        .museJumpRail(
                                            listState = transcriptListState,
                                            sessionId = boundSessionId.takeUnless {
                                                isLoading || loadingOlderTranscript || visibleTranscript.isEmpty()
                                            },
                                            contentPadding = transcriptViewportPadding,
                                            edgeWidth = MuseSpacing.sm,
                                            anchors = { transcriptAnchors },
                                            isCurrentSession = { viewModel.boundSessionId.value == boundSessionId },
                                            onNavigationChanged = transcriptFollow::onJumpRailChanged,
                                        ),
                                    state = transcriptListState,
                                    userScrollEnabled = !isWelcomeEmpty,
                                    contentPadding = transcriptViewportPadding,
                                    verticalArrangement = Arrangement.spacedBy(MusePaddings.auxGap),
                                ) {
                                    if (hasOlderTranscript) {
                                        item(key = "load-older") {
                                            Box(
                                                modifier = Modifier.fillMaxWidth(),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                MuseCapsuleButton(
                                                    text = stringResource(R.string.agent_screen_load_older),
                                                    onClick = viewModel::loadOlderTranscript,
                                                    loading = loadingOlderTranscript,
                                                    variant = IosCapsuleButtonVariant.Text,
                                                    fillWidth = false,
                                                    size = MuseButtonSize.Compact,
                                                )
                                            }
                                        }
                                    }

                                    reconnectFeedback.receipt?.let { receipt ->
                                        item(key = "reconnect-receipt") {
                                            AgentReconnectReceipt(receipt, onOpenTask ?: viewModel::openTaskDetails) {
                                                viewModel.dismissReconnectReceipt(receipt)
                                            }
                                        }
                                    }
                                    items(reconnectCards, key = { "reconnect:${it.cardId}" }) { card ->
                                        AgentReconnectCard(
                                            card = card,
                                            fixActions = reconnectFixActions,
                                            feedback = reconnectFeedback.cards[card.cardId],
                                            onRetry = { viewModel.retryReconnect(card) },
                                            onDismiss = { viewModel.dismissReconnect(card) },
                                        )
                                    }

                                    items(visibleTranscript, key = { it.messageId }) { message ->
                                        val tasks = tasksByAnchor[message.messageId].orEmpty()
                                        val turn = foregroundTurns[message.messageId]
                                        val requestId = retrySources[message.messageId]?.messageId
                                        val replyFailureCard = failedRepliesByAnchor[message.messageId]
                                        val replyFailure = replyFailureCard?.let { agentReplyFailure(it.title) } ?: turn?.replyFailure
                                        val canInlineRetryFailure = replyFailure?.canRetry == true &&
                                            message.messageId == latestRequestId &&
                                            replyFailureCard != null && replyFailureCard.payloadJson != "{}"
                                        val canRetry = requestId != null && !busy.sending && !streaming.active &&
                                            foregroundTurns[requestId]?.needsVerification != true &&
                                            tasksByAnchor[requestId].orEmpty().none { it.status == BotTaskStatus.UNKNOWN }
                                        val hasActionableReplyFailure = canInlineRetryFailure
                                        Column(
                                            modifier = Modifier.then(
                                                if (message.role == AgentBotUiState.Role.USER) {
                                                    Modifier.testTag("bot_input_row:${message.messageId}")
                                                } else {
                                                    Modifier
                                                },
                                            ).then(agentTranscriptItemSemantics(transcriptFollow, message.messageId)),
                                            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                                        ) {
                                            timeline.gapTimestamps[message.messageId]?.let { BotCasualTimeDivider(it) }
                                            timeline.earlierQuestions[message.messageId]?.let { id ->
                                                io.zer0.muse.ui.common.form.MuseTextAction(
                                                    text = stringResource(R.string.memory_audit_open_message),
                                                    onClick = {
                                                        if (isCurrentStatusScope() && !ProcessWriteGate.restoring) {
                                                            val generation = ProcessWriteGate.generation
                                                            val question = timeline.messages[timeline.positions.getValue(id)]
                                                            coroutineScope.launch {
                                                                val location = viewModel.earlierQuestionLocation(
                                                                    assistantId, boundSessionId, question, generation,
                                                                )
                                                                if (isCurrentStatusScope() && generation == ProcessWriteGate.generation) {
                                                                    if (location != null) earlierQuestion = location
                                                                    else MuseToast.show(localizedResources.getString(R.string.quote_source_unavailable))
                                                                }
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                            val nativeLinkSource = if (message.role == AgentBotUiState.Role.BOT) {
                                                NativeChatLinkSource(
                                                    message.messageId,
                                                    taskCardSessionId = boundSessionId.takeIf(String::isNotBlank),
                                                ) { taskId, sessionId ->
                                                    val sameSession = viewModel.boundSessionId.value == sessionId
                                                    if (sameSession) (onOpenTask ?: viewModel::openTaskDetails)(taskId)
                                                    sameSession
                                                }
                                            } else {
                                                null
                                            }
                                            if (message.role == AgentBotUiState.Role.USER && isCurrentStatusScope()) {
                                                taskNotes[message.messageId]?.ShowTaskNote(
                                                    active = pendingAction?.questionId == message.messageId ||
                                                        streaming.active && message.messageId == latestRequestId,
                                                )
                                            }
                                            if (message.hasBotConversationContent()) {
                                                CompositionLocalProvider(LocalNativeChatLinkSource provides nativeLinkSource) {
                                                    AgentMessageBubble(
                                                        message = message,
                                                        assistantReplyReveal = assistantReplyReveal?.takeIf { it.messageId == message.messageId },
                                                        onAssistantBubbleRevealed = {
                                                            if (isCurrentStatusScope() &&
                                                                transcriptFollow.mayFollow(chatPreferences.autoScrollToBottom)
                                                            ) {
                                                                val last = transcriptListState.layoutInfo.totalItemsCount - 1
                                                                if (last >= 0) {
                                                                    transcriptListState.requestScrollToItem(
                                                                        last,
                                                                        Int.MAX_VALUE / 2,
                                                                    )
                                                                }
                                                            }
                                                        },
                                                        reactions = annotationsByMsg[message.messageId].orEmpty(),
                                                        chatPreferences = chatPreferences,
                                                        showPublishedSources = true,
                                                        onRetry = if (canRetry && !hasActionableReplyFailure) {
                                                            { viewModel.retryMessage(message.messageId) }
                                                        } else {
                                                            null
                                                        },
                                                        onDelete = { deleteTarget = message },
                                                        onReact = { emoji -> viewModel.reactToMessage(message.messageId, emoji) },
                                                        onRemoveReaction = viewModel::removeAnnotation,
                                                        onQuote = if (composer.editingMessageId == null) {
                                                            (
                                                                {
                                                                    viewModel.setQuotedMessage(
                                                                        message,
                                                                    )
                                                                }
                                                                )
                                                        } else {
                                                            null
                                                        },
                                                        onEdit = if (message.hasAgentUserInput() && !busy.sending) {
                                                            (
                                                                {
                                                                    viewModel.startEditingMessage(
                                                                        message,
                                                                    )
                                                                }
                                                                )
                                                        } else {
                                                            null
                                                        },
                                                        onSavePreference = {
                                                            viewModel.beginExplicitPreferenceFromMessage(
                                                                message.messageId,
                                                            )
                                                        },
                                                        onSaveSkill = { viewModel.beginChatSkill(message.messageId) },
                                                        onOpenGoalPlan = if (planVisible) {
                                                            { selectGoalPlan(it.plan) }
                                                        } else null,
                                                        onHandoffToAssistant = if (message.text.isNotBlank()) {
                                                            { viewModel.openMessageHandoff(message) }
                                                        } else {
                                                            null
                                                        },
                                                        onRelateToGoal = goalRuns.firstOrNull {
                                                            it.task.botId == assistantId && it.task.originSessionId == boundSessionId
                                                        }?.let { run ->
                                                            { viewModel.relateMessageToGoal(run.task.taskId, message) }
                                                        },
                                                        onSaveAsRoutine = { body ->
                                                            val title = body.lineSequence().firstOrNull(
                                                                String::isNotBlank,
                                                            ).orEmpty().trim().take(24)
                                                                .ifBlank { resolvedName }
                                                            coroutineScope.launch {
                                                                if (viewModel.createRoutine(title = title, goalPrompt = body)) {
                                                                    MuseToast.show(savedRoutineToastText)
                                                                } else {
                                                                    MuseToast.show(
                                                                        localizedResources.getString(R.string.common_save_failed),
                                                                    )
                                                                }
                                                            }
                                                        },
                                                        onOpenMediaViewer = { images, index ->
                                                            viewerMedia = images to index
                                                        },
                                                    )
                                                }
                                            }

                                            MessageHandoffLink(handoffLinks[message.messageId].orEmpty()) { link ->
                                                coroutineScope.launch {
                                                    if (!viewModel.openHandoffDestination(link, ProcessWriteGate.generation)) {
                                                        val reason = R.string.hana_handoff_source_unavailable
                                                        MuseToast.show(localizedResources.getString(reason))
                                                    }
                                                }
                                            }
                                            delegationApprovals.ForMessage(message.messageId)
                                            tasks.forEach { task ->
                                                if (task in collapsedResults) {
                                                    BotOriginResultLink(task.taskId, openScopedTask)
                                                    return@forEach
                                                }
                                                BotCasualTaskStatus(
                                                    task, planVisible && task.taskId in currentTaskIds && !matchingBottomPlan(task),
                                                    liveTaskStatuses, openScopedTask,
                                                    anchoredToSource = true,
                                                )
                                                BotConversationTaskAction(
                                                    task,
                                                    openScopedTask,
                                                    viewModel::continueTask,
                                                    viewModel::retryTask,
                                                    showVerifiedOutputs = task.requestMessageId != latestRequestId,
                                                    onDismissCard = if (requiresAttention(task)) null else { _ -> dismissTaskCard(task) },
                                                )
                                                TeamMemberReceiptsForTask(
                                                    task.taskId,
                                                    boundSessionId,
                                                    onOpenRetry = viewModel::openTeamMemberRetryDetails,
                                                )
                                            }
                                            if (checkingStop && message.messageId == latestRequestId) {
                                                BotConversationStatus(text = stringResource(R.string.chat_motion_stop_check))
                                            } else if (turn?.outcomeUnverified == true) {
                                                BotConversationStatus(text = stringResource(R.string.schedule_execution_unknown))
                                            } else if (replyFailure != null) {
                                                AgentReplyFailureStatus(
                                                    failure = replyFailure,
                                                    canRetry = canRetry && canInlineRetryFailure,
                                                    onRetry = { replyFailureCard?.let(viewModel::retryReplyFailure) },
                                                )
                                            } else if (turn?.stopped == true) {
                                                BotConversationStatus(
                                                    text = stringResource(
                                                        if (turn.needsVerification) R.string.bot_reply_stopped_verify else R.string.bot_reply_stopped,
                                                    ),
                                                    actionLabel = if (canRetry) stringResource(R.string.common_retry) else null,
                                                    onAction = { viewModel.retryMessage(message.messageId) },
                                                )
                                            }
                                            if (showExecutionDetails) {
                                                if (turn != null) {
                                                    BotForegroundExecutionDetails(
                                                        turn = turn,
                                                        awaitingApproval = foregroundMcpApproval != null &&
                                                            statusTurn?.requestId == message.messageId,
                                                    )
                                                }
                                                BotExecutionDetails(tasks.flatMap { it.botExecutionSteps() })
                                            }

                                            choiceCardsByAnchor[message.messageId].orEmpty().forEach { choice ->
                                                AgentChoiceCard(
                                                    card = choice,
                                                    onSelectOption = viewModel::selectChoiceOption,
                                                )
                                            }

                                            watcherConfirmCardsByAnchor[message.messageId].orEmpty().forEach { card ->
                                                AgentWatcherConfirmCard(
                                                    card = card,
                                                    onSelectOption = viewModel::selectChoiceOption,
                                                    onDismiss = viewModel::dismissCard,
                                                )
                                            }
                                        }
                                    }

                                    items(visiblePendingInputs, key = { it.id }) { input ->
                                        Box(
                                            modifier = if (reducedTranscriptMotion) {
                                                Modifier
                                            } else {
                                                Modifier.animateItem(
                                                    fadeInSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
                                                    fadeOutSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
                                                    placementSpec = MuseMotion.spring(MuseSpringTier.STEADY),
                                                )
                                            },
                                        ) {
                                            AgentInputEchoBubble(input, chatPreferences) { viewModel.retryInputEcho(input.id) }
                                        }
                                    }
                                    items(
                                        visibleUnanchoredTaskRows,
                                        key = { "task-outcome:${it.taskId}" },
                                    ) { task ->
                                        Column {
                                            BotCasualTaskStatus(
                                                task, planVisible && task.taskId in currentTaskIds && !matchingBottomPlan(task),
                                                liveTaskStatuses, openScopedTask,
                                            )
                                            if (task.taskId in actionTaskIds || task.hasVerifiedOutputs) {
                                                BotConversationTaskAction(
                                                    task,
                                                    openScopedTask,
                                                    viewModel::continueTask,
                                                    viewModel::retryTask,
                                                    onDismissCard = if (requiresAttention(task)) null else { _ -> dismissTaskCard(task) },
                                                )
                                            }
                                            if (showExecutionDetails) BotExecutionDetails(task.botExecutionSteps())
                                        }
                                    }

                                    // 流内原生审批拍板卡
                                    foregroundMcpApproval?.let { request ->
                                        item(key = "foreground-mcp-approval:${request.requestId}") {
                                            AgentForegroundMcpApprovalCard(
                                                request = request,
                                                onApprove = { viewModel.decideForegroundMcpApproval(request, true) },
                                                onDeny = { viewModel.decideForegroundMcpApproval(request, false) },
                                                showExecutionDetails = showExecutionDetails,
                                                assistantName = resolvedName,
                                            )
                                        }
                                    }
                                    approvalFeedback.receipt?.let { receipt ->
                                        item(key = "approval-receipt") {
                                            AgentApprovalReceipt(
                                                receipt = receipt,
                                                emphasis = receiptEmphasis,
                                                taskLabel = projection?.taskRows?.firstOrNull { it.taskId == receipt.taskId }?.goal.orEmpty(),
                                                onOpenTask = receipt.taskId.takeIf(String::isNotBlank)?.let { tid ->
                                                    { (onOpenTask ?: viewModel::openTaskDetails)(tid) }
                                                },
                                            ) { viewModel.dismissApprovalReceipt(receipt) }
                                        }
                                    }
                                    items(pendingApprovals, key = { "approval:${it.approvalId}" }) { approval ->
                                        AgentInlineApprovalCard(
                                            row = approval,
                                            onDecide = viewModel::decideBackgroundApproval,
                                            submission = approvalFeedback.submissions[approval.approvalId],
                                            onOpenTask = onOpenTask ?: viewModel::openTaskDetails,
                                            assistantName = resolvedName,
                                            taskLabel = projection?.taskRows?.firstOrNull { it.taskId == approval.taskId }?.goal.orEmpty(),
                                            deviceLabel = approval.executionDevice?.let { approvalDeviceLabel(it) }.orEmpty(),
                                        )
                                    }

                                    // 流内待审阅工作区变更交付卡
                                    items(candidates, key = { "candidate:${it.stagedId}" }) { candidate ->
                                        AgentArtifactDeliveryCard(
                                            candidate = candidate,
                                            onOpen = onOpenArtifact ?: viewModel::openCandidatePreview,
                                            onDiscard = viewModel::discardCandidate,
                                        )
                                    }

                                    // 未锚定的后续建议卡
                                    items(unanchoredChoiceCards, key = { "choice:${it.cardId}" }) { choice ->
                                        AgentChoiceCard(
                                            card = choice,
                                            onSelectOption = viewModel::selectChoiceOption,
                                        )
                                    }

                                    // 未锚定的新跟进确认卡
                                    items(unanchoredWatcherConfirmCards, key = { "watcher-confirm:${it.cardId}" }) { card ->
                                        AgentWatcherConfirmCard(
                                            card = card,
                                            onSelectOption = viewModel::selectChoiceOption,
                                            onDismiss = viewModel::dismissCard,
                                        )
                                    }

                                    val publishedTail = assistantReplyReveal?.let { it.messageId == transcript.lastOrNull()?.messageId } == true
                                    if (streaming.hasVisibleAgentContent(chatPreferences) && !publishedTail) {
                                        item(key = "streaming-bubble:$replyKey") {
                                            key(streaming.owner) {
                                                AgentStreamingBubble(
                                                    streaming = streaming,
                                                    chatPreferences = chatPreferences,
                                                    awaitingApproval = foregroundMcpApproval != null,
                                                    replyKey = replyKey,
                                                )
                                            }
                                        }
                                    }
                                    if (streaming.active && !streaming.replyPublished && streaming.runningToolReply && streaming.text.isBlank() &&
                                        foregroundMcpApproval == null && !publishedTail
                                    ) {
                                        item(key = "running-tool-reply:$replyKey") {
                                            io.zer0.muse.ui.common.chat.RunningToolReplyBody(chatPreferences)
                                        }
                                    }
                                    items(
                                        latestOutputs,
                                        key = { (task, output) -> "verified-output:${task.verifiedOutputKey(output)}" },
                                    ) { (task, output) ->
                                        BotVerifiedOutputAction(
                                            task,
                                            output,
                                            openTask,
                                            animateFromWorking = task.verifiedOutputKey(output) == animatedOutputKey,
                                        )
                                    }
                                    if (latestRequestId != null && latestRequestId in retrySources &&
                                        !busy.sending && !streaming.active &&
                                        (latestRequestId !in failedRepliesByAnchor || failedRepliesByAnchor[latestRequestId]?.payloadJson == "{}") &&
                                        foregroundTurns[latestRequestId]?.replyFailure == null &&
                                        busy.error in setOf(AgentBotError.PROVIDER_FAILED, AgentBotError.RATE_LIMITED, AgentBotError.MISSING_BOT_SAY) &&
                                        foregroundTurns[latestRequestId]?.needsVerification != true &&
                                        tasksByAnchor[latestRequestId].orEmpty().none { it.status == BotTaskStatus.UNKNOWN }
                                    ) {
                                        item(key = "retry-reply") {
                                            io.zer0.muse.ui.common.form.MuseTextAction(
                                                text = stringResource(R.string.common_retry),
                                                onClick = { viewModel.retryMessage(latestRequestId) },
                                            )
                                        }
                                    }
                                }
                            }
                            AnimatedVisibility(
                                visible = isWelcomeEmpty && !isLoading && !scopeError,
                                modifier = agentConversationWelcomeBounds(topOverlayPadding, transcriptFollow),
                                enter = MuseMotion.scaleFadeEnter(MuseAnimation.CONTENT_ENTER_MS),
                                exit = MuseMotion.scaleFadeExit(MuseAnimation.FAST_MS),
                            ) {
                                val dreamStore = remember(context) { AgentDreamStore(context) }
                                var dreamReport by remember(assistantId) { mutableStateOf<AgentDreamReport?>(null) }
                                LaunchedEffect(dreamStore, assistantId, isWelcomeEmpty) {
                                    dreamReport = withContext(Dispatchers.IO) { dreamStore.lastReport() }
                                }
                                var dismissedSuggestionIds by remember(assistantId, boundSessionId) {
                                    mutableStateOf(emptySet<String>())
                                }
                                val hourOfDay = remember(assistantId, boundSessionId) {
                                    java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
                                }
                                val enabledRoutineCount = remember(routines) { routines.count { it.enabled } }
                                val welcomeSuggestions = remember(
                                    hourOfDay,
                                    inProgressTasks.size,
                                    pendingApprovals.size,
                                    enabledRoutineCount,
                                    dreamReport,
                                    dismissedSuggestionIds,
                                ) {
                                    AgentSuggestionEngine.generate(
                                        input = AgentSuggestionInput(
                                            hourOfDay = hourOfDay,
                                            activeTaskCount = inProgressTasks.size,
                                            pendingApprovalCount = pendingApprovals.size,
                                            enabledRoutineCount = enabledRoutineCount,
                                            hasConversationHistory = false,
                                        ),
                                        report = dreamReport,
                                        excludedIds = dismissedSuggestionIds,
                                    )
                                }
                                AgentWelcomeCanvas(
                                    assistantName = resolvedName,
                                    suggestions = welcomeSuggestions,
                                    onSelectSuggestion = { suggestion, promptText ->
                                        if (suggestion.kind == AgentSuggestionKind.PENDING_APPROVAL && pendingApprovals.isNotEmpty()) {
                                            workbenchTab = AgentWorkbenchTab.FOLLOW_UP
                                        } else if (promptText.isNotBlank() && !busy.sending && !streaming.active) {
                                            viewModel.onComposerTextChange(promptText)
                                            viewModel.send()
                                        }
                                    },
                                    onDismissSuggestion = { id ->
                                        dismissedSuggestionIds = dismissedSuggestionIds + id
                                    },
                                    onOpenBriefing = onOpenBriefing,
                                    briefingUnreadCount = briefingUnreadCount,
                                    latestBriefingDate = latestBriefingDate,
                                )
                            }
                        }
                    }

                    androidx.compose.runtime.CompositionLocalProvider(
                        io.zer0.muse.ui.theme.LocalLayerBackdrop provides
                            (pageLayerBackdrop ?: io.zer0.muse.ui.theme.LocalLayerBackdrop.current),
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            AgentConversationTopOverlay(onHeightChanged = { topOverlayHeightPx = it }) {
                                val workbenchLabel = stringResource(R.string.agent_hub_open_workbench)
                                val header: @Composable () -> Unit = {
                                    val profileFocus = remember { androidx.compose.ui.focus.FocusRequester() }
                                    if (returnToProfileTrigger && !profileOpen) {
                                        LaunchedEffect(profileFocus) {
                                            androidx.compose.runtime.withFrameNanos { }
                                            profileFocus.requestFocus()
                                            returnToProfileTrigger = false
                                        }
                                    }
                                    AgentFloatingHeader(
                                        profileModifier = Modifier.focusRequester(profileFocus),
                                        avatarMotion = avatarMotion,
                                        assistant = profileAssistant,
                                        leadingIcon = leadingIcon,
                                        leadingLabel = leadingLabel,
                                        leadingUnread = leadingUnread,
                                        onLeadingClick = onLeadingClick,
                                        onOpenProfile = {
                                            returnToProfileTrigger = profileInputMode.inputMode == androidx.compose.ui.input.InputMode.Keyboard
                                            profileOpenedFor = assistantId
                                            profileFocusManager.clearFocus()
                                            onProfileOpenChange(true)
                                        },
                                        onOpenSearch = onOpenSearch,
                                        quickActions = listOf(
                                            ChatQuickAction("spaces", MuseIcons.puzzle, stringResource(R.string.agent_hub_tab_spaces)) {
                                                workbenchTab = AgentWorkbenchTab.SPACES
                                            },
                                            ChatQuickAction("workbench", MuseIcons.computer, workbenchLabel) {
                                                workbenchTab = AgentWorkbenchTab.FOLLOW_UP
                                            },
                                        ) + headerQuickActions + ChatQuickAction(
                                            key = "restart_context",
                                            icon = MuseIcons.refresh,
                                            label = stringResource(R.string.chat_tool_restart_context),
                                            enabled = boundSessionId.isNotBlank() && !busy.sending,
                                            onClick = { confirmRestart = true },
                                        ),
                                        sessionRows = headerRows + listOfNotNull(
                                            acquaintance?.editAction,
                                            stopForegroundReply?.let { stop ->
                                                ChatMoreRow.Action(
                                                    key = "stop_foreground_reply",
                                                    icon = MuseIcons.stop,
                                                    label = stringResource(if (checkingStop) R.string.chat_motion_stop_check else R.string.bot98_think_stop_reply),
                                                    enabled = !checkingStop,
                                                    onClick = stop,
                                                )
                                            },
                                            sessionMemoryEnabled?.let { enabled ->
                                                ChatMoreRow.Toggle(
                                                    "memory",
                                                    MuseIcons.brain,
                                                    stringResource(R.string.chat_more_use_memory),
                                                    checked = enabled,
                                                ) { viewModel.setSessionMemoryEnabled(boundSessionId, it) }
                                            },
                                        ) + botLiveMenuRows,
                                        toolRows = listOf(
                                            ChatMoreRow.Action("conversation_status", MuseIcons.activity, stringResource(R.string.chat_status_title), onClick = openAllBotStatus),
                                        ) + listOfNotNull(
                                            if (hasConversationPlans) {
                                                ChatMoreRow.Action(
                                                    "conversation_plans", MuseIcons.activity,
                                                    stringResource(R.string.mu317_newplan_view),
                                                    onClick = {
                                                        botStatus.close()
                                                        planBarNavigation.openPlanList = true
                                                    },
                                                )
                                            } else {
                                                null
                                            },
                                        ) + headerToolRows,
                                        hasActivity = activeBadgeCount > 0 || pendingApprovals.isNotEmpty(),
                                        museClassic = museClassic,
                                        duration = acquaintance?.duration,
                                        presenceState = deriveAgentPresenceState(
                                            pendingApprovalCount = pendingApprovals.size,
                                            isStreaming = streaming.active || busy.sending,
                                            activeTaskCount = inProgressTasks.size,
                                        ),
                                    )
                                }
                                AgentConversationHeader(headerHost, museClassic, header, profileOpen) {
                                    key(botStatus, statusScopeValid) {
                                        AgentStatusCapsule(
                                            item = currentBotStatus,
                                            count = visibleBotStatusItems.size,
                                            onOpen = openCurrentBotStatus,
                                            onOpenAll = openAllBotStatus,
                                        )
                                    }
                                }
                                if (isLoading) {
                                    MuseIndeterminateProgressBar(modifier = Modifier.fillMaxWidth())
                                }
                                if (scopeError) {
                                    ScopeErrorRow(onRetry = viewModel::retryScope)
                                }
                            }
                        }
                    }
                }
                androidx.compose.runtime.CompositionLocalProvider(
                    io.zer0.muse.ui.theme.LocalLayerBackdrop provides
                        (pageLayerBackdrop ?: io.zer0.muse.ui.theme.LocalLayerBackdrop.current),
                    LocalAgentTranscriptVisible provides (homeTranscriptActive && isTranscriptVisible),
                    LocalComposerWidthObserver provides planBarNavigation::observeComposerWidth,
                ) {
                    AgentConversationBottomOverlay(
                        top = topOverlayPadding,
                        follow = transcriptFollow,
                        jump = {
                            BotCasualTranscriptJump(
                                unreadState = unreadTranscript,
                                timeline = timeline,
                                firstMessageIndex = transcriptStartIndex,
                                follow = transcriptFollow,
                                isConversationVisible = isTranscriptVisible,
                                autoScroll = chatPreferences.autoScrollToBottom,
                                reducedMotion = reducedTranscriptMotion,
                                isCurrentConversation = isCurrentStatusScope,
                            )
                        },
                        suggestions = {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                AgentCueFollowUpPillDock(
                                    cueCards = cueCards,
                                    onSelectAction = viewModel::selectChoiceOption,
                                    onDismiss = viewModel::dismissCard,
                                    alignedWidthPx = planBarNavigation.composerWidth,
                                )
                                AgentPendingInputDock(dockedInput, chatPreferences)
                            }
                        },
                        task = {
                            Ui106BotPlanHost(
                                plans = conversationPlans,
                                onChange = updateConversationPlan,
                                onOpenInline = botStatus::close,
                            ) {
                                BotLiveConversationFooter(
                                    viewModel,
                                    assistantId,
                                    boundSessionId,
                                    settingsRepo,
                                    workbenchTab,
                                    transcriptListState,
                                    visibleTranscript.lastOrNull()?.messageId,
                                    assistantName = activeAssistant?.takeIf { it.id == assistantId }?.name?.takeIf(String::isNotBlank),
                                    projection = projection,
                                    navigation = planBarNavigation,
                                    onOpenTask = openScopedTask,
                                    onViewPlan = { selectGoalPlan(it) },
                                    planVisible = planVisible,
                                    messages = transcript,
                                )
                            }
                        },
                        pendingAction = {
                            Column {
                                TeachRecordingFinishDock(teachState, onFinish = viewModel::finishTeachRecording)
                                AgentBotPendingAction(viewModel, assistantId, boundSessionId)
                            }
                        },
                        hasDraftPhotos = composer.pendingImages.isNotEmpty(),
                    ) {
                        key(boundSessionId, composer.botId) {
                            val savedText = agentTextDrafts?.takeIf { it.first == boundSessionId }?.second.orEmpty()
                            val savedTextControls = io.zer0.muse.ui.chat.SavedTextQueueControls(
                                sessionId = boundSessionId,
                                items = savedText,
                                canSend = !busy.sending && !streaming.active,
                                saving = agentTextDraftSaving || busy.sending,
                                onSend = { viewModel.sendAgentDrafts(composer.botId, boundSessionId, it) },
                                onEdit = { id, text -> viewModel.editAgentDrafts(composer.botId, boundSessionId, listOf(id), text) },
                                onRemove = { id ->
                                    coroutineScope.launch { viewModel.editAgentDrafts(composer.botId, boundSessionId, listOf(id)) }
                                },
                                onClear = {
                                    coroutineScope.launch {
                                        viewModel.editAgentDrafts(composer.botId, boundSessionId, savedText.map { it.id })
                                    }
                                },
                            )
                            val voiceActive = composerVoice.recording ||
                                composerVoice.status == io.zer0.muse.asr.ASRStatus.Stopping ||
                                composerVoice.status == io.zer0.muse.asr.ASRStatus.Connecting ||
                                composerVoice.status == io.zer0.muse.asr.ASRStatus.Reconnecting
                            LaunchedEffect(viewModel, composer.botId, boundSessionId, voiceActive) {
                                viewModel.updateComposerPredictionVoice(composer.botId, boundSessionId, voiceActive)
                            }
                            val prediction = composerPrediction?.takeIf {
                                it.turn.botId == composer.botId && it.turn.sessionId == boundSessionId &&
                                    it.turn.replyId == visibleTranscript.lastOrNull()?.messageId
                            }
                            AgentFloatingComposer(
                                composer = composer,
                                prediction = prediction?.text,
                                onAcceptPrediction = { prediction?.let(viewModel::acceptComposerPrediction) == true },
                                requestInputFocus = requestComposerFocus,
                                onInputFocusConsumed = onComposerFocusConsumed,
                                busy = busy,
                                draftActions = viewModel.agentDraftActions(composer.botId, boundSessionId),
                                savedTextControls = savedTextControls,
                                savingTextDrafts = agentTextDraftSaving,
                                isStreaming = streaming.active,
                                errorText = busy.error?.let { error ->
                                    if (latestRequestId?.let(foregroundTurns::get)?.needsVerification == true) {
                                        agentErrorLabel(error) + "\n" + stringResource(R.string.agent_bot_prompt_verify_result)
                                    } else {
                                        agentErrorLabel(error)
                                    }
                                },
                                enterToSend = chatPreferences.enterToSend,
                                showExpandButton = chatPreferences.showExpandButton,
                                isWebSearchEnabled = webSearchConfig.enabled,
                                isRecording = composerVoice.recording,
                                asrStatus = composerVoice.status,
                                asrErrorMessage = composerVoice.error,
                                recordingAmplitudes = composerVoice.amplitudes,
                                onTextChange = viewModel::onComposerTextChange,
                                onClearQuote = { viewModel.setQuotedMessage(null) },
                                onCancelEdit = viewModel::cancelEditingMessage,
                                onToggleWebSearch = viewModel::toggleWebSearch,
                                onOpenKnowledgePicker = {
                                    viewModel.suppressComposerPrediction()
                                    showKnowledgePicker = true
                                },
                                replyPreference = replyPreference?.value,
                                onOpenReplyPreference = viewModel::openReplyPreferenceEditor,
                                onClearReplyPreference = viewModel::clearReplyPreference,
                                selectedSkillName = selectedChatSkill?.value?.name,
                                onClearSelectedSkill = viewModel::clearSelectedChatSkill,
                                onOpenWorkspaceScope = if (boundSessionId.isNotBlank()) ({ showWorkspaceScope = true }) else null,
                                onOpenConversationBackground = if (settingsRepo != null && boundSessionId.isNotBlank()) {
                                    { showBackground = true }
                                } else {
                                    null
                                },
                                onPreviewPendingImage = { pendingImagePreviewIndex = it },
                                onSend = sendDraft@{
                                    val draft = viewModel.composer.value
                                    if (draft != composer || !isCurrentStatusScope()) return@sendDraft
                                    val photoAdmission = if (draft.editingMessageId == null) {
                                        photoHandoff?.capture(draft.pendingImages)
                                    } else {
                                        null
                                    }
                                    if (photoAdmission == null) {
                                        viewModel.send()
                                    } else {
                                        viewModel.sendWithPhotoHandoff { id -> photoAdmission(id, null) }
                                    }
                                },
                                onPickImages = {
                                    viewModel.suppressComposerPrediction()
                                    pickVisualMedia(false, false)
                                },
                                onPickGalleryImages = { uris ->
                                    viewModel.suppressComposerPrediction()
                                    viewModel.composerRecipient()?.let { recipient ->
                                        viewModel.addPendingImages(recipient, uris, context)
                                    }
                                },
                                onCapturePhoto = {
                                    viewModel.suppressComposerPrediction()
                                    capturePhoto()
                                },
                                onRemoveImage = viewModel::removePendingImage,
                                onStartRecording = {
                                    composerVoice.start().also { if (it) viewModel.suppressComposerPrediction() }
                                },
                                onStopRecording = composerVoice.stop,
                                onCancelRecording = composerVoice.cancel,
                                onOpenWorkbench = { workbenchTab = AgentWorkbenchTab.FOLLOW_UP },
                                onOpenSpaces = { workbenchTab = AgentWorkbenchTab.SPACES },
                                onStartTeach = {
                                    viewModel.startTeachRecording()
                                    workbenchTab = AgentWorkbenchTab.ROUTINES
                                },
                                onOpenModel = onOpenModel,
                                reasoning = foregroundStatus.reasoning,
                                onOpenReasoning = if (canChooseReasoning) ({ showReasoning = true }) else null,
                                onOpenProviderSettings = onOpenProviderSettings,
                                onOpenRuntimeInstall = onOpenRuntimeInstall,
                            )
                        }
                    }
                }
            }
            AgentConversationExpandedChrome {
                androidx.compose.runtime.CompositionLocalProvider(
                    io.zer0.muse.ui.markdown.LocalCardSourceSession provides boundSessionId.takeIf { it.isNotBlank() },
                ) {
                    SpacesEdgeDock(
                        cards = spaces,
                        refreshingIds = refreshingSpaceIds,
                        onRefresh = viewModel::refreshSpaceNow,
                        onCardAction = viewModel::handleSpaceCardAction,
                        onOpenSpacesTab = { workbenchTab = AgentWorkbenchTab.SPACES },
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }

    key(statusConversationKey, contextRestartSequence, planBarGeneration) {
        AgentConversationStatusStack(
            state = botStatus,
            items = botStatusItems,
            visibleItems = statusSheetItems,
            hiddenKinds = hiddenStatusKinds,
            onToggleKind = { kind, enabled ->
                statusCoroutineScope.launch {
                    statusSettings.updateChatPreferences { current ->
                        current.copy(
                            hiddenConversationStatusKinds = if (enabled) {
                                current.hiddenConversationStatusKinds - kind.name
                            } else {
                                current.hiddenConversationStatusKinds + kind.name
                            },
                        )
                    }
                }
            },
            onOpenItem = openBotStatusItem,
        )
    }

    AgentBotGoalPlanPreviewHost(
        viewModel = viewModel,
        assistantId = assistantId,
        sessionId = boundSessionId,
        transcript = transcript,
        selection = goalPlanSelection,
        assistants = assistants,
        onDismiss = { goalPlanSelection = null },
        onOpenTask = openTask,
        backgroundSettingsRow = botLiveMenuRows.filterIsInstance<ChatMoreRow.Toggle>()
            .firstOrNull { it.key == BOT_LIVE_ENABLED_MENU_KEY },
    )

    messageHandoff?.takeIf {
        it.assistantId == assistantId && it.sessionId == boundSessionId && viewModel.visibleHandoff(it)
    }?.let { draft ->
        AgentBotMessageHandoffPreview(
            handoff = draft,
            assistant = assistants.firstOrNull { it.id == draft.assistantId },
            assistants = assistants,
            onDismiss = viewModel::dismissMessageHandoff,
            onSubmit = viewModel::confirmMessageHandoff,
        )
    }

    pendingImagePreviewIndex?.let { index ->
        io.zer0.muse.ui.common.media.PendingImageOrderPreview(
            images = composer.pendingImages,
            initialIndex = index,
            onDismiss = { pendingImagePreviewIndex = null },
            onMove = viewModel::movePendingImage,
        )
    }

    viewerMedia?.let { (images, initialIndex) ->
        io.zer0.muse.ui.common.media.FullScreenMediaViewer(
            images = images,
            initialIndex = initialIndex,
            onDismiss = { viewerMedia = null },
        )
    }

    if (profileOpen && showPersona) {
        UserPersonaEditor(assistantId, resolvedName, onDismiss = { showPersona = false })
    }

    if (showKnowledgePicker) {
        val botId = composer.botId
        val sessionId = boundSessionId
        val editingMessageId = composer.editingMessageId
        androidx.compose.runtime.key(botId, sessionId, editingMessageId) {
            io.zer0.muse.ui.knowledge.KnowledgeDocumentPicker(
                assistant = activeAssistant,
                knowledgeDocs = knowledgeDocs,
                initialIds = io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection.ids(composer.text),
                requiredAssistantId = botId.takeIf { it.isNotBlank() && it != AgentBotViewModel.DEFAULT_BOT_ID },
                onApply = { documents, removed ->
                    val current = viewModel.composer.value
                    if (current.botId != botId || viewModel.boundSessionId.value != sessionId ||
                        current.editingMessageId != editingMessageId
                    ) {
                        false
                    } else {
                        val updated = io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection
                            .applyToDraft(current.text, documents, removed)
                        if (updated != current.text) viewModel.onComposerTextChange(updated)
                        viewModel.composer.value.text == updated
                    }
                },
                onDismiss = { showKnowledgePicker = false },
            )
        }
    }

    // 四域智能体工作台 BottomSheet
    LaunchedEffect(workbenchTab) {
        if (workbenchTab == null) profilePanel = null
    }
    BotWorkbenchHost(workbenchTab) { initialTab ->
        androidx.compose.runtime.CompositionLocalProvider(
            io.zer0.muse.ui.markdown.LocalCardSourceSession provides boundSessionId.takeIf { it.isNotBlank() },
        ) {
        AgentWorkbenchSheet(
            initialTab = initialTab,
            profilePanel = profilePanel,
            onOpenRuntime = onOpenRuntimeInstall,
            onOpenWorkspace = onOpenWorkspace,
            viewModel = viewModel,
            showExecutionDetails = showExecutionDetails,
            currentBotId = composer.botId.ifBlank { AgentBotViewModel.DEFAULT_BOT_ID },
            projection = projection?.takeIf { it.sessionId == boundSessionId },
            sandboxLogs = sandboxLogs,
            activeVirtualDisplays = activeVirtualDisplays.values.toList(),
            onOpenLiveDisplay = openLiveDisplay,
            modelRoutes = modelRoutes,
            providers = providers,
            routines = routines,
            teachState = teachState,
            assistants = assistants,
            channels = channels,
            squadIdentities = squadIdentities,
            artifacts = artifacts,
            watchers = watchers,
            goals = goals,
            aboutYouProfile = aboutYouProfile,
            connectorHealth = connectorHealth,
            computeNodes = computeNodes,
            computeNodeSnapshots = computeNodeSnapshots,
            onDeleteMemoryFact = viewModel::deleteMemoryFact,
            onTogglePinMemoryFact = viewModel::togglePinMemoryFact,
            onCorrectFactInChat = viewModel::correctFactInChat,
            onFixConnector = { key ->
                when (connectorFixTarget(key)) {
                    ConnectorFixTarget.RUNTIME -> onOpenRuntimeInstall?.invoke()
                    ConnectorFixTarget.ACCESSIBILITY -> openAccessibilitySettings(context)
                    ConnectorFixTarget.PERMISSION_WIZARD -> showPermissionWizard = true
                    ConnectorFixTarget.MCP -> onOpenMcpConnections?.invoke()
                    ConnectorFixTarget.NOTIFICATION -> openNotificationListenerSettings(context)
                    ConnectorFixTarget.CALENDAR ->
                        calendarPermissionLauncher.launch(android.Manifest.permission.READ_CALENDAR)
                    ConnectorFixTarget.CHANNEL -> openChannelSettings()
                    ConnectorFixTarget.REFRESH -> viewModel.refreshConnectorHealth()
                }
            },
            onOpenComputeNodeSetup = {
                workbenchTab = null
                showComputeNodeSetup = true
            },
            onRefreshComputeNode = viewModel::refreshComputeNode,
            onInstallComputeBrowserPack = { nodeId ->
                workbenchTab = null
                showComputeNodeSetup = true
                viewModel.installBrowserPack(nodeId)
            },
            onRepairComputeNode = { nodeId ->
                workbenchTab = null
                val node = computeNodes.firstOrNull { it.nodeId == nodeId }
                if (node != null && ComputeNodeMode.fromWire(node.connectionMode) == ComputeNodeMode.SSH_TUNNEL) {
                    sshRepairTarget = node
                    showComputeNodeSetup = true
                } else {
                    showComputeNodeSetup = true
                    viewModel.repairComputeNode(nodeId)
                }
            },
            onDeleteComputeNode = viewModel::deleteComputeNode,
            onOpenComputeTerminal = { nodeId ->
                workbenchTab = null
                viewModel.openComputeTerminal(nodeId)
            },
            onOpenComputeFiles = { nodeId ->
                workbenchTab = null
                viewModel.openComputeFiles(nodeId)
            },
            onOpenComputeBrowser = { nodeId ->
                workbenchTab = null
                viewModel.openRemoteBrowser(nodeId)
            },
            onOpenComputeAgent = boundSessionId.takeIf(String::isNotBlank)?.let { origin ->
                { nodeId ->
                    acpBotId = composer.botId.ifBlank { AgentBotViewModel.DEFAULT_BOT_ID }
                    acpOriginSession = origin
                    acpNodeId = nodeId
                    workbenchTab = null
                }
            },
            onOpenCollaborationRoom = { nodeId ->
                collaborationRoomNodeId = nodeId
                workbenchTab = null
            },
            onOpenA2aDispatch = boundSessionId.takeIf(String::isNotBlank)?.let { origin ->
                {
                    a2aDispatchBot = composer.botId.ifBlank { AgentBotViewModel.DEFAULT_BOT_ID }
                    a2aDispatchOrigin = origin
                    workbenchTab = null
                }
            },
            onDismiss = {
                workbenchTab = null
                profilePanel = null
            },
            onOpenTask = onOpenTask ?: viewModel::openTaskDetails,
            onSteerTask = viewModel::steerTask,
            onOpenSteeringQueue = viewModel::openTaskSteeringQueue,
            onVoiceSteerTask = viewModel::openTaskVoiceDraft,
            onSaveTaskAsRoutine = { taskId -> viewModel.saveTaskAsRoutine(taskId) },
            onContinueTask = viewModel::continueTask,
            onRetryTask = viewModel::retryTask,
            onCancelTask = viewModel::cancelTask,
            onOpenPlanTasks = {
                workbenchTab = null
                planBarNavigation.openTaskList = true
            },
            approvalFeedback = approvalFeedback,
            onDismissApprovalReceipt = viewModel::dismissApprovalReceipt,
            onDecideApproval = viewModel::decideBackgroundApproval,
            onClearSandboxLogs = viewModel::clearSandboxLogs,
            onSetModelRoute = viewModel::setModelRoute,
            onClearModelRoute = viewModel::clearModelRoute,
            onCreateRoutine = viewModel::createRoutine,
            onRunRoutine = viewModel::runRoutineNow,
            onToggleRoutine = viewModel::toggleRoutine,
            onDeleteRoutine = viewModel::deleteRoutine,
            onStartTeach = viewModel::startTeachRecording,
            onUpdateTeachTitle = viewModel::updateTeachTitle,
            onAddTeachStep = { action -> viewModel.recordTeachStep(action) },
            onFinishTeach = viewModel::finishTeachRecording,
            onCancelTeach = viewModel::cancelTeachRecording,
            onSwitchAssistant = { assistantId ->
                onSwitchAssistant?.invoke(assistantId) ?: viewModel.bind(assistantId, "")
            },
            onRefreshChannels = viewModel::refreshChannels,
            onOpenGroupChats = onOpenGroupChats?.let { open ->
                {
                    onProfileOpenChange(false)
                    open()
                }
            },
            onOpenCollaboration = onOpenCollaboration,
            onOpenAgentInbox = onOpenAgentInbox,
            onOpenCandidate = onOpenArtifact ?: viewModel::openCandidatePreview,
            onDiscardCandidate = viewModel::discardCandidate,
            watcherFeedback = watcherFeedback,
            onWatcherAction = viewModel::runWatcherAction,
            onDismissEndedWatcher = viewModel::dismissEndedWatcherReceipt,
            onToggleGoalMilestone = viewModel::toggleGoalMilestone,
            onRefineGoalInChat = { goalId, title -> viewModel.refineEntityInChat("goal", goalId, title) },
            reconnectFeedback = reconnectFeedback,
            reconnectFixActions = reconnectFixActions,
            onRetryReconnect = viewModel::retryReconnect,
            onDismissReconnect = viewModel::dismissReconnect,
            onDismissReconnectReceipt = viewModel::dismissReconnectReceipt,
            onOpenArtifactCenter = onOpenArtifactCenter,
        )
        }
    }

    BotEditingDialogs(viewModel)

    if (showWorkspaceScope && boundSessionId.isNotBlank()) {
        io.zer0.muse.ui.workspace.SessionWorkspaceScopeDialog(boundSessionId, onDismiss = { showWorkspaceScope = false })
    }

    BotComputeSheets(viewModel, computeNodes, setupOpen, repairTarget)

    computeNodes.firstOrNull { it.nodeId == acpNodeId }?.let { node ->
        if (acpBotId.isNotBlank() && acpOriginSession.isNotBlank()) {
            AcpConsoleSheet(node, acpBotId, acpOriginSession, onDismiss = { acpNodeId = null })
        }
    }
    computeNodes.firstOrNull { it.nodeId == collaborationRoomNodeId }?.let { node ->
        CollaborationRoomSheet(node, onDismiss = { collaborationRoomNodeId = null })
    }
    a2aDispatchOrigin?.let { origin ->
        if (a2aDispatchBot.isNotBlank()) {
            A2aDispatchSheet(a2aDispatchBot, origin, onDismiss = { a2aDispatchOrigin = null })
        }
    }

    taskDisplayPreview?.let { (selection, recipient) ->
        val sameRecipient = { recipient == viewModel.composerRecipient() }
        val current = if (sameRecipient()) scopedDisplays.firstOrNull { selection.matchesLiveDisplay(it) } else null
        AgentTaskDisplayPreview(
            display = current,
            showExecutionDetails = showExecutionDetails,
            screenIsCurrent = {
                sameRecipient() &&
                    selection.matchesLiveDisplay(viewModel.activeVirtualDisplays.value[selection.displayId])
            },
            onClose = { taskDisplayPreview = null },
            onVoiceSteer = selection.taskId.takeIf(String::isNotBlank)?.let { taskId ->
                {
                    taskDisplayPreview = null
                    viewModel.openTaskVoiceDraft(taskId)
                }
            },
        )
    }

    BotRemoteBrowser(viewModel)

    deleteTarget?.let { message ->
        key(boundSessionId, message.messageId) {
            val deletion = rememberListAction()
            val dismiss = { if (!deletion.pending) deleteTarget = null }
            val excerpt = remember(message) { agentMessageExcerpt(message) }
            MuseDialog(
                onDismissRequest = dismiss,
                title = stringResource(R.string.chat_delete_message),
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        if (excerpt.isNotBlank()) {
                            Text(
                                text = excerpt,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(stringResource(R.string.chat_delete_message_confirm), style = MaterialTheme.typography.bodySmall)
                        ListActionFeedback(deletion, R.string.chat_message_delete_failed)
                    }
                },
                confirmText = stringResource(R.string.common_delete),
                confirmEnabled = !deletion.pending,
                onConfirm = {
                    deletion.submit(onSuccess = { deleteTarget = null }) {
                        viewModel.deleteMessage(message.messageId, boundSessionId)
                    }
                },
                onDismiss = dismiss,
                destructive = true,
            )
        }
    }

    taskVoiceDraft?.let { draft ->
        TaskVoiceDraftDialog(draft, asrState, asrConfig.provider, viewModel)
    }
    taskSteeringSelection?.let { selection ->
        TaskSteeringQueueDialog(selection, viewModel)
    }

    taskDetails?.let { details ->
        val canOpenPlan = isCurrentStatusScope() && !ProcessWriteGate.restoring &&
            details.originSessionId == boundSessionId
        val taskPlan = goalRuns.takeIf { canOpenPlan }?.firstOrNull { run ->
            run.task.originSessionId == boundSessionId && run.task.botId == assistantId &&
                run.task.taskId == details.taskId && run.task.revision == details.taskRevision &&
                (run.runId == null || run.runId == details.decisionRunId)
        }
        AgentTaskDetailsDialog(
            details,
            viewModel,
            goalPlan = taskPlan,
            onResultDraftReady = {
                workbenchTab = null
                if (profileOpen) onProfileOpenChange(false)
            },
            onHidePlan = allTasks.firstOrNull {
                planVisible && it.taskId == details.taskId && !requiresAttention(it) && details.originSessionId == boundSessionId
            }?.let { task ->
                val run = currentGoalForTask(task)
                if (run == null) {
                    {
                        dismissTaskCard(task)
                        viewModel.closeTaskDetails()
                    }
                } else if (planBarNavigation.planIsOpen(run.dockKey(), !run.dockHidden)) {
                    {
                        planBarNavigation.changePlanVisibility(run.dockKey(), false) { result ->
                            viewModel.setConversationGoalPlanOpen(run, false, result)
                        }
                        viewModel.closeTaskDetails()
                    }
                } else null
            },
        )
    }

    candidatePreview?.let { preview ->
        if (preview.workspaceReceipt != null) {
            AgentWorkspaceCandidatePreview(
                preview,
                onAction = viewModel::actOnWorkspaceCandidate,
                onCloseComparison = viewModel::closeWorkspaceCandidateComparison,
                onCancel = viewModel::closeCandidatePreview,
            )
            return@let
        }
        val context = LocalContext.current
        val localizedResources = LocalResources.current
        val (mode, lang) = remember(preview.targetRef, preview.workspaceOutput) {
            val inferred = io.zer0.muse.ui.artifact.inferRenderModeFromFileName(preview.targetRef)
            if (preview.workspaceOutput && inferred.first == io.zer0.muse.ui.artifact.ArtifactRenderMode.RichWeb) {
                io.zer0.muse.ui.artifact.ArtifactRenderMode.PlainText to null
            } else {
                inferred
            }
        }
        val stateLine = if (preview.workspaceOutput) {
            stringResource(R.string.agent_history_file_current)
        } else {
            stringResource(
                R.string.agent_screen_candidate_review_state,
                preview.taskRevision,
                candidateStateLabel(preview.verificationState),
            )
        }
        val banner = if (preview.truncated) {
            "$stateLine · ${stringResource(R.string.agent_screen_candidate_preview_truncated)}"
        } else {
            stateLine
        }
        if (preview.generatedFileTitle != null) {
            AgentGeneratedFilePreview(preview, stateLine, viewModel::closeCandidatePreview)
        } else if (mode == io.zer0.muse.ui.artifact.ArtifactRenderMode.RichWeb) {
            androidx.compose.ui.window.Dialog(
                onDismissRequest = viewModel::closeCandidatePreview,
                properties = androidx.compose.ui.window.DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                ),
            ) {
                io.zer0.muse.ui.common.surface.MuseDialogWindowEffect(forceFullScreen = true)
                io.zer0.muse.ui.screen.HtmlPreviewScreen(
                    html = preview.content,
                    language = lang ?: "html",
                    title = preview.targetRef,
                    onBack = viewModel::closeCandidatePreview,
                )
            }
        } else {
            io.zer0.muse.ui.artifact.FullScreenDocumentReader(
                title = preview.targetRef,
                subtitle = stringResource(R.string.agent_screen_artifact_preview),
                content = preview.content,
                mode = mode,
                language = lang,
                bannerNote = banner,
                onDismiss = viewModel::closeCandidatePreview,
                onCopy = { copied ->
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText(preview.targetRef, copied))
                    MuseToast.show(localizedResources.getString(R.string.chat_copied_toast))
                },
                onShare = {
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, preview.targetRef)
                        putExtra(Intent.EXTRA_TEXT, preview.content)
                    }
                    io.zer0.muse.util.ShareIntentHelper.startChooserSafely(
                        context = context,
                        shareIntent = shareIntent,
                        chooserTitle = localizedResources.getString(R.string.artifact_share_chooser),
                    )
                },
            )
        }
    }
}

internal const val AGENT_WELCOME_SUGGESTIONS_TAG = "agent-welcome-suggestions"

@Composable
internal fun AgentWelcomeCanvas(
    assistantName: String,
    modifier: Modifier = Modifier,
    suggestions: List<AgentSuggestion> = emptyList(),
    onSelectSuggestion: (AgentSuggestion, String) -> Unit = { _, _ -> },
    onDismissSuggestion: (String) -> Unit = {},
    onOpenBriefing: (() -> Unit)? = null,
    briefingUnreadCount: Int = 0,
    latestBriefingDate: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.screen),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.lg),
    ) {
        Text(
            text = stringResource(R.string.assistant_intro, assistantName),
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.titleMedium,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        if (suggestions.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .widthIn(max = MuseBottomDockSizes.maxWidth)
                    .fillMaxWidth()
                    .then(
                        if (MuseMotion.isReducedMotion()) Modifier
                        else Modifier.animateContentSize(animationSpec = MuseMotion.spring(MuseSpringTier.STEADY)),
                    )
                    .testTag(AGENT_WELCOME_SUGGESTIONS_TAG),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Text(
                    text = stringResource(R.string.agent_suggestion_strip_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = MuseSpacing.xs),
                )
                suggestions.forEach { suggestion ->
                    val title = suggestion.titleText ?: suggestion.titleCount?.let {
                        stringResource(suggestion.titleRes, it)
                    } ?: stringResource(suggestion.titleRes)
                    val prompt = suggestion.promptText ?: suggestion.promptCount?.let {
                        stringResource(suggestion.promptRes, it)
                    } ?: stringResource(suggestion.promptRes)
                    val icon = when (suggestion.kind) {
                        AgentSuggestionKind.PENDING_APPROVAL -> MuseIcons.alertCircle
                        AgentSuggestionKind.ACTIVE_TASK -> MuseIcons.activity
                        AgentSuggestionKind.ROUTINE -> MuseIcons.clock
                        AgentSuggestionKind.CALENDAR -> MuseIcons.calendar
                        AgentSuggestionKind.MORNING_BRIEF -> MuseIcons.sun
                        AgentSuggestionKind.EVENING_REVIEW -> MuseIcons.moonStars
                        AgentSuggestionKind.AFTERNOON_PROGRESS -> MuseIcons.sparkle
                    }
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MuseIconSizes.touchTarget)
                            .testTag("agent-suggestion-${suggestion.id}")
                            .clickable(
                                role = androidx.compose.ui.semantics.Role.Button,
                                onClick = { onSelectSuggestion(suggestion, prompt) },
                            ),
                        shape = MuseShapes.largeCard,
                        color = colors.surface,
                        border = BorderStroke(MuseBorderWidth.hairline, colors.outlineVariant),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = MuseSpacing.md,
                                    top = MusePaddings.compactChipVertical,
                                    end = MuseSpacing.xs,
                                    bottom = MusePaddings.compactChipVertical,
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                        ) {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = if (suggestion.kind == AgentSuggestionKind.PENDING_APPROVAL) {
                                    colors.error
                                } else {
                                    colors.onSurfaceVariant
                                },
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(vertical = MuseSpacing.xs),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                            ) {
                                Text(
                                    text = title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = prompt,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            IconButton(
                                onClick = { onDismissSuggestion(suggestion.id) },
                                modifier = Modifier
                                    .size(MuseIconSizes.touchTarget)
                                    .testTag("agent-suggestion-dismiss-${suggestion.id}"),
                            ) {
                                Icon(
                                    imageVector = MuseIcons.x,
                                    contentDescription = stringResource(R.string.agent_suggestion_dismiss_cd),
                                    tint = colors.onSurfaceVariant,
                                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (onOpenBriefing != null) {
            io.zer0.muse.ui.common.BriefingCornerPeekCard(
                latestDate = latestBriefingDate,
                unreadCount = briefingUnreadCount,
                onClick = onOpenBriefing,
                modifier = Modifier.widthIn(max = MuseBottomDockSizes.maxWidth),
            )
        }
    }
}

@Composable
private fun ScopeErrorRow(onRetry: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.padding(horizontal = MusePaddings.screen),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(MusePaddings.cardInner),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(
                text = stringResource(R.string.agent_screen_load_failed),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            MuseCapsuleButton(
                text = stringResource(R.string.agent_screen_retry_load),
                onClick = onRetry,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                size = MuseButtonSize.Compact,
            )
        }
    }
}

@Composable
private fun agentErrorLabel(error: AgentBotError): String = when (error) {
    AgentBotError.NO_SESSION -> stringResource(R.string.agent_bot_error_no_session)
    AgentBotError.BINDING_UNREADABLE -> stringResource(R.string.agent_bot_error_binding_unreadable)
    AgentBotError.SAVE_FAILED -> stringResource(R.string.agent_bot_error_save_failed)
    AgentBotError.RATE_LIMITED -> stringResource(R.string.err_chat_rate_limited)
    AgentBotError.PROVIDER_FAILED -> stringResource(R.string.agent_bot_error_provider_failed)
    AgentBotError.ALREADY_DECIDED -> stringResource(R.string.agent_bot_error_already_decided)
    AgentBotError.APPROVAL_EXPIRED -> stringResource(R.string.agent_bot_error_approval_expired)
    AgentBotError.APPROVAL_STALE -> stringResource(R.string.agent_bot_error_approval_stale)
    AgentBotError.MISSING_BOT_SAY -> stringResource(R.string.agent_bot_error_missing_say)
    AgentBotError.PROVIDER_TOOL_BLIND -> stringResource(R.string.agent_bot_error_tool_blind)
    AgentBotError.ATTACHMENT_FAILED -> stringResource(R.string.agent_screen_attachment_failed)
    AgentBotError.HISTORY_LOAD_FAILED -> stringResource(R.string.agent_screen_history_load_failed)
    AgentBotError.TASK_HISTORY_READ_FAILED -> stringResource(R.string.agent_history_read_failed)
    AgentBotError.TASK_DETAILS_UNAVAILABLE -> stringResource(R.string.agent_task_details_unavailable)
    AgentBotError.CANDIDATE_UNAVAILABLE -> stringResource(R.string.agent_history_candidate_unavailable)
    AgentBotError.SELECTED_SKILL_UNAVAILABLE -> stringResource(R.string.agent_chat_skill_unavailable)
}

@Composable
private fun candidateStateLabel(state: String): String = when (state) {
    io.zer0.muse.data.agentbot.VerificationState.PROPOSED -> stringResource(R.string.agent_screen_candidate_proposed)
    io.zer0.muse.data.agentbot.VerificationState.VERIFIED -> stringResource(R.string.agent_screen_candidate_verified)
    io.zer0.muse.data.agentbot.VerificationState.CONFLICTED -> stringResource(R.string.agent_screen_candidate_conflicted)
    io.zer0.muse.data.agentbot.VerificationState.APPLIED_PENDING_COMMIT ->
        stringResource(R.string.agent_screen_candidate_applied_pending)
    else -> stringResource(R.string.agent_screen_candidate_verified)
}

internal fun openAccessibilitySettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.onFailure { error ->
        Logger.w("AgentBotScreen", "无法打开无障碍设置", error)
        MuseToast.show(context.getString(R.string.automation_guard_settings_failed))
    }
}

private fun openNotificationListenerSettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.onFailure { error ->
        Logger.w("AgentBotScreen", "无法打开通知使用权设置: ${error.message}", error)
    }
}

/** 状态项只在会话仍有效时构建，单独组合可缩短任务筛选临时值的作用域。 */
@Composable
private fun botConversationStatusItems(
    scopeValid: Boolean,
    items: @Composable () -> List<Ui106BotStatusItem>,
): List<Ui106BotStatusItem> = if (scopeValid) items() else emptyList()

// Keep the workbench's event handlers in a separate Compose function. Inlining them
// into the screen can exhaust DEX registers shared by the surrounding dialog state.
@Composable
private fun BotWorkbenchHost(tab: AgentWorkbenchTab?, content: @Composable (AgentWorkbenchTab) -> Unit) {
    if (tab != null) content(tab)
}

private data class BotChatBackdrop(
    val selectedPath: String?,
    val wallpaper: io.zer0.muse.ui.theme.ChatWallpaper?,
    val gradient: io.zer0.muse.data.ChatGradient?,
    val dark: Boolean?,
) {
    val custom: Boolean get() = wallpaper != null || gradient != null
}

@Composable
private fun rememberBotChatBackdrop(
    settingsRepo: io.zer0.muse.data.SettingsRepository?,
    boundSessionId: String,
    assistantId: String,
): BotChatBackdrop {
    val globalChatBackground by (settingsRepo?.chatBackgroundFlow ?: flowOf(null))
        .collectAsStateWithLifecycle(initialValue = null)
    val darkChatBackground by (settingsRepo?.chatBackgroundDarkFlow ?: flowOf(null))
        .collectAsStateWithLifecycle(initialValue = null)
    val assistantBackgrounds by (settingsRepo?.assistantChatBackgroundFlow ?: flowOf(emptyMap()))
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    val sessionBackgrounds by (settingsRepo?.sessionChatBackgroundFlow ?: flowOf(emptyMap()))
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    val chatGradient by (settingsRepo?.chatGradientFlow ?: flowOf(null))
        .collectAsStateWithLifecycle(initialValue = null)
    val isDarkTheme = io.zer0.muse.ui.theme.LocalIsDarkTheme.current
    val effectiveGlobalBackground = if (isDarkTheme && !darkChatBackground.isNullOrBlank()) {
        darkChatBackground
    } else {
        globalChatBackground
    }
    val chatBackground: String? = io.zer0.muse.data.resolveChatBackground(
        sessionId = boundSessionId.takeIf { it.isNotBlank() },
        assistantId = assistantId,
        sessionBackgrounds = sessionBackgrounds,
        assistantBackgrounds = assistantBackgrounds,
        globalBackground = effectiveGlobalBackground,
    )
    val wallpaper = rememberChatWallpaper(chatBackground)
    val wallpaperIsDark = rememberChatWallpaperIsDark(
        wallpaper = wallpaper,
        gradient = chatGradient,
        conversationId = boundSessionId,
        assistantId = assistantId,
    )
    return BotChatBackdrop(sessionBackgrounds[boundSessionId], wallpaper, chatGradient, wallpaperIsDark)
}

@Composable
private fun BotChatBackdropDialog(
    settingsRepo: io.zer0.muse.data.SettingsRepository?,
    boundSessionId: String,
    selectedPath: String?,
    showBackground: Boolean,
    onDismiss: () -> Unit,
) {
    val backgroundEditor = settingsRepo?.let { io.zer0.muse.ui.settings.rememberChatBackgroundEditor(it, key = "agent") }
    if (showBackground && backgroundEditor != null && boundSessionId.isNotBlank()) {
        MuseDialog(
            title = stringResource(R.string.chat_conversation_background),
            onDismissRequest = onDismiss,
            content = {
                io.zer0.muse.ui.settings.ChatBackgroundButtons(
                    backgroundEditor,
                    io.zer0.muse.data.ChatBackgroundTarget.Conversation(boundSessionId),
                    selectedPath,
                )
            },
            dismissText = stringResource(R.string.common_close),
        )
    }
}

@Composable
private fun BotEditingDialogs(viewModel: AgentBotViewModel) {
    val teachReview by viewModel.teachReview.collectAsStateWithLifecycle()
    val preferenceDraft by viewModel.preferenceDraft.collectAsStateWithLifecycle()
    val replyPreferenceEditor by viewModel.replyPreferenceEditor.collectAsStateWithLifecycle()
    val chatSkillDraft by viewModel.chatSkillDraft.collectAsStateWithLifecycle()
    teachReview?.let { review ->
        TeachSkillReviewDialog(
            review = review,
            onDismiss = viewModel::dismissTeachReview,
            onSave = viewModel::saveTeachReview,
        )
    }

    preferenceDraft?.let { draft ->
        ExplicitPreferenceDialog(
            draft = draft,
            onDismiss = viewModel::dismissExplicitPreference,
            onSave = viewModel::saveExplicitPreference,
        )
    }
    replyPreferenceEditor?.let { editor ->
        ReplyPreferenceDialog(
            editor = editor,
            onDismiss = viewModel::dismissReplyPreferenceEditor,
            onAttach = viewModel::attachReplyPreference,
        )
    }
    chatSkillDraft?.let { draft ->
        ChatSkillEditorDialog(draft, onDismiss = viewModel::dismissChatSkill, onSave = viewModel::saveChatSkill)
    }
}

@Composable
private fun BotComputeSheets(
    viewModel: AgentBotViewModel,
    computeNodes: List<RemoteComputeNodeEntity>,
    setupOpen: androidx.compose.runtime.MutableState<Boolean>,
    repairTarget: androidx.compose.runtime.MutableState<RemoteComputeNodeEntity?>,
) {
    val computeNodeSetup by viewModel.computeNodeSetup.collectAsStateWithLifecycle()
    val computeTerminal by viewModel.computeTerminal.collectAsStateWithLifecycle()
    val computeFiles by viewModel.computeFiles.collectAsStateWithLifecycle()
    var showComputeNodeSetup by setupOpen
    var sshRepairTarget by repairTarget
    if (showComputeNodeSetup) {
        ComputeNodeSetupSheet(
            state = computeNodeSetup,
            nodes = computeNodes,
            onDismiss = {
                showComputeNodeSetup = false
                sshRepairTarget = null
                viewModel.clearComputeNodeSetupState()
            },
            onStartSsh = viewModel::startSshBootstrap,
            onStartPairing = viewModel::startPairing,
            onDeleteNode = viewModel::deleteComputeNode,
            repairTarget = sshRepairTarget,
            onRepairSsh = viewModel::repairComputeNode,
        )
    }

    if (computeTerminal.nodeId.isNotBlank()) {
        ComputeNodeTerminalSheet(
            state = computeTerminal,
            onDismiss = viewModel::closeComputeTerminal,
            onRun = viewModel::runRemoteCommand,
            onClear = viewModel::clearComputeTerminal,
        )
    }

    if (computeFiles.nodeId.isNotBlank()) {
        ComputeNodeFilesSheet(
            state = computeFiles,
            onDismiss = viewModel::closeComputeFiles,
            onOpenDirectory = viewModel::loadRemoteDirectory,
            onPreview = viewModel::previewRemoteFile,
            onClosePreview = viewModel::closeRemoteFilePreview,
        )
    }
}

@Composable
private fun BotRemoteBrowser(viewModel: AgentBotViewModel) {
    val remoteBrowser by viewModel.remoteBrowser.collectAsStateWithLifecycle()
    remoteBrowser?.let { browser ->
        MuseBottomSheet(
            onDismissRequest = viewModel::closeRemoteBrowser,
            maxHeightFraction = 0.92f,
            securePolicy = SecureFlagPolicy.SecureOn,
        ) {
            RemoteBrowserLivePanel(
                state = browser,
                onTap = viewModel::tapRemoteBrowser,
                onType = viewModel::typeRemoteBrowserText,
                onTakeoverChange = viewModel::setRemoteBrowserTakeover,
                onOpenPrivate = viewModel::openPrivateRemoteBrowser,
                onSaveProfile = viewModel::saveRemoteBrowserProfile,
                onForgetProfile = viewModel::forgetRemoteBrowserProfile,
                onClose = viewModel::closeRemoteBrowser,
            )
        }
    }
}
