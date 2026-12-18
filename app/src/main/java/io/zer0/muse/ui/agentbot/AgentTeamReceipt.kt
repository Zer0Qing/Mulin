package io.zer0.muse.ui.agentbot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.DelegationCallReceipt
import io.zer0.ai.core.DelegationCallState
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.TeamReviewTarget
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BotTaskScheduler
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.data.agentbot.TaskRunStatus
import io.zer0.muse.data.agentbot.TeamMemberRetryProgress
import io.zer0.muse.data.agentbot.TeamMemberRetryRoute
import io.zer0.muse.data.agentbot.TeamMemberRetrySource
import io.zer0.muse.data.agentbot.TeamMemberRetryStatus
import io.zer0.muse.data.agentbot.TeamReviewStore
import io.zer0.muse.data.agentbot.TeamRunReceipt
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.LlmAggregator
import io.zer0.muse.tools.TeamDelegationHistory
import io.zer0.muse.tools.TeamReplyComparison
import io.zer0.muse.tools.TeamReplyExcerpt
import io.zer0.muse.tools.TeamReplyKey
import io.zer0.muse.tools.TeamRetrySelection
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.tools.memberReceipts
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.surface.MuseSurface
import io.zer0.muse.ui.taskcard.DelegationReceiptsCard
import io.zer0.muse.ui.taskcard.SubagentTaskDetailSheet
import io.zer0.muse.ui.taskcard.delegationReceiptModel
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.pill
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun AgentTeamReceipts(
    details: AgentBotUiState.TaskDetails,
    onOpenRetry: (TeamMemberRetryRoute, WorkflowJournal) -> Unit,
    repository: AgentBotRepository = koinInject(),
) {
    val observed = remember(details.taskId, details.originSessionId, repository) {
        repository.observeTeamReceipts(details.taskId, details.originSessionId)
    }
    val receipts by observed.collectAsStateWithLifecycle(initialValue = emptyList())
    if (receipts.isEmpty()) return

    var selected by remember(details.taskId) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(stringResource(R.string.quick_task_team_title), style = MaterialTheme.typography.titleSmall)
        receipts.forEachIndexed { index, receipt ->
            val label = stringResource(R.string.quick_task_team_attempt, receipts.size - index)
            MuseCapsuleButton(label, onClick = { selected = receipt.run.runId }, variant = IosCapsuleButtonVariant.Secondary)
        }
    }
    receipts.firstOrNull { it.run.runId == selected }?.let { receipt ->
        TeamRunReceiptDialog(
            receipt,
            details.goal,
            details.originSessionId,
            onDismiss = { selected = null },
            onOpenRetry = { route, journal ->
                selected = null
                onOpenRetry(route, journal)
            },
        )
    }
}

@Composable
internal fun TeamMemberReceiptsForTask(
    taskId: String,
    originSessionId: String,
    modifier: Modifier = Modifier,
    repository: AgentBotRepository = koinInject(),
    onOpenRetry: ((TeamMemberRetryRoute, WorkflowJournal) -> Unit)? = null,
) {
    key(taskId, originSessionId) {
        val observed = remember(repository) { repository.observeTeamReceipts(taskId, originSessionId) }
        val latest by observed.collectAsStateWithLifecycle(initialValue = emptyList())
        latest.firstOrNull()?.let { TeamMemberReceiptsForRun(it, originSessionId, modifier, onOpenRetry) }
    }
}

@Composable
internal fun ActiveTeamMemberReceipts(requestId: String, modifier: Modifier = Modifier, repository: AgentBotRepository = koinInject()) {
    key(requestId) {
        val active = remember(repository) { repository.observeActiveTeamRun(requestId) }
        val receipt by active.collectAsStateWithLifecycle(initialValue = null)
        receipt?.let {
            val states = rememberTeamMemberCalls(it, koinInject()).values.map { member ->
                member.copy(result = null, error = null, retryNodeId = null)
            }
            DelegationReceiptsCard(states, modifier)
        }
    }
}

@Composable
private fun TeamMemberReceiptsForRun(
    receipt: TeamRunReceipt,
    originSessionId: String,
    modifier: Modifier,
    onOpenRetry: ((TeamMemberRetryRoute, WorkflowJournal) -> Unit)?,
    journal: WorkflowJournal = koinInject(),
    repository: AgentBotRepository = koinInject(),
) {
    val members = rememberTeamMemberCalls(receipt, journal)
    val retry = rememberBotTeamMemberRetry(receipt, originSessionId, repository, journal)
    DelegationReceiptsCard(
        members.values.toList(),
        modifier,
        memberContent = { member ->
            member.retryNodeId?.let { node ->
                TeamMemberRetryActions(
                    node,
                    retry,
                    onOpen = onOpenRetry?.let { open -> { route -> open(route, journal) } },
                )
            }
        },
    )
}

