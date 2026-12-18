package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotProjection
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalControlCommand
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotLiveActionConfirmations
import io.zer0.muse.data.agentbot.BotLiveCommand
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveEnvironment
import io.zer0.muse.data.agentbot.BotLiveFeatures
import io.zer0.muse.data.agentbot.BotLivePendingAction
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveState
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.executionSpaceId
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.MuseBottomSheet
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.LocalMuseCompactList
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import org.koin.compose.koinInject

internal enum class BotLiveTargetConflictAction { STATUS, CONTROL }

internal data class BotLiveTargetConflictOption(
    val taskId: String,
    val title: String,
    val reference: String,
)

internal data class BotLiveTargetConflict(
    val id: String,
    val assistantId: String,
    val sessionId: String,
    val spaceId: String,
    val generation: Long,
    val action: BotLiveTargetConflictAction,
    val options: List<BotLiveTargetConflictOption>,
)

internal fun botLiveTargetConflictChoiceAllowed(
    enabled: Boolean,
    selectedTaskId: String?,
    taskIds: List<String>,
    inFlight: Boolean = false,
    alreadySubmitted: Boolean = false,
): Boolean = enabled && !inFlight && !alreadySubmitted && selectedTaskId != null && selectedTaskId in taskIds

internal fun botLiveTargetConflictRestoreAllowed(
    currentOwner: Boolean,
    currentScope: Boolean,
    pendingSubmission: Boolean,
    hasSpecialDraft: Boolean,
    composerBlank: Boolean,
): Boolean = currentOwner && currentScope && !pendingSubmission && !hasSpecialDraft && composerBlank

@Composable
internal fun BotLiveConversationPanel(
    viewModel: AgentBotViewModel,
    assistantId: String,
    boundSessionId: String,
    assistantName: String?,
    projection: AgentBotProjection? = null,
    navigation: BotPlanBarNavigation? = null,
    onOpenTask: (String) -> Unit = viewModel::openTaskDetails,
    onViewPlan: ((BotGoalPlan) -> Unit)? = null,
    planVisible: Boolean = true,
    transcript: List<AgentBotUiState.PublishedMessage> = emptyList(),
) {
    if (boundSessionId.isBlank() || !viewModel.isCurrentStatusScope(assistantId, boundSessionId)) return
    val conversation = viewModel.liveConversation
    val hasPlanHost = LocalUi106BotPlanHost.current != null
    val observed by conversation.tasks.collectAsStateWithLifecycle()
    val choices by conversation.clarification.collectAsStateWithLifecycle()
    val choiceSource by conversation.clarificationMessageId.collectAsStateWithLifecycle()
    val selected by conversation.selected.collectAsStateWithLifecycle()
    val targetConflict by viewModel.targetConflict.collectAsStateWithLifecycle()
    val chatRequest by viewModel.planChatRequest.collectAsStateWithLifecycle()
    val features by remember(assistantId) { BotLiveFeatures.observe(assistantId) }.collectAsStateWithLifecycle()
    val generation = ProcessWriteGate.generation
    val inConversation = { row: BotLiveRow -> row.belongsTo(assistantId, boundSessionId, generation) }
    val scopedProjection = projection?.takeIf { it.assistantId == assistantId && it.sessionId == boundSessionId }
    val pendingApprovalIds = scopedProjection?.pendingApprovals.orEmpty().mapTo(hashSetOf()) { it.taskId }
    val rows = observed.filter { row ->
        inConversation(row) && (row.requiresConversationAttention() || row.task.taskId in choices ||
            row.task.taskId in pendingApprovalIds ||
            (planVisible && scopedProjection != null && row.task.taskId !in scopedProjection.hiddenConversationTaskIds))
    }
    val expectedRowIsCurrent = { row: BotLiveRow ->
        inConversation(row) && conversation.tasks.value.any { current ->
            current.state.binding == row.state.binding && current.state.stateVersion == row.state.stateVersion
        }
    }
    val canUseConversation = {
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
            viewModel.isCurrentStatusScope(assistantId, boundSessionId)
    }

    key(assistantId, boundSessionId, generation, scopedProjection?.contextRestartSequence) {
        val goalFlow = remember(viewModel) { viewModel.observeGoalPlans() }
        val observedGoals by goalFlow.collectAsStateWithLifecycle(initialValue = null)
        val projectedTasks = remember(scopedProjection, observedGoals != null, planVisible, hasPlanHost) {
            if (observedGoals == null) emptyList() else scopedProjection?.taskRows.orEmpty().filter {
                it.taskId !in scopedProjection?.hiddenConversationTaskIds.orEmpty() &&
                    (planVisible || hasPlanHost || BotTaskStatus.requiresConversationAttention(it.status) ||
                        it.taskId in pendingApprovalIds)
            }
        }
        val dockGoals = observedGoals.orEmpty().filter { it.task.originSessionId == boundSessionId }
        val goals = remember(dockGoals, projectedTasks) {
            val revisions = projectedTasks.associate { it.taskId to it.revision }
            dockGoals.filter { revisions[it.task.taskId] == it.task.revision }
        }
        val tasksById = remember(projectedTasks) { projectedTasks.associateBy { it.taskId } }
        val planBarTasks = remember(goals, projectedTasks, rows) {
            botPlanBarTasks(goals, projectedTasks, rows.mapTo(hashSetOf()) { it.task.taskId })
        }
        val request = chatRequest?.takeIf { viewModel.isPlanChatRequestCurrent(it) && canUseConversation() }
        val drafts = remember(transcript, goals) {
            val acceptedPlanIds = goals.mapTo(hashSetOf()) { it.plan.id }
            transcript.mapNotNull { it.goalPlanDraft()?.plan }
                .filterNot { it.id in acceptedPlanIds }.distinctBy { it.id }
        }
        LaunchedEffect(features.enabled) {
            if (!features.enabled && canUseConversation()) {
                if (rows.any { it.task.taskId == selected }) conversation.select(null)
                conversation.dismissChoice()
            }
        }
        val quoteFlow = remember(viewModel, choiceSource) {
            viewModel.transcript.map { messages ->
                messages.firstOrNull { it.messageId == choiceSource && it.role == AgentBotUiState.Role.USER }
                    ?.text?.let(ToolDataPrivacy::redactText)?.trim()?.takeIf(String::isNotBlank)
            }
        }
        val quote by key(choiceSource) { quoteFlow.collectAsStateWithLifecycle(initialValue = null) }
        val commands = ux89TaskCommands(rows.map { it.state })
        val pending = ux89TaskPendingDownloads(rows, features.enabled && features.web)
        BotLiveConversationContent(
            rows = rows,
            choiceIds = choices,
            selectedId = selected,
            enabled = features.enabled,
            onChoose = { row ->
                val source = choiceSource
                if (source != null && canUseConversation() && expectedRowIsCurrent(row) && row.ux89CanChoose() &&
                    source == conversation.clarificationMessageId.value &&
                    row.task.taskId in conversation.clarification.value && BotLiveFeatures.enabled(assistantId)
                ) {
                    conversation.choose(row.task.taskId, source)
                }
            },
            onDismissChoice = {},
            onSelect = { row ->
                if (canUseConversation()) {
                    if (row == null) {
                        conversation.select(null)
                    } else if (expectedRowIsCurrent(row) && BotLiveFeatures.enabled(assistantId)) {
                        conversation.select(row.task.taskId)
                    }
                }
            },
            onControl = { row, kind ->
                if (canUseConversation() && expectedRowIsCurrent(row) &&
                    (kind == BotLiveCommandKind.CANCEL || BotLiveFeatures.enabled(assistantId))
                ) {
                    conversation.control(row, kind)
                }
            },
            choiceSource = choiceSource,
            choiceQuote = quote,
            assistantName = assistantName,
            webEnabled = features.web,
            commands = commands,
            pendingDownloads = pending.keys,
            canOpenPending = { row ->
                val action = pending[row.task.taskId]
                canUseConversation() && expectedRowIsCurrent(row) && BotLiveFeatures.enabled(assistantId) &&
                    BotLiveFeatures.web(assistantId) && action != null && action.isCurrentDownload(row)
            },
            planBarTasks = planBarTasks.takeIf { canUseConversation() }.orEmpty(),
            recordedTasks = tasksById,
            navigation = navigation,
            planVisible = planVisible,
            chatRequest = request?.takeIf { observedGoals != null && scopedProjection != null },
            drafts = drafts,
            onDismissChatRequest = viewModel::dismissPlanChatRequest,
            dockGoals = dockGoals,
            dockGoalInContext = { run ->
                run.dockInContext && run.dockContextSequence == scopedProjection?.contextRestartSequence &&
                    run.task.taskId !in scopedProjection?.hiddenConversationTaskIds.orEmpty()
            },
            onSetGoalOpen = { run, open ->
                navigation?.changePlanVisibility(run.dockKey(), open) { result ->
                    viewModel.setConversationGoalPlanOpen(run, open, result)
                } ?: viewModel.setConversationGoalPlanOpen(run, open)
            },
            onOpenDraft = onViewPlan?.let { viewPlan ->
                { plan ->
                    if (canUseConversation() && drafts.any { it == plan }) viewPlan(plan)
                }
            },
            onDismissTaskCard = { taskId, revision ->
                if (canUseConversation() && taskId !in pendingApprovalIds) {
                    viewModel.dismissConversationTask(assistantId, boundSessionId, taskId, revision)
                }
            },
            pendingApprovalIds = pendingApprovalIds,
            onOpenRecordedTask = { taskId -> if (canUseConversation()) onOpenTask(taskId) },
            onViewPlan = onViewPlan?.let { viewPlan ->
                { plan -> if (canUseConversation() && goals.any { it.plan == plan }) viewPlan(plan) }
            },
            onStopRecorded = { row ->
                if (canUseConversation() && tasksById[row.taskId] == row) {
                    viewModel.cancelRecordedTask(row.taskId, expectedRevision = row.revision)
                }
            },
            onSelectGoal = { run ->
                if (canUseConversation() && goals.any { it.task.taskId == run.task.taskId && it.task.revision == run.task.revision }) {
                    conversation.selectGoal(run)
                }
            },
            onGoalControl = { run, kind ->
                if (canUseConversation() && goals.any { it == run } && kind in run.availablePlanBarControls()) {
                    viewModel.controlGoalPlan(run.task.taskId, run.runId, kind, expectedRevision = run.task.revision)
                }
            },
        )
    }
    targetConflict?.takeIf {
        it.assistantId == assistantId && it.sessionId == boundSessionId && it.generation == ProcessWriteGate.generation
    }?.let { conflict ->
        BotLiveTargetConflictDialog(
            conflict = conflict,
            enabled = canUseConversation() && BotLiveFeatures.enabled(assistantId),
            onConfirm = { taskId -> viewModel.chooseTargetConflict(conflict.id, taskId) },
            onDismiss = viewModel::dismissTargetConflict,
        )
    }
}

