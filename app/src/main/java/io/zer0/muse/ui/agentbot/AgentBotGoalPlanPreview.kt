package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Hashing
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotGoalPlanDraft
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotGoalTeamOption
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.tools.BotGoalEvidenceQueries
import io.zer0.muse.ui.chat.ChatMoreActionSheet
import io.zer0.muse.ui.chat.ChatMoreRow
import io.zer0.muse.ui.chat.Ui106MessageQuote
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.chat.assistantChoiceIdentities
import io.zer0.muse.ui.chat.label
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.navigation.MuseTopBar
import io.zer0.muse.ui.common.navigation.MuseTopBarMenu
import io.zer0.muse.ui.common.surface.MuseDialogWindowEffect
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.common.surface.museBottomBarInsets
import io.zer0.muse.ui.markdown.CardAction
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

internal data class HanaHandoffMaterial(
    val id: String,
    val name: String,
    val workspacePath: String?,
    val knowledgeDocId: String? = null,
    val version: String? = null,
) {
    fun identityKey(): String = listOf(
        id, name, workspacePath.orEmpty(), knowledgeDocId.orEmpty(),
    ).joinToString("\u0000")
}

internal enum class HanaHandoffPhase {
    READY,
    SUBMITTING,
    SUBMITTED,
    SOURCE_UNAVAILABLE,
    MATERIALS_UNAVAILABLE,
}

internal data class HanaMessageHandoff(
    val assistantId: String,
    val assistantName: String,
    val sessionId: String,
    val sourceSessionId: String,
    val spaceId: String,
    val sourceMessageId: String,
    val sourceVariantGroupId: String?,
    val sourceVariantIndex: Int,
    val sourceVariantCount: Int,
    val sourceSeq: Long,
    val sourceText: String,
    val materials: List<HanaHandoffMaterial>,
    val images: List<String>,
    val generation: Long,
    val phase: HanaHandoffPhase = HanaHandoffPhase.READY,
    val origin: io.zer0.muse.data.agentbot.MessageHandoffOrigin? = null,
    val computerName: String? = null,
    val directory: String? = null,
    val editedText: String? = null,
) {
    val key: String
        get() = origin?.requestId ?: hanaHandoffKey(
            assistantId, sessionId, sourceSessionId, sourceMessageId, sourceVariantGroupId.orEmpty(),
            sourceVariantIndex, sourceVariantCount, sourceSeq, sourceText,
            materials.map(HanaHandoffMaterial::identityKey),
        )

    fun confirmAllowed(activeKey: String?): Boolean =
        phase == HanaHandoffPhase.READY && sourceText.isNotBlank() && (editedText ?: sourceText).isNotBlank() && activeKey != key

    /** 用户在预览卡里改过正文后提交的副本；空白改动回退到原话。 */
    fun withEditedText(text: String): HanaMessageHandoff {
        val edited = text.trim().ifBlank { sourceText.trim() }
        return copy(editedText = edited.takeIf { it != sourceText.trim() })
    }

    fun loadingForConfirmation(activeKey: String?): HanaMessageHandoff =
        if (confirmAllowed(activeKey)) copy(phase = HanaHandoffPhase.SUBMITTING) else this

    fun cancelled(): HanaMessageHandoff? =
        if (phase == HanaHandoffPhase.SUBMITTING) this else null

    fun failed(): HanaMessageHandoff =
        if (phase == HanaHandoffPhase.SUBMITTING) copy(phase = HanaHandoffPhase.READY) else this
}

internal data class HanaGoalExecutionState(
    val backgroundEnabled: Boolean,
    val enabledEpoch: Long = 0L,
) {
    val canExecute: Boolean get() = backgroundEnabled
}

internal data class HanaGoalPlanContext(
    val targetAssistantName: String,
    val sourceSeq: Long?,
    val sourceText: String,
    val materials: List<HanaHandoffMaterial>,
    val imageCount: Int,
    val materialsAvailable: Boolean,
)

internal fun hanaHandoffKey(
    assistantId: String,
    targetSessionId: String,
    sourceSessionId: String,
    sourceMessageId: String,
    sourceVariantGroupId: String,
    sourceVariantIndex: Int,
    sourceVariantCount: Int,
    sourceSeq: Long,
    sourceText: String,
    materialKeys: List<String>,
): String = Hashing.sha256Hex(
    (
        listOf(
            assistantId, targetSessionId, sourceSessionId, sourceMessageId, sourceVariantGroupId,
            sourceVariantIndex.toString(), sourceVariantCount.toString(), sourceSeq.toString(), sourceText,
        ) + materialKeys
    )
        .joinToString("\u0000") { part -> "${part.length}:$part" },
)

internal fun hanaGoalExecutionAllowed(
    accepted: Boolean,
    materialsAvailable: Boolean,
    inFlight: Boolean,
): Boolean = !accepted && !inFlight && materialsAvailable

