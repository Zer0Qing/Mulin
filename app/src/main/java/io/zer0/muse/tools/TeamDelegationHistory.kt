package io.zer0.muse.tools

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class TeamRetryClaim(val nodeId: String, val attemptId: String)

class TeamDelegationHistory(private val journal: WorkflowJournal) {
    suspend fun save(result: DelegationContract.DelegationResult) {
        journal.recordRequired(
            logId(result.requestId),
            0,
            "outcome",
            DelegationContract.resultToJson(result),
            "done",
            WorkflowJournal.NODE_KIND_SENSITIVE_TOOL,
        )
    }

    suspend fun read(requestId: String): DelegationContract.DelegationResult? =
        journal.load(logId(requestId))[0]?.takeIf { it.status == "done" && it.key == "outcome" }
            ?.let { DelegationContract.resultFromJson(it.result) }
            ?.takeIf { it.requestId == requestId }

    internal suspend fun saveScope(requestId: String, scope: TeamRetryScope) {
        journal.recordRequired(
            logId(requestId),
            1,
            "scope",
            AppJson.encodeToString(TeamRetryScope.serializer(), scope),
            "done",
            WorkflowJournal.NODE_KIND_SENSITIVE_TOOL,
        )
    }

    internal suspend fun readScope(requestId: String): TeamRetryScope? =
        journal.load(logId(requestId))[1]?.takeIf { it.status == "done" && it.key == "scope" }?.let {
            AppJson.decodeFromString(TeamRetryScope.serializer(), it.result)
        }

    internal suspend fun isRetryAvailable(sourceRequestId: String): Boolean =
        !journal.pathOf(retryLog(sourceRequestId)).exists() && readScope(sourceRequestId) != null

    internal suspend fun readRetrySource(requestId: String): Pair<TeamRetryScope, DelegationContract.DelegationResult>? {
        val entries = journal.loadForDeviceResume(logId(requestId))
        val scope = entries[1]?.takeIf {
            it.status == "done" && it.key == "scope" && it.nodeKind == WorkflowJournal.NODE_KIND_SENSITIVE_TOOL
        }
            ?.let { AppJson.decodeFromString(TeamRetryScope.serializer(), it.result) } ?: return null
        val result = entries[0]?.takeIf {
            it.status == "done" && it.key == "outcome" && it.nodeKind == WorkflowJournal.NODE_KIND_SENSITIVE_TOOL
        }
            ?.let { DelegationContract.resultFromJson(it.result) }?.takeIf { it.requestId == requestId } ?: return null
        return scope to result
    }

    internal suspend fun readRetryClaim(sourceRequestId: String): TeamRetryClaim? {
        val log = retryLog(sourceRequestId)
        return journal.withRunLock(log) {
            val file = journal.pathOf(log)
            val exists = withContext(Dispatchers.IO) {
                if (!file.exists()) return@withContext false
                file.bufferedReader().use { reader ->
                    check(reader.readLine() != null && reader.readLine() == null) { "Invalid team retry claim length" }
                }
                true
            }
            if (!exists) return@withRunLock null
            val entry = journal.loadForDeviceResume(log).values.single()
            check(
                entry.nodeSeq == 0 && entry.nodeKind == WorkflowJournal.NODE_KIND_SENSITIVE_TOOL &&
                    entry.status == "done" && entry.key.isNotBlank() && entry.result.isNotBlank(),
            ) { "Invalid team retry claim" }
            TeamRetryClaim(entry.key, entry.result)
        }
    }

    internal suspend fun claimRetry(selection: TeamRetrySelection, attemptId: String): Boolean {
        val log = retryLog(selection.sourceRequestId)
        return journal.withRunLock(log) {
            if (journal.pathOf(log).exists()) return@withRunLock false
            journal.recordRequired(
                log,
                0,
                selection.nodeId,
                attemptId,
                "done",
                WorkflowJournal.NODE_KIND_SENSITIVE_TOOL,
            )
            true
        }
    }

    private fun retryLog(sourceRequestId: String) = "team-retry-${Hashing.sha256Hex(sourceRequestId)}"

    private fun logId(requestId: String) = "team-receipt-${Hashing.sha256Hex(requestId)}"
}