@Composable
private fun BotLiveTargetConflictDialog(
    conflict: BotLiveTargetConflict,
    enabled: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by rememberSaveable(conflict.id, conflict.options.map { it.taskId }) { mutableStateOf<String?>(null) }
    val validSelection = selected?.takeIf { id -> conflict.options.any { it.taskId == id } }
    val confirm = validSelection?.let { taskId -> { onConfirm(taskId) } }
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.bot_live_target_conflict_title),
        confirmText = stringResource(
            if (conflict.action == BotLiveTargetConflictAction.STATUS) {
                R.string.bot_live_target_conflict_view
            } else {
                R.string.bot_live_target_conflict_confirm
            },
        ),
        onConfirm = confirm,
        confirmEnabled = botLiveTargetConflictChoiceAllowed(
            enabled = enabled,
            selectedTaskId = validSelection,
            taskIds = conflict.options.map(BotLiveTargetConflictOption::taskId),
        ),
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
        confirmModifier = Modifier.testTag("bot_live_target_conflict_confirm"),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Text(
                    stringResource(R.string.bot_live_target_conflict_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                conflict.options.forEach { option ->
                    MuseListItem(
                        onClick = { if (enabled) selected = option.taskId },
                        headlineContent = {
                            Text(option.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        },
                        supportingContent = {
                            Text(stringResource(R.string.bot_live_target_conflict_ref, option.reference))
                        },
                        trailingContent = {
                            if (selected == option.taskId) {
                                Icon(MuseIcons.check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            }
                        },
                    )
                }
            }
        },
    )
}

private fun BotLiveRow.belongsTo(botId: String, sessionId: String, generation: Long): Boolean {
    val binding = state.binding
    return task.nativeLive && binding.botId == botId && binding.originSessionId == sessionId &&
        task.botId == botId && task.originSessionId == sessionId && task.taskId == binding.taskId &&
        task.requestMessageId == binding.requestMessageId && task.revision == binding.revision &&
        task.executionSpaceId() == binding.spaceId && binding.generation == generation && !ProcessWriteGate.restoring
}

