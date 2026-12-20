@file:Suppress("LongMethod", "LongParameterList")

package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.computenode.ComputeNodeSnapshot
import io.zer0.muse.computenode.ExecutionTargetSelection
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.agentbot.AgentBotProjection
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotScopeState
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentConnectorHealthSnapshot
import io.zer0.muse.data.agentbot.AgentGoalEntity
import io.zer0.muse.data.agentbot.AgentModelRouter
import io.zer0.muse.data.agentbot.AgentRoutineEngine
import io.zer0.muse.data.agentbot.AgentSquadIdentityStore
import io.zer0.muse.data.agentbot.AgentTeachRecorder
import io.zer0.muse.data.agentbot.AgentWatcherEntity
import io.zer0.muse.data.agentbot.BotRoutineEntity
import io.zer0.muse.data.agentbot.ConnectorHealthStatus
import io.zer0.muse.data.agentbot.LiveMissionProgressBus
import io.zer0.muse.data.agentbot.ReconnectActionKind
import io.zer0.muse.data.agentbot.RoutineEventMatch
import io.zer0.muse.data.agentbot.RoutineTriggerSettings
import io.zer0.muse.data.agentbot.RoutineTriggerType
import io.zer0.muse.data.agentbot.RoutineWorkflowPlan
import io.zer0.muse.data.artifact.ArtifactEntity
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.data.skill.pluginOwned
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MuseSettingsIcon
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.settings.SectionLabel
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.markdown.card.clearCardFocusOutside
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseElevation
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.ui.theme.statusColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject

/**
 * 按需拉起的四域 Agent 工作台：
 * 1. 实况（活跃任务、审批、沙盒终端流、后台虚拟屏观战/接管、分角色模型路由）；
 * 2. 惯例（示范学习录制、定时/事件/手动惯例管理与一键运行）；
 * 3. 队友（专职智能体切换、外部渠道数字身份绑定、多智能体群聊入口）；
 * 4. 产物（待审阅工作区变更、已放行工具收回、历史交付产物归档）。
 */
internal enum class AgentWorkbenchProfilePanel { ENVIRONMENT, MODEL_ROUTING }

