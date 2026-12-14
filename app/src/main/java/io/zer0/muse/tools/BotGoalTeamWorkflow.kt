package io.zer0.muse.tools

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.agentbot.BotGoalPlan
import io.zer0.muse.data.agentbot.BotGoalStepState
import io.zer0.muse.tools.DelegationContract.DelegationRequest
import io.zer0.muse.tools.DelegationContract.DelegationResult
import io.zer0.muse.tools.DelegationContract.TeamWorkflow
import io.zer0.muse.tools.DelegationContract.TeamWorkflowNode
import kotlinx.serialization.Serializable
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class BotGoalTeamExecution(
    val plan: BotGoalPlan,
    val runId: String,
    val reviewerId: String,
    val reviewCriteria: List<String>,
    val dispatch: BotGoalDispatchGate,
    val permit: suspend () -> Boolean,
    val read: suspend (String) -> String?,
    val write: suspend (String, String) -> Boolean,
    val progress: suspend (Int, BotGoalStepState, String, String?) -> Boolean,
    val steer: suspend () -> List<String>,
    val pendingSteering: suspend () -> Boolean,
    val conclusionLabel: String,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<BotGoalTeamExecution>
}

internal data class BotGoalTeamHooks(
    val permit: suspend () -> Boolean,
    val recordSkip: suspend (TeamWorkflowNode, BotGoalSkipCause, Map<String, DelegationResult>) -> Boolean,
    val completeCondition: suspend (String, List<io.zer0.ai.core.UIMessage>) -> String?,
)

@Serializable
internal enum class BotGoalSkipCause { CONDITION_FALSE, PREREQUISITE_SKIPPED }

@Serializable
internal data class BotGoalRejection(val reason: String, val remedy: String)

@Serializable
internal data class BotGoalTeamOutput(
    val reviewDigest: String,
    val reviewerRoute: String,
    val markdown: String,
    val verdict: BotGoalReviewVerdict = BotGoalReviewVerdict.ACCEPT,
    val rejection: BotGoalRejection? = null,
)

internal data class BotGoalTeamGraph(
    val nodes: List<TeamWorkflowNode>,
    val stepIndices: Map<String, List<Int>>,
    val criteria: List<String>,
) {
    fun affectedBy(returned: Set<String>): Set<String> {
        val affected = returned.toMutableSet()
        do {
            val downstream = nodes.filter { it.id !in affected && it.dependsOn.any(affected::contains) }
            affected.addAll(downstream.map(TeamWorkflowNode::id))
        } while (downstream.isNotEmpty())
        return affected
    }

    companion object {
        fun build(team: AgentTeam, owner: String, reviewer: String, plan: BotGoalPlan, criteria: List<String>): BotGoalTeamGraph? {
            if (reviewer == owner || reviewer !in team.memberIds || plan.steps.isEmpty() || plan.steps.size > 12) return null
            val configured = team.workflow?.nodes.orEmpty()
            val members = team.memberIds.distinct().filter { it != reviewer && it != owner }
            val skeleton = configured.ifEmpty {
                if (members.isEmpty()) return null
                plan.steps.mapIndexed { index, _ ->
                    TeamWorkflowNode(
                        id = "step-${index + 1}",
                        assistantId = members[index % members.size],
                        mode = TeamWorkflowNode.Mode.PARALLEL,
                    )
                }
            }
            val ids = skeleton.map(TeamWorkflowNode::id).toSet()
            if (skeleton.size > 12 || skeleton.size != ids.size || skeleton.any {
                    it.id.isBlank() || it.assistantId == reviewer || it.assistantId == owner ||
                        it.assistantId.isBlank() || it.dependsOn.any { dependency -> dependency !in ids }
                }
            ) return null
            val stepIndices = skeleton.mapIndexed { index, node ->
                node.id to plan.steps.indices.filter { it % skeleton.size == index }
            }.toMap()
            val nodes = skeleton.map { node ->
                val assigned = stepIndices.getValue(node.id).map(plan.steps::get)
                node.copy(
                    taskTemplate = listOf(node.taskTemplate, assigned.joinToString("\n")).filter(String::isNotBlank).joinToString("\n"),
                )
            }
            return BotGoalTeamGraph(nodes, stepIndices, criteria.ifEmpty { plan.steps }.distinct())
        }
    }
}