@Composable
internal fun BotLiveConversationContent(
    rows: List<BotLiveRow>,
    choiceIds: List<String>,
    selectedId: String?,
    enabled: Boolean,
    onChoose: (BotLiveRow) -> Unit,
    onDismissChoice: () -> Unit,
    onSelect: (BotLiveRow?) -> Unit,
    onControl: (BotLiveRow, BotLiveCommandKind) -> Unit,
    choiceSource: String? = null,
    choiceQuote: String? = null,
    assistantName: String? = null,
    webEnabled: Boolean = true,
    commands: Map<String, BotLiveCommand> = emptyMap(),
    pendingDownloads: Set<String> = emptySet(),
    canOpenPending: (BotLiveRow) -> Boolean = { true },
    planBarTasks: List<BotPlanBarTask> = emptyList(),
    recordedTasks: Map<String, AgentBotUiState.TaskRow> = emptyMap(),
    navigation: BotPlanBarNavigation? = null,
    onOpenRecordedTask: (String) -> Unit = {},
    onStopRecorded: (AgentBotUiState.TaskRow) -> Unit = {},
    onGoalControl: (BotGoalPlanRun, BotGoalControlCommand) -> Unit = { _, _ -> },
    onSelectGoal: (BotGoalPlanRun) -> Unit = {},
    onViewPlan: ((BotGoalPlan) -> Unit)? = null,
    planVisible: Boolean = true,
    onDismissTaskCard: ((String, Int) -> Unit)? = null,
    pendingApprovalIds: Set<String> = emptySet(),
    chatRequest: BotPlanChatRequest? = null,
    drafts: List<BotGoalPlan> = emptyList(),
    onDismissChatRequest: (BotPlanChatRequest) -> Unit = {},
    onOpenDraft: ((BotGoalPlan) -> Unit)? = null,
    dockGoals: List<BotGoalPlanRun> = planBarTasks.filterIsInstance<BotPlanBarTask.Goal>().map { it.run },
    dockGoalInContext: (BotGoalPlanRun) -> Boolean = { true },
    onSetGoalOpen: ((BotGoalPlanRun, Boolean) -> Unit)? = null,
) {
    val dockHost = LocalUi106BotPlanHost.current
    val dockNavigation = navigation?.takeIf { dockHost != null }
    val choices = if (enabled) rows.filter { it.task.taskId in choiceIds && it.ux89CanChoose() } else emptyList()
    val selected = rows.firstOrNull { enabled && it.task.taskId == selectedId && it.acceptsInterjection() }
    val pending = rows.firstOrNull { it.task.taskId in pendingDownloads }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var detailsId by rememberSaveable { mutableStateOf<String?>(null) }
    var detailsUnavailable by rememberSaveable { mutableStateOf(false) }
    var choiceDeferred by rememberSaveable(choiceSource, choiceIds) { mutableStateOf(false) }
    var preferredId by rememberSaveable { mutableStateOf<String?>(null) }
    var inlineExpandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val activePlans = planBarTasks.filter { task ->
        task.active && (dockHost == null || task !is BotPlanBarTask.Goal ||
            dockGoalInContext(task.run) && dockNavigation?.planIsOpen(task.run.dockKey(), !task.run.dockHidden) != false)
    }
    val attentionPlans = planBarTasks.filter {
        BotTaskStatus.requiresConversationAttention(it.status) || it.target.taskId in pendingApprovalIds
    }
    val visiblePlans = if (planVisible) activePlans else attentionPlans
    val nativeAttention = pending ?: rows.firstOrNull {
        it.requiresConversationAttention() || it.task.taskId in pendingApprovalIds
    }
    val nativeFocus = if (planVisible) {
        nativeAttention ?: selected ?: rows.firstOrNull { it.state.phase == BotLivePhase.USER_CONTROL }
    } else nativeAttention
    val preferredNative = rows.firstOrNull { planVisible && !it.state.phase.terminal && it.task.taskId == preferredId }
    val preferredPlan = visiblePlans.firstOrNull { it.target.taskId == selectedId }
        ?: visiblePlans.firstOrNull { it.target.taskId == preferredId }
    val planFocus = if (nativeAttention != null) {
        null
    } else {
        attentionPlans.firstOrNull() ?: if (nativeFocus == null && preferredNative == null) {
            preferredPlan ?: visiblePlans.firstOrNull()
        } else null
    }
    val focus = if (planFocus == null) {
        nativeFocus ?: preferredNative ?: rows.firstOrNull { !it.state.phase.terminal }
            ?: rows.singleOrNull()?.takeIf { it.task.status != BotTaskStatus.UNKNOWN }
    } else null
    val focusedId = planFocus?.target?.taskId ?: focus?.task?.taskId
    val compact = LocalAgentCompactConversation.current || LocalAgentNarrowLandscape.current
    val showStrip = planVisible || nativeAttention != null || attentionPlans.isNotEmpty() || choices.isNotEmpty()
    val inlineAvailable = dockNavigation == null && planVisible && !compact && navigation != null && choices.isEmpty() && focusedId != null &&
        pendingDownloads.isEmpty()
    val expanded = inlineAvailable && inlineExpandedId == focusedId

    fun openTask(row: BotLiveRow) {
        if (row.acceptsInterjection()) onSelect(row)
        detailsId = row.task.taskId
        preferredId = row.task.taskId
        detailsUnavailable = row.task.taskId in pendingDownloads && !canOpenPending(row)
    }

    fun openPlan(task: BotPlanBarTask) {
        if (task is BotPlanBarTask.Goal) onSelectGoal(task.run)
        detailsId = task.target.taskId
        preferredId = task.target.taskId
        detailsUnavailable = false
    }

    val presentedGoals = dockGoals.filter { it.steps.isNotEmpty() }.map { BotPlanBarTask.Goal(it) }
    var selectedPlanKey by rememberSaveable { mutableStateOf<String?>(null) }
    var previewPlanKey by remember { mutableStateOf<String?>(null) }
    var undoPlanKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(undoPlanKey) {
        if (undoPlanKey != null) {
            delay(PLAN_CLOSE_UNDO_MILLIS)
            undoPlanKey = null
        }
    }
    val plans = buildList<Ui106BotPlanItem> {
        if (dockHost != null) {
            for (plan in dockHost.plans) {
                val open = dockNavigation?.planIsOpen(plan.dockKey, plan.open) ?: plan.open
                add(key(plan.cardId) { plan.copy(open = plan.inContext && open).toUi106Plan(dockHost.onChange) })
            }
            presentedGoals.forEach { goal ->
                val itemKey = goal.run.dockKey()
                val currentContext = dockGoalInContext(goal.run)
                key(itemKey) {
                    add(
                        Ui106BotPlanItem(
                            key = itemKey,
                            createdAt = goal.run.task.createdAt,
                            title = goal.titleLabel(),
                            steps = goal.run.steps.map { it.state.planBarStepState() },
                            isOpen = currentContext &&
                                dockNavigation?.planIsOpen(itemKey, !goal.run.dockHidden) != false,
                            canRestore = currentContext,
                            onSetOpen = { open -> if (currentContext) onSetGoalOpen?.invoke(goal.run, open) },
                            stepRows = { ui106BotPlanGoalRows(goal.run) },
                            target = goal.target,
                            onSelect = { preferredId = goal.target.taskId },
                            onDetails = {
                                dockNavigation?.closeInlinePlan()
                                keyboard?.hide()
                                onOpenRecordedTask(goal.run.task.taskId)
                            },
                        ),
                    )
                }
            }
        }
    }.sortedByDescending { it.createdAt }
    val floatingPlan = if (planVisible) {
        plans.firstOrNull { it.isOpen && it.key == selectedPlanKey } ?: plans.firstOrNull { it.isOpen }
    } else null
    val previewPlan = plans.firstOrNull { it.key == previewPlanKey && it.key == dockNavigation?.expandedInlineKey }
    val currentPlan = previewPlan ?: floatingPlan
    val undoPlan = plans.firstOrNull { planVisible && it.key == undoPlanKey && !it.isOpen && it.canRestore }
    val showDock = dockNavigation != null && (currentPlan != null || undoPlan != null || dockNavigation.pickingInlinePlan)
    val needsLegacyStrip = choices.isNotEmpty() || nativeAttention != null ||
        selected != null || attentionPlans.any { it.target != currentPlan?.target }
    val showLegacyStrip = showStrip && (!showDock || needsLegacyStrip)
    val visibleTarget = floatingPlan?.target
    DisposableEffect(dockNavigation) {
        onDispose {
            dockNavigation?.hasInlinePlanDock = false
            dockNavigation?.visiblePlanTarget = null
        }
    }
    SideEffect {
        dockNavigation?.hasInlinePlanDock = showDock
        dockNavigation?.visiblePlanTarget = visibleTarget
        if (dockNavigation != null && dockHost != null) {
            dockNavigation.reconcilePlanVisibility(buildMap {
                dockHost.plans.filter { it.inContext }.forEach { put(it.dockKey, it.open) }
                dockGoals.filter(dockGoalInContext).forEach { put(it.dockKey(), !it.dockHidden) }
            })
        }
    }

    fun openPicker() {
        previewPlanKey = null
        dockHost?.onOpenInline?.invoke()
        dockNavigation?.expandedInlineKey = null
        dockNavigation?.pickingInlinePlan = true
    }

    fun openPlanSteps(item: Ui106BotPlanItem, reopen: Boolean) {
        val canFloat = planVisible && item.canRestore && (item.isOpen || reopen)
        if (canFloat) {
            if (!item.isOpen) item.onSetOpen(true)
            selectedPlanKey = item.key
            item.onSelect?.invoke()
        }
        previewPlanKey = item.key.takeUnless { canFloat }
        undoPlanKey = null
        dockHost?.onOpenInline?.invoke()
        dockNavigation?.pickingInlinePlan = false
        dockNavigation?.expandedInlineKey = item.key
    }

    fun closeDockPlan(item: Ui106BotPlanItem) {
        if (item != previewPlan) {
            item.onSetOpen(false)
            undoPlanKey = item.key
            if (selectedPlanKey == item.key) selectedPlanKey = null
        }
        previewPlanKey = null
        dockNavigation?.closeInlinePlan()
    }

    LaunchedEffect(planVisible) {
        if (!planVisible && dockNavigation?.openPlanList != true) {
            dockNavigation?.closeInlinePlan()
            undoPlanKey = null
        }
    }
    val openPlanList = dockNavigation?.openPlanList == true
    LaunchedEffect(openPlanList, plans.isNotEmpty(), drafts.isNotEmpty()) {
        if (!openPlanList || dockNavigation == null) return@LaunchedEffect
        if (plans.isNotEmpty()) {
            dockNavigation.openPlanList = false
            openPicker()
        } else if (drafts.isNotEmpty()) {
            dockNavigation.openPlanList = false
            detailsId = null
            detailsUnavailable = false
            keyboard?.hide()
            sheetOpen = true
        }
    }

    val request = navigation?.request
    LaunchedEffect(request) {
        if (request == null || navigation == null) return@LaunchedEffect
        navigation.request = null
        val native = rows.firstOrNull { it.planBarTarget() == request }
        val plan = planBarTasks.firstOrNull { it.target == request }
        if (native != null || plan != null) {
            val dockPlan = plans.firstOrNull { it.target == request }
            if (dockPlan != null && dockNavigation != null && request.taskId !in pendingApprovalIds) {
                openPlanSteps(dockPlan, reopen = false)
            } else if (dockNavigation == null && planVisible && !compact && choices.isEmpty() && pendingDownloads.isEmpty()) {
                if (plan is BotPlanBarTask.Goal) onSelectGoal(plan.run)
                preferredId = request.taskId
                inlineExpandedId = request.taskId
            } else {
                dockNavigation?.closeInlinePlan()
                keyboard?.hide()
                sheetOpen = true
                if (native != null) openTask(native) else if (plan != null) openPlan(plan)
            }
        }
    }
    if (chatRequest != null) {
        val closeRequest = { onDismissChatRequest(chatRequest) }
        BotPlanChatChoice(
            request = chatRequest,
            rows = rows,
            plans = if (chatRequest.command == BotPlanChatCommand.VIEW) {
                (presentedGoals + planBarTasks).distinctBy { it.target.taskId }
            } else planBarTasks,
            drafts = drafts.takeIf { onOpenDraft != null }.orEmpty(),
            liveEnabled = enabled,
            onDismiss = closeRequest,
            taskPlans = plans.filter { it.target == null },
            onOpenTaskPlan = { item ->
                closeRequest()
                openPlanSteps(item, reopen = false)
            },
            onOpenRow = {
                closeRequest()
                sheetOpen = true
                openTask(it)
            },
            onOpenPlan = { task ->
                closeRequest()
                val item = plans.firstOrNull { it.target == task.target }
                if (chatRequest.command == BotPlanChatCommand.VIEW && item != null) {
                    openPlanSteps(item, reopen = false)
                } else {
                    sheetOpen = true
                    openPlan(task)
                }
            },
            onOpenDraft = {
                closeRequest()
                onOpenDraft?.invoke(it)
            },
        )
    }
    val openTaskList = navigation?.openTaskList == true
    LaunchedEffect(openTaskList) {
        if (openTaskList && navigation != null) {
            dockNavigation?.closeInlinePlan()
            navigation.openTaskList = false
            keyboard?.hide()
            detailsId = null
            detailsUnavailable = false
            sheetOpen = true
        }
    }
    LaunchedEffect(planVisible) {
        if (!planVisible) inlineExpandedId = null
    }
    val recordedFocus = (planFocus as? BotPlanBarTask.Recorded)?.row ?: focus?.let {
        recordedTasks[it.task.taskId]?.takeIf { task -> task.revision == it.task.revision }
    }
    val action = if (planVisible && choices.isEmpty()) {
        planFocus?.planBarAction() ?: focus?.planBarAction(enabled, recordedFocus)
    } else null
    SideEffect { navigation?.action = action }

    val displayCount = rows.size + visiblePlans.size
    val inspectedRun = (planFocus as? BotPlanBarTask.Goal)?.run
    if (showLegacyStrip && displayCount > 0) {
        BotLiveStatusStrip(
            focus = focus,
            planFocus = planFocus,
            selected = selected.takeIf { planVisible },
            needsChoice = choices.isNotEmpty(),
            choiceDeferred = choiceDeferred,
            count = displayCount,
            enabled = enabled,
            pendingDownload = focus != null && focus.task.taskId in pendingDownloads,
            pendingCount = pendingDownloads.size,
            command = focus?.let { commands[it.task.taskId] },
            confirmedAction = focus?.confirmedPlanBarStepLabel(recordedFocus),
            navigation = navigation,
            expanded = expanded,
            canExpandInline = inlineAvailable,
            inlineContent = if (expanded) {
                {
                    BotPlanBarInline(
                        run = inspectedRun,
                        recorded = recordedFocus,
                        onOpenDetails = {
                            keyboard?.hide()
                            sheetOpen = true
                            if (planFocus != null) openPlan(planFocus) else focus?.let(::openTask)
                        },
                        onViewPlan = if (inspectedRun != null && onViewPlan != null) {
                            { onViewPlan(inspectedRun.plan) }
                        } else null,
                        onCollapse = { inlineExpandedId = null },
                        onSwitchTask = if (displayCount > 1) {
                            {
                                keyboard?.hide()
                                detailsId = null
                                detailsUnavailable = false
                                sheetOpen = true
                            }
                        } else null,
                    )
                }
            } else null,
            onOpen = {
                dockNavigation?.closeInlinePlan()
                if (inlineAvailable) {
                    if (!expanded && planFocus is BotPlanBarTask.Goal) onSelectGoal(planFocus.run)
                    inlineExpandedId = if (expanded) null else focusedId
                } else {
                    keyboard?.hide()
                    sheetOpen = true
                    if (choices.isEmpty()) {
                        if (focus != null && focus.task.taskId in pendingDownloads &&
                            (pendingDownloads.size == 1 || selected != null)
                        ) {
                            openTask(focus)
                        } else if (displayCount == 1) {
                            if (planFocus != null) openPlan(planFocus) else rows.singleOrNull()?.let(::openTask)
                        }
                    }
                }
            },
            onClearSelection = { onSelect(null) },
            onControl = onControl,
        )
    }
    if (showDock && dockNavigation != null && dockHost != null) {
        Ui106BotPlanDock(
            navigation = dockNavigation,
            current = currentPlan,
            plans = plans,
            undo = undoPlan,
            visible = planVisible,
            onToggle = {
                if (currentPlan != null) {
                    if (dockNavigation.expandedInlineKey == currentPlan.key || dockNavigation.pickingInlinePlan) {
                        dockNavigation.closeInlinePlan()
                    } else {
                        dockHost.onOpenInline()
                        undoPlanKey = null
                        dockNavigation.expandedInlineKey = currentPlan.key
                    }
                }
            },
            onClose = ::closeDockPlan,
            onPick = { item -> openPlanSteps(item, reopen = true) },
            onUndo = { item ->
                item.onSetOpen(true)
                selectedPlanKey = item.key
                undoPlanKey = null
            },
            onOpenList = ::openPicker,
            onOpenManagement = if (displayCount > 0 || drafts.isNotEmpty()) {
                {
                    dockNavigation.closeInlinePlan()
                    keyboard?.hide()
                    detailsId = null
                    detailsUnavailable = false
                    sheetOpen = true
                }
            } else null,
            useLegacyToggleTag = !showLegacyStrip || displayCount == 0,
        )
    }
    if (!sheetOpen) return

    val showList = {
        detailsId = null
        detailsUnavailable = false
    }
    val close = {
        sheetOpen = false
        showList()
    }
    fun dismissCard(taskId: String, revision: Int, requiresAttention: Boolean): (() -> Unit)? {
        val dismiss = onDismissTaskCard ?: return null
        if (!planVisible || requiresAttention || taskId in pendingApprovalIds) return null
        return {
            inlineExpandedId = null
            close()
            dismiss(taskId, revision)
        }
    }
    val detail = rows.firstOrNull { it.task.taskId == detailsId }
    val planDetail = planBarTasks.firstOrNull { it.target.taskId == detailsId }
    fun boundPlan(taskId: String, revision: Int): Ui106BotPlanItem? =
        plans.firstOrNull { it.target?.let { target -> target.taskId == taskId && target.revision == revision } == true }

    fun viewBoundPlan(taskId: String, revision: Int): (() -> Unit)? =
        boundPlan(taskId, revision)?.let { item ->
            {
                close()
                openPlanSteps(item, reopen = false)
            }
        }

    fun hideBoundPlan(taskId: String, revision: Int, requiresAttention: Boolean): (() -> Unit)? {
        val item = boundPlan(taskId, revision) ?: return dismissCard(taskId, revision, requiresAttention)
        if (!planVisible || !item.isOpen || !item.canRestore) return null
        return {
            close()
            closeDockPlan(item)
        }
    }
    when {
        detailsUnavailable || (detailsId != null && detail == null && planDetail == null) ->
            MuseBottomSheet(onDismissRequest = close, returnToBottom = true) {
                BotLivePanelHeading(stringResource(R.string.ux89_tasks_unavailable))
                if (displayCount > 0) BotLivePanelAction(R.string.bot_live_panel_tasks, showList)
            }
        choices.isNotEmpty() && detailsId == null -> BotLiveTaskList(
            rows = choices,
            allRows = rows,
            enabled = enabled,
            choosing = true,
            choiceQuote = choiceQuote,
            commands = commands,
            onDismiss = close,
            onDeferChoice = {
                choiceDeferred = true
                onDismissChoice()
                close()
            },
            onOpen = {
                onChoose(it)
                close()
            },
        )
        detail != null -> key(detail.task.taskId, detail.task.revision) {
            BotLiveTaskDetails(
                row = detail,
                enabled = enabled,
                webEnabled = webEnabled,
                assistantName = assistantName,
                identity = ux89TaskIdentity(detail, rows),
                command = commands[detail.task.taskId],
                onDismiss = close,
                onShowList = if (displayCount > 1) showList else null,
                onSelect = {
                    onSelect(detail)
                    close()
                },
                onControl = onControl,
                recordedTask = recordedTasks[detail.task.taskId]?.takeIf { it.revision == detail.task.revision },
                onHidePlan = hideBoundPlan(detail.task.taskId, detail.task.revision, detail.requiresConversationAttention()),
                onViewPlan = viewBoundPlan(detail.task.taskId, detail.task.revision),
                onOpenTask = recordedTasks[detail.task.taskId]?.takeIf { it.revision == detail.task.revision }?.let {
                    {
                        close()
                        onOpenRecordedTask(detail.task.taskId)
                    }
                },
            )
        }
        planDetail != null -> key(planDetail.target.taskId, planDetail.target.revision) {
            BotPlanBarTaskDetail(
                task = planDetail,
                onDismiss = close,
                onHidePlan = hideBoundPlan(
                    planDetail.target.taskId,
                    planDetail.target.revision,
                    BotTaskStatus.requiresConversationAttention(planDetail.status),
                ),
                onShowList = if (displayCount > 1) showList else null,
                onOpenTask = { taskId ->
                    close()
                    onOpenRecordedTask(taskId)
                },
                onStopRecorded = onStopRecorded,
                onGoalControl = onGoalControl,
                onViewPlan = viewBoundPlan(planDetail.target.taskId, planDetail.target.revision)
                    ?: if (planDetail is BotPlanBarTask.Goal && onViewPlan != null) {
                        {
                            close()
                            onViewPlan(planDetail.run.plan)
                        }
                    } else null,
            )
        }
        else -> BotLiveTaskList(
            rows = rows,
            allRows = rows,
            enabled = enabled,
            choosing = false,
            commands = commands,
            pendingDownloads = pendingDownloads,
            onDismiss = close,
            onDeferChoice = {},
            onOpen = ::openTask,
            planBarTasks = planBarTasks,
            onOpenPlan = ::openPlan,
            drafts = drafts.takeIf { onOpenDraft != null }.orEmpty(),
            onOpenDraft = { plan ->
                close()
                onOpenDraft?.invoke(plan)
            },
        )
    }
}