@Composable
internal fun AgentWorkbenchSheet(
    initialTab: AgentWorkbenchTab,
    profilePanel: AgentWorkbenchProfilePanel? = null,
    onOpenRuntime: (() -> Unit)? = null,
    onOpenWorkspace: (() -> Unit)? = null,
    showExecutionDetails: Boolean,
    currentBotId: String,
    projection: AgentBotProjection?,
    sandboxLogs: List<LiveMissionProgressBus.SandboxLogLine>,
    activeVirtualDisplays: List<LiveMissionProgressBus.ActiveVirtualDisplay>,
    modelRoutes: AgentModelRouter.Snapshot,
    providers: List<ProviderConfig>,
    routines: List<BotRoutineEntity>,
    teachState: AgentTeachRecorder.State,
    assistants: List<AssistantEntity>,
    channels: List<ChannelConfig>,
    squadIdentities: Map<String, AgentSquadIdentityStore.IdentityBinding>,
    artifacts: List<ArtifactEntity>,
    watchers: List<AgentWatcherEntity>,
    goals: List<AgentGoalEntity>,
    aboutYouProfile: AboutYouProfile,
    connectorHealth: AgentConnectorHealthSnapshot,
    computeNodes: List<RemoteComputeNodeEntity>,
    computeNodeSnapshots: Map<String, ComputeNodeSnapshot>,
    onDeleteMemoryFact: (AboutYouFact) -> Unit,
    onTogglePinMemoryFact: (AboutYouFact) -> Unit,
    onCorrectFactInChat: (String) -> Unit,
    onFixConnector: (String) -> Unit,
    onOpenComputeNodeSetup: () -> Unit,
    onRefreshComputeNode: (String) -> Unit,
    onInstallComputeBrowserPack: (String) -> Unit,
    onRepairComputeNode: (String) -> Unit,
    onDeleteComputeNode: (String) -> Unit,
    onOpenComputeTerminal: (String) -> Unit,
    onOpenComputeFiles: (String) -> Unit,
    onOpenComputeBrowser: (String) -> Unit,
    onOpenComputeAgent: ((String) -> Unit)?,
    onOpenCollaborationRoom: ((String) -> Unit)? = null,
    onOpenA2aDispatch: (() -> Unit)?,
    onDismiss: () -> Unit,
    onOpenTask: (String) -> Unit,
    onSteerTask: suspend (AgentBotUiState.TaskRow, String) -> Boolean,
    onOpenSteeringQueue: (AgentBotUiState.TaskRow) -> Unit,
    onVoiceSteerTask: (String) -> Unit,
    onSaveTaskAsRoutine: (String) -> Unit,
    onContinueTask: (String) -> Unit,
    onRetryTask: (String) -> Unit,
    onCancelTask: (String) -> Unit,
    onOpenPlanTasks: (() -> Unit)? = null,
    approvalFeedback: AgentApprovalFeedback,
    onDismissApprovalReceipt: (AgentApprovalFeedback.Receipt) -> Unit,
    onDecideApproval: (AgentBotUiState.ApprovalRow, Boolean) -> Unit,
    onClearSandboxLogs: () -> Unit,
    onSetModelRoute: (AgentModelRouter.Role, String, String) -> Unit,
    onClearModelRoute: (AgentModelRouter.Role) -> Unit,
    onCreateRoutine: suspend (
        title: String,
        goal: String,
        steps: String,
        triggerType: String,
        triggerExpr: String,
        stepByStep: Boolean,
    ) -> Boolean,
    onRunRoutine: (BotRoutineEntity, String) -> Unit,
    onToggleRoutine: (BotRoutineEntity, Boolean) -> Unit,
    onDeleteRoutine: suspend (BotRoutineEntity) -> Boolean,
    onStartTeach: (String) -> Unit,
    onUpdateTeachTitle: (String) -> Unit,
    onAddTeachStep: (String) -> Boolean,
    onFinishTeach: () -> Unit,
    onCancelTeach: () -> Unit,
    onSwitchAssistant: (String) -> Unit,
    onRefreshChannels: () -> Unit,
    onOpenGroupChats: (() -> Unit)?,
    onOpenCollaboration: ((teamId: String?) -> Unit)? = null,
    onOpenAgentInbox: (() -> Unit)? = null,
    onOpenCandidate: (String) -> Unit,
    onDiscardCandidate: suspend (String) -> Boolean,
    watcherFeedback: AgentWatcherFeedback,
    onWatcherAction: (AgentWatcherEntity, WatcherCardAction) -> Unit,
    onDismissEndedWatcher: (AgentWatcherFeedback.EndedReceipt) -> Unit,
    onToggleGoalMilestone: (goalId: String, milestoneId: String, done: Boolean) -> Unit,
    onRefineGoalInChat: (goalId: String, title: String) -> Unit,
    reconnectFeedback: AgentReconnectFeedback,
    reconnectFixActions: Map<ReconnectActionKind, () -> Unit>,
    onRetryReconnect: (AgentBotUiState.MessageCardUi) -> Unit,
    onDismissReconnect: (AgentBotUiState.MessageCardUi) -> Unit,
    onDismissReconnectReceipt: (AgentReconnectFeedback.Receipt) -> Unit,
    onOpenArtifactCenter: (() -> Unit)? = null,
    onOpenLiveDisplay: (LiveMissionProgressBus.ActiveVirtualDisplay) -> Unit,
    viewModel: AgentBotViewModel = koinViewModel(),
) {
    if (profilePanel == AgentWorkbenchProfilePanel.MODEL_ROUTING) {
        MuseBottomSheet(onDismissRequest = onDismiss) {
            WorkbenchModelRoutingSection(modelRoutes, providers, onSetModelRoute, onClearModelRoute)
        }
        return
    }
    if (profilePanel == AgentWorkbenchProfilePanel.ENVIRONMENT) {
        MuseBottomSheet(onDismissRequest = onDismiss) {
            Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap)) {
                val runtimeLabel = stringResource(R.string.agent_profile_local)
                val workspaceLabel = stringResource(R.string.home_drawer_hub_workspace)
                if (onOpenRuntime != null || onOpenWorkspace != null) {
                    CardGroup {
                        if (onOpenRuntime != null) {
                            navigationItem(runtimeLabel, {
                                onDismiss()
                                onOpenRuntime()
                            }) {
                                MuseSettingsIcon(MuseIcons.terminal)
                            }
                        }
                        if (onOpenWorkspace != null) {
                            navigationItem(workspaceLabel, {
                                onDismiss()
                                onOpenWorkspace()
                            }) {
                                MuseSettingsIcon(MuseIcons.code)
                            }
                        }
                    }
                }
                ComputeNodesSection(
                    nodes = computeNodes,
                    snapshots = computeNodeSnapshots,
                    onOpenSetup = onOpenComputeNodeSetup,
                    onRefresh = onRefreshComputeNode,
                    onInstallBrowserPack = onInstallComputeBrowserPack,
                    onRepair = onRepairComputeNode,
                    onDelete = onDeleteComputeNode,
                    onOpenTerminal = onOpenComputeTerminal,
                    onOpenFiles = onOpenComputeFiles,
                    onOpenBrowser = onOpenComputeBrowser,
                    onOpenAgent = onOpenComputeAgent,
                    onOpenCollaborationRoom = onOpenCollaborationRoom,
                )
            }
        }
        return
    }
    val settings: io.zer0.muse.data.SettingsRepository = koinInject()
    val squadIdentityStore: AgentSquadIdentityStore = koinInject()
    val scheduleWorkEnabled by settings.scheduleWorkEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val multiAgentConfig by settings.multiAgentConfigFlow.collectAsStateWithLifecycle(initialValue = MultiAgentConfig())
    var selectedTab by rememberSaveable { mutableStateOf(initialTab) }
    val tabScrollStates = AgentWorkbenchTab.entries.map { rememberScrollState() }
    val tabStates = rememberSaveableStateHolder()
    var deleteRoutineTarget by remember { mutableStateOf<BotRoutineEntity?>(null) }
    val teachControlState by viewModel.teachControlState.collectAsStateWithLifecycle()
    var teachOverlayGranted by remember(viewModel) { mutableStateOf(viewModel.canShowTeachOverlay()) }
    LifecycleResumeEffect(viewModel) {
        teachOverlayGranted = viewModel.canShowTeachOverlay()
        onPauseOrDispose { }
    }
    val routineEngine: AgentRoutineEngine? = koinInject()
    val agentBotRepository: AgentBotRepository? = koinInject()
    val workbenchScope = rememberCoroutineScope()
    // 「做过即学会」：完成任务的旧入口改为先沉淀共享技能+惯例；任一步不可用时退回纯惯例路径。
    val saveTaskAsSkillAndRoutine: (String) -> Unit = { taskId ->
        val engine = routineEngine
        val repository = agentBotRepository
        if (engine == null || repository == null) {
            onSaveTaskAsRoutine(taskId)
        } else {
            workbenchScope.launch {
                val task = repository.getTask(taskId)
                if (task == null) {
                    onSaveTaskAsRoutine(taskId)
                    return@launch
                }
                val bundle = try {
                    engine.saveTaskAsSkillAndRoutine(task)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: java.io.IOException) {
                    Logger.w("AgentWorkbenchSheet", "任务沉淀为技能失败: ${e.message}", e)
                    null
                }
                if (bundle == null) onSaveTaskAsRoutine(taskId)
            }
        }
    }

    LaunchedEffect(selectedTab) {
        if (selectedTab == AgentWorkbenchTab.SQUAD) {
            onRefreshChannels()
        }
    }

    MuseBottomSheet(
        onDismissRequest = onDismiss,
        maxHeightFraction = 0.86f,
        scrollContent = false,
        headerContent = {
            Column(
                modifier = Modifier.fillMaxWidth().clearCardFocusOutside(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                val tabs = listOf(
                    stringResource(R.string.agent_hub_tab_follow_up),
                    stringResource(R.string.agent_hub_tab_spaces),
                    stringResource(R.string.agent_hub_tab_routines),
                    stringResource(R.string.agent_hub_tab_squad),
                    stringResource(R.string.agent_hub_tab_about_you),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.ui106_botdesk_workbench),
                        modifier = Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    MuseTactileButton(
                        icon = MuseIcons.x,
                        contentDescription = stringResource(R.string.common_close),
                        onClick = onDismiss,
                    )
                }
                MusePageTabs(
                    tabs = tabs,
                    selectedIndex = selectedTab.ordinal,
                    onSelect = { idx ->
                        selectedTab = AgentWorkbenchTab.entries.getOrElse(idx) { AgentWorkbenchTab.FOLLOW_UP }
                    },
                    backgroundColor = MaterialTheme.colorScheme.surface,
                )
                MuseDivider(startIndent = MuseElevation.none)
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clearCardFocusOutside()
                .verticalScroll(tabScrollStates[selectedTab.ordinal])
                .padding(bottom = MusePaddings.largeGap),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
        ) {
            tabStates.SaveableStateProvider(selectedTab.name) {
                when (selectedTab) {
                    AgentWorkbenchTab.FOLLOW_UP -> Column(
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
                    ) {
                        val scopeState by viewModel.scopeState.collectAsStateWithLifecycle()
                        if (scopeState is AgentBotScopeState.Error) {
                            Text(
                                stringResource(R.string.agent_screen_load_failed),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            MuseTextAction(stringResource(R.string.agent_screen_retry_load), viewModel::retryScope)
                        }
                        if (projection == null && scopeState is AgentBotScopeState.Loading) {
                            MuseSpinner()
                        }
                        val executionSelection = ExecutionTargetSelection.fromPersisted(
                            squadIdentities[currentBotId]?.taskExecutionTarget.orEmpty(),
                        )
                        ExecutionDeviceCard(
                            selected = executionSelection,
                            nodes = computeNodes,
                            snapshots = computeNodeSnapshots,
                            onSelect = { selection ->
                                squadIdentityStore.setTaskExecutionTarget(
                                    currentBotId,
                                    selection.persistedValue,
                                )
                            },
                        )
                        WorkbenchFollowUpTab(
                            projection = projection,
                            showExecutionDetails = showExecutionDetails,
                            watchers = watchers,
                            githubScheduleEnabled = scheduleWorkEnabled,
                            goals = goals,
                            sandboxLogs = if (showExecutionDetails) sandboxLogs else emptyList(),
                            activeVirtualDisplays = activeVirtualDisplays,
                            onOpenLiveDisplay = onOpenLiveDisplay,
                            onOpenTask = onOpenTask,
                            onSteerTask = onSteerTask,
                            onOpenSteeringQueue = onOpenSteeringQueue,
                            onVoiceSteerTask = onVoiceSteerTask,
                            onSaveTaskAsRoutine = saveTaskAsSkillAndRoutine,
                            onContinueTask = onContinueTask,
                            onRetryTask = onRetryTask,
                            onCancelTask = onCancelTask,
                            approvalFeedback = approvalFeedback,
                            onDismissApprovalReceipt = onDismissApprovalReceipt,
                            onDecideApproval = onDecideApproval,
                            onClearSandboxLogs = onClearSandboxLogs,
                            watcherFeedback = watcherFeedback,
                            onWatcherAction = onWatcherAction,
                            onDismissEndedWatcher = onDismissEndedWatcher,
                            onToggleGoalMilestone = onToggleGoalMilestone,
                            onRefineGoalInChat = onRefineGoalInChat,
                            reconnectFeedback = reconnectFeedback,
                            reconnectFixActions = reconnectFixActions,
                            onRetryReconnect = onRetryReconnect,
                            onDismissReconnect = onDismissReconnect,
                            onDismissReconnectReceipt = onDismissReconnectReceipt,
                            showEmptyTasks = scopeState == AgentBotScopeState.Empty || scopeState is AgentBotScopeState.Content,
                        )
                        val taskContext = LocalContext.current
                        CardGroup {
                            if (onOpenPlanTasks != null) {
                                navigationItem(stringResource(R.string.mu316_planctl_view_tasks), onOpenPlanTasks, icon = MuseIcons.activity)
                            }
                            if (onOpenAgentInbox != null) {
                                navigationItem(stringResource(R.string.settings141_scope_dm), {
                                    onDismiss()
                                    onOpenAgentInbox()
                                }, icon = MuseIcons.messages)
                            }
                            navigationItem(stringResource(R.string.quick_task_title), {
                                onDismiss()
                                io.zer0.muse.quicktask.QuickTaskActivity.open(taskContext)
                            }, icon = MuseIcons.sparkle)
                            navigationItem(stringResource(R.string.quick_task_inbox_title), {
                                onDismiss()
                                io.zer0.muse.quicktask.QuickTaskActivity.openInbox(taskContext)
                            }, icon = MuseIcons.inbox)
                        }
                        if (showExecutionDetails) {
                            WorkbenchModelRoutingSection(
                                modelRoutes = modelRoutes,
                                providers = providers,
                                onSetModelRoute = onSetModelRoute,
                                onClearModelRoute = onClearModelRoute,
                            )
                        }
                        WorkbenchArtifactsTab(
                            projection = projection,
                            artifacts = artifacts,
                            onOpenCandidate = onOpenCandidate,
                            onDiscardCandidate = onDiscardCandidate,
                            onOpenArtifactCenter = onOpenArtifactCenter?.let { open ->
                                {
                                    onDismiss()
                                    open()
                                }
                            },
                        )
                    }
                    AgentWorkbenchTab.SPACES -> {
                        val spaces by viewModel.spacesFlow.collectAsStateWithLifecycle(initialValue = emptyList())
                        val refreshingSpaceIds by viewModel.refreshingSpaceIds.collectAsStateWithLifecycle()
                        val spaceRefreshFailures by viewModel.spaceRefreshFailures.collectAsStateWithLifecycle(initialValue = emptyMap())
                        WorkbenchSpacesTab(
                            cards = spaces,
                            refreshingIds = refreshingSpaceIds,
                            refreshFailures = spaceRefreshFailures,
                            onRefresh = viewModel::refreshSpaceNow,
                            onSetRefreshPolicy = { cardId, minutes, prompt ->
                                viewModel.setSpaceRefreshPolicy(cardId, minutes, prompt)
                            },
                            onUnpin = viewModel::unpinSpace,
                            onRefineInChat = viewModel::refineSpaceInChat,
                            onCreateTemplate = viewModel::createSpaceTemplate,
                            onCardAction = viewModel::handleSpaceCardAction,
                        )
                    }
                    AgentWorkbenchTab.ROUTINES -> WorkbenchRoutinesTab(
                        routines = routines,
                        teachState = teachState,
                        teachControl = teachControlState,
                        teachOverlayGranted = teachOverlayGranted,
                        onCreateRoutine = onCreateRoutine,
                        onRunRoutine = onRunRoutine,
                        onToggleRoutine = onToggleRoutine,
                        onDeleteRoutine = { deleteRoutineTarget = it },
                        viewModel = viewModel,
                        onOpenRoutineRun = { taskId ->
                            onDismiss()
                            onOpenTask(taskId)
                        },
                        onStartTeach = onStartTeach,
                        onUpdateTeachTitle = onUpdateTeachTitle,
                        onAddTeachStep = onAddTeachStep,
                        onFinishTeach = onFinishTeach,
                        onCancelTeach = onCancelTeach,
                        onPauseOrResumeTeach = viewModel::pauseOrResumeTeachRecording,
                        onRequestOverlayPermission = viewModel::requestTeachOverlayPermission,
                        onChatSkillSelected = onDismiss,
                    )
                    AgentWorkbenchTab.SQUAD -> WorkbenchSquadTab(
                        currentBotId = currentBotId,
                        showExecutionDetails = showExecutionDetails,
                        assistants = assistants,
                        teams = multiAgentConfig.teams,
                        onRunTeam = { team, name ->
                            io.zer0.muse.tools.ExplicitDelegationTarget.team(team, multiAgentConfig, name)
                        },
                        teamRunScope = viewModel::teamRunScope,
                        runTeam = { target, goal, source ->
                            viewModel.runTeam(target, goal, source)
                            onDismiss()
                        },
                        teamRunsEnabled = multiAgentConfig.enabled,
                        channels = channels,
                        squadIdentities = squadIdentities,
                        routines = routines,
                        recentTaskCount = projection?.recent?.size ?: 0,
                        connectorHealth = connectorHealth,
                        computeNodes = computeNodes,
                        computeNodeSnapshots = computeNodeSnapshots,
                        onOpenComputeNodeSetup = onOpenComputeNodeSetup,
                        onRefreshComputeNode = onRefreshComputeNode,
                        onInstallComputeBrowserPack = onInstallComputeBrowserPack,
                        onRepairComputeNode = onRepairComputeNode,
                        onDeleteComputeNode = onDeleteComputeNode,
                        onOpenComputeTerminal = onOpenComputeTerminal,
                        onOpenComputeFiles = onOpenComputeFiles,
                        onOpenComputeBrowser = onOpenComputeBrowser,
                        onOpenComputeAgent = onOpenComputeAgent,
                        onOpenCollaborationRoom = onOpenCollaborationRoom,
                        onOpenA2aDispatch = onOpenA2aDispatch,
                        onSwitchAssistant = { id ->
                            onSwitchAssistant(id)
                            onDismiss()
                        },
                        onOpenGroupChats = onOpenGroupChats?.let { open ->
                            {
                                onDismiss()
                                open()
                            }
                        },
                        onFixConnector = onFixConnector,
                        onOpenCollaboration = onOpenCollaboration?.let { open ->
                            { teamId ->
                                onDismiss()
                                open(teamId)
                            }
                        },
                        onOpenAgentInbox = onOpenAgentInbox?.let { open ->
                            {
                                onDismiss()
                                open()
                            }
                        },
                    )
                    AgentWorkbenchTab.ABOUT_YOU -> Column(
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
                    ) {
                        val chatPreferences by viewModel.chatPreferencesFlow.collectAsStateWithLifecycle(
                            initialValue = io.zer0.muse.data.ChatPreferences(),
                        )
                        val composer by viewModel.composer.collectAsStateWithLifecycle()
                        WorkbenchAboutYouTab(
                            profile = aboutYouProfile,
                            assistantId = composer.botId,
                            onOpenMilestoneSource = onDismiss,
                            onDelete = onDeleteMemoryFact,
                            onTogglePin = onTogglePinMemoryFact,
                            onCorrectFact = onCorrectFactInChat,
                            aboutYouEnabled = chatPreferences.aboutYouProfileEnabled,
                            onToggleAboutYou = viewModel::setAboutYouProfileEnabled,
                            onDeleteDomain = viewModel::deleteProfileDomain,
                            onAddPreference = viewModel::beginExplicitPreference,
                        )
                    }
                }
            }
        }
    }

    deleteRoutineTarget?.takeIf { target -> routines.any { it.routineId == target.routineId } }?.let { target ->
        WorkbenchDeleteDialog(
            targetId = target.routineId,
            title = stringResource(R.string.common_delete),
            itemName = target.title,
            delete = { onDeleteRoutine(target) },
            onDismiss = { deleteRoutineTarget = null },
        )
    }
}

@Composable
internal fun WorkbenchDeleteDialog(
    targetId: String,
    title: String,
    itemName: String,
    delete: suspend () -> Boolean,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var deleting by remember(targetId) { mutableStateOf(false) }
    var failed by remember(targetId) { mutableStateOf(false) }
    ConfirmDeleteDialog(
        title = title,
        itemName = itemName,
        confirmText = title,
        deleting = deleting,
        errorMessage = if (failed) stringResource(R.string.resilience_delete_failed) else null,
        onConfirm = {
            if (!deleting) {
                deleting = true
                failed = false
                scope.launch {
                    try {
                        val removed = io.zer0.common.resultOf { delete() }
                            .onError { _, error -> Logger.w("AgentWorkbench", "Delete failed", error) }
                        if (removed.getOrNull() == true) onDismiss() else failed = true
                    } finally {
                        deleting = false
                    }
                }
            }
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun WorkbenchModelRoutingSection(
    modelRoutes: AgentModelRouter.Snapshot,
    providers: List<ProviderConfig>,
    onSetModelRoute: (AgentModelRouter.Role, String, String) -> Unit,
    onClearModelRoute: (AgentModelRouter.Role) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        SectionLabel(text = stringResource(R.string.agent_hub_model_routing_title))
        Text(
            text = stringResource(R.string.settings141_scope_local_routes),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column {
            AgentModelRouteRow(
                role = AgentModelRouter.Role.FOREGROUND,
                label = stringResource(R.string.agent_hub_route_foreground),
                binding = modelRoutes.foreground,
                providers = providers,
                onSelect = { pId, mId -> onSetModelRoute(AgentModelRouter.Role.FOREGROUND, pId, mId) },
                onReset = { onClearModelRoute(AgentModelRouter.Role.FOREGROUND) },
            )
            MuseDivider(startIndent = MuseElevation.none)
            AgentModelRouteRow(
                role = AgentModelRouter.Role.BACKGROUND,
                label = stringResource(R.string.agent_hub_route_background),
                binding = modelRoutes.background,
                providers = providers,
                onSelect = { pId, mId -> onSetModelRoute(AgentModelRouter.Role.BACKGROUND, pId, mId) },
                onReset = { onClearModelRoute(AgentModelRouter.Role.BACKGROUND) },
            )
            MuseDivider(startIndent = MuseElevation.none)
            AgentModelRouteRow(
                role = AgentModelRouter.Role.VISION,
                label = stringResource(R.string.agent_hub_route_vision),
                binding = modelRoutes.vision,
                providers = providers,
                onSelect = { pId, mId -> onSetModelRoute(AgentModelRouter.Role.VISION, pId, mId) },
                onReset = { onClearModelRoute(AgentModelRouter.Role.VISION) },
            )
        }
    }
}

@Composable
private fun WorkbenchSharedSkillsSection(skills: List<SkillEntity>, onToggle: (SkillEntity, Boolean) -> Unit) {
    var trialSkillId by remember { mutableStateOf<String?>(null) }
    skills.firstOrNull { it.id == trialSkillId }?.let { skill ->
        SavedTeachSkillTrialDialog(skill) { trialSkillId = null }
    }
    if (skills.isEmpty()) {
        MuseEmptyState(
            title = stringResource(R.string.skill_no_skill_title),
            subtitle = stringResource(R.string.skill_no_skill_subtitle),
        )
        return
    }
    skills.forEach { skill ->
        Surface(
            shape = MuseShapes.semiLarge,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = skill.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (skill.description.isNotBlank()) {
                        Text(
                            text = skill.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = stringResource(R.string.skill_custom),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (skill.teachProfileJson.isNotBlank()) {
                        MuseTextAction(text = stringResource(R.string.agent_hub_teach_trial_run), onClick = { trialSkillId = skill.id })
                    }
                }
                MuseSwitch(
                    contentDescription = skill.name,
                    checked = skill.enabled,
                    onCheckedChange = { enabled -> onToggle(skill, enabled) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkbenchRoutinesTab(
    routines: List<BotRoutineEntity>,
    teachState: AgentTeachRecorder.State,
    teachControl: TeachOverlayController.UiState,
    teachOverlayGranted: Boolean,
    onCreateRoutine: suspend (
        title: String,
        goal: String,
        steps: String,
        triggerType: String,
        triggerExpr: String,
        stepByStep: Boolean,
    ) -> Boolean,
    onRunRoutine: (BotRoutineEntity, String) -> Unit,
    onToggleRoutine: (BotRoutineEntity, Boolean) -> Unit,
    onDeleteRoutine: (BotRoutineEntity) -> Unit,
    viewModel: AgentBotViewModel,
    onOpenRoutineRun: (String) -> Unit,
    onStartTeach: (String) -> Unit,
    onUpdateTeachTitle: (String) -> Unit,
    onAddTeachStep: (String) -> Boolean,
    onFinishTeach: () -> Unit,
    onCancelTeach: () -> Unit,
    onPauseOrResumeTeach: () -> Unit,
    onRequestOverlayPermission: () -> Unit,
    onChatSkillSelected: () -> Unit,
    skillRepository: SkillRepository = koinInject(),
) {
    val allSkills by skillRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val sharedSkills = remember(allSkills) {
        allSkills.filter { skill -> !skill.pluginOwned && (skill.category == "user" || skill.category == "custom") }
    }
    val routineScope = rememberCoroutineScope()
    var creatingOpen by rememberSaveable { mutableStateOf(false) }
    var draftTitle by rememberSaveable { mutableStateOf("") }
    var draftGoal by rememberSaveable { mutableStateOf("") }
    var draftSteps by rememberSaveable { mutableStateOf("") }
    var draftStepByStep by rememberSaveable { mutableStateOf(false) }
    var draftTrigger by rememberSaveable { mutableStateOf(RoutineTriggerType.MANUAL) }
    var draftExpr by rememberSaveable { mutableStateOf("") }
    var savingRoutine by remember { mutableStateOf(false) }
    var routineCreationFailed by remember { mutableStateOf(false) }
    val teachPermissionContext = LocalContext.current
    var teachStepDraft by rememberSaveable(teachState.startedAt) { mutableStateOf("") }
    var manualStepOpen by rememberSaveable(teachState.startedAt) { mutableStateOf(false) }
    var confirmTeachCancel by remember(teachState.startedAt) { mutableStateOf(false) }
    var routineToEdit by remember { mutableStateOf<BotRoutineEntity?>(null) }
    var routineToInspect by remember { mutableStateOf<BotRoutineEntity?>(null) }
    var routineToRun by remember { mutableStateOf<BotRoutineEntity?>(null) }
    var routinePreviewOnly by remember { mutableStateOf(false) }
    var routineEvent by remember { mutableStateOf<RoutineEventMatch?>(null) }
    val routineEvents by remember(viewModel, routines) { viewModel.observeRoutineEvents(routines) }
        .collectAsStateWithLifecycle(initialValue = emptyMap())
    val chatSkills by viewModel.chatSkills.collectAsStateWithLifecycle(initialValue = emptyList())
    var openChatSkillId by remember { mutableStateOf<String?>(null) }
    chatSkills.firstOrNull { it.id == openChatSkillId }?.let { skill ->
        ChatSkillDetailsDialog(
            skill = skill,
            readSource = viewModel::readChatSkillSource,
            onUse = {
                viewModel.selectChatSkill(skill) {
                    openChatSkillId = null
                    onChatSkillSelected()
                }
            },
            onDelete = { viewModel.deleteChatSkill(skill) },
            onDismiss = { openChatSkillId = null },
        )
    }
    if (chatSkills.isNotEmpty()) {
        SectionLabel(text = stringResource(R.string.agent_chat_skill_section))
        chatSkills.forEach { skill ->
            MuseListItem(
                headlineContent = { Text(skill.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                onClick = { openChatSkillId = skill.id },
                trailingContent = {
                    MuseSwitch(
                        contentDescription = skill.name,
                        checked = skill.enabled,
                        onCheckedChange = { viewModel.setChatSkillEnabled(skill, it) },
                    )
                },
            )
        }
    }

    // 上半段：共享技能库。技能只保存“怎么做”，跨队友共享，不绑定任何 botId。
    SectionLabel(text = stringResource(R.string.skill_management))
    Text(
        text = stringResource(
            R.string.skill_bulk_summary,
            sharedSkills.size,
            sharedSkills.count { skill -> skill.enabled },
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    )
    WorkbenchSharedSkillsSection(
        skills = sharedSkills,
        onToggle = { skill, enabled ->
            routineScope.launch {
                try {
                    if (!skillRepository.setManagedEnabled(skill, enabled)) {
                        Logger.w("AgentWorkbenchSheet", "技能已变化，忽略过期操作")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: java.io.IOException) {
                    Logger.w("AgentWorkbenchSheet", "切换技能开关失败: ${e.message}", e)
                }
            }
        },
    )
    MuseDivider(startIndent = MuseElevation.none)

    // 下半段：定时 / 事件触发器。这里只管理“什么时候做”，执行剧本交给上方技能或任务沉淀。
    SectionLabel(text = stringResource(R.string.schedule_condition_title))
    // 聊天优先引导：由对话中的助手自然语言编排自动化，这里作为已生效自动化的监督与启停台
    Text(
        text = stringResource(R.string.agent_hub_routines_chat_first_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    )
    MuseCapsuleButton(
        text = stringResource(R.string.agent_hub_routines_new),
        onClick = { creatingOpen = true },
        leadingIcon = MuseIcons.plus,
        variant = IosCapsuleButtonVariant.Secondary,
        fillWidth = false,
        size = MuseButtonSize.Compact,
    )

    val teachActive = teachState.recording
    val teachStepCount = teachState.steps.size

    TeachRecordingSurface(recording = teachActive) {
        if (!teachActive) {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Text(
                    text = stringResource(R.string.agent_hub_quick_teach),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.agent_hub_teach_step_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.agent_hub_teach_start),
                        onClick = { onStartTeach("") },
                        leadingIcon = MuseIcons.handFinger,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                    if (!teachOverlayGranted) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.quick_capture_overlay_title),
                            onClick = onRequestOverlayPermission,
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                            size = MuseButtonSize.Compact,
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Text(
                    text = stringResource(teachState.recordingLabel, teachStepCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    TeachRecordingFinishButton(onFinish = onFinishTeach)
                    MuseCapsuleButton(
                        text = stringResource(
                            if (teachState.paused) R.string.speech_resume_cd else R.string.speech_pause_cd,
                        ),
                        onClick = onPauseOrResumeTeach,
                        enabled = !teachState.limitReached,
                        leadingIcon = if (teachState.paused) MuseIcons.play else MuseIcons.pause,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_cancel),
                        onClick = {
                            if (teachStepCount == 0 && teachStepDraft.isBlank()) onCancelTeach()
                            else confirmTeachCancel = true
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                }
                if (teachState.manualOnly && !teachState.limitReached) {
                    Text(stringResource(R.string.automation_guard_manual_hint), style = MaterialTheme.typography.bodySmall)
                    MuseTextAction(
                        text = stringResource(R.string.agent_hub_rom_diag_open_accessibility),
                        onClick = { openAccessibilitySettings(teachPermissionContext) },
                    )
                }
                if (teachControl.active && teachControl.presentation == TeachOverlayController.Presentation.NONE) {
                    Text(stringResource(R.string.automation_guard_in_app), style = MaterialTheme.typography.bodySmall)
                }
                MuseTextField(
                    value = teachState.titleDraft,
                    onValueChange = onUpdateTeachTitle,
                    placeholder = { Text(stringResource(R.string.agent_hub_routines_title_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                teachState.steps.takeLast(5).forEach { step ->
                    Text(
                        text = "${step.index}. ${step.action}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (teachState.canRecord || manualStepOpen) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.agent_hub_teach_add_step),
                        onClick = { manualStepOpen = !manualStepOpen },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                    if (manualStepOpen) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                        ) {
                            MuseTextField(
                                value = teachStepDraft,
                                onValueChange = { teachStepDraft = it },
                                placeholder = { Text(stringResource(R.string.agent_hub_teach_step_hint)) },
                                modifier = Modifier.weight(1f),
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.agent_hub_teach_add_step),
                                onClick = {
                                    if (teachStepDraft.isNotBlank() && onAddTeachStep(teachStepDraft)) {
                                        teachStepDraft = ""
                                    }
                                },
                                enabled = teachState.canRecord && teachStepDraft.isNotBlank(),
                                variant = IosCapsuleButtonVariant.Secondary,
                                fillWidth = false,
                                size = MuseButtonSize.Compact,
                            )
                        }
                    }
                }
            }
        }
    }

    if (teachActive && confirmTeachCancel) {
        TeachDiscardConfirmation(
            onKeep = { confirmTeachCancel = false },
            onDiscard = {
                confirmTeachCancel = false
                onCancelTeach()
            },
        )
    }

    if (creatingOpen) {
        Surface(
            shape = MuseShapes.semiLarge,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = MuseAlpha.disabled),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                MuseTextField(
                    value = draftTitle,
                    onValueChange = { draftTitle = it },
                    enabled = !savingRoutine,
                    placeholder = { Text(stringResource(R.string.agent_hub_routines_title_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                MuseTextField(
                    value = draftGoal,
                    onValueChange = { draftGoal = it },
                    enabled = !savingRoutine,
                    placeholder = { Text(stringResource(R.string.agent_hub_routines_goal_hint)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                RoutineStepModeSwitch(draftStepByStep, !savingRoutine) { draftStepByStep = it }
                RoutineStepsField(
                    value = draftSteps,
                    onChange = { draftSteps = it },
                    enabled = !savingRoutine,
                    stepByStep = draftStepByStep,
                )
                val trigger = RoutineTriggerSettings(draftTrigger, draftExpr)
                RoutineTriggerFields(
                    value = trigger,
                    onChange = {
                        draftTrigger = it.type
                        draftExpr = it.expression
                    },
                    enabled = !savingRoutine,
                )
                if (routineCreationFailed) {
                    Text(
                        text = stringResource(R.string.agent_hub_routine_plan_failed),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_save),
                        onClick = {
                            if (!savingRoutine) {
                                savingRoutine = true
                                routineCreationFailed = false
                                routineScope.launch {
                                    try {
                                        if (onCreateRoutine(draftTitle, draftGoal, draftSteps, draftTrigger, draftExpr, draftStepByStep)) {
                                            draftTitle = ""
                                            draftGoal = ""
                                            draftSteps = ""
                                            draftStepByStep = false
                                            draftTrigger = RoutineTriggerType.MANUAL
                                            draftExpr = ""
                                            creatingOpen = false
                                        } else {
                                            routineCreationFailed = true
                                        }
                                    } finally {
                                        savingRoutine = false
                                    }
                                }
                            }
                        },
                        enabled = !savingRoutine && draftTitle.isNotBlank() && draftGoal.isNotBlank() && trigger.isValid &&
                            (!draftStepByStep || RoutineWorkflowPlan.isValid(RoutineWorkflowPlan.stepsFrom(draftSteps))),
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.common_cancel),
                        onClick = {
                            creatingOpen = false
                            routineCreationFailed = false
                        },
                        enabled = !savingRoutine,
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        size = MuseButtonSize.Compact,
                    )
                }
            }
        }
    }

    routines.forEach { routine ->
        val linkedSkillName = (chatSkills + sharedSkills).firstOrNull { skill -> skill.id == routine.skillId }?.name.orEmpty()
        Surface(
            shape = MuseShapes.semiLarge,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = routine.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val triggerLabel = stringResource(routineTriggerLabel(routine.triggerType))
                        Text(
                            text = if (routine.triggerExpr.isNotBlank()) {
                                "$triggerLabel · ${routine.triggerExpr}"
                            } else {
                                triggerLabel
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (linkedSkillName.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.agent_hub_routine_bound_skill, linkedSkillName),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    MuseSwitch(
                        contentDescription = routine.title,
                        checked = routine.enabled,
                        onCheckedChange = { onToggleRoutine(routine, it) },
                    )
                }
                if (routine.stepsSummary.isNotBlank()) {
                    Text(
                        text = routine.stepsSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val event = routineEvents[routine.routineId]
                if (event != null) {
                    RoutineEventReadout(event)
                    MuseTextAction(
                        text = stringResource(R.string.native_task_card_review),
                        onClick = {
                            routinePreviewOnly = false
                            routineEvent = event
                            routineToRun = routine
                        },
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.agent_hub_routines_run_now),
                        onClick = {
                            routinePreviewOnly = false
                            routineEvent = null
                            routineToRun = routine
                        },
                        enabled = routine.enabled,
                        leadingIcon = MuseIcons.play,
                        variant = IosCapsuleButtonVariant.Secondary,
                        fillWidth = false,
                        modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.routine_trigger_dry_run),
                        onClick = {
                            routinePreviewOnly = true
                            routineEvent = null
                            routineToRun = routine
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                    )
                    MuseTactileButton(
                        icon = MuseIcons.edit,
                        contentDescription = stringResource(R.string.common_edit),
                        onClick = { routineToEdit = routine },
                    )
                    MuseTactileButton(
                        icon = MuseIcons.clock,
                        contentDescription = stringResource(R.string.agent_hub_routine_runs),
                        onClick = { routineToInspect = routine },
                    )
                    MuseTactileButton(
                        icon = MuseIcons.trash,
                        contentDescription = stringResource(R.string.common_delete),
                        onClick = { onDeleteRoutine(routine) },
                    )
                }
            }
        }
    }

    routineToEdit?.takeIf { target -> routines.any { it.routineId == target.routineId } }?.let { routine ->
        RoutinePlanEditorDialog(
            routine = routine,
            onDismiss = { routineToEdit = null },
            onSave = { edit -> viewModel.updateRoutinePlan(routine, edit) },
        )
    }
    routineToInspect?.takeIf { target -> routines.any { it.routineId == target.routineId } }?.let { routine ->
        RoutineRunHistoryDialog(
            routine = routine,
            viewModel = viewModel,
            onDismiss = { routineToInspect = null },
            onOpen = { taskId ->
                routineToInspect = null
                onOpenRoutineRun(taskId)
            },
        )
    }
    routineToRun?.takeIf { target -> routines.any { it.routineId == target.routineId } }?.let { routine ->
        RoutineWorkflowStartDialog(
            routine = routine,
            previewOnly = routinePreviewOnly,
            event = routineEvent,
            onDismiss = { routineToRun = null },
            onRun = { input ->
                routineToRun = null
                val event = routineEvent
                if (event == null) onRunRoutine(routine, input) else viewModel.runRoutineFromEvent(routine, input, event)
                routineToInspect = routine
            },
        )
    }

    val context = LocalContext.current
    var wakeDiagnostics by remember {
        mutableStateOf<io.zer0.muse.schedule.WakeDiagnostics?>(null)
    }
    val diagnosticsScope = rememberCoroutineScope()
    LifecycleResumeEffect(context) {
        val refresh = diagnosticsScope.launch {
            wakeDiagnostics = io.zer0.muse.schedule.BackgroundWakeDiagnostics.collectWithSettings(context)
        }
        onPauseOrDispose { refresh.cancel() }
    }
    val deviceLabel = wakeDiagnostics?.device?.takeIf { it.isNotBlank() }
        ?: "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}"
    val batteryExempt = wakeDiagnostics?.batteryOptimizationExempt
    val bgEnabled = wakeDiagnostics?.backgroundWorkEnabled
    Surface(
        shape = MuseShapes.semiLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Icon(
                    imageVector = MuseIcons.shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                )
                Text(
                    text = stringResource(R.string.agent_hub_rom_diag_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = stringResource(R.string.agent_hub_rom_diag_body, deviceLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Surface(
                    shape = MuseShapes.pill,
                    color = when (batteryExempt) {
                        true -> MaterialTheme.colorScheme.primaryContainer
                        false -> MaterialTheme.colorScheme.errorContainer
                        null -> MaterialTheme.colorScheme.surfaceVariant
                    },
                ) {
                    Text(
                        text = stringResource(
                            when (batteryExempt) {
                                true -> R.string.agent_hub_rom_diag_battery_ok
                                false -> R.string.agent_hub_rom_diag_battery_restricted
                                null -> R.string.perf_battery_unknown
                            },
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = when (batteryExempt) {
                            true -> MaterialTheme.colorScheme.onPrimaryContainer
                            false -> MaterialTheme.colorScheme.onErrorContainer
                            null -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(
                            horizontal = MuseSpacing.sm,
                            vertical = MuseSpacing.xxs,
                        ),
                    )
                }
                Surface(
                    shape = MuseShapes.pill,
                    color = when (bgEnabled) {
                        true -> MaterialTheme.colorScheme.secondaryContainer
                        false -> MaterialTheme.colorScheme.errorContainer
                        null -> MaterialTheme.colorScheme.surfaceVariant
                    },
                ) {
                    Text(
                        text = stringResource(
                            when (bgEnabled) {
                                true -> R.string.agent_hub_rom_diag_bg_enabled
                                false -> R.string.agent_hub_rom_diag_bg_disabled
                                null -> R.string.perf_background_unknown
                            },
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = when (bgEnabled) {
                            true -> MaterialTheme.colorScheme.onSecondaryContainer
                            false -> MaterialTheme.colorScheme.onErrorContainer
                            null -> MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.padding(
                            horizontal = MuseSpacing.sm,
                            vertical = MuseSpacing.xxs,
                        ),
                    )
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                MuseCapsuleButton(
                    text = stringResource(R.string.agent_hub_rom_diag_open_battery),
                    onClick = {
                        runCatching {
                            val batteryIntent = android.content.Intent(
                                android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(batteryIntent)
                        }.onFailure {
                            runCatching {
                                val fallback = android.content.Intent(
                                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    android.net.Uri.fromParts("package", context.packageName, null),
                                ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(fallback)
                            }.onFailure { err ->
                                Logger.w("AgentWorkbenchSheet", "打开电池设置失败: ${err.message}", err)
                            }
                        }
                    },
                    leadingIcon = MuseIcons.battery,
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.agent_hub_rom_diag_open_accessibility),
                    onClick = {
                        runCatching {
                            val intent = android.content.Intent(
                                android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS,
                            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startActivity(intent)
                        }.onFailure { err ->
                            Logger.w("AgentWorkbenchSheet", "打开无障碍设置失败: ${err.message}", err)
                        }
                    },
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                    size = MuseButtonSize.Compact,
                )
            }
        }
    }
}

internal data class SquadTeamConfigRow(
    val id: String,
    val name: String,
    val memberCount: Int,
    val nodeCount: Int,
)

/** 工作台团队摘要的纯映射，便于在没有 Compose 环境时核对配置来源。 */
internal fun squadTeamConfigRows(teams: List<AgentTeam>): List<SquadTeamConfigRow> = teams.map { team ->
    SquadTeamConfigRow(
        id = team.id,
        name = team.name,
        memberCount = team.memberIds.size,
        nodeCount = team.workflow?.nodes?.size ?: 0,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkbenchSquadTab(
    currentBotId: String,
    showExecutionDetails: Boolean,
    assistants: List<AssistantEntity>,
    teams: List<AgentTeam>,
    onRunTeam: (AgentTeam, String) -> io.zer0.muse.tools.ExplicitDelegationTarget,
    teamRunScope: () -> Long,
    runTeam: (io.zer0.muse.tools.ExplicitDelegationTarget, String, Long) -> Unit,
    teamRunsEnabled: Boolean,
    channels: List<ChannelConfig>,
    squadIdentities: Map<String, AgentSquadIdentityStore.IdentityBinding>,
    routines: List<BotRoutineEntity>,
    recentTaskCount: Int,
    connectorHealth: AgentConnectorHealthSnapshot,
    computeNodes: List<RemoteComputeNodeEntity>,
    computeNodeSnapshots: Map<String, ComputeNodeSnapshot>,
    onOpenComputeNodeSetup: () -> Unit,
    onRefreshComputeNode: (String) -> Unit,
    onInstallComputeBrowserPack: (String) -> Unit,
    onRepairComputeNode: (String) -> Unit,
    onDeleteComputeNode: (String) -> Unit,
    onOpenComputeTerminal: (String) -> Unit,
    onOpenComputeFiles: (String) -> Unit,
    onOpenComputeBrowser: (String) -> Unit,
    onOpenComputeAgent: ((String) -> Unit)?,
    onOpenCollaborationRoom: ((String) -> Unit)? = null,
    onOpenA2aDispatch: (() -> Unit)?,
    onSwitchAssistant: (String) -> Unit,
    onOpenGroupChats: (() -> Unit)?,
    onOpenCollaboration: ((teamId: String?) -> Unit)?,
    onOpenAgentInbox: (() -> Unit)?,
    onFixConnector: (String) -> Unit,
    skillRepository: SkillRepository = koinInject(),
) {
    var selectedTeam by remember(currentBotId) {
        mutableStateOf<Pair<io.zer0.muse.tools.ExplicitDelegationTarget, Long>?>(null)
    }
    selectedTeam?.let { (target, source) ->
        io.zer0.muse.ui.taskcard.DelegationGoalDialog(
            targetName = target.label,
            onSubmit = { goal ->
                selectedTeam = null
                runTeam(target, goal, source)
            },
            onDismiss = { selectedTeam = null },
        )
    }
    val allSkills by skillRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val sharedSkillCount = remember(allSkills) {
        allSkills.count { it.category == "user" || it.category == "custom" }
    }
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        if (onOpenCollaboration != null || onOpenAgentInbox != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                onOpenCollaboration?.let { open ->
                    MuseCapsuleButton(
                        text = stringResource(R.string.settings_agent_collab_team),
                        onClick = { open(null) },
                        modifier = Modifier.weight(1f),
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                }
                onOpenAgentInbox?.let { open ->
                    MuseCapsuleButton(
                        text = stringResource(R.string.settings141_scope_dm),
                        onClick = open,
                        modifier = Modifier.weight(1f),
                        variant = IosCapsuleButtonVariant.Secondary,
                    )
                }
            }
        }
        if (teams.isNotEmpty()) {
            SectionLabel(text = stringResource(R.string.settings_agent_collab_team))
            val assistantsById = assistants.associateBy(AssistantEntity::id)
            teams.zip(squadTeamConfigRows(teams)).forEach { (team, row) ->
                val teamName = row.name.ifBlank { stringResource(R.string.settings_multi_agent_unnamed_team) }
                val memberNames = team.memberIds.mapNotNull { assistantsById[it]?.name?.takeIf(String::isNotBlank) }
                Surface(
                    shape = MuseShapes.medium,
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    ) {
                        Text(text = teamName, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = stringResource(
                                R.string.agent_hub_squad_team_summary,
                                row.memberCount,
                                row.nodeCount,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (memberNames.isNotEmpty()) {
                            Text(
                                text = memberNames.joinToString(", "),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        androidx.compose.foundation.layout.FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                        ) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.delegation_run_team),
                                onClick = { selectedTeam = onRunTeam(team, teamName) to teamRunScope() },
                                enabled = teamRunsEnabled && (row.memberCount > 0 || row.nodeCount > 0),
                                fillWidth = false,
                            )
                            if (onOpenCollaboration != null) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.common_edit),
                                    onClick = { onOpenCollaboration(team.id) },
                                    variant = IosCapsuleButtonVariant.Secondary,
                                    fillWidth = false,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (showExecutionDetails) {
            ComputeNodesSection(
                nodes = computeNodes,
                snapshots = computeNodeSnapshots,
                onOpenSetup = onOpenComputeNodeSetup,
                onRefresh = onRefreshComputeNode,
                onInstallBrowserPack = onInstallComputeBrowserPack,
                onRepair = onRepairComputeNode,
                onDelete = onDeleteComputeNode,
                onOpenTerminal = onOpenComputeTerminal,
                onOpenFiles = onOpenComputeFiles,
                onOpenBrowser = onOpenComputeBrowser,
                onOpenAgent = onOpenComputeAgent,
                onOpenCollaborationRoom = onOpenCollaborationRoom,
            )
            if (onOpenA2aDispatch != null) {
                MuseCapsuleButton(
                    text = stringResource(R.string.a2a_outbound_title),
                    onClick = onOpenA2aDispatch,
                    fillWidth = false,
                    variant = IosCapsuleButtonVariant.Secondary,
                )
            }
            ConnectorHealthCard(snapshot = connectorHealth, onFix = onFixConnector)
        }
        assistants.forEach { assistant ->
            val active = assistant.id == currentBotId
            val boundChannels = channels.filter { it.assistantId == assistant.id }
            Surface(
                shape = MuseShapes.semiLarge,
                color = if (active) {
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = MuseAlpha.disabled)
                } else {
                    MaterialTheme.colorScheme.surface
                },
                border = BorderStroke(
                    width = MuseBorderWidth.hairline,
                    color = if (active) {
                        MaterialTheme.colorScheme.primary.copy(alpha = MuseAlpha.mutedSurface)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MusePaddings.cardInner),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    AssistantAvatar(
                        assistant = assistant,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = assistant.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val identity = squadIdentities[assistant.id]
                        val tagsLabel = identity?.specialtyTags.orEmpty()
                            .joinToString(" · ")
                            .takeIf { it.isNotBlank() }
                        val specialtyText = tagsLabel ?: identity?.specialty.orEmpty()
                        if (specialtyText.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.agent_hub_squad_specialty, specialtyText),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (showExecutionDetails) {
                            val nodeId = identity?.defaultComputeNodeId.orEmpty()
                            val computeLabel = if (nodeId.isBlank()) {
                                stringResource(R.string.agent_hub_squad_local_compute)
                            } else {
                                computeNodes.firstOrNull { it.nodeId == nodeId }?.name
                                    ?.takeIf { it.isNotBlank() } ?: nodeId
                            }
                            Text(
                                text = stringResource(R.string.agent_hub_squad_compute_target, computeLabel),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val dedicatedRoutineCount = routines.count { routine ->
                            routine.botId == assistant.id && routine.skillId.isNotBlank()
                        }
                        Text(
                            text = stringResource(
                                R.string.agent_hub_squad_skill_counts,
                                sharedSkillCount,
                                dedicatedRoutineCount,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (active) {
                            Text(
                                text = stringResource(R.string.agent_hub_squad_recent_completed, recentTaskCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (boundChannels.isNotEmpty()) {
                            Text(
                                text = boundChannels.size.toString() + " · " +
                                    stringResource(R.string.agent_hub_squad_channels),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    if (active) {
                        Text(
                            text = stringResource(R.string.agent_hub_squad_active),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        MuseCapsuleButton(
                            text = stringResource(R.string.agent_hub_squad_switch),
                            onClick = { onSwitchAssistant(assistant.id) },
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                            size = MuseButtonSize.Compact,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComputeNodesSection(
    nodes: List<RemoteComputeNodeEntity>,
    snapshots: Map<String, ComputeNodeSnapshot>,
    onOpenSetup: () -> Unit,
    onRefresh: (String) -> Unit,
    onInstallBrowserPack: (String) -> Unit,
    onRepair: (String) -> Unit,
    onDelete: (String) -> Unit,
    onOpenTerminal: (String) -> Unit,
    onOpenFiles: (String) -> Unit,
    onOpenBrowser: (String) -> Unit,
    onOpenAgent: ((String) -> Unit)?,
    onOpenCollaborationRoom: ((String) -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            SectionLabel(
                text = stringResource(R.string.compute_node_section_title),
                modifier = Modifier.weight(1f),
            )
            MuseCapsuleButton(
                text = stringResource(R.string.compute_node_add),
                onClick = onOpenSetup,
                variant = IosCapsuleButtonVariant.Secondary,
                fillWidth = false,
                size = MuseButtonSize.Compact,
                leadingIcon = MuseIcons.plus,
            )
        }
        if (nodes.isEmpty()) {
            Text(
                text = stringResource(R.string.compute_node_section_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            nodes.forEach { node ->
                ComputeNodeCard(
                    node = node,
                    snapshot = snapshots[node.nodeId],
                    onRefresh = { onRefresh(node.nodeId) },
                    onRepair = { onRepair(node.nodeId) },
                    onInstallBrowserPack = { onInstallBrowserPack(node.nodeId) },
                    onOpenTerminal = { onOpenTerminal(node.nodeId) },
                    onOpenFiles = { onOpenFiles(node.nodeId) },
                    onOpenBrowser = { onOpenBrowser(node.nodeId) },
                    onOpenAgent = onOpenAgent?.let { open -> { open(node.nodeId) } },
                    onDelete = { onDelete(node.nodeId) },
                    onOpenCollaborationRoom = onOpenCollaborationRoom?.let { open -> { open(node.nodeId) } },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConnectorHealthCard(snapshot: AgentConnectorHealthSnapshot, onFix: (String) -> Unit) {
    if (snapshot.items.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        SectionLabel(text = stringResource(R.string.agent_connector_health_title))
        Surface(
            shape = MuseShapes.semiLarge,
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = MuseBorderWidth.hairline,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = MuseAlpha.subtleBorder),
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            FlowRow(
                modifier = Modifier.padding(MusePaddings.cardInner),
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                snapshot.items.forEach { item ->
                    val statusColor = when (item.status) {
                        ConnectorHealthStatus.OK -> MaterialTheme.statusColors.success
                        ConnectorHealthStatus.WARN -> MaterialTheme.statusColors.warning
                        ConnectorHealthStatus.ERROR -> MaterialTheme.statusColors.error
                        ConnectorHealthStatus.UNKNOWN -> MaterialTheme.statusColors.neutral
                    }
                    Surface(
                        shape = MuseShapes.pill,
                        color = statusColor.copy(alpha = MuseAlpha.statusTint),
                        border = BorderStroke(
                            width = MuseBorderWidth.hairline,
                            color = statusColor.copy(alpha = MuseAlpha.mutedSurface),
                        ),
                        modifier = Modifier.clickable(
                            enabled = item.fixable && item.status != ConnectorHealthStatus.OK,
                        ) { onFix(item.key) },
                    ) {
                        Row(
                            modifier = Modifier.padding(
                                horizontal = MusePaddings.contentGap,
                                vertical = MusePaddings.tightGap,
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.tinyGap),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(MuseSpacing.sm)
                                    .background(statusColor, androidx.compose.foundation.shape.CircleShape),
                            )
                            Text(
                                text = stringResource(item.titleRes),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(item.detailRes),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkbenchArtifactsTab(
    projection: AgentBotProjection?,
    artifacts: List<ArtifactEntity>,
    onOpenCandidate: (String) -> Unit,
    onDiscardCandidate: suspend (String) -> Boolean,
    onOpenArtifactCenter: (() -> Unit)? = null,
) {
    var viewingArtifact by remember { mutableStateOf<ArtifactEntity?>(null) }
    val candidates = projection?.candidates.orEmpty()
    if (candidates.isEmpty() && artifacts.isEmpty()) {
        MuseEmptyState(
            icon = MuseIcons.fileText,
            title = stringResource(R.string.artifact_center_empty),
            subtitle = stringResource(R.string.artifact_center_empty_hint),
        )
        return
    }

    if (candidates.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
            SectionLabel(text = stringResource(R.string.agent_bot_candidates_title))
            candidates.forEach { candidate ->
                AgentArtifactDeliveryCard(
                    candidate = candidate,
                    onOpen = onOpenCandidate,
                    onDiscard = onDiscardCandidate,
                )
            }
        }
    }

    if (artifacts.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SectionLabel(text = stringResource(R.string.agent_hub_artifacts_history))
                if (onOpenArtifactCenter != null) {
                    Text(
                        text = stringResource(R.string.artifact_view_all),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable(onClick = onOpenArtifactCenter),
                    )
                }
            }
            artifacts.take(25).forEach { artifact ->
                Surface(
                    onClick = { viewingArtifact = artifact },
                    shape = MuseShapes.semiLarge,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = MuseAlpha.disabled),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(MuseIconSizes.topBarSolid)
                                .background(
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = MuseAlpha.subtleBorder),
                                    MuseShapes.small,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = io.zer0.muse.ui.artifact.artifactTypeIcon(artifact.type, artifact.language),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = artifact.title.ifBlank { stringResource(R.string.artifact_untitled) },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = io.zer0.muse.ui.artifact.artifactMetaLabel(artifact.type, artifact.language),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(
                            imageVector = MuseIcons.chevronRight,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconSmallTiny),
                        )
                    }
                }
            }
        }
    }

    io.zer0.muse.ui.artifact.ArtifactOpenHost(
        artifact = viewingArtifact,
        onDismiss = { viewingArtifact = null },
    )
}