@Composable
private fun rememberTeamMemberCalls(receipt: TeamRunReceipt, journal: WorkflowJournal): Map<String, DelegationCallReceipt> {
    val calls by produceState(emptyMap<String, DelegationCallReceipt>(), receipt, journal) {
        val requestId = receipt.run.delegationRequestId ?: return@produceState
        val history = TeamDelegationHistory(journal)
        value = try {
            val outcome = history.read(requestId)
            val terminal = outcome?.subResults.orEmpty().map { it.requestId }
                .zip(outcome?.memberReceipts().orEmpty()).toMap()
            receipt.steps.associate { step ->
                val key = TeamReplyKey.nodeRequest(requestId, step.nodeId)
                val stored = terminal[key] ?: history.read(key)
                    ?.memberReceipts(step.displayLabel, fallbackId = step.assigneeBotId)?.firstOrNull()
                val fallback = DelegationCallReceipt(
                    state = when (step.status) {
                        StepExecutionStatus.RUNNING -> DelegationCallState.RUNNING
                        StepExecutionStatus.SUCCEEDED -> DelegationCallState.COMPLETED
                        StepExecutionStatus.CANCELLED -> DelegationCallState.CANCELLED
                        StepExecutionStatus.SKIPPED -> DelegationCallState.POLICY_BLOCKED
                        else -> DelegationCallState.FAILED
                    },
                    assistantId = step.assigneeBotId,
                    assistantName = null,
                    task = step.displayLabel,
                    result = step.summary.takeIf { step.status == StepExecutionStatus.SUCCEEDED && it.isNotBlank() },
                    error = step.summary.takeIf { step.status == StepExecutionStatus.FAILED && it.isNotBlank() },
                )
                key to (stored ?: fallback)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("AgentTeamReceipt", "读取团队成员回执失败", error)
            emptyMap()
        }
    }
    return calls
}

private data class MemberReply(
    val assistantId: String,
    val assignment: String,
    val body: String,
    val threadId: String,
    val stepStatus: String,
    val call: DelegationCallReceipt?,
    val nodeId: String,
) {
    fun excerpt() = TeamReplyExcerpt(
        assistantId,
        ToolDataPrivacy.redactText(assignment),
        ToolDataPrivacy.redactText(body).take(TeamReplyComparison.MAX_REPLY_CHARS),
        originalText = body,
    )
}

private data class TeamMemberRetryActionsState(
    val status: TeamMemberRetryStatus = TeamMemberRetryStatus.Unavailable,
    val submit: ((String, String?) -> Unit)? = null,
    val takeoverCandidates: Map<String, List<String>> = emptyMap(),
    val assistantNames: Map<String, String> = emptyMap(),
)

@Composable
private fun rememberBotTeamMemberRetry(
    receipt: TeamRunReceipt,
    sessionId: String,
    repository: AgentBotRepository,
    journal: WorkflowJournal,
): TeamMemberRetryActionsState {
    val requestId = receipt.run.delegationRequestId ?: return TeamMemberRetryActionsState()
    if (!TaskRunStatus.isTerminal(receipt.run.status)) return TeamMemberRetryActionsState()
    val source = remember(receipt.run.runId, receipt.recipientId, sessionId) {
        TeamMemberRetrySource(receipt.run.parentTaskId, requestId, receipt.recipientId, sessionId, ProcessWriteGate.generation)
    }
    val scheduler: BotTaskScheduler = koinInject()
    val history = remember(journal) { TeamDelegationHistory(journal) }
    val assistantRepository: AssistantRepository = koinInject()
    val assistants by assistantRepository.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val assistantNames = remember(assistants) { assistants.associate { it.id to it.name } }
    val observed = remember(source, history, repository, scheduler) {
        repository.observeTeamMemberRetry(source, history, scheduler::isTaskActiveInMemory)
    }
    val takeoverCandidates by produceState(
        emptyMap<String, List<String>>(),
        source.taskId,
        sessionId,
        requestId,
        repository,
    ) {
        value = resultOf { repository.teamTakeoverCandidates(source.taskId, sessionId, requestId) }
            .onError { _, error -> Logger.w("AgentTeamReceipt", "Could not load takeover candidates", error) }
            .getOrNull() ?: emptyMap()
    }
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    var refresh by remember(source) { mutableIntStateOf(0) }
    val status by key(source, refresh) {
        observed.collectAsStateWithLifecycle(initialValue = TeamMemberRetryStatus.Unavailable)
    }
    var submitting by remember(source, refresh) { mutableStateOf(false) }
    val submit: ((String, String?) -> Unit)? = if (submitting) {
        null
    } else {
        submit@{ node, takeoverToAssistantId ->
            if (submitting) return@submit
            submitting = true
            coroutineScope.launch {
                val selection = TeamRetrySelection(requestId, node, takeoverToAssistantId)
                val current = repository.readTeamMemberRetry(source, history)
                val queued = if (current is TeamMemberRetryStatus.Available && node in current.nodeIds) {
                    resultOf { repository.queueTeamMemberRetry(source.taskId, sessionId, selection, source.restoreGeneration) }
                        .onError { _, error -> Logger.w("AgentTeamReceipt", "Could not queue member retry", error) }
                        .getOrNull()
                } else {
                    null
                }
                if (queued == null && repository.readTeamMemberRetry(source, history) !is TeamMemberRetryStatus.Recorded) {
                    MuseToast.show(resources.getString(R.string.delegation_retry_unavailable))
                }
                refresh++
            }
        }
    }
    return TeamMemberRetryActionsState(status, submit, takeoverCandidates, assistantNames)
}

@Composable
private fun TeamMemberRetryActions(
    nodeId: String,
    retry: TeamMemberRetryActionsState,
    onOpen: ((TeamMemberRetryRoute) -> Unit)?,
) {
    when (val status = retry.status) {
        is TeamMemberRetryStatus.Available -> {
            val submit = retry.submit
            if (nodeId in status.nodeIds && submit != null) {
                val submitAction = submit
                val candidates = retry.takeoverCandidates[nodeId].orEmpty()
                var choosing by remember(nodeId, status) { mutableStateOf(false) }
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.delegation_retry_member),
                            onClick = { submitAction(nodeId, null) },
                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                            variant = IosCapsuleButtonVariant.Secondary,
                            fillWidth = false,
                        )
                        if (candidates.isNotEmpty()) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.delegation_takeover_member),
                                onClick = { choosing = true },
                                modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                variant = IosCapsuleButtonVariant.Secondary,
                                fillWidth = false,
                            )
                        }
                    }
                    if (choosing) {
                        MuseDialog(
                            onDismissRequest = { choosing = false },
                            title = stringResource(R.string.delegation_takeover_choose),
                            content = {
                                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                    candidates.forEach { candidate ->
                                        MuseCapsuleButton(
                                            text = retry.assistantNames[candidate] ?: candidate,
                                            onClick = {
                                                choosing = false
                                                submitAction(nodeId, candidate)
                                            },
                                            modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                                            variant = IosCapsuleButtonVariant.Secondary,
                                            fillWidth = true,
                                        )
                                    }
                                }
                            },
                            dismissText = stringResource(R.string.common_close),
                        )
                    }
                }
            }
        }
        is TeamMemberRetryStatus.Recorded -> if (status.route.nodeId == nodeId) {
            val text = when (status.progress) {
                TeamMemberRetryProgress.ACCEPTED -> R.string.delegation_member_retry_accepted
                TeamMemberRetryProgress.PROCESSING -> R.string.delegation_member_retry_processing
                TeamMemberRetryProgress.UNCONFIRMED -> R.string.delegation_member_retry_unconfirmed
                TeamMemberRetryProgress.COMPLETED -> R.string.delegation_member_retry_completed
                TeamMemberRetryProgress.FAILED -> R.string.delegation_member_retry_failed
            }
            Text(
                text = stringResource(text),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (onOpen != null) {
                val open = onOpen
                MuseCapsuleButton(
                    text = stringResource(R.string.delegation_member_retry_open),
                    onClick = { open(status.route) },
                    modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    variant = IosCapsuleButtonVariant.Secondary,
                    fillWidth = false,
                )
            }
        }
        TeamMemberRetryStatus.Unavailable -> Unit
    }
}