private const val PLAN_CLOSE_UNDO_MILLIS = 4_000L

private fun BotLiveRow.requiresConversationAttention(): Boolean =
    BotTaskStatus.requiresConversationAttention(task.status) ||
        (!state.revoked && (state.unresolvedActions > 0 || state.phase == BotLivePhase.NEEDS_CONFIRMATION))

@Composable
private fun BotLiveStatusStrip(
    focus: BotLiveRow?,
    planFocus: BotPlanBarTask?,
    selected: BotLiveRow?,
    needsChoice: Boolean,
    choiceDeferred: Boolean,
    count: Int,
    enabled: Boolean,
    pendingDownload: Boolean,
    pendingCount: Int,
    command: BotLiveCommand?,
    confirmedAction: Int?,
    navigation: BotPlanBarNavigation?,
    expanded: Boolean,
    canExpandInline: Boolean,
    inlineContent: (@Composable () -> Unit)?,
    onOpen: () -> Unit,
    onClearSelection: () -> Unit,
    onControl: (BotLiveRow, BotLiveCommandKind) -> Unit,
) {
    val taskLabel = stringResource(confirmedAction ?: R.string.bot_live_panel_tasks)
    val title = when {
        needsChoice && choiceDeferred -> stringResource(R.string.ux89_tasks_continue_choice)
        needsChoice -> stringResource(R.string.bot_live_panel_choose)
        selected != null -> stringResource(R.string.bot_live_panel_addressed_to, taskLabel)
        pendingCount > 1 -> stringResource(R.string.bot_live_panel_tasks)
        planFocus != null -> planFocus.stripHeading()
        focus != null && !focus.state.phase.terminal -> taskLabel
        else -> stringResource(R.string.bot_live_panel_history)
    }
    val status = when {
        needsChoice && choiceDeferred -> stringResource(R.string.ux89_tasks_choice_deferred)
        needsChoice -> null
        pendingCount > 1 && selected == null -> stringResource(R.string.ux89_tasks_confirm_download_count, pendingCount)
        pendingDownload -> stringResource(R.string.ux89_tasks_confirm_download)
        planFocus != null -> planFocus.stripStatus()
        focus != null && focus.state.confirmedSteps > 0 -> stringResource(
            R.string.bot98_planbar_status_count,
            stringResource(focus.statusLabel(enabled, command)),
            stringResource(R.string.bot_live_panel_confirmed_steps, focus.state.confirmedSteps),
        )
        focus != null -> stringResource(focus.statusLabel(enabled, command))
        else -> null
    }
    val compact = LocalAgentCompactConversation.current
    val narrow = LocalAgentNarrowKeyboardDock.current != null
    val statusLine = if (status != null && count > 1 && !needsChoice && !narrow && !pendingDownload) {
        stringResource(R.string.bot_live_panel_status_with_tasks, status, count)
    } else {
        status
    }
    val sidePadding = if (compact) MusePaddings.tightGap else MusePaddings.inputIslandHorizontal
    val disclosure = stringResource(if (expanded) R.string.bot_details_expanded else R.string.bot_details_collapsed)
    val islandWidth = if (compact || navigation == null) Modifier else Modifier
        .wrapContentWidth(Alignment.CenterHorizontally)
        .layout { measurable, constraints ->
            val width = navigation.composerWidth.takeIf { it > 0 && constraints.hasBoundedWidth }
                ?.coerceAtMost(constraints.maxWidth)
            val child = measurable.measure(if (width == null) constraints else constraints.copy(minWidth = width, maxWidth = width))
            layout(child.width, child.height) { child.placeRelative(0, 0) }
        }
    MuseSurface(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))
            .then(
                if (!compact && navigation != null && navigation.composerWidth > 0) Modifier
                else Modifier.padding(horizontal = sidePadding),
            )
            .then(islandWidth)
            .testTag("bot98_planbar_strip"),
        shape = MuseShapes.large,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CompositionLocalProvider(LocalMuseCompactList provides (compact || LocalMuseCompactList.current)) {
                    MuseListItem(
                        onClick = onOpen,
                        modifier = Modifier.weight(1f).testTag("bot_live_panel_open").then(
                            if (canExpandInline) Modifier.semantics { stateDescription = disclosure } else Modifier,
                        ),
                        minHeight = MuseIconSizes.touchTarget,
                        contentHorizontalPadding = if (compact) MuseSpacing.sm else MuseSpacing.md,
                        headlineContent = {
                            Text(
                                title,
                                modifier = if (needsChoice) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = statusLine?.let { label -> // essential: Users need to see the current state before acting.
                            { Text(label, maxLines = if (narrow) 1 else 2, overflow = TextOverflow.Ellipsis) }
                        },
                        trailingContent = if (compact) null else ({
                            Icon(
                                imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                                contentDescription = null,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        }),
                    )
                }
                if (selected != null && !needsChoice) {
                    MuseTactileButton(
                        icon = MuseIcons.x,
                        iconSize = MuseIconSizes.iconSmall,
                        contentDescription = stringResource(R.string.bot_live_panel_clear_selection),
                        onClick = onClearSelection,
                    )
                } else if (!needsChoice && focus != null && !pendingDownload) {
                    val control = focus.primaryControl(enabled)
                    if (control != null) {
                        MuseTactileButton(
                            icon = if (control == BotLiveCommandKind.PAUSE) MuseIcons.pause else MuseIcons.play,
                            iconSize = MuseIconSizes.iconSmall,
                            contentDescription = stringResource(focus.controlLabel(control, command)),
                            onClick = { onControl(focus, control) },
                        )
                    }
                }
            }
            inlineContent?.invoke()
        }
    }
}

