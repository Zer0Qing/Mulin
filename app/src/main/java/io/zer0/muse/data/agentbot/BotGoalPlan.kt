package io.zer0.muse.data.agentbot

import io.zer0.common.Hashing
import io.zer0.muse.data.MultiAgentConfig
import io.zer0.muse.tools.ExplicitDelegationOrigin
import io.zer0.muse.tools.ExplicitDelegationTarget
import io.zer0.muse.tools.executionMemberIds
import java.util.UUID
import kotlinx.serialization.Serializable

@Serializable
internal data class BotGoalPlan(val id: String, val revision: Int, val title: String, val steps: List<String>, val sourceMessageId: String)

@Serializable
internal data class AcceptedBotGoalPlan(
    val plan: BotGoalPlan,
    val goalId: String,
    val target: ExplicitDelegationTarget?,
    val reviewerId: String?,
    val origin: ExplicitDelegationOrigin,
    val workspaceMarkdownPath: String? = null,
    val reviewCriteria: List<String> = emptyList(),
    val publicEvidenceQueries: List<String> = emptyList(),
)

@Serializable
internal data class BotGoalPlanMaterialSnapshot(
    val attachmentId: String? = null,
    val workspacePath: String? = null,
    val attachmentSize: Long? = null,
    val knowledgeDocId: String? = null,
    val knowledgeUpdatedAt: Long? = null,
    val knowledgeContentHash: String? = null,
) {
    fun isComplete(): Boolean = when {
        attachmentId != null -> attachmentId.isNotBlank() && knowledgeDocId == null
        knowledgeDocId != null -> knowledgeDocId.isNotBlank() && knowledgeUpdatedAt != null &&
            !knowledgeContentHash.isNullOrBlank()
        else -> false
    }
}

@Serializable
internal data class BotGoalPlanSourceSnapshot(
    val proposalSeq: Long = 0L,
    val proposalCommitSeq: Long = 0L,
    val proposalVariantGroupId: String? = null,
    val proposalVariantIndex: Int = 0,
    val proposalVariantCount: Int = 1,
    val proposalContentDigest: String = "",
    val requestMessageId: String = "",
    val requestSeq: Long = 0L,
    val requestCommitSeq: Long = 0L,
    val requestVariantGroupId: String? = null,
    val requestVariantIndex: Int = 0,
    val requestVariantCount: Int = 1,
    val requestContentDigest: String = "",
    val requestImageDigest: String = "",
    val materials: List<BotGoalPlanMaterialSnapshot> = emptyList(),
    val handoff: MessageHandoffOrigin? = null,
    val executionEpoch: Long? = null,
) {
    fun isComplete(): Boolean =
        proposalContentDigest.isNotBlank() &&
            requestMessageId.isNotBlank() &&
            (if (isHandoffRequest(requestMessageId)) {
                handoff?.requestId == requestMessageId && executionEpoch != null
            } else {
                handoff == null
            }) &&
            requestContentDigest.isNotBlank() &&
            requestImageDigest.isNotBlank() &&
            proposalVariantCount > 0 &&
            requestVariantCount > 0 &&
            materials.all { it.isComplete() }
}

internal enum class BotGoalPlanSourceState { LEGACY, VERIFIED, NEEDS_RECHECK }

internal data class BotGoalTeamOption(
    val id: String,
    val label: String,
    val reviewers: List<BotGoalReviewerOption>,
    val target: ExplicitDelegationTarget? = null,
)

internal data class BotGoalReviewerOption(val id: String, val label: String)

internal data class BotGoalRelatedLink(
    val sessionId: String,
    val messageId: String,
    val label: String,
    val readable: Boolean,
    val assistantId: String = "",
    val spaceId: String = "",
    val version: String = "",
    val userLinked: Boolean = false,
)

@Serializable
internal data class BotGoalRelatedRecord(
    val sessionId: String,
    val messageId: String,
    val assistantId: String,
    val spaceId: String,
    val version: String,
    val label: String = "linked",
)

internal fun BotGoalRelatedLink.isOpenable(permitted: Boolean, currentVersion: String?): Boolean =
    readable && permitted && version.isNotBlank() && currentVersion == version

/** 跨会话关联只合并链接视图：同一事在两段聊天的链接都保留，按会话与消息去重，不改原文。 */
internal fun mergeGoalRelatedLinks(links: List<BotGoalRelatedLink>): List<BotGoalRelatedLink> =
    links.filter { it.messageId.isNotBlank() }.distinctBy { it.sessionId to it.messageId }

internal data class BotGoalRelatedSummary(
    val goalId: String,
    val status: String,
    val participants: List<String>,
    val nextStep: String?,
    val links: List<BotGoalRelatedLink>,
)

internal data class BotGoalPlanRun(
    val plan: BotGoalPlan,
    val task: BotTaskEntity,
    val goalId: String,
    val runId: String?,
    val control: BotGoalControlState,
    val steps: List<BotGoalStepProgress>,
    val canRepeat: Boolean = false,
    val dockInContext: Boolean = true,
    val dockHidden: Boolean = false,
    val dockContextSequence: Long = 0L,
    val sourceState: BotGoalPlanSourceState = BotGoalPlanSourceState.LEGACY,
    val handoffExecutionEpoch: Long? = null,
    val related: BotGoalRelatedSummary? = null,
)

