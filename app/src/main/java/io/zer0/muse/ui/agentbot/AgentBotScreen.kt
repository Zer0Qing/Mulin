@file:Suppress("LongMethod", "CyclomaticComplexMethod")

package io.zer0.muse.ui.agentbot

import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.ui.taskcard.ForMessage
import io.zer0.muse.ui.taskcard.rememberDelegationApprovals

import io.zer0.muse.ui.chat.rememberComposerAudioCapture
import org.koin.compose.koinInject
import io.zer0.muse.ui.common.chat.ConversationStatusEvent
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.chat.rememberConversationStatus
import io.zer0.muse.ui.chat.ChatMoreRow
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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import coil.compose.AsyncImage
import com.kyant.backdrop.backdrops.LayerBackdrop
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotError
import io.zer0.muse.data.agentbot.AgentBotScopeState
import io.zer0.muse.data.agentbot.ConnectorFixTarget
import io.zer0.muse.data.agentbot.connectorFixTarget
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.LiveMissionProgressBus.ActiveVirtualDisplay
import io.zer0.muse.data.agentbot.AgentSuggestion
import io.zer0.muse.data.agentbot.AgentWatcherEngine
import io.zer0.muse.data.agentbot.BotCardKind
import io.zer0.muse.data.agentbot.BotCardStatus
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
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.speech.SpeechInput
import io.zer0.muse.ui.theme.brush
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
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
) {
    var showPermissionWizard by rememberSaveable { mutableStateOf(false) }
    if (showPermissionWizard) {
        io.zer0.muse.ui.settings.PermissionWizardScreen(onBack = { showPermissionWizard = false })
        return
    }
    val composer by viewModel.composer.collectAsStateWithLifecycle()
    val transcript by viewModel.transcript.collectAsStateWithLifecycle()
    val retrySources = remember(transcript) { agentMessageRetrySources(transcript) }
    val showExecutionDetails by viewModel.showBotExecutionDetailsFlow.collectAsStateWithLifecycle(initialValue = false)
    val foregroundTurns by viewModel.foregroundPresentation.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val streaming by viewModel.streaming.collectAsStateWithLifecycle()
    val foregroundMcpApproval by viewModel.foregroundMcpApproval.collectAsStateWithLifecycle()
    val approvalFeedback by viewModel.approvalFeedback.collectAsStateWithLifecycle()
    val reconnectFeedback by viewModel.reconnectFeedback.collectAsStateWithLifecycle()
    val scopeState by viewModel.scopeState.collectAsStateWithLifecycle()
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val aboutYouProfile by viewModel.aboutYouProfile.collectAsStateWithLifecycle()
    val connectorHealth by viewModel.connectorHealth.collectAsStateWithLifecycle()
    val computeNodes by viewModel.computeNodes.collectAsStateWithLifecycle()
    val computeNodeSnapshots by viewModel.computeNodeSnapshots.collectAsStateWithLifecycle()
    val computeNodeSetup by viewModel.computeNodeSetup.collectAsStateWithLifecycle()
    val computeTerminal by viewModel.computeTerminal.collectAsStateWithLifecycle()
    val computeFiles by viewModel.computeFiles.collectAsStateWithLifecycle()
    val hasOlderTranscript by viewModel.hasOlderTranscript.collectAsStateWithLifecycle()
    val loadingOlderTranscript by viewModel.loadingOlderTranscript.collectAsStateWithLifecycle()
    val taskDetails by viewModel.taskDetails.collectAsStateWithLifecycle()
    val candidatePreview by viewModel.candidatePreview.collectAsStateWithLifecycle()
    val sandboxLogs by viewModel.sandboxLogs.collectAsStateWithLifecycle()
    val activeVirtualDisplays by viewModel.activeVirtualDisplays.collectAsStateWithLifecycle()
    val boundSessionId by viewModel.boundSessionId.collectAsStateWithLifecycle()
    val delegationApprovals = rememberDelegationApprovals(
        DelegationOrigin.Surface.AGENT, boundSessionId, composer.botId,
    )
    val sessionMemoryEnabled by remember(viewModel, boundSessionId) {
        viewModel.observeSessionMemoryEnabled(boundSessionId)
    }.collectAsStateWithLifecycle(initialValue = null)
    val remoteBrowser by viewModel.remoteBrowser.collectAsStateWithLifecycle()
    val modelRoutes by viewModel.modelRoutes.collectAsStateWithLifecycle()
    val routines by viewModel.routinesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val watchers by viewModel.watchersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val watcherFeedback by viewModel.watcherFeedback.collectAsStateWithLifecycle()
    val goals by viewModel.goalsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val spaces by viewModel.spacesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val refreshingSpaceIds by viewModel.refreshingSpaceIds.collectAsStateWithLifecycle()
    val teachState by viewModel.teachState.collectAsStateWithLifecycle()
    val teachReview by viewModel.teachReview.collectAsStateWithLifecycle()
    val preferenceDraft by viewModel.preferenceDraft.collectAsStateWithLifecycle()
    val replyPreference by viewModel.replyPreference.collectAsStateWithLifecycle()
    val replyPreferenceEditor by viewModel.replyPreferenceEditor.collectAsStateWithLifecycle()
    val chatSkillDraft by viewModel.chatSkillDraft.collectAsStateWithLifecycle()
    val selectedChatSkill by viewModel.selectedChatSkill.collectAsStateWithLifecycle()
    val assistants by viewModel.assistantsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val channels by viewModel.channelsFlow.collectAsStateWithLifecycle()
    val squadIdentities by viewModel.squadIdentityBindings.collectAsStateWithLifecycle()
    val artifacts by viewModel.artifactsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val chatPreferences by viewModel.chatPreferencesFlow.collectAsStateWithLifecycle(
        initialValue = io.zer0.muse.data.ChatPreferences(),
    )
    val webSearchConfig by viewModel.webSearchConfigFlow.collectAsStateWithLifecycle(
        initialValue = io.zer0.muse.web.WebSearchConfig(),
    )
    val knowledgeDocs by viewModel.knowledgeDocsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val asrConfig by viewModel.asrConfig.collectAsStateWithLifecycle()
    val asrState by viewModel.asrState.collectAsStateWithLifecycle()
    val taskVoiceDraft by viewModel.taskVoiceDraft.collectAsStateWithLifecycle()
    val taskSteeringSelection by viewModel.taskSteeringSelection.collectAsStateWithLifecycle()
    val localModelReady by io.zer0.muse.asr.local.LocalModelStoreBridge.readyFlow.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val systemRecognizerAvailable = remember(context) { SpeechInput.isAvailable(context) }
    val showMic = io.zer0.muse.asr.isAsrInputAvailable(
        provider = asrConfig.provider,
        apiKey = asrConfig.apiKey,
        localModelReady = localModelReady,
        systemRecognizerAvailable = systemRecognizerAvailable,
    )
    var systemRecording by remember { mutableStateOf(false) }
    var systemSpeechTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var systemSpeechInFlight by rememberSaveable { mutableStateOf(false) }
    val coroutineScope = rememberCoroutineScope()
    val voiceUnavailableText = stringResource(R.string.agent_hub_voice_unavailable)
    val voiceRecordingPrompt = stringResource(R.string.agent_hub_voice_recording)

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            MuseToast.show(localizedResources.getString(R.string.chat_err_mic_permission))
        }
    }
    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (!granted) {
            MuseToast.show(localizedResources.getString(R.string.agent_connector_calendar_request_failed))
            viewModel.refreshConnectorHealth()
        }
    }

    val lifecycleOwnerForAsr = LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwnerForAsr, viewModel) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                systemRecording = false
                viewModel.disposeAsr()
            }
        }
        lifecycleOwnerForAsr.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwnerForAsr.lifecycle.removeObserver(observer)
            systemRecording = false
            viewModel.disposeAsr()
        }
    }

    val pickVisualMedia = io.zer0.muse.ui.chat.rememberVisualAttachmentPicker(
        maxItems = AgentBotUiState.MAX_PENDING_IMAGES,
        currentRecipient = viewModel::composerRecipient,
        onSelected = { request, uris -> viewModel.addPendingImages(request.recipient, uris, context) },
    )
    val capturePhoto = io.zer0.muse.ui.chat.rememberCameraAttachmentCapture(
        currentRecipient = viewModel::composerRecipient,
        onSelected = { request, uri -> viewModel.addPendingImages(request.recipient, listOf(uri), context) },
    )

    val audioCapture = rememberComposerAudioCapture()
    val recordedAudio by audioCapture.state.collectAsStateWithLifecycle()
    LaunchedEffect(boundSessionId, composer.botId, profileOpen) {
        audioCapture.cancel()
        systemRecording = false
        systemSpeechTarget = null
    }

    val voiceLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = systemSpeechTarget
        systemSpeechTarget = null
        systemSpeechInFlight = false
        val spoken = SpeechInput.parseResult(result.resultCode, result.data?.extras)
        if (target != null && spoken != null && !viewModel.sendComposerSpeech(target, spoken)) {
            MuseToast.show(voiceUnavailableText)
        }
    }

    val projection = when (val state = scopeState) {
        is AgentBotScopeState.Content -> state.projection
        is AgentBotScopeState.Error -> state.lastContent
        AgentBotScopeState.Empty,
        AgentBotScopeState.Loading,
        -> null
    }
    val scopeError = scopeState is AgentBotScopeState.Error
    val isLoading = scopeState is AgentBotScopeState.Loading

    var workbenchTab by rememberSaveable { mutableStateOf<AgentWorkbenchTab?>(null) }
    var profilePanel by rememberSaveable { mutableStateOf<AgentWorkbenchProfilePanel?>(null) }
    var showPersona by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = profileOpen) { onProfileOpenChange(false) }
    var taskDisplayPreview by remember(boundSessionId) { mutableStateOf<AgentTaskDisplaySelection?>(null) }
    var showComputeNodeSetup by rememberSaveable { mutableStateOf(false) }
    var sshRepairTarget by remember { mutableStateOf<RemoteComputeNodeEntity?>(null) }
    var showKnowledgePicker by rememberSaveable { mutableStateOf(false) }
    var viewerMedia by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }

    val reconnectFixActions = buildMap<ReconnectActionKind, () -> Unit> {
        onOpenProviderSettings?.let { put(ReconnectActionKind.API_KEY, it) }
        onOpenRuntimeInstall?.let { put(ReconnectActionKind.RUNTIME, it) }
        put(ReconnectActionKind.ACCESSIBILITY) { openAccessibilitySettings(context) }
        put(ReconnectActionKind.CHANNEL) { workbenchTab = AgentWorkbenchTab.SQUAD }
        if (showExecutionDetails) put(ReconnectActionKind.COMPUTE_NODE) { workbenchTab = AgentWorkbenchTab.SQUAD }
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

    val transcriptListState = key(boundSessionId) { rememberLazyListState() }
    val reducedTranscriptMotion = io.zer0.muse.ui.theme.MuseMotion.isReducedMotion()
    var shouldFollowTranscript by rememberSaveable(boundSessionId) { mutableStateOf(true) }
    var jumpRailActive by remember(boundSessionId) { mutableStateOf(false) }
    LaunchedEffect(transcriptListState) {
        snapshotFlow {
            val layout = transcriptListState.layoutInfo
            val nearEnd = layout.totalItemsCount == 0 ||
                (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 2
            nearEnd to !transcriptListState.canScrollForward
        }.collect { (nearEnd, atEnd) ->
            if (!jumpRailActive) shouldFollowTranscript = if (shouldFollowTranscript) nearEnd else atEnd
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                viewModel.tickScheduler()
                viewModel.runTurnOnce()
                delay(3_000)
            }
        }
    }

    LaunchedEffect(
        boundSessionId, transcript.lastOrNull()?.messageId, streaming.active, foregroundMcpApproval?.requestId,
        projection?.inProgress?.size, busy.error,
    ) {
        if (jumpRailActive || !shouldFollowTranscript || !chatPreferences.autoScrollToBottom) return@LaunchedEffect
        snapshotFlow { transcriptListState.layoutInfo.totalItemsCount }.first { it > 0 }
        val lastIndex = transcriptListState.layoutInfo.totalItemsCount - 1
        if (!jumpRailActive && lastIndex >= 0) {
            if (reducedTranscriptMotion) transcriptListState.scrollToItem(lastIndex)
            else transcriptListState.animateScrollToItem(lastIndex)
        }
    }
    LaunchedEffect(boundSessionId, streaming.active, reducedTranscriptMotion, chatPreferences.agentShowThinking, chatPreferences.agentShowMood) {
        if (!streaming.active) return@LaunchedEffect
        var lastScrollUptime = 0L
        snapshotFlow {
            streaming.text.length +
                (if (chatPreferences.agentShowThinking) streaming.reasoning.length else 0) +
                (if (chatPreferences.agentShowMood) streaming.mood.length else 0)
        }
            .collect { length ->
                if (length <= 0 || jumpRailActive || !shouldFollowTranscript || !chatPreferences.autoScrollToBottom) return@collect
                val now = android.os.SystemClock.uptimeMillis()
                if (now - lastScrollUptime >= 280L) {
                    val lastIndex = transcriptListState.layoutInfo.totalItemsCount - 1
                    if (lastIndex >= 0) {
                        lastScrollUptime = now
                        if (reducedTranscriptMotion) transcriptListState.scrollToItem(lastIndex)
                        else transcriptListState.animateScrollToItem(lastIndex)
                    }
                }
            }
    }

    val activeAssistant = assistants.firstOrNull { it.id == composer.botId }
    val resolvedName = activeAssistant?.name.orEmpty().ifBlank {
        assistantName.ifBlank { stringResource(R.string.assistant_repo_default_name) }
    }
    val assistantId = composer.botId.ifBlank { AgentBotViewModel.DEFAULT_BOT_ID }
    val profileAssistant = agentProfileAssistant(activeAssistant, resolvedName, avatarUri)
    val foregroundStatus by remember(viewModel, assistantId) {
        viewModel.observeForegroundStatus(assistantId)
    }.collectAsStateWithLifecycle(initialValue = AgentForegroundStatus())

    val inProgressTasks = projection?.inProgress.orEmpty()
    val needsActionTasks = projection?.needsAction.orEmpty()
    val recentTasks = projection?.recent.orEmpty()
    val allTasks = inProgressTasks + needsActionTasks + recentTasks
    val openTask = onOpenTask ?: viewModel::openTaskDetails
    val scopedTaskIds = remember(projection, boundSessionId) {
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
    val pendingApprovals = projection?.pendingApprovals.orEmpty()
    val candidates = projection?.candidates.orEmpty()
    val annotationsByMsg = projection?.annotationsByMessage.orEmpty()
    val cards = projection?.cards.orEmpty()

    val missionAnchorByTaskId = remember(cards) {
        cards.filter { it.kind == BotCardKind.MISSION && it.taskId.isNotBlank() && it.anchorMessageId.isNotBlank() }
            .associate { it.taskId to it.anchorMessageId }
    }
    val tasksByAnchor = remember(allTasks, transcript, missionAnchorByTaskId, retrySources) {
        val messageIds = transcript.mapTo(mutableSetOf()) { it.messageId }
        allTasks.groupBy { task ->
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

    val unhandledTasks = remember(tasksByAnchor, needsActionTasks) {
        val unanchored = tasksByAnchor[null].orEmpty().filter { it.needsConversationAction() }
        val seenIds = unanchored.mapTo(mutableSetOf()) { it.taskId }
        unanchored + needsActionTasks.filter { it.taskId !in seenIds && it.needsConversationAction() }
    }
    val activeBadgeCount = inProgressTasks.size + unhandledTasks.size + pendingApprovals.size
    val latestRequestId = transcript.lastOrNull { it.role == AgentBotUiState.Role.USER }?.messageId
    val runningTasks = inProgressTasks.filter { it.status in setOf(BotTaskStatus.QUEUED, BotTaskStatus.RUNNING, BotTaskStatus.REVIEWING) }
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
    val visibleTranscript = remember(transcript, tasksByAnchor, choiceCardsByAnchor, watcherConfirmCardsByAnchor, showExecutionDetails) {
        transcript.filter { message ->
            val tasks = tasksByAnchor[message.messageId].orEmpty()
            message.hasBotConversationContent() ||
                tasks.any { it.needsConversationAction() || it.hasVerifiedOutputs || (showExecutionDetails && it.steps.isNotEmpty()) } ||
                message.messageId in choiceCardsByAnchor || message.messageId in watcherConfirmCardsByAnchor
        }
    }
    val transcriptStartIndex = cueCards.size + reconnectCards.size +
        (if (hasOlderTranscript) 1 else 0) + (if (reconnectFeedback.receipt != null) 1 else 0)
    val unanchoredOutputs = tasksByAnchor[null].orEmpty().filter {
        it.hasVerifiedOutputs || (showExecutionDetails && it.steps.isNotEmpty())
    }
    val foregroundApprovalIndex = transcriptStartIndex + visibleTranscript.size + unanchoredOutputs.size
    val backgroundApprovalStart = foregroundApprovalIndex +
        (if (foregroundMcpApproval != null) 1 else 0) + (if (approvalFeedback.receipt != null) 1 else 0)
    val isCurrentStatusScope = { viewModel.isCurrentStatusScope(assistantId, boundSessionId) }
    val openApproval: (Int) -> Unit = { index ->
        if (isCurrentStatusScope()) {
            shouldFollowTranscript = false
            transcriptListState.requestScrollToItem(index)
        }
    }
    val statusTurn = viewModel.currentStatusTurn(assistantId, boundSessionId)
    val scopedStatusProjection = isCurrentStatusScope() &&
        projection?.let { it.sessionId == boundSessionId && it.assistantId == assistantId } == true
    val statusConversationKey = "$assistantId:$boundSessionId"
    val statusSettings: io.zer0.muse.data.SettingsRepository = koinInject()
    val conversationStatus = key(statusConversationKey) {
        rememberConversationStatus(
            conversationId = statusConversationKey,
            events = buildList {
                foregroundMcpApproval?.takeIf { statusTurn != null }?.let { request ->
                    add(
                        ConversationStatusEvent(
                            id = "foreground:${request.requestId}",
                            kind = ConversationStatusKind.ACTION,
                            detail = safeBotApprovalValue(request.purpose).ifBlank { agentApprovalToolLabel(request.toolName) },
                            actionLabel = stringResource(R.string.agent_status_open_approval),
                            action = {
                                if (viewModel.foregroundMcpApproval.value?.requestId == request.requestId) {
                                    openApproval(foregroundApprovalIndex)
                                }
                            },
                            statusNote = stringResource(R.string.agent_bot_approvals_title),
                        ),
                    )
                }
                if (scopedStatusProjection) {
                    pendingApprovals.forEachIndexed { index, approval ->
                        add(
                            ConversationStatusEvent(
                                id = "approval:${approval.approvalId}",
                                kind = ConversationStatusKind.ACTION,
                                detail = agentApprovalToolLabel(approval.toolName),
                                actionLabel = stringResource(R.string.agent_status_open_approval),
                                action = { openApproval(backgroundApprovalStart + index) },
                                statusNote = stringResource(R.string.agent_bot_approvals_title),
                            ),
                        )
                    }
                    unhandledTasks.forEach { task ->
                        add(
                            ConversationStatusEvent(
                                id = "unhandled-task:${task.taskId}:${task.revision}",
                                kind = ConversationStatusKind.ACTION,
                                detail = task.goal.ifBlank { stringResource(R.string.chat_status_action) },
                                actionLabel = stringResource(R.string.agent_screen_open_task),
                                action = { if (isCurrentStatusScope()) openTask(task.taskId) },
                                statusNote = agentStatusLabel(task.status),
                            ),
                        )
                    }
                }
                if (showingReply && statusTurn != null) {
                    add(
                        ConversationStatusEvent(
                            id = "thinking:${statusTurn.requestId}:${statusTurn.requestRevision}",
                            kind = ConversationStatusKind.THINKING,
                            detail = stringResource(
                                if (streaming.isThinkingActive || streaming.text.isBlank()) R.string.chat_status_thinking
                                else R.string.agent_status_replying,
                            ),
                            actionLabel = stringResource(R.string.chat_status_stop_reply),
                            action = { viewModel.stopReplyFromStatus(statusTurn) },
                        ),
                    )
                }
                if (scopedStatusProjection) {
                    runningTasks.forEach { task ->
                        add(
                            ConversationStatusEvent(
                                id = "task:${task.taskId}",
                                kind = ConversationStatusKind.COLLABORATION,
                                detail = task.goal.ifBlank { stringResource(R.string.chat_status_collaboration) },
                                actionLabel = stringResource(R.string.agent_screen_open_task),
                                action = { if (isCurrentStatusScope()) openTask(task.taskId) },
                                statusNote = agentStatusLabel(task.status),
                            ),
                        )
                    }
                    scopedDisplays.forEach { display ->
                        add(
                            ConversationStatusEvent(
                                id = "display:${display.displayId}",
                                kind = ConversationStatusKind.BROWSER,
                                detail = stringResource(R.string.chat_status_browser),
                                actionLabel = stringResource(R.string.chat_status_open_activity),
                                action = { if (isCurrentStatusScope()) openLiveDisplay(display) },
                            ),
                        )
                    }
                }
            },
            hiddenKinds = chatPreferences.hiddenConversationStatusKinds,
            settings = statusSettings,
        )
    }
    val transcriptAnchors by remember(visibleTranscript, transcriptStartIndex, retrySources) {
        derivedStateOf {
            JumpRailAnchors(visibleTranscript.mapIndexed { index, message ->
                JumpRailAnchor(
                    index = transcriptStartIndex + index,
                    key = message.messageId,
                    replacementKey = retrySources[message.messageId]?.messageId ?: message.messageId,
                )
            })
        }
    }

    val isWelcomeEmpty = transcript.isEmpty() && allTasks.isEmpty() && cueCards.isEmpty() &&
        !streaming.active && foregroundMcpApproval == null && pendingApprovals.isEmpty()
    val density = LocalDensity.current
    var topOverlayHeightPx by remember { mutableIntStateOf(0) }
    val topOverlayPadding = with(density) { topOverlayHeightPx.toDp() }
    var bottomOverlayHeightPx by remember { mutableIntStateOf(0) }
    val bottomOverlayPadding = with(density) { bottomOverlayHeightPx.toDp() }
    val savedRoutineToastText = stringResource(R.string.agent_hub_mission_saved_routine)

    // 接入外观设置中的三层聊天背景与液态玻璃效果（背景层与内容层作为兄弟节点，防止采样递归）
    val settingsRepo = remember {
        runCatching {
            org.koin.mp.KoinPlatformTools.defaultContext().getOrNull()
                ?.getOrNull<io.zer0.muse.data.SettingsRepository>()
        }.getOrNull()
    }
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
    var confirmRestart by remember(composer.botId, boundSessionId) { mutableStateOf(false) }
    if (confirmRestart) {
        MuseDialog(
            title = stringResource(R.string.slash_command_reset_confirm_title),
            confirmText = stringResource(R.string.common_clear),
            content = { Text(stringResource(R.string.slash_command_reset_confirm_body)) },
            destructive = true,
            onDismissRequest = { confirmRestart = false },
            onConfirm = {
                confirmRestart = false
                viewModel.restartConversationContext(composer.botId, boundSessionId)
            },
        )
    }
    var deleteTarget by remember(composer.botId, boundSessionId) { mutableStateOf<AgentBotUiState.PublishedMessage?>(null) }
    val backgroundEditor = settingsRepo?.let { io.zer0.muse.ui.settings.rememberChatBackgroundEditor(it, key = "agent") }
    var showBackground by remember(boundSessionId) { mutableStateOf(false) }
    if (showBackground && backgroundEditor != null && boundSessionId.isNotBlank()) {
        MuseDialog(
            title = stringResource(R.string.chat_conversation_background),
            onDismissRequest = { showBackground = false },
            content = {
                io.zer0.muse.ui.settings.ChatBackgroundButtons(
                    backgroundEditor,
                    io.zer0.muse.data.ChatBackgroundTarget.Conversation(boundSessionId),
                    sessionBackgrounds[boundSessionId],
                )
            },
            dismissText = stringResource(R.string.common_close),
        )
    }
    var acpNodeId by rememberSaveable { mutableStateOf<String?>(null) }
    var acpBotId by rememberSaveable { mutableStateOf("") }
    var acpOriginSession by rememberSaveable { mutableStateOf("") }
    var a2aDispatchOrigin by rememberSaveable { mutableStateOf<String?>(null) }
    var a2aDispatchBot by rememberSaveable { mutableStateOf("") }
    var showWorkspaceScope by remember(boundSessionId, composer.botId) { mutableStateOf(false) }
    val isDarkTheme = io.zer0.muse.ui.theme.LocalIsDarkTheme.current
    val effectiveGlobalBackground = if (isDarkTheme && !darkChatBackground.isNullOrBlank()) {
        darkChatBackground
    } else {
        globalChatBackground
    }
    val chatBackground: String? = io.zer0.muse.data.resolveChatBackground(
        sessionId = boundSessionId.takeIf { it.isNotBlank() },
        assistantId = composer.botId.ifBlank { "default" },
        sessionBackgrounds = sessionBackgrounds,
        assistantBackgrounds = assistantBackgrounds,
        globalBackground = effectiveGlobalBackground,
    )
    val glassConfig = io.zer0.muse.ui.theme.LocalLiquidGlass.current
    val pageLayerBackdrop = sharedPageBackdrop ?: rememberGlassBackdrop(glassConfig)

    if (profileOpen) {
        val runtime by RuntimeInstallStatus.state.collectAsStateWithLifecycle()
        val installing by RuntimeInstallStatus.serviceActive.collectAsStateWithLifecycle()
        val mcpConfigured by viewModel.profileMcpConfigured.collectAsStateWithLifecycle(initialValue = false)
        var runtimeChecked by remember { mutableStateOf(false) }
        LaunchedEffect(context) {
            withContext(Dispatchers.IO) { RuntimeInstallStatus.refresh(context) }
            runtimeChecked = true
        }
        val identity = squadIdentities[assistantId]
        val node = computeNodes.firstOrNull { it.nodeId == identity?.defaultComputeNodeId }
            ?: computeNodes.firstOrNull { it.isDefault }
            ?: computeNodes.firstOrNull()
        val nodeStatus = node?.let { computeNodeSnapshots[it.nodeId]?.status ?: ComputeNodeStatus.fromWire(it.status) }
        val profileEnvironment = agentProfileEnvironment(
            runtime.takeIf { runtimeChecked }, installing, node?.name.orEmpty(), nodeStatus, activeVirtualDisplay, node != null,
        )
        AgentProfileDetailScreen(
            assistant = profileAssistant,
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
            onOpenStatus = conversationStatus.open,
            onNavigate = { onOpenProfileDestination(it, assistantId) },
            modifier = modifier,
        )
    } else Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
    ) {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .recordGlassBackdrop(pageLayerBackdrop).background(MaterialTheme.colorScheme.background),
                ) {
                    // 内容层内部隔离 backdrop 采样源，避免滚动流内的流内玻璃胶囊（如 AgentInlineIdentityBar）
                    // 反向采样自身所属的 backdrop 导致 HWUI RenderThread 递归崩溃。
                    androidx.compose.runtime.CompositionLocalProvider(
                        io.zer0.muse.ui.theme.LocalLayerBackdrop provides null,
                        io.zer0.muse.ui.theme.LocalInsideBackdropRecorder provides
                            (
                                pageLayerBackdrop != null ||
                                    io.zer0.muse.ui.theme.LocalInsideBackdropRecorder.current
                                ),
                    ) {
                        if (!chatBackground.isNullOrBlank()) {
                            AsyncImage(
                                model = chatBackground,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            chatGradient?.let { gradient -> Box(Modifier.fillMaxSize().background(gradient.brush())) }
                        }

                        if (isWelcomeEmpty) {
                            if (!isLoading && !scopeError) AgentWelcomeCanvas(
                                assistantName = resolvedName,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .padding(top = topOverlayPadding, bottom = bottomOverlayPadding),
                            )
                        } else {
                            val transcriptMargin = if (chatPreferences.bubbleFullWidth) MuseSpacing.sm else MusePaddings.screen
                            val transcriptViewportPadding = PaddingValues(
                                start = transcriptMargin,
                                end = transcriptMargin,
                                top = topOverlayPadding + MusePaddings.contentGap,
                                bottom = bottomOverlayPadding + MusePaddings.contentGap,
                            )
                            LazyColumn(
                                modifier = Modifier.fillMaxSize()
                                    .onSizeChanged {
                                        val last = transcriptListState.layoutInfo.totalItemsCount - 1
                                        if (last >= 0 && !jumpRailActive && shouldFollowTranscript && chatPreferences.autoScrollToBottom &&
                                            !transcriptListState.isScrollInProgress
                                        ) {
                                            transcriptListState.requestScrollToItem(last)
                                        }
                                    }
                                    .museJumpRail(
                                        listState = transcriptListState,
                                        sessionId = boundSessionId.takeUnless {
                                            isLoading || loadingOlderTranscript || visibleTranscript.isEmpty()
                                        },
                                        contentPadding = transcriptViewportPadding,
                                        edgeWidth = MuseSpacing.sm,
                                        anchors = { transcriptAnchors },
                                        isCurrentSession = { viewModel.boundSessionId.value == boundSessionId },
                                        onNavigationChanged = { active ->
                                            jumpRailActive = active
                                            shouldFollowTranscript = !active && !transcriptListState.canScrollForward
                                        },
                                    )
                                    .agentTranscriptFade(topOverlayHeightPx),
                                state = transcriptListState,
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

                                // 主动简报 / 建议行动卡
                                items(cueCards, key = { "cue:${it.cardId}" }) { cue ->
                                    AgentCueBriefingCard(
                                        card = cue,
                                        onSelectAction = viewModel::selectChoiceOption,
                                        onDismiss = viewModel::dismissCard,
                                    )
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
                                    val canRetry = requestId != null && !busy.sending && !streaming.active &&
                                        foregroundTurns[requestId]?.needsVerification != true &&
                                        tasksByAnchor[requestId].orEmpty().none { it.status == BotTaskStatus.UNKNOWN }
                                    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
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
                                        if (message.hasBotConversationContent()) CompositionLocalProvider(LocalNativeChatLinkSource provides nativeLinkSource) {
                                            AgentMessageBubble(
                                                message = message,
                                                reactions = annotationsByMsg[message.messageId].orEmpty(),
                                                chatPreferences = chatPreferences,
                                                showPublishedSources = true,
                                                onRetry = if (canRetry) {
                                                    { viewModel.retryMessage(message.messageId) }
                                                } else null,
                                                onDelete = { deleteTarget = message },
                                                onReact = { emoji -> viewModel.reactToMessage(message.messageId, emoji) },
                                                onRemoveReaction = viewModel::removeAnnotation,
                                                onQuote = if (composer.editingMessageId == null) ({ viewModel.setQuotedMessage(message) }) else null,
                                                onEdit = if (message.hasAgentUserInput() && !busy.sending) ({ viewModel.startEditingMessage(message) }) else null,
                                                onSavePreference = { viewModel.beginExplicitPreferenceFromMessage(message.messageId) },
                                                onSaveSkill = { viewModel.beginChatSkill(message.messageId) },
                                                onSaveAsRoutine = { body ->
                                                    val title = body.lineSequence().firstOrNull(String::isNotBlank).orEmpty().trim().take(24)
                                                        .ifBlank { resolvedName }
                                                    coroutineScope.launch {
                                                        if (viewModel.createRoutine(title = title, goalPrompt = body)) {
                                                            MuseToast.show(savedRoutineToastText)
                                                        } else {
                                                            MuseToast.show(localizedResources.getString(R.string.common_save_failed))
                                                        }
                                                    }
                                                },
                                                onOpenMediaViewer = { images, index ->
                                                    viewerMedia = images to index
                                                },
                                            )
                                        }

                                        delegationApprovals.ForMessage(message.messageId)
                                        tasks.forEach { task ->
                                            BotConversationTaskAction(
                                                task, openTask, viewModel::continueTask, viewModel::retryTask, viewModel::cancelTask,
                                                showVerifiedOutputs = task.requestMessageId != latestRequestId,
                                            )
                                            TeamMemberReceiptsForTask(task.taskId, boundSessionId)
                                        }
                                        if (turn?.stopped == true) {
                                            BotConversationStatus(
                                                text = stringResource(
                                                    if (turn.needsVerification) R.string.bot_reply_stopped_verify else R.string.bot_reply_stopped,
                                                ),
                                                actionLabel = if (canRetry) stringResource(R.string.common_retry) else null,
                                                onAction = { viewModel.retryMessage(message.messageId) },
                                            )
                                        }
                                        if (showExecutionDetails) {
                                            BotExecutionDetails(turn?.steps.orEmpty() + tasks.flatMap { it.botExecutionSteps() })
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

                                // 未锚定历史待处理任务已收拢到顶栏对话状态与助手详情页，流内仅保留已验证产物和执行明细。
                                items(unanchoredOutputs, key = { "task-outcome:${it.taskId}" }) { task ->
                                    Column {
                                        task.verifiedOutputs.forEach { output ->
                                            BotVerifiedOutputAction(task, output, openTask)
                                        }
                                        if (showExecutionDetails) BotExecutionDetails(task.botExecutionSteps())
                                    }
                                }

                                // 流内原生审批拍板卡
                                foregroundMcpApproval?.let { request ->
                                    item(key = "foreground-mcp-approval:${request.requestId}") {
                                        AgentForegroundMcpApprovalCard(
                                            request = request,
                                            onApprove = { viewModel.decideForegroundMcpApproval(request.requestId, true) },
                                            onDeny = { viewModel.decideForegroundMcpApproval(request.requestId, false) },
                                            showExecutionDetails = showExecutionDetails,
                                        )
                                    }
                                }
                                approvalFeedback.receipt?.let { receipt ->
                                    item(key = "approval-receipt") {
                                        AgentApprovalReceipt(receipt) { viewModel.dismissApprovalReceipt(receipt) }
                                    }
                                }
                                items(pendingApprovals, key = { "approval:${it.approvalId}" }) { approval ->
                                    AgentInlineApprovalCard(
                                        row = approval,
                                        onDecide = viewModel::decideBackgroundApproval,
                                        submission = approvalFeedback.submissions[approval.approvalId],
                                        onOpenTask = onOpenTask ?: viewModel::openTaskDetails,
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

                                val replyHasContent = streaming.text.isNotBlank() ||
                                    (chatPreferences.agentShowThinking && streaming.reasoning.isNotBlank()) ||
                                    (chatPreferences.agentShowMood && streaming.mood.isNotBlank())
                                if (showingReply || (streaming.active && replyHasContent)) {
                                    item(key = "streaming-bubble") {
                                        AgentStreamingBubble(
                                            streaming = streaming,
                                            chatPreferences = chatPreferences,
                                            awaitingApproval = foregroundMcpApproval != null,
                                            replyKey = latestRequestId,
                                        )
                                    }
                                }
                                items(latestOutputs, key = { (task, output) -> "verified-output:${task.verifiedOutputKey(output)}" }) { (task, output) ->
                                    BotVerifiedOutputAction(task, output, openTask, animateFromWorking = task.verifiedOutputKey(output) == animatedOutputKey)
                                }
                                if (streaming.active && (composer.text.isNotBlank() || composer.pendingImages.isNotEmpty())) {
                                    item(key = "stop-reply") {
                                        io.zer0.muse.ui.common.form.MuseTextAction(
                                            text = stringResource(R.string.agent_bot_stop_reply),
                                            onClick = viewModel::stopReply,
                                        )
                                    }
                                }
                                if (latestRequestId != null && latestRequestId in retrySources &&
                                    !busy.sending && !streaming.active &&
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
                    }
                }

                androidx.compose.runtime.CompositionLocalProvider(
                    io.zer0.muse.ui.theme.LocalLayerBackdrop provides
                        (pageLayerBackdrop ?: io.zer0.muse.ui.theme.LocalLayerBackdrop.current),
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // 上滑历史时浮现的回到底部悬浮圆按钮（与普通对话一致居中对齐，避让底部悬浮输入岛）
                        androidx.compose.animation.AnimatedVisibility(
                            visible = !shouldFollowTranscript && transcript.isNotEmpty(),
                            enter = if (reducedTranscriptMotion) androidx.compose.animation.EnterTransition.None else fadeIn() + scaleIn(),
                            exit = if (reducedTranscriptMotion) androidx.compose.animation.ExitTransition.None else fadeOut() + scaleOut(),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(
                                    bottom = MusePaddings.contentGap,
                                ),
                        ) {
                            Surface(
                                onClick = {
                                    shouldFollowTranscript = true
                                    coroutineScope.launch {
                                        val last = transcriptListState.layoutInfo.totalItemsCount - 1
                                        if (last >= 0) {
                                            if (reducedTranscriptMotion) transcriptListState.scrollToItem(last)
                                            else transcriptListState.animateScrollToItem(last)
                                        }
                                    }
                                },
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.surface,
                                shadowElevation = MuseElevation.high,
                                border = BorderStroke(
                                    width = MuseBorderWidth.hairline,
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                ),
                                modifier = Modifier.size(MuseIconSizes.topBarSolid),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = MuseIcons.arrowDown,
                                        contentDescription = stringResource(R.string.agent_hub_scroll_bottom_cd),
                                        tint = MaterialTheme.colorScheme.onSurface,
                                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                                    )
                                }
                            }
                        }

                        Column(
                            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth()
                                .onSizeChanged { topOverlayHeightPx = it.height }
                                .statusBarsPadding()
                                .padding(top = MuseSpacing.xs),
                        ) {
                            val workbenchLabel = stringResource(R.string.agent_hub_open_workbench)
                            val header: @Composable () -> Unit = {
                                AgentFloatingHeader(
                                    assistant = profileAssistant,
                                    leadingIcon = leadingIcon,
                                    leadingLabel = leadingLabel,
                                    leadingUnread = leadingUnread,
                                    onLeadingClick = onLeadingClick,
                                    onOpenProfile = { onProfileOpenChange(true) },
                                    onOpenSearch = onOpenSearch,
                                    quickActions = listOf(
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
                                        sessionMemoryEnabled?.let { enabled ->
                                            ChatMoreRow.Toggle(
                                                "memory",
                                                MuseIcons.brain,
                                                stringResource(R.string.chat_more_use_memory),
                                                checked = enabled,
                                            ) { viewModel.setSessionMemoryEnabled(boundSessionId, it) }
                                        },
                                    ),
                                    toolRows = listOf(
                                        ChatMoreRow.Action("conversation_status", MuseIcons.activity, stringResource(R.string.chat_status_title), onClick = conversationStatus.open),
                                    ) + headerToolRows,
                                    hasActivity = activeBadgeCount > 0 || pendingApprovals.isNotEmpty(),
                                )
                            }
                            if (headerHost == null) {
                                header()
                            } else {
                                val latestHeader = androidx.compose.runtime.rememberUpdatedState(header)
                                androidx.compose.runtime.DisposableEffect(headerHost) {
                                    headerHost.content = { latestHeader.value() }
                                    onDispose { headerHost.content = null }
                                }
                                androidx.compose.foundation.layout.Spacer(Modifier.height(headerHost.height))
                            }

                            AgentConversationStatusStack(
                                conversationKey = statusConversationKey,
                                events = conversationStatus.visible,
                                onHideEvent = conversationStatus.hideEvent,
                                hiddenKinds = conversationStatus.hiddenKinds,
                                onToggleKind = conversationStatus.toggleKind,
                                modifier = Modifier.padding(horizontal = MusePaddings.screen),
                            )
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
            ) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .onSizeChanged { bottomOverlayHeightPx = it.height },
                ) {
                    if (!isWelcomeEmpty && suggestions.isNotEmpty()) {
                        AgentSuggestionStrip(
                            suggestions = suggestions,
                            onSendSuggestion = viewModel::sendQuickPrompt,
                            onDismissSuggestion = viewModel::dismissSuggestion,
                        )
                    }
                    key(boundSessionId, composer.botId) {
                        AgentFloatingComposer(
                            composer = composer,
                            requestInputFocus = requestComposerFocus,
                            onInputFocusConsumed = onComposerFocusConsumed,
                            busy = busy,
                            isStreaming = streaming.active,
                            errorText = busy.error?.let { error ->
                                if (latestRequestId?.let(foregroundTurns::get)?.needsVerification == true) {
                                    agentErrorLabel(error) + "\n" + stringResource(R.string.agent_bot_prompt_verify_result)
                                } else agentErrorLabel(error)
                            },
                            enterToSend = chatPreferences.enterToSend,
                            showExpandButton = chatPreferences.showExpandButton,
                            isWebSearchEnabled = webSearchConfig.enabled,
                            isRecording = recordedAudio.status == io.zer0.muse.asr.ASRStatus.Listening || systemRecording,
                            asrStatus = recordedAudio.status,
                            asrErrorMessage = recordedAudio.errorMessage,
                            recordingAmplitudes = recordedAudio.amplitudes,
                            showMic = showMic,
                            onTextChange = viewModel::onComposerTextChange,
                            onClearQuote = { viewModel.setQuotedMessage(null) },
                            onCancelEdit = viewModel::cancelEditingMessage,
                            onToggleWebSearch = viewModel::toggleWebSearch,
                            onOpenKnowledgePicker = { showKnowledgePicker = true },
                            replyPreference = replyPreference?.value,
                            onOpenReplyPreference = viewModel::openReplyPreferenceEditor,
                            onClearReplyPreference = viewModel::clearReplyPreference,
                            selectedSkillName = selectedChatSkill?.value?.name,
                            onClearSelectedSkill = viewModel::clearSelectedChatSkill,
                            onOpenWorkspaceScope = if (boundSessionId.isNotBlank()) ({ showWorkspaceScope = true }) else null,
                            onOpenConversationBackground = if (backgroundEditor != null && boundSessionId.isNotBlank()) {
                                { showBackground = true }
                            } else {
                                null
                            },
                            onPreviewPendingImage = { index ->
                                val images = composer.pendingImages.map { "data:image/jpeg;base64,$it" }
                                if (images.isNotEmpty()) viewerMedia = images to index
                            },
                            onSend = viewModel::send,
                            onStopReply = viewModel::stopReply,
                            onPickImages = { pickVisualMedia(false, false) },
                            onPickGalleryImages = { uris ->
                                viewModel.composerRecipient()?.let { recipient ->
                                    viewModel.addPendingImages(recipient, uris, context)
                                }
                            },
                            onCapturePhoto = capturePhoto,
                            onRemoveImage = viewModel::removePendingImage,
                            onStartRecording = startRecording@{
                                if (systemSpeechInFlight) return@startRecording false
                                if (viewModel.shouldUseApiRecording()) {
                                    val hasMic = androidx.core.content.ContextCompat.checkSelfPermission(
                                        context,
                                        android.Manifest.permission.RECORD_AUDIO,
                                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                    if (hasMic) {
                                        val recipient = viewModel.composerRecipient() ?: return@startRecording false
                                        audioCapture.start(
                                            asrConfig,
                                            isCurrent = { viewModel.composerRecipient() == recipient },
                                            submit = { viewModel.sendComposerSpeech(recipient, it) },
                                        )
                                    } else {
                                        micPermissionLauncher.launchSafely(
                                            android.Manifest.permission.RECORD_AUDIO,
                                            context,
                                        )
                                        MuseToast.show(localizedResources.getString(R.string.chat_err_mic_permission))
                                        false
                                    }
                                } else if (SpeechInput.isAvailable(context)) {
                                    systemSpeechTarget = viewModel.composerRecipient() ?: return@startRecording false
                                    systemRecording = true
                                    true
                                } else {
                                    MuseToast.show(voiceUnavailableText)
                                    false
                                }
                            },
                            onStopRecording = {
                                if (!systemRecording) {
                                    audioCapture.commit()
                                } else {
                                    systemRecording = false
                                    val target = systemSpeechTarget
                                    if (!systemSpeechInFlight && target != null && target == viewModel.composerRecipient()) {
                                        systemSpeechInFlight = voiceLauncher.launchSafely(
                                            SpeechInput.createIntent(voiceRecordingPrompt),
                                            context,
                                            voiceUnavailableText,
                                        )
                                        if (!systemSpeechInFlight) systemSpeechTarget = null
                                    } else {
                                        systemSpeechTarget = null
                                    }
                                }
                            },
                            onCancelRecording = {
                                if (!systemRecording) {
                                    audioCapture.cancel()
                                } else {
                                    systemRecording = false
                                    systemSpeechTarget = null
                                }
                            },
                            onOpenWorkbench = { workbenchTab = AgentWorkbenchTab.FOLLOW_UP },
                            onStartTeach = {
                                viewModel.startTeachRecording()
                                workbenchTab = AgentWorkbenchTab.ROUTINES
                            },
                            onOpenModel = onOpenModel,
                            onOpenProviderSettings = onOpenProviderSettings,
                            onOpenRuntimeInstall = onOpenRuntimeInstall,
                        )
                    }
                }
            }
        }
        SpacesEdgeDock(
            cards = spaces,
            refreshingIds = refreshingSpaceIds,
            onRefresh = viewModel::refreshSpaceNow,
            onCardAction = viewModel::handleSpaceCardAction,
            onOpenSpacesTab = { workbenchTab = AgentWorkbenchTab.SPACES },
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }

    viewerMedia?.let { (images, initialIndex) ->
        io.zer0.muse.ui.common.media.FullScreenMediaViewer(
            images = images,
            initialIndex = initialIndex,
            onDismiss = { viewerMedia = null },
        )
    }

    if (profileOpen && showPersona) UserPersonaEditor(assistantId, onDismiss = { showPersona = false })

    if (showKnowledgePicker) {
        io.zer0.muse.ui.knowledge.KnowledgeDocumentPicker(
            assistant = activeAssistant,
            knowledgeDocs = knowledgeDocs,
            onPick = { document ->
                val label = io.zer0.muse.knowledge.retrieval.KnowledgeDocumentSelection.label(document) + " "
                val current = composer.text
                viewModel.onComposerTextChange(if (current.isBlank()) label else "$current\n$label")
                showKnowledgePicker = false
            },
            onDismiss = { showKnowledgePicker = false },
        )
    }

    // 四域智能体工作台 BottomSheet
    LaunchedEffect(workbenchTab) {
        if (workbenchTab == null) profilePanel = null
    }
    workbenchTab?.let { initialTab ->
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
                    ConnectorFixTarget.CHANNEL -> workbenchTab = AgentWorkbenchTab.SQUAD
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
    if (showWorkspaceScope && boundSessionId.isNotBlank()) {
        io.zer0.muse.ui.workspace.SessionWorkspaceScopeDialog(boundSessionId, onDismiss = { showWorkspaceScope = false })
    }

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

    computeNodes.firstOrNull { it.nodeId == acpNodeId }?.let { node ->
        if (acpBotId.isNotBlank() && acpOriginSession.isNotBlank()) {
            AcpConsoleSheet(node, acpBotId, acpOriginSession, onDismiss = { acpNodeId = null })
        }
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
                        if (excerpt.isNotBlank()) Text(
                            text = excerpt,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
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

    taskDetails?.let { AgentTaskDetailsDialog(it, viewModel) }

    candidatePreview?.let { preview ->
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
        val stateLine = if (preview.workspaceOutput) stringResource(R.string.agent_history_file_current) else stringResource(
            R.string.agent_screen_candidate_review_state,
            preview.taskRevision,
            candidateStateLabel(preview.verificationState),
        )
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

@Composable
internal fun AgentWelcomeCanvas(
    assistantName: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = stringResource(R.string.assistant_intro, assistantName),
        modifier = modifier.fillMaxWidth().padding(horizontal = MusePaddings.screen),
        style = MaterialTheme.typography.titleMedium,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

@Composable
internal fun AgentSuggestionStrip(
    suggestions: List<AgentSuggestion>,
    onSendSuggestion: (String) -> Unit,
    onDismissSuggestion: (String) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val expansionState = stringResource(if (expanded) R.string.bot_details_expanded else R.string.bot_details_collapsed)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MusePaddings.inputIslandHorizontal, vertical = MusePaddings.tightGap),
        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Surface(
            shape = MuseShapes.pill,
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier
                .clip(MuseShapes.pill)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = expansionState },
        ) {
            Row(
                modifier = Modifier.padding(
                    horizontal = MusePaddings.contentGap,
                    vertical = MusePaddings.contentGap,
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Icon(
                    imageVector = MuseIcons.sparkle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                )
                Text(
                    text = stringResource(R.string.agent_suggestion_strip_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = suggestions.size.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Icon(
                    imageVector = if (expanded) MuseIcons.chevronDown else MuseIcons.chevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                )
            }
        }
        AnimatedVisibility(visible = expanded, enter = fadeIn(), exit = fadeOut()) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
                contentPadding = PaddingValues(horizontal = MusePaddings.tightGap),
            ) {
                items(suggestions, key = { it.id }) { suggestion ->
                    val prompt = suggestionPrompt(suggestion)
                    AgentSuggestionPill(
                        title = suggestionTitle(suggestion),
                        onClick = { onSendSuggestion(prompt) },
                        onDismiss = { onDismissSuggestion(suggestion.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AgentSuggestionPill(title: String, onClick: () -> Unit, onDismiss: () -> Unit) {
    val dismissCd = stringResource(R.string.agent_suggestion_dismiss_cd)
    Surface(
        shape = MuseShapes.pill,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.clip(MuseShapes.pill).clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(
                start = MusePaddings.contentGap,
                end = MusePaddings.contentGap,
                top = MusePaddings.contentGap,
                bottom = MusePaddings.contentGap,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Icon(
                imageVector = MuseIcons.sparkle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(MuseIconSizes.iconTiny),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = MusePaddings.maxInlineWidth),
            )
            Box(
                modifier = Modifier
                    .size(MuseIconSizes.touchTarget)
                    .clickable(onClick = onDismiss)
                    .semantics { contentDescription = dismissCd },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MuseIcons.x,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconTiny),
                )
            }
        }
    }
}

@Composable
private fun suggestionTitle(suggestion: AgentSuggestion): String =
    suggestion.titleText ?: suggestion.titleCount?.let { stringResource(suggestion.titleRes, it) }
        ?: stringResource(suggestion.titleRes)

@Composable
private fun suggestionPrompt(suggestion: AgentSuggestion): String =
    suggestion.promptText ?: suggestion.promptCount?.let { stringResource(suggestion.promptRes, it) }
        ?: stringResource(suggestion.promptRes)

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
    AgentBotError.ATTACHMENT_LIMIT ->
        stringResource(R.string.agent_screen_attachment_limit, AgentBotUiState.MAX_PENDING_IMAGES)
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

private fun openAccessibilitySettings(context: Context) {
    runCatching {
        context.startActivity(
            Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }.onFailure { error ->
        Logger.w("AgentBotScreen", "无法打开无障碍设置: ${error.message}", error)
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

private fun Modifier.agentTranscriptFade(heightPx: Int): Modifier {
    if (heightPx <= 0) return this
    return graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val maxFade = (io.zer0.muse.ui.theme.MuseBotHeaderSizes.centerAvatar + MuseSpacing.lg).toPx()
            val fadeHeight = minOf(heightPx.toFloat(), maxFade)
            val fade = Brush.verticalGradient(
                0f to Color.Transparent,
                0.45f to Color.Black.copy(alpha = 0.25f),
                1f to Color.Black,
                endY = fadeHeight,
            )
            onDrawWithContent {
                drawContent()
                drawRect(brush = fade, size = androidx.compose.ui.geometry.Size(size.width, fadeHeight), blendMode = BlendMode.DstIn)
            }
        }
}