@Composable
private fun BotLiveTaskList(
    rows: List<BotLiveRow>,
    allRows: List<BotLiveRow>,
    enabled: Boolean,
    choosing: Boolean,
    commands: Map<String, BotLiveCommand>,
    onDismiss: () -> Unit,
    onDeferChoice: () -> Unit,
    onOpen: (BotLiveRow) -> Unit,
    choiceQuote: String? = null,
    pendingDownloads: Set<String> = emptySet(),
    planBarTasks: List<BotPlanBarTask> = emptyList(),
    onOpenPlan: (BotPlanBarTask) -> Unit = {},
    drafts: List<BotGoalPlan> = emptyList(),
    onOpenDraft: (BotGoalPlan) -> Unit = {},
) {
    MuseBottomSheet(onDismissRequest = onDismiss, scrollContent = false, returnToBottom = true) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            item {
                BotLivePanelHeading(stringResource(if (choosing) R.string.bot_live_panel_choose else R.string.bot_live_panel_tasks))
            }
            if (rows.isEmpty() && planBarTasks.isEmpty() && drafts.isEmpty()) {
                item { BotLiveWorkNote(R.string.mu316_planctl_unavailable) }
            }
            if (choosing) {
                item {
                    BotLivePanelNote(
                        choiceQuote?.let { stringResource(R.string.ux89_tasks_change_quote, it) }
                            ?: stringResource(R.string.ux89_tasks_choice_deferred),
                    )
                }
            }
            items(rows, key = { it.task.taskId }) { row ->
                val command = commands[row.task.taskId]
                val pendingDownload = row.task.taskId in pendingDownloads
                val identity = ux89TaskIdentity(row, allRows)
                MuseSurface(shape = MuseShapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column {
                        MuseListItem(
                            onClick = { onOpen(row) },
                            minHeight = MuseIconSizes.touchTarget,
                            modifier = Modifier.testTag("bot_live_panel_task_${row.task.taskId}"),
                            headlineContent = { Text(row.title()) },
                            supportingContent = { // essential: Identifies matching task titles and pending decisions.
                                Column {
                                    identity?.let { Text(it) }
                                    Text(
                                        stringResource(
                                            if (pendingDownload) {
                                                R.string.ux89_tasks_confirm_download
                                            } else {
                                                row.statusLabel(enabled, command)
                                            },
                                        ),
                                    )
                                }
                            },
                            trailingContent = { ChevronRight() },
                        )
                        if (!choosing && !pendingDownload) BotLiveTaskAccessPanels(row)
                    }
                }
            }
            botPlanBarTaskRows(planBarTasks, onOpenPlan)
            items(drafts, key = { "draft:" + it.id }) { draft ->
                BotLiveTaskChoiceRow(ToolDataPrivacy.redactText(draft.title), null) { onOpenDraft(draft) }
            }
            if (choosing) {
                item { BotLivePanelAction(R.string.bot_live_panel_dismiss_choice, onDeferChoice) }
            }
        }
    }
}

