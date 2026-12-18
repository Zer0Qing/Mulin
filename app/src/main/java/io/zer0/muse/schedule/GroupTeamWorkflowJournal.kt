package io.zer0.muse.schedule

import io.zer0.common.AppJson
import io.zer0.muse.tools.DelegationContract.DelegationResult
import io.zer0.muse.tools.TeamRetrySelection
import io.zer0.muse.tools.WorkflowJournal
import kotlinx.serialization.Serializable

@Serializable
internal data class GroupTeamWorkflowRequest(
    val chatId: String,
    val inputMessageId: String,
    val teamId: String,
    val teamName: String,
    val revision: String,
    val retrySelection: TeamRetrySelection? = null,
)

@Serializable
internal data class GroupTeamWorkflowReceipt(
    val result: String,
    val outcome: DelegationResult? = null,
)

internal const val GROUP_TEAM_OUTCOME_SUFFIX = "-team-outcome"

internal class GroupTeamWorkflowJournal(private val journal: WorkflowJournal) {
    suspend fun markCancelled(runId: String) {
        journal.recordRequired(
            receiptLog(runId),
            2,
            "cancelled",
            "",
            "done",
            WorkflowJournal.NODE_KIND_SENSITIVE_TOOL,
        )
    }

    suspend fun isCancelled(runId: String): Boolean =
        journal.load(receiptLog(runId))[2]?.let { it.status == "done" && it.key == "cancelled" } == true

    suspend fun saveRequest(runId: String, request: GroupTeamWorkflowRequest) {
        journal.recordRequired(
            receiptLog(runId),
            0,
            "request",
            AppJson.encodeToString(GroupTeamWorkflowRequest.serializer(), request),
            "done",
            WorkflowJournal.NODE_KIND_SENSITIVE_TOOL,
        )
    }

    suspend fun saveReceipt(runId: String, receipt: GroupTeamWorkflowReceipt) {
        journal.recordRequired(
            receiptLog(runId),
            1,
            "receipt",
            AppJson.encodeToString(GroupTeamWorkflowReceipt.serializer(), receipt),
            "done",
            WorkflowJournal.NODE_KIND_SENSITIVE_TOOL,
        )
    }

    suspend fun read(runId: String): Pair<GroupTeamWorkflowRequest?, GroupTeamWorkflowReceipt?> {
        val entries = journal.load(receiptLog(runId))
        val request = entries[0]?.takeIf { it.status == "done" && it.key == "request" }?.let {
            AppJson.decodeFromString(GroupTeamWorkflowRequest.serializer(), it.result)
        }
        val receipt = entries[1]?.takeIf { it.status == "done" && it.key == "receipt" }?.let {
            AppJson.decodeFromString(GroupTeamWorkflowReceipt.serializer(), it.result)
        }
        return request to receipt
    }

    private fun receiptLog(runId: String) = "$runId-team"
}
