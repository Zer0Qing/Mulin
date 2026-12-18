package io.zer0.muse.data.agentbot

import android.content.Context
import io.zer0.ai.ProviderConfigStore
import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.tools.BotGoalDispatchGate
import io.zer0.muse.tools.BotGoalEvidenceAuthorization
import io.zer0.muse.tools.BotGoalEvidenceCollector
import io.zer0.muse.tools.BotGoalEvidenceGap
import io.zer0.muse.tools.BotGoalReviewVerdict
import io.zer0.muse.tools.BotGoalTeamExecution
import io.zer0.muse.tools.BotGoalTeamOutput
import io.zer0.muse.tools.DelegationContract.DelegationRequest
import io.zer0.muse.tools.DelegationContract.DelegationResult
import io.zer0.muse.tools.DelegationOrigin
import io.zer0.muse.tools.DelegationTaskContext
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolPermissionResolver
import io.zer0.muse.tools.ToolSchemaRules
import io.zer0.muse.tools.ToolDataPrivacy
import io.zer0.muse.tools.WorkspaceDocumentTool
import io.zer0.muse.tools.WorkspaceTool
import io.zer0.muse.tools.botGoalReviewRouteKey
import io.zer0.muse.tools.executionMemberIds
import io.zer0.muse.tools.resolveBotGoalModelRoute
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
internal data class BotGoalTeamSettlement(
    val decision: ReviewDecision,
    val reviewDigest: String = "",
    val reviewerId: String? = null,
    val resource: BotGoalFileDelivery.Prepared? = null,
    val reviewerRoute: String? = null,
    val contentHash: String,
    val markdown: String,
)