@Composable
internal fun BotLiveRow.title(): String = remember(task.goal) { ToolDataPrivacy.redactText(task.goal).trim() }
    .ifBlank { stringResource(R.string.bot_live_panel_untitled) }

@Composable
private fun ux89TaskIdentity(row: BotLiveRow, rows: List<BotLiveRow>): String? {
    val title = row.title()
    val untitled = stringResource(R.string.bot_live_panel_untitled)
    val group = remember(title, rows, untitled) {
        rows.filter { ToolDataPrivacy.redactText(it.task.goal).trim().ifBlank { untitled } == title }
    }
    if (group.size < 2) return null
    val ordinal = ux89TaskDuplicateOrdinal(group, row)
    val timestamp = row.task.createdAt
    return when {
        timestamp > 0 && ordinal != null ->
            stringResource(R.string.ux89_tasks_created_numbered, botLiveTime(timestamp, includeSeconds = true), ordinal)
        timestamp > 0 -> stringResource(R.string.ux89_tasks_created, botLiveTime(timestamp, includeSeconds = true))
        ordinal != null -> stringResource(R.string.ux89_tasks_numbered, ordinal)
        else -> null
    }
}

internal fun BotLiveRow.acceptsInterjection(): Boolean = ux89CanChoose()

internal fun BotLiveRow.primaryControl(enabled: Boolean): BotLiveCommandKind? {
    if (!enabled || !acceptsInterjection() || state.hasPendingControl || state.unresolvedActions > 0) return null
    return when (state.phase) {
        BotLivePhase.QUEUED, BotLivePhase.RUNNING, BotLivePhase.WAITING_RESULT -> BotLiveCommandKind.PAUSE
        BotLivePhase.PAUSED, BotLivePhase.RECOVERY, BotLivePhase.NEEDS_CONFIRMATION -> BotLiveCommandKind.RESUME
        BotLivePhase.USER_CONTROL, BotLivePhase.CANCELLED, BotLivePhase.FINISHED -> null
    }
}