internal data class BotGoalStepProgress(val index: Int, val title: String, val state: BotGoalStepState, val detail: String?)

@Serializable
internal enum class BotGoalStepState { PENDING, RUNNING, REVIEWING, REWORK, VERIFIED, SKIPPED, FAILED, NEEDS_USER, STOPPED }

internal enum class BotGoalControlState { RUNNING, PAUSE_REQUESTED, PAUSED }

internal enum class BotGoalControlCommand { PAUSE, RESUME, STOP }

internal data class BotGoalScope(val botId: String, val sessionId: String, val spaceId: String, val generation: Long)

internal data class BotGoalTeamSelection(
    val target: ExplicitDelegationTarget,
    val reviewerId: String,
    val publicEvidenceQueries: List<String> = emptyList(),
)

@Serializable
internal data class BotGoalPlanBinding(
    val accepted: AcceptedBotGoalPlan,
    val userMessageDigest: String,
    val previousTaskId: String? = null,
    val source: BotGoalPlanSourceSnapshot? = null,
    val sourceRequired: Boolean = false,
)

@Serializable
internal data class BotGoalStepRecord(val index: Int, val revision: Int, val state: BotGoalStepState, val detail: String?)

internal const val BOT_GOAL_MESSAGE_ID_SEED = "bot-goal-confirmed:"
internal const val BOT_GOAL_SINGLE_TASK_PREFIX = "bot-goal-single:"
private const val BOT_GOAL_TEAM_TASK_PREFIX = EXPLICIT_DELEGATION_TASK_PREFIX + "bot-goal:"

internal val BotTaskEntity.isGoalPlanTask: Boolean
    get() = taskId.startsWith(BOT_GOAL_SINGLE_TASK_PREFIX) || taskId.startsWith(BOT_GOAL_TEAM_TASK_PREFIX)

internal fun botGoalMessageId(scope: BotGoalScope, plan: BotGoalPlan, previousTaskId: String? = null): UUID {
    val versionKey = goalLedgerKey(scope.botId, scope.sessionId, plan.sourceMessageId, plan.id, plan.revision.toString())
    val key = if (previousTaskId == null) {
        BOT_GOAL_MESSAGE_ID_SEED + versionKey
    } else {
        "bot-goal-repeated:" + goalLedgerKey(versionKey, previousTaskId)
    }
    return UUID.nameUUIDFromBytes(key.encodeToByteArray())
}

internal fun goalPlanTaskId(messageId: String, team: Boolean): String =
    if (team) BOT_GOAL_TEAM_TASK_PREFIX + messageId else BOT_GOAL_SINGLE_TASK_PREFIX + messageId

internal fun goalLedgerKey(vararg values: String): String = Hashing.sha256Hex(
    values.joinToString("") { "${it.length}:$it" },
)

internal fun goalTeamOptions(
    config: MultiAgentConfig,
    ownerId: String,
    eligibleAssistants: Map<String, String>,
): List<BotGoalTeamOption> {
    if (!config.enabled) return emptyList()
    val teamCounts = config.teams.groupingBy { it.id }.eachCount()
    return config.teams.filter { teamCounts[it.id] == 1 }.mapNotNull { team ->
        val workflowMembers = team.workflow?.nodes?.map { it.assistantId }.orEmpty()
        val reviewers = team.memberIds.distinct().mapNotNull candidate@{ reviewer ->
            val workers = team.executionMemberIds().filterNot { workflowMembers.isEmpty() && it == reviewer }
            if (reviewer == ownerId || reviewer in workflowMembers || workers.isEmpty() ||
                workers.any { it == ownerId || it !in eligibleAssistants }
            ) {
                return@candidate null
            }
            eligibleAssistants[reviewer]?.let { BotGoalReviewerOption(reviewer, it) }
        }
        team.takeIf { reviewers.isNotEmpty() }?.let {
            val label = it.name.ifBlank { it.id }
            BotGoalTeamOption(it.id, label, reviewers, ExplicitDelegationTarget.team(it, config, label))
        }
    }
}

internal fun projectGoalStep(
    title: String,
    index: Int,
    latest: BotGoalStepRecord?,
    taskStatus: String,
): BotGoalStepProgress {
    val lastState = latest?.state ?: BotGoalStepState.PENDING
    val state = when {
        lastState in setOf(BotGoalStepState.VERIFIED, BotGoalStepState.SKIPPED, BotGoalStepState.FAILED) -> lastState
        taskStatus == BotTaskStatus.CANCELLED -> BotGoalStepState.STOPPED
        taskStatus == BotTaskStatus.UNKNOWN && lastState != BotGoalStepState.PENDING -> BotGoalStepState.NEEDS_USER
        BotTaskStatus.isTerminal(taskStatus) -> BotGoalStepState.PENDING
        else -> lastState
    }
    return BotGoalStepProgress(index, title, state, latest?.detail.takeIf { latest?.state == state })
}