internal class BotGoalRunCoordinator(
    private val repository: AgentBotRepository,
    private val context: Context?,
    private val config: Flow<MultiAgentConfig>?,
    private val models: ProviderConfigStore?,
    private val assistants: AssistantRepository?,
    private val policies: ToolConfigStore?,
    private val delegate: (suspend (DelegationRequest) -> DelegationResult)?,
    private val files: BotGoalFileDelivery,
    private val pendingSteering: (BotTaskEntity, Long) -> Boolean,
) {
    suspend fun runTeam(
        task: BotTaskEntity,
        run: TaskRunEntity,
        accepted: AcceptedBotGoalPlan,
        generation: Long,
        steer: suspend () -> List<String>,
    ) {
        val output = executeTeam(task, run, accepted, generation, steer)
        val markdown = output?.markdown.orEmpty()
        val settlement = prepare(task, run, accepted, markdown, output)
        settle(task, run, accepted, markdown, settlement, generation)
    }

    fun needsFileReview(task: BotTaskEntity, accepted: AcceptedBotGoalPlan): Boolean =
        accepted.workspaceMarkdownPath != null || BotGoalFileDelivery.isWorkspaceMarkdownRequested(task.goal)

    suspend fun runSingleFile(
        task: BotTaskEntity,
        run: TaskRunEntity,
        accepted: AcceptedBotGoalPlan,
        candidate: String,
        generation: Long,
    ) {
        val markdown = ToolDataPrivacy.redactText(candidate.trim()).takeIf(::hasMarkdownBody).orEmpty()
        val settlement = prepare(task, run, accepted, markdown, null)
        settle(task, run, accepted, markdown, settlement, generation)
    }

    suspend fun recover(task: BotTaskEntity, run: TaskRunEntity, markdown: String, generation: Long): Boolean {
        val accepted = repository.loadAcceptedGoalPlan(task) ?: return false
        val settled = loadSettlement(task, run) ?: return false
        if (settled.markdown != markdown || settled.contentHash != Hashing.sha256Hex(markdown)) return false
        commit(task, run, accepted, markdown, settled, generation)
        return true
    }

    suspend fun resumeSettlement(
        task: BotTaskEntity,
        run: TaskRunEntity,
        accepted: AcceptedBotGoalPlan,
        generation: Long,
    ): Boolean {
        val settlement = loadSettlement(task, run) ?: return false
        if (settlement.contentHash != Hashing.sha256Hex(settlement.markdown)) return false
        settle(task, run, accepted, settlement.markdown, settlement, generation)
        return true
    }

    private suspend fun loadSettlement(task: BotTaskEntity, run: TaskRunEntity): BotGoalTeamSettlement? {
        val receipt = repository.loadGoalPlanReceipt(task, run, FINAL_RECEIPT) ?: return null
        return resultOf { AppJson.decodeFromString(BotGoalTeamSettlement.serializer(), receipt) }
            .onError { _, cause -> Logger.w("BotGoalRunCoordinator", "Invalid final goal receipt", cause) }
            .getOrNull()
    }

    private suspend fun executeTeam(
        task: BotTaskEntity,
        run: TaskRunEntity,
        accepted: AcceptedBotGoalPlan,
        generation: Long,
        steer: suspend () -> List<String>,
    ): BotGoalTeamOutput? {
        val execute = delegate ?: return null
        val target = accepted.target ?: return null
        val reviewer = accepted.reviewerId ?: return null
        val origin = accepted.origin
        val policy = policies?.getConfiguredPolicy("delegate_agent")
        val allowed: suspend (String?) -> Boolean = { member ->
            repository.mayExecuteGoalPlan(task, run, generation) && teamAuthorized(task, accepted, member)
        }
        if (!allowed(reviewer)) return null
        val execution = BotGoalTeamExecution(
            plan = accepted.plan,
            runId = run.runId,
            reviewerId = reviewer,
            reviewCriteria = accepted.reviewCriteria,
            dispatch = BotGoalDispatchGate(
                awaitPermit = { repository.awaitGoalPlanPermit(task, run, generation) && allowed(null) },
                mayDispatch = {
                    allowed(null) && repository.mayWriteGoalRequest(task, run, generation)
                },
            ),
            permit = {
                repository.awaitGoalPlanPermit(task, run, generation) && allowed(null)
            },
            read = { key -> repository.loadGoalPlanReceipt(task, run, key) },
            write = { key, body -> repository.recordGoalPlanReceipt(task, run, generation, key, body) },
            progress = { index, state, receiptId, detail ->
                repository.recordGoalPlanStep(task, run, generation, index, state, receiptId, detail?.let(ToolDataPrivacy::redactText))
            },
            steer = steer,
            pendingSteering = { pendingSteering(task, generation) },
            conclusionLabel = context?.getString(R.string.bot98_goalrun_conclusion) ?: "Review conclusion",
        )
        val authorization = DelegationTaskContext(task.taskId, run.runId, run.taskRevision, origin.sessionId, allowed)
        val publicEvidence = BotGoalEvidenceAuthorization(accepted.publicEvidenceQueries) {
            allowed(null) && repository.goalPlanControl(task) == BotGoalControlState.RUNNING
        }
        val result = withContext(execution + authorization + publicEvidence) {
            execute(
                DelegationRequest(
                    requestId = "goal-${run.runId}",
                    task = task.goal,
                    targetType = target.type,
                    targetId = target.id,
                    parentSessionId = origin.sessionId,
                    access = "read",
                    callerAssistantId = task.botId,
                    label = target.label,
                    expectedTeamRevision = target.teamRevision,
                    requireApproval = policy == ToolApprovalPolicy.ASK_EVERY_TIME,
                    origin = DelegationOrigin(
                        surface = DelegationOrigin.Surface.AGENT,
                        sessionId = origin.sessionId,
                        assistantId = origin.botId,
                        turnId = origin.turnId,
                        anchorMessageId = origin.messageId,
                        runId = run.runId,
                        branchId = origin.branchId,
                    ),
                    metadata = DelegationRequest.RequestMetadata(
                        originBotId = origin.botId,
                        originTurnId = origin.turnId,
                        originBranchId = origin.branchId,
                        originSpaceId = origin.spaceId,
                        originMessageId = origin.messageId,
                    ),
                ),
            )
        }
        if (result.resultText.isBlank() || !allowed(reviewer)) return null
        return resultOf { AppJson.decodeFromString(BotGoalTeamOutput.serializer(), result.resultText) }
            .onError { _, cause -> Logger.w("BotGoalRunCoordinator", "Invalid team completion", cause) }
            .getOrNull()
            ?.takeIf {
                result.success == (it.verdict == BotGoalReviewVerdict.ACCEPT) &&
                    ((it.verdict == BotGoalReviewVerdict.REJECT) == (it.rejection != null)) &&
                    it.reviewDigest.isNotBlank() && (!result.success || it.markdown.isNotBlank()) &&
                    reviewerRoute(reviewer) == it.reviewerRoute
            }
    }

    private suspend fun prepare(
        task: BotTaskEntity,
        run: TaskRunEntity,
        accepted: AcceptedBotGoalPlan,
        markdown: String,
        output: BotGoalTeamOutput?,
    ): BotGoalTeamSettlement {
        val team = accepted.target != null
        val path = accepted.workspaceMarkdownPath
        val contentReady = markdown.isNotBlank() && (!team || output?.verdict == BotGoalReviewVerdict.ACCEPT)
        val resource = if (contentReady && path != null && canWriteFile(task.botId, path)) {
            val preparation = files.prepare(task, run, path, markdown)
            (preparation as? BotGoalFileDelivery.Preparation.Ready)?.file
        } else {
            null
        }
        val success = contentReady && (!needsFileReview(task, accepted) || resource != null)
        val evidenceGap = if (team && output == null) {
            val receipt = repository.loadGoalPlanReceipt(task, run, BotGoalEvidenceCollector.GAP_RECEIPT)
            BotGoalEvidenceGap.entries.firstOrNull { it.name == receipt }
        } else {
            null
        }
        val summary = when {
            output?.verdict == BotGoalReviewVerdict.REJECT && output.rejection != null -> {
                val reason = ToolDataPrivacy.redactText(output.rejection.reason)
                val remedy = ToolDataPrivacy.redactText(output.rejection.remedy)
                listOf(reason, remedy).joinToString("\n\n")
            }
            evidenceGap != null -> evidenceGapSummary(evidenceGap)
            resource != null -> BotGoalFileDelivery.savedSummary(context, resource.path)
            success -> markdown
            needsFileReview(task, accepted) -> BotGoalFileDelivery.blockedSummary(context, markdown.take(4_000))
            else -> context?.getString(R.string.bot98_goalrun_verify) ?: "The result needs verification."
        }
        return BotGoalTeamSettlement(
            decision = decision(task, run, success, summary, resource, rejected = output?.rejection != null),
            reviewDigest = output?.reviewDigest.orEmpty(),
            reviewerId = accepted.reviewerId,
            reviewerRoute = output?.reviewerRoute,
            resource = resource,
            contentHash = Hashing.sha256Hex(markdown),
            markdown = markdown,
        )
    }

    private fun evidenceGapSummary(gap: BotGoalEvidenceGap): String {
        val resource = when (gap) {
            BotGoalEvidenceGap.APPROVAL -> R.string.bot98_evidence_approval_gap
            BotGoalEvidenceGap.UNAVAILABLE -> R.string.bot98_evidence_unavailable
            BotGoalEvidenceGap.NO_RESULTS -> R.string.bot98_evidence_no_results
        }
        return context?.getString(resource) ?: "Public evidence is missing. Provide a source for the facts that need checking."
    }

    private suspend fun settle(
        task: BotTaskEntity,
        run: TaskRunEntity,
        accepted: AcceptedBotGoalPlan,
        markdown: String,
        settlement: BotGoalTeamSettlement,
        generation: Long,
    ) {
        val encoded = AppJson.encodeToString(BotGoalTeamSettlement.serializer(), settlement)
        if (!repository.recordGoalPlanReceipt(task, run, generation, FINAL_RECEIPT, encoded)) {
            repository.reconcileInterruptedRun(run, generation, "goal_settlement_unavailable")
            return
        }
        while (repository.awaitGoalPlanPermit(task, run, generation)) {
            if (repository.finishExecution(task.taskId, run.runId, run.taskRevision, markdown, generation)) {
                commit(task, run, accepted, markdown, settlement, generation)
                return
            }
            if (repository.goalPlanControl(task) == BotGoalControlState.RUNNING) break
        }
        repository.reconcileInterruptedRun(run, generation, "goal_settlement_unavailable")
    }

    private suspend fun commit(
        task: BotTaskEntity,
        run: TaskRunEntity,
        accepted: AcceptedBotGoalPlan,
        markdown: String,
        settlement: BotGoalTeamSettlement,
        generation: Long,
    ) {
        val decision = settlement.decision
        val transition = when (decision.disposition) {
            ReviewDisposition.ACCEPT -> BotTaskStatusMachine.Event.REVIEW_ACCEPT
            ReviewDisposition.REJECT -> BotTaskStatusMachine.Event.REVIEW_FAIL
            else -> BotTaskStatusMachine.Event.REVIEW_NEEDS_USER
        }
        val reviewer = accepted.reviewerId
        val file = settlement.resource
        suspend fun publicationCurrent(): Boolean =
            mayCommit(task, accepted, generation) && !pendingSteering(task, generation) &&
                (reviewer == null || settlement.reviewerId == reviewer && settlement.reviewDigest.isNotBlank() &&
                    teamAuthorized(task, accepted, reviewer) && reviewerRoute(reviewer) == settlement.reviewerRoute)

        val result = repository.commitReview(task.taskId, run.runId, run.taskRevision, transition, decision.encode()) {
            if (!decision.publicationAllowed) {
                !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
                    (markdown.isBlank() && decision.disposition != ReviewDisposition.REJECT || publicationCurrent())
            } else if (!publicationCurrent()) {
                false
            } else if (file == null) {
                !needsFileReview(task, accepted)
            } else {
                val allowed = file.path == accepted.workspaceMarkdownPath && canWriteFile(task.botId, file.path)
                if (allowed) repository.recordFileDevice(task, run, file.stagedId, DeviceReceiptPhase.PREPARED, generation)
                val saved = allowed && files.writeAndVerify(task, run, file, markdown) {
                    publicationCurrent() && canWriteFile(task.botId, file.path)
                }
                val phase = when {
                    saved -> DeviceReceiptPhase.ENDED
                    allowed -> DeviceReceiptPhase.INTERRUPTED
                    else -> DeviceReceiptPhase.BLOCKED
                }
                repository.recordFileDevice(task, run, file.stagedId, phase, generation)
                saved
            }
        }
        when (result) {
            AgentBotRepository.ReviewCommitResult.COMMITTED, AgentBotRepository.ReviewCommitResult.ALREADY_COMMITTED -> {
                if (file != null) files.discard(file)
            }
            AgentBotRepository.ReviewCommitResult.EFFECT_REJECTED -> {
                val notice = context?.getString(R.string.bot98_goalrun_verify) ?: "The result needs verification."
                val summary = if (file != null && publicationCurrent()) {
                    listOf(notice, markdown.take(4_000)).filter(String::isNotBlank).joinToString("\n\n")
                } else {
                    notice
                }
                val blocked = decision(task, run, false, summary, null)
                repository.commitReview(
                    task.taskId, run.runId, run.taskRevision, BotTaskStatusMachine.Event.REVIEW_NEEDS_USER, blocked.encode(),
                ) { !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation }
            }
            AgentBotRepository.ReviewCommitResult.STALE -> Unit
        }
    }

    private suspend fun mayCommit(task: BotTaskEntity, accepted: AcceptedBotGoalPlan, generation: Long): Boolean =
        !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation &&
            repository.loadAcceptedGoalPlan(task) == accepted &&
            repository.goalPlanControl(task) == BotGoalControlState.RUNNING

    internal suspend fun canWriteFile(botId: String, path: String): Boolean {
        val configured = policies ?: return false
        val settings = models as? SettingsRepository ?: return false
        val assistant = assistants?.getById(botId)?.takeIf { it.enabled } ?: return false
        val criteria = ToolSchemaRules.criteriaFor(assistant)
        val mode = settings.defaultSessionPermissionModeFlow.first()
        return listOf(WorkspaceTool.NAME_WRITE, WorkspaceDocumentTool.NAME).all { tool ->
            ToolSchemaRules.localSelected(tool, criteria) &&
                ToolPermissionResolver.resolve(tool, null, mode, configured.getConfiguredPolicy(tool), mapOf("path" to path)) ==
                ToolApprovalState.Auto
        }
    }

    private suspend fun teamAuthorized(task: BotTaskEntity, accepted: AcceptedBotGoalPlan, member: String?): Boolean {
        val target = accepted.target ?: return false
        val reviewer = accepted.reviewerId ?: return false
        val settings = config?.first() ?: return false
        val team = settings.teams.firstOrNull { it.id == target.id } ?: return false
        if (target.type != DelegationRequest.TargetType.TEAM || !target.matches(settings) ||
            policies?.getConfiguredPolicy("delegate_agent") == ToolApprovalPolicy.ALWAYS_DENY ||
            reviewer == task.botId || reviewer !in team.memberIds ||
            team.workflow?.nodes.orEmpty().any { it.assistantId == reviewer }
        ) return false
        val sources = team.executionMemberIds().toSet() - reviewer
        return (member == null || member == reviewer || member in sources) && sources.isNotEmpty() &&
            (sources + reviewer).all { id ->
                id != task.botId && assistants?.getById(id)?.enabled == true && repository.getBinding(id)?.enabled != false
            }
    }

    internal suspend fun hasGoalReviewerRoute(reviewerId: String): Boolean = reviewerRoute(reviewerId) != null

    private suspend fun reviewerRoute(reviewer: String): String? {
        val settings = models as? SettingsRepository ?: return null
        val assistant = assistants?.getById(reviewer)?.takeIf { it.enabled } ?: return null
        val route = resolveBotGoalModelRoute(assistant, settings) ?: return null
        return botGoalReviewRouteKey(reviewer, route.provider, route.model.id)
    }

    private fun decision(
        task: BotTaskEntity,
        run: TaskRunEntity,
        success: Boolean,
        summary: String,
        resource: BotGoalFileDelivery.Prepared?,
        rejected: Boolean = false,
    ) = ReviewDecision(
        disposition = when {
            success -> ReviewDisposition.ACCEPT
            rejected -> ReviewDisposition.REJECT
            else -> ReviewDisposition.NEEDS_USER
        },
        publicationAllowed = success,
        finalState = when {
            success -> BotTaskStatus.SUCCEEDED
            rejected -> BotTaskStatus.FAILED
            else -> BotTaskStatus.NEEDS_USER
        },
        userVisibleSummary = summary,
        publicationKey = PublicationService.publicationKeyFor(task.taskId, run.runId, run.taskRevision),
        taskRevision = run.taskRevision,
        candidateRefs = listOfNotNull(resource?.path),
        candidateContentHashes = resource?.let { mapOf(it.path to it.sha256) }.orEmpty(),
        generatedFileRefs = setOfNotNull(resource?.path),
    )

    companion object {
        const val FINAL_RECEIPT = "team-final"

        internal fun hasMarkdownBody(markdown: String): Boolean {
            val lines = markdown.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            return markdown.length in 1..48_000 && lines.firstOrNull()?.startsWith("# ") == true &&
                lines.drop(1).any { !it.startsWith('#') && it.length >= 24 }
        }
    }
}