@Composable
private fun TeamRunReceiptDialog(
    receipt: TeamRunReceipt,
    goal: String,
    originSessionId: String,
    onDismiss: () -> Unit,
    onOpenRetry: (TeamMemberRetryRoute, WorkflowJournal) -> Unit,
    repository: AgentBotRepository = koinInject(),
    dm: AgentDmRepository = koinInject(),
    assistants: AssistantRepository = koinInject(),
    reviewer: LlmAggregator = koinInject(),
    settings: SettingsRepository = koinInject(),
    journal: WorkflowJournal = koinInject(),
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val names by assistants.observeAll.collectAsStateWithLifecycle(initialValue = emptyList())
    val review by settings.teamReviewSettingsFlow.collectAsStateWithLifecycle(initialValue = null)
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val calls = rememberTeamMemberCalls(receipt, journal)
    val retry = rememberBotTeamMemberRetry(receipt, originSessionId, repository, journal)
    val members by produceState(emptyList<MemberReply>(), receipt, calls) {
        val requestId = receipt.run.delegationRequestId ?: return@produceState
        value = receipt.steps.map { step ->
            val key = TeamReplyKey.nodeRequest(requestId, step.nodeId)
            val call = calls[key]
            val reply = try {
                dm.getTeamReply(key, step.assigneeBotId, receipt.recipientId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("AgentTeamReceipt", "读取团队回信失败", error)
                null
            }
            MemberReply(
                step.assigneeBotId, call?.task ?: step.displayLabel,
                reply ?: call?.result ?: call?.error ?: step.summary, step.childThreadId, step.status, call, step.nodeId,
            )
        }
    }
    val successful = remember(members) {
        members.filter {
            it.stepStatus == StepExecutionStatus.SUCCEEDED && it.body.isNotBlank() &&
                it.assistantId.isNotBlank()
        }.distinctBy { it.assistantId }.take(TeamReplyComparison.MAX_REPLIES)
    }
    val excerpts = remember(successful) { successful.map(MemberReply::excerpt) }
    val digest = remember(receipt.run.runId, excerpts, goal) {
        val source = buildString {
            append(receipt.run.runId)
            append(TeamReplyComparison.prompt(excerpts, goal))
            excerpts.forEach {
                append(it.assistantId)
                append(Hashing.sha256Hex(it.originalText))
            }
        }
        Hashing.sha256Hex(source.encodeToByteArray())
    }
    val runId = receipt.run.runId
    val store = remember(context) { TeamReviewStore(context) }
    var comparison by remember(digest) { mutableStateOf<TeamReplyComparison?>(null) }
    var comparing by remember(digest) { mutableStateOf(false) }
    var compareFailed by remember(digest) { mutableStateOf(false) }
    var openReply by remember(receipt.run.runId) { mutableStateOf<MemberReply?>(null) }
    val stored by produceState<Pair<String, TeamReplyComparison?>?>(null, runId, digest) {
        val saved = try {
            store.get(runId, digest, excerpts)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("AgentTeamReceipt", "读取回信比较失败", error)
            null
        }
        value = digest to saved
    }
    val result = comparison ?: stored?.takeIf { it.first == digest }?.second
    fun compare(target: TeamReviewTarget) {
        if (comparing) return
        comparing = true
        compareFailed = false
        coroutineScope.launch {
            try {
                val answer = reviewer.compareTeamReplies(excerpts, ToolDataPrivacy.redactText(goal), target)
                comparison = answer
                compareFailed = answer == null
                if (answer != null) store.save(runId, digest, answer)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("AgentTeamReceipt", "保存回信比较失败", error)
                compareFailed = comparison == null
            } finally {
                comparing = false
            }
        }
    }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.quick_task_team_title),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Surface(
                    shape = MuseShapes.pill,
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                ) {
                    Text(
                        text = teamRunStatus(receipt.run.status),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = MuseSpacing.sm, vertical = MuseSpacing.xxs),
                    )
                }
                if (result != null) {
                    TeamComparisonContent(result, successful, onOpenReply = { openReply = it })
                } else if (comparing) {
                    Text(
                        text = stringResource(R.string.quick_task_team_comparing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (review?.enabled == true && stored?.first == digest &&
                    successful.size >= 2 && TaskRunStatus.isTerminal(receipt.run.status)
                ) {
                    val target = review?.target
                    if (target == null) {
                        Text(
                            text = stringResource(R.string.quick_task_team_review_unavailable),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.quick_task_team_model_info, target.providerName, target.modelName),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.quick_task_team_compare),
                            onClick = { compare(target) },
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Compact,
                            fillWidth = false,
                        )
                    }
                }
                if (compareFailed) {
                    Text(
                        text = stringResource(R.string.quick_task_team_compare_failed),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(stringResource(R.string.quick_task_team_reply), style = MaterialTheme.typography.titleSmall)
                members.forEach { member ->
                    val name = member.call?.assistantName ?: names.firstOrNull { it.id == member.assistantId }?.name
                        ?: stringResource(R.string.subagent_task_detail_assistant)
                    MuseSurface(
                        shape = MuseShapes.large,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = name,
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = if (member.call?.executionUncertain == true) {
                                        stringResource(R.string.delegation_outcome_unconfirmed)
                                    } else {
                                        stepRunStatus(member.stepStatus)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (member.assignment.isNotBlank()) {
                                Text(
                                    text = member.assignment,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            member.call?.let { call ->
                                val providerId = call.actualRequest?.providerId ?: call.expectedProviderId
                                val provider = providers.firstOrNull { it.id == providerId }?.displayName
                                delegationReceiptModel(call, provider)?.let { model ->
                                    Text(model, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            if (member.body.isNotBlank() || member.threadId.isNotBlank()) {
                                val action = if (member.stepStatus == StepExecutionStatus.FAILED) {
                                    stringResource(R.string.delegation_reply_open_reason)
                                } else {
                                    stringResource(R.string.quick_task_team_open_reply, name)
                                }
                                MuseTextAction(
                                    text = action,
                                    onClick = { openReply = member },
                                )
                            }
                            TeamMemberRetryActions(member.nodeId, retry, onOpen = { onOpenRetry(it, journal) })
                        }
                    }
                }
            }
        },
        dismissText = stringResource(R.string.common_close),
    )
    openReply?.let { reply ->
        if (reply.body.isBlank() && reply.threadId.isNotBlank()) {
            SubagentTaskDetailSheet(reply.threadId, reply.assistantId, originSessionId) { openReply = null }
        } else {
            MuseDialog(
                onDismissRequest = { openReply = null },
                title = stringResource(R.string.quick_task_team_reply),
                content = { SelectionContainer { Text(reply.body) } },
                dismissText = stringResource(R.string.common_close),
            )
        }
    }
}

@Composable
private fun TeamComparisonContent(comparison: TeamReplyComparison, replies: List<MemberReply>, onOpenReply: (MemberReply) -> Unit) {
    comparison.findings.groupBy { it.kind }.forEach { (kind, findings) ->
        val resource = when (kind) {
            TeamReplyComparison.Kind.AGREEMENT -> R.string.quick_task_team_agreement
            TeamReplyComparison.Kind.DISAGREEMENT -> R.string.quick_task_team_disagreement
            TeamReplyComparison.Kind.UNVERIFIED -> R.string.quick_task_team_unresolved
        }
        Text(stringResource(resource), style = MaterialTheme.typography.titleSmall)
        findings.forEach { finding ->
            Text(finding.summary)
            finding.sources.forEach { quote ->
                val reply = replies.getOrNull(quote.reply - 1)
                if (reply != null) {
                    MuseCapsuleButton(quote.text, onClick = { onOpenReply(reply) }, variant = IosCapsuleButtonVariant.Secondary)
                }
            }
        }
    }
}

@Composable
private fun teamRunStatus(status: String): String = stringResource(
    when (status) {
        TaskRunStatus.COMPLETED -> R.string.agent_history_run_execution_ended
        TaskRunStatus.PARTIAL -> R.string.delegation_reply_partial_title
        TaskRunStatus.WAITING_APPROVAL -> R.string.agent_bot_status_waiting_approval
        TaskRunStatus.WAITING_USER -> R.string.agent_bot_status_needs_user
        TaskRunStatus.WAITING_RESOURCE -> R.string.agent_bot_status_waiting_resource
        TaskRunStatus.RUNNING, TaskRunStatus.QUEUED -> R.string.agent_bot_status_running
        TaskRunStatus.FAILED -> R.string.agent_bot_status_failed
        TaskRunStatus.CANCELLED -> R.string.agent_bot_status_cancelled
        else -> R.string.quick_task_needs_check
    },
)

@Composable
private fun stepRunStatus(status: String): String = stringResource(
    when (status) {
        StepExecutionStatus.SUCCEEDED -> R.string.common_done
        StepExecutionStatus.RUNNING -> R.string.agent_bot_status_running
        StepExecutionStatus.CANCELLED -> R.string.agent_bot_status_cancelled
        StepExecutionStatus.SKIPPED -> R.string.quick_task_team_skipped
        StepExecutionStatus.FAILED -> R.string.agent_bot_status_failed
        else -> R.string.quick_task_needs_check
    },
)