internal fun BotLiveRow.controlLabel(kind: BotLiveCommandKind, command: BotLiveCommand?): Int =
    if (kind == BotLiveCommandKind.RESUME && ux89ControlLabel(command) == R.string.ux89_tasks_held) {
        R.string.ux89_tasks_resume_without_change
    } else {
        kind.controlLabel()
    }

internal fun BotLiveCommandKind.controlLabel(): Int = when (this) {
    BotLiveCommandKind.PAUSE -> R.string.bot_live_panel_pause
    BotLiveCommandKind.RESUME -> R.string.bot_live_panel_resume
    BotLiveCommandKind.CANCEL -> R.string.bot_live_panel_cancel
    BotLiveCommandKind.AMEND, BotLiveCommandKind.TAKEOVER, BotLiveCommandKind.RETURN,
    BotLiveCommandKind.REVOKE, BotLiveCommandKind.FREEZE,
    -> R.string.bot_live_panel_pending
}

internal fun BotLiveRow.statusLabel(enabled: Boolean): Int = statusLabel(enabled, null)

internal fun BotLiveRow.statusLabel(enabled: Boolean, command: BotLiveCommand?): Int {
    if (state.revoked) return R.string.bot_live_panel_revoked
    if (state.phase == BotLivePhase.CANCELLED || task.status == BotTaskStatus.CANCELLED) {
        return R.string.bot_live_panel_cancelled
    }
    if (task.status == BotTaskStatus.CANCEL_REQUESTED) return R.string.bot_live_panel_cancelling
    if (!state.phase.terminal && !BotTaskStatus.isTerminal(task.status)) {
        ux89ControlLabel(command)?.let { return it }
        if (state.hasPendingControl) return R.string.bot_live_panel_pending
        if (state.unresolvedActions > 0) return R.string.bot_live_panel_unknown
        if (!enabled) return R.string.bot_live_panel_disabled
    }
    return when (state.phase) {
        BotLivePhase.QUEUED -> R.string.bot_live_panel_queued
        BotLivePhase.RUNNING -> R.string.bot_live_panel_running
        BotLivePhase.WAITING_RESULT -> R.string.ux91_wake_waiting_result
        BotLivePhase.PAUSED -> R.string.bot_live_panel_paused
        BotLivePhase.USER_CONTROL -> R.string.bot_live_panel_user_control
        BotLivePhase.NEEDS_CONFIRMATION -> R.string.bot_live_panel_needs_confirmation
        BotLivePhase.RECOVERY -> R.string.bot_live_panel_recovery
        BotLivePhase.CANCELLED -> R.string.bot_live_panel_cancelled
        BotLivePhase.FINISHED -> when (task.status) {
            BotTaskStatus.FAILED -> R.string.bot_live_panel_failed
            BotTaskStatus.PARTIAL -> R.string.bot_live_panel_partial
            BotTaskStatus.UNKNOWN -> R.string.bot_live_panel_unknown
            else -> R.string.bot_live_panel_ended
        }
    }
}