internal class BotGoalTeamWorkflow(
    private val goal: BotGoalTeamExecution,
    private val graph: BotGoalTeamGraph,
    private val parent: DelegationRequest,
    private val history: TeamDelegationHistory,
    private val authorized: suspend (String?) -> Boolean,
    private val memberReply: suspend (String, String) -> String?,
    private val reviewerRoute: suspend () -> String?,
    private val reviewText: suspend (String, String) -> String?,
    private val checkPublicEvidence: suspend (List<String>, BotGoalReviewDecision) -> Boolean = { _, _ -> true },
) {
    private sealed interface NodeReceipt {
        val result: DelegationResult
        val state: BotGoalStepState

        data class Candidate(val evidence: BotGoalReviewCandidate, override val result: DelegationResult) : NodeReceipt {
            override val state = BotGoalStepState.REVIEWING
        }

        data class Skipped(val evidence: BotGoalReviewSkip) : NodeReceipt {
            override val state = BotGoalStepState.SKIPPED
            override val result = DelegationResult(evidence.attemptId, success = true)
        }
    }

    @Serializable
    private data class MemberIntent(val inputDigest: String, val assignment: String)

    suspend fun execute(
        runRound: suspend (
            TeamWorkflow, String, String, Map<String, TeamReusedMember>,
            suspend (TeamWorkflowNode, BotGoalSkipCause, Map<String, DelegationResult>) -> Boolean,
            suspend (DelegationRequest) -> DelegationResult,
        ) -> DelegationResult,
        runMember: suspend (DelegationRequest) -> DelegationResult,
    ): BotGoalTeamOutput? {
        if (!goal.permit() || !hasAuthority()) return null
        val route = reviewerRoute() ?: return null
        if (!goal.write("reviewer-route", route)) return null
        var previous = emptyMap<String, NodeReceipt>()
        var repair = emptyMap<String, String>()
        for (round in 0..BotGoalReviewer.MAX_REWORK_ROUNDS) {
            if (!goal.permit() || !hasAuthority() || reviewerRoute() != route) return null
            val active = if (round == 0) graph.nodes.map(TeamWorkflowNode::id).toSet() else graph.affectedBy(repair.keys)
            val roundId = "${parent.requestId}-r$round"
            val journalId = "goal-${goal.runId}-r$round"
            val retained = previous.filterKeys { it !in active }
            val nodes = graph.nodes.map { node ->
                val repairReason = repair[node.id]
                when {
                    repairReason != null -> node.copy(taskTemplate = "${node.taskTemplate}\n\nReview returned this step: $repairReason")
                    round != 0 && node.id in active -> node.copy(taskTemplate = "${node.taskTemplate}\n\nRecheck against the revised prerequisite.")
                    else -> node
                }
            }
            val recovered = mutableMapOf<String, NodeReceipt>()
            for (node in nodes.filter { it.id in active }) {
                val attempt = TeamReplyKey.nodeRequest(roundId, node.id)
                val key = nodeKey(round, node)
                val prior = loadReceipt(node, attempt, key)
                if (prior == null) {
                    if (goal.read("$key-intent") != null || goal.read("$key-skip") != null) return null
                    continue
                }
                if (!verifyReceipt(node, prior) || !projectReceipt(node.id, prior)) return null
                recovered[node.id] = prior
            }
            val reused = (retained + recovered).mapValues { (_, receipt) ->
                TeamReusedMember(receipt.result, if (receipt is NodeReceipt.Skipped) "skipped" else "success")
            }
            val outcome = runRound(
                TeamWorkflow(nodes = nodes),
                roundId,
                journalId,
                reused,
                { node, cause, prerequisites -> recordSkip(node, roundId, round, cause, prerequisites) },
            ) { request -> executeMember(nodes, roundId, round, request, runMember) }
            if (!goal.permit() || !hasAuthority() || goal.pendingSteering() || !outcome.success) return null
            val receipts = collectReceipts(nodes, roundId, round, retained) ?: return null
            val candidates = receipts.mapNotNull { (id, receipt) ->
                (receipt as? NodeReceipt.Candidate)?.let { id to it }
            }.toMap()
            val skipped = receipts.values.filterIsInstance<NodeReceipt.Skipped>().map(NodeReceipt.Skipped::evidence)
            val binding = BotGoalReviewBinding(goal.runId, goal.plan.revision, round, goal.reviewerId, graph.criteria, skipped)
            val evidence = candidates.values.map(NodeReceipt.Candidate::evidence)
            val decision = readOrReview(binding, evidence, route)
            if (decision == null) {
                nodeStates(candidates.keys, BotGoalStepState.NEEDS_USER, "review-unavailable:$round")
                return null
            }
            if (!goal.permit() || !hasAuthority() || reviewerRoute() != route || goal.pendingSteering() ||
                !BotGoalReviewer.validates(binding, evidence, decision)
            ) return null
            when (decision.verdict) {
                BotGoalReviewVerdict.ACCEPT -> {
                    val skippedRequired = skipped.any { skip ->
                        graph.stepIndices.getValue(skip.nodeId).map(goal.plan.steps::get).any(graph.criteria::contains)
                    }
                    if (skippedRequired) return null
                    if (!checkPublicEvidence(graph.criteria, decision)) {
                        nodeStates(candidates.keys, BotGoalStepState.NEEDS_USER, "public-evidence-gap:$round")
                        return null
                    }
                    for ((nodeId, candidate) in candidates) {
                        val key = "verified:$round:${decision.candidateDigest}:${candidate.evidence.attemptId}"
                        for (index in graph.stepIndices.getValue(nodeId)) {
                            val title = goal.plan.steps[index]
                            if (io.zer0.muse.data.agentbot.BotGoalFileDelivery.isWorkspaceMarkdownRequested(title)) continue
                            if (!goal.progress(index, BotGoalStepState.VERIFIED, "step:$index:$key", null)) return null
                        }
                    }
                    val markdown = render(candidates, decision.summary)
                    if (markdown.length > MAX_REPORT_CHARS) return null
                    return BotGoalTeamOutput(decision.candidateDigest, route, markdown)
                }
                BotGoalReviewVerdict.RETURN_FOR_REWORK -> {
                    if (round != 0) return null
                    repair = decision.returns.associate { it.nodeId to it.reason }
                    if (repair.isEmpty()) return null
                    for (nodeId in graph.affectedBy(repair.keys)) {
                        if (!step(nodeId, BotGoalStepState.REWORK, "rework:${decision.candidateDigest}:$nodeId", repair[nodeId])) return null
                    }
                    previous = receipts
                }
                BotGoalReviewVerdict.NEEDS_USER, BotGoalReviewVerdict.REJECT -> {
                    val state = if (decision.verdict == BotGoalReviewVerdict.REJECT) BotGoalStepState.FAILED else BotGoalStepState.NEEDS_USER
                    nodeStates(candidates.keys, state, "review:${decision.candidateDigest}")
                    val rejection = decision.takeIf { it.verdict == BotGoalReviewVerdict.REJECT }?.let {
                        BotGoalRejection(ToolDataPrivacy.redactText(it.summary), ToolDataPrivacy.redactText(it.remedy))
                    }
                    return BotGoalTeamOutput(decision.candidateDigest, route, "", decision.verdict, rejection)
                }
            }
        }
        return null
    }

    private suspend fun hasAuthority(): Boolean =
        authorized(null) && authorized(goal.reviewerId) && graph.nodes.all { authorized(it.assistantId) }

    private suspend fun executeMember(
        nodes: List<TeamWorkflowNode>,
        roundId: String,
        round: Int,
        request: DelegationRequest,
        run: suspend (DelegationRequest) -> DelegationResult,
    ): DelegationResult {
        val node = nodes.singleOrNull { TeamReplyKey.nodeRequest(roundId, it.id) == request.requestId }
            ?: return blocked(request)
        if (request.targetId != node.assistantId || !authorized(node.assistantId)) return blocked(request)
        val key = nodeKey(round, node)
        loadCandidate(node, request.requestId, key)?.let { candidate ->
            return if (step(node.id, BotGoalStepState.REVIEWING, "candidate:${request.requestId}")) candidate.result else blocked(request)
        }
        if (goal.read("$key-intent") != null) return blocked(request)
        val identity = MemberIntent(
            inputDigest = Hashing.sha256Hex(request.task + request.contextMessages.joinToString { Hashing.sha256Hex(it.content) }),
            assignment = ToolDataPrivacy.redactText(request.task).take(4_000),
        )
        val intent = AppJson.encodeToString(MemberIntent.serializer(), identity)
        if (!goal.write("$key-intent", intent) || !step(node.id, BotGoalStepState.RUNNING, "started:${request.requestId}")) {
            return blocked(request)
        }
        val result = run(request)
        val text = result.resultText
        if (!result.success || result.requestId != request.requestId || result.metadata.assistantId != node.assistantId ||
            text.isBlank() || text.length > MAX_CANDIDATE_CHARS || result.artifacts.isNotEmpty()
        ) {
            step(node.id, BotGoalStepState.NEEDS_USER, "unverified:${request.requestId}")
            return blocked(request)
        }
        if (!authorized(node.assistantId) || memberReply(request.requestId, node.assistantId) != text) return blocked(request)
        history.save(result)
        val checksum = Hashing.sha256Hex(text)
        if (!goal.write("$key-result", checksum) || !step(node.id, BotGoalStepState.REVIEWING, "candidate:${request.requestId}")) {
            return blocked(request)
        }
        return result
    }

    private suspend fun collectReceipts(
        nodes: List<TeamWorkflowNode>,
        roundId: String,
        round: Int,
        retained: Map<String, NodeReceipt>,
    ): Map<String, NodeReceipt>? = buildMap {
        for (node in nodes) {
            val receipt = retained[node.id] ?: loadReceipt(node, TeamReplyKey.nodeRequest(roundId, node.id), nodeKey(round, node))
                ?: return null
            if (!verifyReceipt(node, receipt) || !projectReceipt(node.id, receipt)) return null
            put(node.id, receipt)
        }
    }

    private suspend fun verifyReceipt(node: TeamWorkflowNode, receipt: NodeReceipt): Boolean =
        authorized(node.assistantId) && when (receipt) {
            is NodeReceipt.Candidate -> memberReply(receipt.evidence.attemptId, node.assistantId) == receipt.evidence.text
            is NodeReceipt.Skipped -> receipt.evidence.nodeId == node.id
        }

    private suspend fun projectReceipt(nodeId: String, receipt: NodeReceipt): Boolean =
        step(nodeId, receipt.state, "candidate:${receipt.result.requestId}")

    private suspend fun recordSkip(
        node: TeamWorkflowNode,
        roundId: String,
        round: Int,
        cause: BotGoalSkipCause,
        prerequisites: Map<String, DelegationResult>,
    ): Boolean {
        if (!authorized(node.assistantId) || prerequisites.isEmpty() || prerequisites.values.any { !it.success }) return false
        val attempt = TeamReplyKey.nodeRequest(roundId, node.id)
        val key = nodeKey(round, node)
        if (goal.read("$key-intent") != null) return false
        val digest = Hashing.sha256Hex(prerequisites.toSortedMap().entries.joinToString {
            Hashing.sha256Hex(it.key) + Hashing.sha256Hex(it.value.requestId) + Hashing.sha256Hex(it.value.resultText)
        })
        val skip = BotGoalReviewSkip(
            node.id, attempt, cause, ToolDataPrivacy.redactText(node.taskTemplate).take(4_000), prerequisites.keys.sorted(), digest,
        )
        return goal.write("$key-skip", AppJson.encodeToString(BotGoalReviewSkip.serializer(), skip)) &&
            projectReceipt(node.id, NodeReceipt.Skipped(skip))
    }

    private suspend fun loadReceipt(node: TeamWorkflowNode, attempt: String, key: String): NodeReceipt? {
        val skip = goal.read("$key-skip") ?: return loadCandidate(node, attempt, key)
        if (goal.read("$key-intent") != null) return null
        return resultOf { AppJson.decodeFromString(BotGoalReviewSkip.serializer(), skip) }
            .onError { _, cause -> Logger.w("BotGoalTeamWorkflow", "Invalid skipped node receipt", cause) }
            .getOrNull()
            ?.takeIf { it.nodeId == node.id && it.attemptId == attempt && it.prerequisites == node.dependsOn.sorted() }
            ?.let { NodeReceipt.Skipped(it) }
    }

    private suspend fun loadCandidate(node: TeamWorkflowNode, attemptId: String, key: String): NodeReceipt.Candidate? {
        val checksum = goal.read("$key-result") ?: return null
        val result = history.read(attemptId) ?: return null
        val text = result.resultText
        val rawIntent = goal.read("$key-intent") ?: return null
        val intent = resultOf { AppJson.decodeFromString(MemberIntent.serializer(), rawIntent) }
            .onError { _, cause -> Logger.w("BotGoalTeamWorkflow", "Invalid member intent", cause) }
            .getOrNull() ?: return null
        if (!result.success || result.metadata.assistantId != node.assistantId || text.isBlank() ||
            intent.inputDigest.isBlank() || Hashing.sha256Hex(text) != checksum
        ) return null
        return NodeReceipt.Candidate(
            BotGoalReviewCandidate(node.id, attemptId, node.assistantId, intent.assignment, text, "$key-result:$checksum:${intent.inputDigest}"),
            result,
        )
    }

    private suspend fun readOrReview(
        binding: BotGoalReviewBinding,
        candidates: List<BotGoalReviewCandidate>,
        route: String,
    ): BotGoalReviewDecision? {
        val digest = BotGoalReviewer.digest(binding, candidates)
        val key = "review-${binding.round}-$digest"
        val persisted = goal.read(key)
        if (persisted != null) {
            return resultOf { AppJson.decodeFromString(BotGoalReviewDecision.serializer(), persisted) }
                .onError { _, cause -> Logger.w("BotGoalTeamWorkflow", "Invalid review receipt", cause) }
                .getOrNull()?.takeIf { BotGoalReviewer.validates(binding, candidates, it) }
        }
        if (goal.read("$key-intent") != null || !goal.write("$key-intent", route)) return null
        val decision = BotGoalReviewer.review(binding, candidates) { prompt ->
            if (goal.permit() && hasAuthority()) reviewText(route, prompt) else null
        }
        if (!hasAuthority() || reviewerRoute() != route || !BotGoalReviewer.validates(binding, candidates, decision)) return null
        return decision.takeIf { goal.write(key, AppJson.encodeToString(BotGoalReviewDecision.serializer(), it)) }
    }

    private suspend fun nodeStates(nodes: Set<String>, state: BotGoalStepState, receipt: String) {
        for (node in nodes) step(node, state, "$receipt:$node")
    }

    private suspend fun step(nodeId: String, state: BotGoalStepState, receipt: String, detail: String? = null): Boolean =
        graph.stepIndices.getValue(nodeId).all { goal.progress(it, state, "step:$it:$receipt", detail) }

    private fun render(candidates: Map<String, NodeReceipt.Candidate>, conclusion: String): String = buildString {
        appendLine("# ${ToolDataPrivacy.redactText(goal.plan.title)}")
        appendLine()
        appendLine("## ${goal.conclusionLabel}")
        appendLine()
        appendLine(ToolDataPrivacy.redactText(conclusion))
        for ((nodeId, candidate) in candidates) {
            appendLine()
            val steps = graph.stepIndices.getValue(nodeId).map(goal.plan.steps::get)
            if (steps.isNotEmpty()) {
                appendLine("## ${ToolDataPrivacy.redactText(steps.joinToString(" · "))}")
                appendLine()
            }
            appendLine(ToolDataPrivacy.redactText(candidate.evidence.text))
        }
    }.trimEnd()

    private fun nodeKey(round: Int, node: TeamWorkflowNode): String = "member-$round-${Hashing.sha256Hex(node.id)}"

    private fun blocked(request: DelegationRequest): DelegationResult =
        DelegationResult(request.requestId, success = false, error = "goal_candidate_unverified")

    private companion object {
        const val MAX_REPORT_CHARS = 48_000
        const val MAX_CANDIDATE_CHARS = 8_000
    }
}