internal fun AgentBotUiState.PublishedMessage.goalPlanDraft(): BotGoalPlanDraft? =
    if (goalPlanDraftSource && role == AgentBotUiState.Role.BOT) BotGoalPlanDraft.read(messageId, text) else null

@Composable
internal fun AgentBotGoalPlanCard(draft: BotGoalPlanDraft, onOpen: () -> Unit) {
    MuseSurface(
        modifier = Modifier.fillMaxWidth().testTag("bot98_planview_card"),
        shape = MuseShapes.extraLarge,
        border = BorderStroke(MuseBorderWidth.hairline, MaterialTheme.colorScheme.outlineVariant),
        onClick = onOpen,
    ) {
        Column(
            Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            Text(draft.plan.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                draft.objective,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
            ) {
                Text(
                    stringResource(R.string.bot98_planview_open),
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(MuseIcons.chevronRight, contentDescription = null)
            }
        }
    }
}

@Composable
internal fun AgentBotMessageHandoffPreview(
    handoff: HanaMessageHandoff,
    assistant: AssistantEntity?,
    onDismiss: () -> Unit,
    onSubmit: (HanaMessageHandoff) -> Unit,
    assistants: List<AssistantEntity> = emptyList(),
) {
    val submitting = handoff.phase == HanaHandoffPhase.SUBMITTING
    val submitted = handoff.phase == HanaHandoffPhase.SUBMITTED
    val canConfirm = handoff.confirmAllowed(null)
    var draftBody by rememberSaveable(handoff.key) { mutableStateOf(handoff.editedText ?: handoff.sourceText) }
    val canSubmit = canConfirm && draftBody.isNotBlank()
    val status = when (handoff.phase) {
        HanaHandoffPhase.READY -> null
        HanaHandoffPhase.SUBMITTING -> R.string.hana_handoff_submitting
        HanaHandoffPhase.SUBMITTED -> R.string.hana_handoff_submitted
        HanaHandoffPhase.SOURCE_UNAVAILABLE -> R.string.hana_handoff_source_unavailable
        HanaHandoffPhase.MATERIALS_UNAVAILABLE -> R.string.hana_handoff_material_unavailable
    }
    val unnamed = stringResource(R.string.chat_delegate_unnamed_assistant)
    val assistantName = (assistant?.name ?: handoff.assistantName).ifBlank { unnamed }
    val assistantIdentity = remember(assistants, unnamed) { assistantChoiceIdentities(assistants, unnamed) }
        .get(handoff.assistantId)
    val avatarAssistant = assistant ?: AssistantEntity(id = handoff.assistantId, name = assistantName)
    MuseDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        title = stringResource(R.string.hana_handoff_title),
        confirmText = stringResource(if (submitting) R.string.hana_handoff_submitting else R.string.hana_handoff_confirm),
        onConfirm = if (submitted) null else ({ if (canSubmit) onSubmit(handoff.withEditedText(draftBody)) }),
        confirmEnabled = canSubmit,
        dismissText = when {
            submitting -> null
            submitted -> stringResource(R.string.common_close)
            else -> stringResource(R.string.common_cancel)
        },
        onDismiss = if (submitting) null else onDismiss,
        confirmModifier = Modifier.testTag("hana_handoff_confirm"),
        dismissModifier = Modifier.testTag("hana_handoff_dismiss"),
        content = {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                ) {
                    AssistantAvatar(avatarAssistant, modifier = Modifier.clearAndSetSemantics {}, avatarSize = MuseAvatarSize.inline)
                    if (assistantIdentity == null) {
                        Text(
                            assistantName,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}) {
                            Text(
                                assistantName,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                assistantIdentity.label(),
                                maxLines = 1,
                                softWrap = false,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                HandoffSourceQuote(handoff)
                handoff.computerName?.let { name ->
                    Text(
                        stringResource(R.string.hana_handoff_preview_computer, name),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                handoff.directory?.let { path ->
                    Text(
                        stringResource(R.string.hana_handoff_preview_directory, path),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (!submitting && !submitted) {
                    MuseTextField(
                        value = draftBody,
                        onValueChange = { draftBody = it },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = canConfirm,
                        label = { Text(stringResource(R.string.hana_handoff_preview_body_label)) },
                    )
                }
                if (handoff.materials.isNotEmpty() || handoff.images.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                        Text(stringResource(R.string.hana_handoff_materials), style = MaterialTheme.typography.labelLarge)
                        handoff.materials.forEach { material ->
                            Text(material.name, style = MaterialTheme.typography.bodyMedium)
                        }
                        if (handoff.images.isNotEmpty()) {
                            Text(
                                stringResource(R.string.hana_handoff_images_count, handoff.images.size),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                if (status != null && !submitting) {
                    Text(
                        stringResource(status),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (submitted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    stringResource(
                        if (handoff.sourceSessionId == handoff.sessionId) R.string.hana_handoff_delivery_here
                        else R.string.hana_handoff_delivery_origin,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
    )
}

@Composable
private fun HandoffSourceQuote(handoff: HanaMessageHandoff) {
    var expanded by rememberSaveable(handoff.key) { mutableStateOf(false) }
    var overflows by remember(handoff.key) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
        Text(stringResource(R.string.hana_handoff_quote), style = MaterialTheme.typography.labelLarge)
        if (handoff.sourceVariantCount > 1 && handoff.sourceVariantIndex in 0 until handoff.sourceVariantCount) {
            Text(
                stringResource(R.string.hana_handoff_branch, handoff.sourceVariantIndex + 1, handoff.sourceVariantCount),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        SelectionContainer {
            Ui106MessageQuote(
                text = handoff.sourceText,
                contentColor = MaterialTheme.colorScheme.onSurface,
                onOpen = null,
                maxLines = if (expanded) Int.MAX_VALUE else 4,
                onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
            )
        }
        if (expanded || overflows) {
            MuseTextAction(
                stringResource(if (expanded) R.string.common_collapse else R.string.common_expand),
                onClick = { expanded = !expanded },
            )
        }
    }
}

private data class LoadedPlanContext(val handoff: HanaGoalPlanContext?)

internal fun goalPlanAdmissionAllowed(
    loaded: Boolean,
    handoff: Boolean,
    state: HanaGoalExecutionState?,
    previousEpoch: Long? = null,
): Boolean = loaded && if (handoff) {
    state != null && state.canExecute && (previousEpoch == null || state.enabledEpoch == previousEpoch)
} else {
    previousEpoch == null
}

private sealed interface GoalPlanPreviewSource {
    data object Loading : GoalPlanPreviewSource
    data class Loaded(val message: AgentBotUiState.PublishedMessage?) : GoalPlanPreviewSource
}

@Composable
internal fun AgentBotGoalPlanPreviewHost(
    viewModel: AgentBotViewModel,
    assistantId: String,
    sessionId: String,
    transcript: List<AgentBotUiState.PublishedMessage>,
    selection: List<String>?,
    assistants: List<AssistantEntity>,
    onDismiss: () -> Unit,
    onOpenTask: (String) -> Unit,
    onHidePlan: (() -> Unit)? = null,
    backgroundSettingsRow: ChatMoreRow.Toggle? = null,
) {
    val (owner, origin, sourceMessageId, planId, generation) = selection?.takeIf { it.size == 5 } ?: return
    if (owner != assistantId || origin != sessionId || sessionId.isBlank()) return
    val restoreRevision by ProcessWriteGate.restoreChanges.collectAsStateWithLifecycle()
    val currentGeneration = remember(restoreRevision) {
        ProcessWriteGate.generation.takeUnless { ProcessWriteGate.restoring }?.toString()
    }
    if (generation != currentGeneration) return

    val visibleSource = transcript.firstOrNull { it.messageId == sourceMessageId }
    val historicalSource by produceState<GoalPlanPreviewSource>(
        GoalPlanPreviewSource.Loading, viewModel, origin, sourceMessageId, visibleSource,
    ) {
        value = GoalPlanPreviewSource.Loaded(
            visibleSource ?: viewModel.loadGoalPlanPreviewSource(owner, origin, sourceMessageId),
        )
    }
    val message = visibleSource ?: (historicalSource as? GoalPlanPreviewSource.Loaded)?.message
    val draft = remember(message) { message?.goalPlanDraft() }?.takeIf { it.plan.id == planId }
    val runs: List<BotGoalPlanRun>? by remember(viewModel, assistantId, sessionId) { viewModel.observeGoalPlans() }
        .collectAsStateWithLifecycle(initialValue = null)
    // 读取完成之前不能把未知来源当作普通计划放行。
    val loadedContext by key(viewModel, owner, origin, sourceMessageId, generation) {
        produceState<LoadedPlanContext?>(null) {
            value = LoadedPlanContext(viewModel.loadGoalPlanPreviewContext(owner, origin, sourceMessageId))
        }
    }
    val planContext = loadedContext?.handoff
    val unnamed = stringResource(R.string.chat_delegate_unnamed_assistant)
    val target = assistants.firstOrNull { it.id == assistantId }
    val targetIdentity = remember(assistants, unnamed) { assistantChoiceIdentities(assistants, unnamed) }[assistantId]
    val targetLabel = targetIdentity?.label()
    // 材料闸门只针对交办来源：普通计划没有交办上下文，沿用原执行条件。
    val handoffMaterialsAvailable = planContext?.materialsAvailable != false
    val executionState by remember(viewModel, assistantId) { viewModel.observeGoalPlanExecutionState() }
        .collectAsStateWithLifecycle(initialValue = null)
    val accepted = runs?.firstOrNull { run ->
        if (draft == null) run.plan.id == planId && run.plan.sourceMessageId == sourceMessageId else run.plan == draft.plan
    }
    var submitted by remember(planId, generation) { mutableStateOf(false) }
    var submittedPreviousTaskId by remember(planId, generation) { mutableStateOf<String?>(null) }
    LaunchedEffect(accepted?.task?.taskId, submitted, submittedPreviousTaskId) {
        if (submitted && accepted != null && accepted.task.taskId != submittedPreviousTaskId) onDismiss()
    }
    fun inOrigin(): Boolean = viewModel.boundSessionId.value == sessionId &&
        viewModel.composer.value.botId.ifBlank { AgentBotViewModel.DEFAULT_BOT_ID } == assistantId &&
        !ProcessWriteGate.restoring && generation == ProcessWriteGate.generation.toString()

    val openRun: (() -> Unit)? = accepted?.task?.taskId?.let { taskId ->
        {
            if (inOrigin()) {
                onDismiss()
                onOpenTask(taskId)
            }
        }
    }
    val hidePlan: (() -> Unit)? = onHidePlan?.let { changeVisibility ->
        {
            if (inOrigin()) {
                changeVisibility()
                onDismiss()
            }
        }
    }
    if (draft == null) {
        if (accepted != null) {
            BotTaskPlanStepsDialog(accepted, onDismiss)
        } else if ((visibleSource != null || historicalSource is GoalPlanPreviewSource.Loaded) && runs != null) {
            MuseDialog(
                onDismissRequest = onDismiss,
                title = stringResource(R.string.mu317_newplan_view),
                dismissText = stringResource(R.string.common_close),
                content = { Text(stringResource(R.string.mu316_planctl_unavailable)) },
            )
        }
        return
    }
    val teams by remember(viewModel, assistantId, sessionId) { viewModel.observeGoalTeamOptions() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val expectedEpoch = if (planContext != null) executionState?.enabledEpoch else null
    val mayStart = goalPlanAdmissionAllowed(loadedContext != null, planContext != null, executionState)
    val repeatTaskId = accepted?.takeIf {
        it.canRepeat && handoffMaterialsAvailable &&
            goalPlanAdmissionAllowed(loadedContext != null, planContext != null, executionState, it.handoffExecutionEpoch)
    }?.task?.taskId

    val backgroundBlocked = planContext?.materialsAvailable == true && executionState?.canExecute == false &&
        (accepted == null || accepted.canRepeat)
    val previousEpoch = accepted?.handoffExecutionEpoch
    val repeatAuthorizationExpired = planContext?.materialsAvailable == true && accepted?.canRepeat == true &&
        previousEpoch != null && expectedEpoch != null && previousEpoch != expectedEpoch

    fun submitPlan(teamId: String?, reviewerId: String?, publicQueries: List<String>) {
        if (inOrigin() && mayStart && hanaGoalExecutionAllowed(
                accepted != null, handoffMaterialsAvailable, inFlight = false,
            )
        ) {
            if (teamId != null && reviewerId != null) {
                viewModel.selectGoalPlanReviewer(draft.plan, teamId, reviewerId, publicEvidenceQueries = publicQueries)
            }
            submitted = true
            viewModel.executeGoalPlan(draft.plan, teamId, expectedHandoffEpoch = expectedEpoch)
        }
    }

    AgentBotGoalPlanPreview(
        draft = draft,
        teams = teams,
        canExecute = runs != null && mayStart && hanaGoalExecutionAllowed(
            accepted != null, handoffMaterialsAvailable, inFlight = false,
        ),
        planContext = planContext?.let { context ->
            context.copy(targetAssistantName = (target?.name ?: context.targetAssistantName)
                .takeUnless { it.isBlank() || target == null && it == assistantId } ?: unnamed)
        },
        handoffTargetLabel = targetLabel,
        executionState = executionState.takeIf { loadedContext != null },
        backgroundBlocked = backgroundBlocked,
        repeatAuthorizationExpired = repeatAuthorizationExpired,
        backgroundSettingsRow = backgroundSettingsRow,
        onDismiss = onDismiss,
        onHidePlan = hidePlan,
        onFavorite = {
            if (inOrigin()) viewModel.handleSpaceCardAction(
                draft.plan.sourceMessageId,
                CardAction.Favorite(
                    language = BotGoalPlanDraft.SNAPSHOT_LANGUAGE,
                    content = draft.snapshot,
                    title = draft.plan.title,
                    cardId = "goal-plan:$assistantId:$sessionId:${draft.plan.id}:${draft.plan.revision}",
                ),
            )
        },
        onExecute = { teamId, reviewerId -> submitPlan(teamId, reviewerId, emptyList()) },
        onExecuteWithEvidence = ::submitPlan,
        onOpenRun = openRun,
        repeatTaskId = repeatTaskId,
        onRepeatWithEvidence = { previousTaskId, teamId, reviewerId, publicQueries ->
            if (inOrigin() && mayStart && previousTaskId == repeatTaskId && hanaGoalExecutionAllowed(
                    accepted = false, handoffMaterialsAvailable, inFlight = false,
                )
            ) {
                if (teamId != null && reviewerId != null) {
                    viewModel.selectGoalPlanReviewer(
                        draft.plan, teamId, reviewerId,
                        previousTaskId = previousTaskId,
                        publicEvidenceQueries = publicQueries,
                    )
                }
                submittedPreviousTaskId = previousTaskId
                submitted = true
                viewModel.executeGoalPlan(
                    draft.plan, teamId, previousTaskId = previousTaskId, expectedHandoffEpoch = expectedEpoch,
                )
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AgentBotGoalPlanPreview(
    draft: BotGoalPlanDraft,
    teams: List<BotGoalTeamOption>,
    canExecute: Boolean,
    onDismiss: () -> Unit,
    onFavorite: () -> Unit,
    onExecute: (teamId: String?, reviewerId: String?) -> Unit,
    onOpenRun: (() -> Unit)? = null,
    onExecuteWithEvidence: ((String?, String?, List<String>) -> Unit)? = null,
    repeatTaskId: String? = null,
    onRepeat: ((previousTaskId: String, teamId: String?, reviewerId: String?) -> Unit)? = null,
    onRepeatWithEvidence: ((previousTaskId: String, teamId: String?, reviewerId: String?, publicQueries: List<String>) -> Unit)? = null,
    onHidePlan: (() -> Unit)? = null,
    planContext: HanaGoalPlanContext? = null,
    handoffTargetLabel: String? = null,
    backgroundBlocked: Boolean = false,
    repeatAuthorizationExpired: Boolean = false,
    backgroundSettingsRow: ChatMoreRow.Toggle? = null,
    executionState: HanaGoalExecutionState? = null,
) {
    var teamId by rememberSaveable(draft.plan.id) { mutableStateOf<String?>(null) }
    var reviewerId by rememberSaveable(draft.plan.id) { mutableStateOf<String?>(null) }
    val eligibleTeams = teams.filter { it.reviewers.isNotEmpty() }
    val selectedTeam = eligibleTeams.firstOrNull { it.id == teamId }
    val validSelection = teamId == null || selectedTeam?.reviewers?.any { it.id == reviewerId } == true
    val research = remember(draft) { draft.needsPublicSearch() }
    var evidenceInput by rememberSaveable(draft.plan.id, selectedTeam?.id) { mutableStateOf("") }
    val showEvidence = canExecute && onOpenRun == null && selectedTeam != null && research && onExecuteWithEvidence != null
    val evidenceQueries = if (showEvidence) BotGoalEvidenceQueries.parse(evidenceInput) else emptyList()
    val availableRepeatId = repeatTaskId.takeIf { onOpenRun != null && (onRepeat != null || onRepeatWithEvidence != null) }
    var repeatConfirmationId by remember(draft.plan) { mutableStateOf<String?>(null) }
    val materialsBlocked = planContext?.materialsAvailable == false
    val sourceUnavailable = materialsBlocked && planContext?.sourceText.isNullOrBlank()
    var backgroundSettingsOpen by remember(draft.plan) { mutableStateOf(false) }
    LaunchedEffect(availableRepeatId) {
        if (repeatConfirmationId != availableRepeatId) repeatConfirmationId = null
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        MuseDialogWindowEffect(forceFullScreen = true)
        MusePageScaffold(
            modifier = Modifier.fillMaxSize().testTag("bot98_planview_fullscreen"),
            topBar = {
                MuseTopBar(
                    title = stringResource(R.string.bot98_planview_title),
                    actions = {
                        MuseTactileButton(
                            icon = MuseIcons.x,
                            onClick = onDismiss,
                            modifier = Modifier.testTag("bot_detail_close_preview"),
                            contentDescription = stringResource(R.string.mu316_detail_close_preview),
                        )
                        if (onHidePlan != null || availableRepeatId != null) key(availableRepeatId) {
                            MuseTopBarMenu(
                                contentDescription = stringResource(R.string.action_more),
                                items = buildList {
                                    if (onHidePlan != null) add(MuseFloatingActionItem(
                                        key = "hide_goal_plan",
                                        label = stringResource(R.string.mu316_detail_hide_plan),
                                        icon = MuseIcons.eyeOff,
                                        onClick = onHidePlan,
                                    ))
                                    if (availableRepeatId != null) add(MuseFloatingActionItem(
                                        key = "repeat_goal_plan",
                                        label = stringResource(R.string.bot98_planview_repeat),
                                        icon = MuseIcons.refresh,
                                        onClick = { repeatConfirmationId = availableRepeatId },
                                    ))
                                },
                            )
                        }
                    },
                )
            },
            bottomBar = {
                MuseSurface {
                    Column(
                        Modifier.fillMaxWidth().museBottomBarInsets().padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                    ) {
                        if (sourceUnavailable && onOpenRun == null) {
                            Text(
                                stringResource(R.string.user_inbox_original_missing),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        if (backgroundBlocked || repeatAuthorizationExpired) {
                            Text(
                                stringResource(
                                    if (repeatAuthorizationExpired) R.string.hana_goal_repeat_permission_expired
                                    else R.string.hana_goal_handoff_enable_background,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (backgroundBlocked && backgroundSettingsRow != null) {
                                MuseTextAction(
                                    text = stringResource(R.string.hana_goal_background_settings),
                                    onClick = { backgroundSettingsOpen = true },
                                )
                            }
                        }
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.bot98_planview_favorite),
                                onClick = onFavorite,
                                variant = IosCapsuleButtonVariant.Text,
                                size = MuseButtonSize.Compact,
                                labelMaxLines = Int.MAX_VALUE,
                                fillWidth = false,
                                modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                            )
                            MuseCapsuleButton(
                                text = stringResource(
                                    when {
                                        onOpenRun != null -> R.string.bot98_planview_progress
                                        materialsBlocked && !sourceUnavailable -> R.string.hana_goal_materials_unavailable
                                        else -> R.string.bot98_planview_execute
                                    },
                                ),
                                enabled = onOpenRun != null || canExecute && validSelection && evidenceQueries != null &&
                                    !materialsBlocked,
                                onClick = onOpenRun ?: {
                                    val reviewer = reviewerId.takeIf { teamId != null }
                                    if (showEvidence && evidenceQueries != null && onExecuteWithEvidence != null) {
                                        onExecuteWithEvidence(teamId, reviewer, evidenceQueries)
                                    } else {
                                        onExecute(teamId, reviewer)
                                    }
                                },
                                size = MuseButtonSize.Compact,
                                labelMaxLines = Int.MAX_VALUE,
                                fillWidth = false,
                                modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Column(
                Modifier.fillMaxSize().padding(innerPadding).verticalScroll(rememberScrollState()).padding(MusePaddings.screen),
                verticalArrangement = Arrangement.spacedBy(MusePaddings.sectionGap),
            ) {
                key(draft.plan.id, draft.plan.revision) {
                    Ui106BotDeskSurface {
                        Column(
                            Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            Text(
                                draft.plan.title, Modifier.semantics { heading() },
                                style = MaterialTheme.typography.headlineSmall,
                            )
                            Text(
                                stringResource(R.string.bot98_planview_revision, draft.plan.revision),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (draft.objective.isNotBlank()) {
                                Ui106BotDeskDisclosure(
                                    title = stringResource(R.string.bot98_planview_objective),
                                    detail = draft.objective,
                                ) {
                                    SelectionContainer { Text(draft.objective, style = MaterialTheme.typography.bodyMedium) }
                                }
                            }
                        }
                    }
                    if (planContext != null) {
                        if (!sourceUnavailable) GoalPlanHandoffContextSection(planContext, handoffTargetLabel)
                        GoalPlanPermissionNotice()
                    } else if (executionState != null) {
                        GoalPlanExecutionNotice(executionState)
                    }
                    if (draft.plan.steps.isNotEmpty()) {
                        Text(
                            stringResource(R.string.bot98_planview_steps), Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Ui106BotDeskSurface {
                            Column {
                                draft.plan.steps.forEachIndexed { index, step ->
                                    if (index > 0) {
                                        val cardPadding = MusePaddings.cardInner
                                        MuseDivider(startIndent = cardPadding.calculateStartPadding(LocalLayoutDirection.current))
                                    }
                                    Row(
                                        Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                                    ) {
                                        Text(stringResource(R.string.ui106_botdesk_step_index, index + 1),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis)
                                        SelectionContainer(Modifier.weight(1f)) {
                                            Text(step, style = MaterialTheme.typography.bodyMedium)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (draft.deliverable.isNotBlank()) GoalPlanSection(R.string.bot98_planview_deliverable, draft.deliverable)
                    draft.workspaceMarkdownPath?.let { GoalPlanSection(R.string.bot98_planview_workspace_path, it) }
                    if (draft.scope.isNotBlank() || draft.acceptance.isNotEmpty()) {
                        Ui106BotDeskSurface {
                            Ui106BotDeskDisclosure(title = stringResource(R.string.ui106_botdesk_plan_details)) {
                                Column(
                                    Modifier.padding(MusePaddings.cardInner),
                                    verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
                                ) {
                                    if (draft.scope.isNotBlank()) GoalPlanSection(R.string.bot98_planview_scope, draft.scope)
                                    if (draft.acceptance.isNotEmpty()) {
                                        GoalPlanSection(R.string.bot98_planview_acceptance, numbered(draft.acceptance))
                                    }
                                }
                            }
                        }
                    }
                }
                if (onOpenRun == null) {
                    GoalPlanParticipants(
                        teams = eligibleTeams,
                        teamId = teamId,
                        team = selectedTeam,
                        reviewerId = reviewerId,
                        onTeam = { id ->
                            teamId = id
                            reviewerId = null
                        },
                        onReviewer = { reviewerId = it },
                    )
                    if (showEvidence) {
                        GoalEvidenceQueryField(
                            evidenceInput,
                            invalid = evidenceQueries == null,
                            onChange = { evidenceInput = it },
                        )
                    }
                }
            }
        }
        if (backgroundSettingsOpen && backgroundSettingsRow != null) {
            ChatMoreActionSheet(
                quickActions = emptyList(),
                sessionRows = listOf(backgroundSettingsRow),
                toolRows = emptyList(),
                onDismiss = { backgroundSettingsOpen = false },
                paneTitle = stringResource(R.string.hana_goal_background_settings),
            )
        }
        val previousTaskId = repeatConfirmationId?.takeIf { it == availableRepeatId }
        if (previousTaskId != null) key(previousTaskId) {
            GoalPlanRepeatConfirmation(
                draft = draft,
                teams = eligibleTeams,
                onDismiss = { repeatConfirmationId = null },
                allowPublicSearch = research && onRepeatWithEvidence != null,
                onConfirm = { selectedTeamId, selectedReviewerId, queries ->
                    if (repeatConfirmationId == previousTaskId) {
                        repeatConfirmationId = null
                        if (onRepeatWithEvidence != null) {
                            onRepeatWithEvidence(previousTaskId, selectedTeamId, selectedReviewerId, queries)
                        } else {
                            onRepeat?.invoke(previousTaskId, selectedTeamId, selectedReviewerId)
                        }
                    }
                },
            )
        }
    }
}

@Composable
private fun GoalPlanRepeatConfirmation(
    draft: BotGoalPlanDraft,
    teams: List<BotGoalTeamOption>,
    onDismiss: () -> Unit,
    allowPublicSearch: Boolean,
    onConfirm: (String?, String?, List<String>) -> Unit,
) {
    var teamId by remember { mutableStateOf<String?>(null) }
    var reviewerId by remember { mutableStateOf<String?>(null) }
    var choseSolo by remember { mutableStateOf(false) }
    val selectedTeam = teams.firstOrNull { it.id == teamId }
    var evidenceInput by rememberSaveable(selectedTeam?.id) { mutableStateOf("") }
    val showEvidence = allowPublicSearch && selectedTeam != null
    val evidenceQueries = if (showEvidence) BotGoalEvidenceQueries.parse(evidenceInput) else emptyList()
    val canConfirm = evidenceQueries != null && (choseSolo || selectedTeam?.reviewers?.any { it.id == reviewerId } == true)
    MuseDialog(
        title = stringResource(R.string.bot98_planview_repeat),
        onDismissRequest = onDismiss,
        confirmText = stringResource(R.string.bot98_planview_repeat_confirm),
        confirmEnabled = canConfirm,
        onConfirm = { if (canConfirm && evidenceQueries != null) onConfirm(teamId, reviewerId, evidenceQueries) },
        confirmModifier = Modifier.testTag("bot98_planview_repeat_confirm"),
        content = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                Text(draft.plan.title, style = MaterialTheme.typography.titleSmall)
                Text(draft.scope, style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.bot98_planview_repeat_permissions), style = MaterialTheme.typography.bodyMedium)
                draft.workspaceMarkdownPath?.let { path ->
                    GoalPlanSection(R.string.bot98_planview_workspace_path, path)
                    Text(stringResource(R.string.bot98_planview_repeat_file), style = MaterialTheme.typography.bodyMedium)
                }
                GoalPlanParticipants(
                    teams = teams,
                    teamId = teamId,
                    team = selectedTeam,
                    reviewerId = reviewerId,
                    onTeam = { selection ->
                        teamId = selection
                        reviewerId = null
                        choseSolo = selection == null
                    },
                    onReviewer = { reviewerId = it },
                    soloSelected = choseSolo,
                    requireExplicitChoice = true,
                )
                if (showEvidence) {
                    GoalEvidenceQueryField(evidenceInput, invalid = evidenceQueries == null, onChange = { evidenceInput = it })
                }
            }
        },
    )
}

private fun BotGoalPlanDraft.needsPublicSearch(): Boolean =
    BotGoalEvidenceQueries.needed(plan.title, plan.steps, acceptance + objective + scope)

@Composable
private fun GoalPlanHandoffContextSection(context: HanaGoalPlanContext, targetLabel: String?) {
    Ui106BotDeskSurface {
        Column(
            Modifier.padding(MusePaddings.cardInner),
            verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
        ) {
            if (targetLabel == null) {
                GoalPlanSection(R.string.hana_handoff_target, context.targetAssistantName)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Text(stringResource(R.string.hana_handoff_target), style = MaterialTheme.typography.titleSmall)
                    Column(Modifier.semantics(mergeDescendants = true) {}) {
                        Text(context.targetAssistantName, style = MaterialTheme.typography.bodyMedium)
                        Text(targetLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (context.sourceText.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    val sourceLabel = if (context.sourceSeq != null && context.sourceSeq > 0L) {
                        stringResource(R.string.hana_handoff_source_label, context.sourceSeq)
                    } else {
                        stringResource(R.string.hana_handoff_source)
                    }
                    Text(sourceLabel, style = MaterialTheme.typography.titleSmall)
                    Text(
                        context.sourceText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            val shown = context.materials.take(3)
            val lines = mutableListOf<String>()
            lines.addAll(shown.map(HanaHandoffMaterial::name))
            if (context.imageCount > 0) lines += stringResource(R.string.hana_handoff_images_count, context.imageCount)
            val remaining = context.materials.size - shown.size
            if (remaining > 0) lines += stringResource(R.string.hana_handoff_material_more, remaining)
            if (lines.isNotEmpty()) GoalPlanSection(R.string.hana_handoff_materials, lines.joinToString("\n"))
        }
    }
}

@Composable
private fun GoalPlanExecutionNotice(executionState: HanaGoalExecutionState) {
    Text(
        when {
            executionState.canExecute -> stringResource(R.string.hana_goal_execution_ready)
            else -> stringResource(R.string.hana_goal_execution_background_off)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    GoalPlanPermissionNotice()
}

@Composable
private fun GoalPlanPermissionNotice() {
    Text(
        stringResource(R.string.hana_goal_execution_permission),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun GoalEvidenceQueryField(value: String, invalid: Boolean, onChange: (String) -> Unit) {
    MuseTextField(
        value = value,
        onValueChange = { onChange(it.take(BotGoalEvidenceQueries.MAX_INPUT_CHARS + 1)) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.bot98_evidence_query_label)) },
        supportingText = {
            Text(stringResource(
                if (invalid) R.string.bot98_evidence_query_error else R.string.bot98_evidence_query_help,
            ))
        },
        isError = invalid,
        maxLines = BotGoalEvidenceQueries.MAX_QUERIES,
    )
}

@Composable
private fun GoalPlanParticipants(
    teams: List<BotGoalTeamOption>,
    teamId: String?,
    team: BotGoalTeamOption?,
    reviewerId: String?,
    onTeam: (String?) -> Unit,
    onReviewer: (String) -> Unit,
    soloSelected: Boolean = teamId == null,
    requireExplicitChoice: Boolean = false,
) {
    val solo = stringResource(R.string.bot98_planview_solo)
    if (teams.isEmpty() && teamId == null && !requireExplicitChoice) {
        GoalPlanSection(R.string.bot98_planview_participants, solo)
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
        Text(stringResource(R.string.bot98_planview_participants), style = MaterialTheme.typography.titleSmall)
        Column(Modifier.selectableGroup()) {
            GoalPlanOption(solo, soloSelected) { onTeam(null) }
            teams.forEach { option -> GoalPlanOption(option.label, teamId == option.id) { onTeam(option.id) } }
        }
        if (teamId != null && team == null) {
            Text(stringResource(R.string.bot98_planview_team_unavailable), style = MaterialTheme.typography.bodyMedium)
        }
        if (team != null) {
            Text(stringResource(R.string.bot98_planview_reviewer), style = MaterialTheme.typography.titleSmall)
            Column(Modifier.selectableGroup()) {
                team.reviewers.forEach { reviewer ->
                    GoalPlanOption(reviewer.label, reviewerId == reviewer.id) { onReviewer(reviewer.id) }
                }
            }
        }
    }
}

@Composable
private fun GoalPlanOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(MusePaddings.cardInner),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) Icon(MuseIcons.check, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun GoalPlanSection(label: Int, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
        Text(stringResource(label), style = MaterialTheme.typography.titleSmall)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun BotGoalPlanDraft.localizedSnapshotText(): String = listOfNotNull(
    stringResource(R.string.bot98_planview_revision, plan.revision),
    "${stringResource(R.string.bot98_planview_objective)}\n$objective",
    "${stringResource(R.string.bot98_planview_scope)}\n$scope",
    "${stringResource(R.string.bot98_planview_steps)}\n${numbered(plan.steps)}",
    "${stringResource(R.string.bot98_planview_deliverable)}\n$deliverable",
    workspaceMarkdownPath?.let { "${stringResource(R.string.bot98_planview_workspace_path)}\n$it" },
    "${stringResource(R.string.bot98_planview_acceptance)}\n${numbered(acceptance)}",
).joinToString("\n\n")

private fun numbered(items: List<String>): String =
    items.mapIndexed { index, item -> "${index + 1}. $item" }.joinToString("\n")