@Composable
private fun ux89TaskCommands(states: List<BotLiveState>): Map<String, BotLiveCommand> {
    val relevant = states.filter {
        !it.phase.terminal && !it.revoked && it.controlSequence > 0 &&
            (it.hasPendingControl || it.phase == BotLivePhase.NEEDS_CONFIRMATION)
    }
    if (relevant.isEmpty()) return emptyMap()
    val db: MuseDb = koinInject()
    return key(relevant) {
        val commands by produceState(emptyMap<String, BotLiveCommand>(), db, relevant) {
            val ledger = BotLiveEnvironment.repository.liveLedger ?: return@produceState
            value = relevant.mapNotNull { state ->
                val binding = state.binding
                resultOf {
                    if (ledger.get(binding.taskId) != state) return@resultOf null
                    val command = db.botLiveLedgerDao().command(binding.taskId, state.controlSequence)
                    command?.takeIf { ledger.get(binding.taskId) == state }
                }.onError { _, error ->
                    Logger.w("BotLiveChat", "Could not read task control status", error)
                }.getOrNull()?.let { binding.taskId to it }
            }.toMap()
        }
        commands
    }
}

@Composable
private fun ux89TaskPendingDownloads(rows: List<BotLiveRow>, enabled: Boolean): Map<String, BotLivePendingAction> {
    if (!enabled) return emptyMap()
    val bindings = rows.filter { it.ux89CanChoose() && it.state.phase == BotLivePhase.RUNNING }
        .map { it.state.binding }
    if (bindings.isEmpty()) return emptyMap()
    val pendingFlow = remember(bindings) {
        combine(bindings.map(BotLiveActionConfirmations::observe)) { it.filterNotNull() }
    }
    val observed by key(bindings) { pendingFlow.collectAsStateWithLifecycle(initialValue = emptyList()) }

    // Expiry can pass before the registered request is removed.
    var expired by remember(observed) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(observed) {
        for (action in observed.sortedBy { it.receipt.approvalExpiresAt }) {
            delay((action.receipt.approvalExpiresAt - System.currentTimeMillis()).coerceAtLeast(0))
            expired = expired + action.receipt.confirmationId
        }
    }
    return observed.mapNotNull { action ->
        val id = action.receipt.taskId
        val row = rows.firstOrNull { it.task.taskId == id } ?: return@mapNotNull null
        if (action.receipt.confirmationId !in expired && action.isCurrentDownload(row)) id to action else null
    }.toMap()
}

private fun BotLivePendingAction.isCurrentDownload(row: BotLiveRow): Boolean =
    !response.isCompleted && BotLiveActionConfirmations.contains(this) && page.current() &&
        matches(row.state.binding, row.state.stateVersion, row.state.controlSequence) &&
        row.ux89MatchesPendingDownload(receipt, System.currentTimeMillis())
