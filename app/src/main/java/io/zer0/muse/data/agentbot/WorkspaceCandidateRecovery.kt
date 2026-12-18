package io.zer0.muse.data.agentbot

import io.zer0.muse.workspace.PostUnknownCheckResult
import io.zer0.muse.workspace.PreviewSnapshotResult
import io.zer0.muse.workspace.SaveCommitOutcome
import io.zer0.muse.workspace.UnifiedLineDiff
import io.zer0.muse.workspace.WorkspaceFileSnapshot
import io.zer0.muse.workspace.WorkspaceManager

internal enum class WorkspaceCandidateAction { COMPARE, SAVE_COPY, CHECK }

internal sealed interface WorkspaceCandidateActionResult {
    data class Updated(val state: WorkspaceCandidateSaveState) : WorkspaceCandidateActionResult
    data class Compared(val diff: String) : WorkspaceCandidateActionResult
    data object Rejected : WorkspaceCandidateActionResult
}

internal class WorkspaceCandidateRecovery(
    private val repository: AgentBotRepository,
    private val store: StagedArtifactStore,
    private val workspace: WorkspaceManager,
) {
    suspend fun act(
        stagedId: String,
        receipt: WorkspaceCandidateReceipt,
        currentBotId: String,
        currentSessionId: String,
        generation: Long,
        action: WorkspaceCandidateAction,
        stillCurrent: () -> Boolean,
    ): WorkspaceCandidateActionResult {
        val owner = receipt.owner
        if (owner.botId != currentBotId || owner.sessionId != currentSessionId) return WorkspaceCandidateActionResult.Rejected
        val opened = store.read(stagedId)?.takeIf { it.workspaceReceipt == receipt }
            ?: return WorkspaceCandidateActionResult.Rejected
        val initial = opened.workspaceVersion ?: return WorkspaceCandidateActionResult.Rejected
        if (initial.ownerAssistantId != owner.botId || initial.path != opened.targetRef ||
            opened.sourceRunId != owner.runId || opened.taskRevision != owner.revision
        ) return WorkspaceCandidateActionResult.Rejected
        val source = receipt.state.copySource()
        if (source != null && (source.resourceId != initial.resourceId || source.path != initial.path)) {
            return WorkspaceCandidateActionResult.Rejected
        }
        return repository.withWorkspaceCandidateOwner(owner, initial.ownerAssistantId, generation) {
            if (io.zer0.muse.tools.WorkspaceTool.resourceScopeError(
                    name = io.zer0.muse.tools.WorkspaceTool.NAME_WRITE,
                    args = mapOf("path" to opened.targetRef),
                    declaredScope = owner.resourceScope,
                    knownMountIds = workspace.mounts().mapTo(mutableSetOf()) { it.id },
                ) != null
            ) return@withWorkspaceCandidateOwner WorkspaceCandidateActionResult.Rejected
            val candidate = store.read(stagedId)?.takeIf { it == opened && stillCurrent() }
                ?: return@withWorkspaceCandidateOwner WorkspaceCandidateActionResult.Rejected
            val result = when (action) {
                WorkspaceCandidateAction.COMPARE -> compare(candidate, receipt, stillCurrent)
                WorkspaceCandidateAction.SAVE_COPY -> saveCopy(stagedId, candidate, receipt, stillCurrent)
                WorkspaceCandidateAction.CHECK -> check(stagedId, candidate, receipt)
            }
            if (action != WorkspaceCandidateAction.COMPARE) {
                val task = repository.getTask(owner.taskId)
                val run = repository.listRuns(owner.taskId).firstOrNull { it.runId == owner.runId }
                if (task != null && run != null && owner.matches(task, run)) {
                    val state = (result as? WorkspaceCandidateActionResult.Updated)?.state
                    val phase = when (state) {
                        is WorkspaceCandidateSaveState.Verified -> DeviceReceiptPhase.ENDED
                        is WorkspaceCandidateSaveState.Located,
                        is WorkspaceCandidateSaveState.CheckRequired,
                        -> DeviceReceiptPhase.INTERRUPTED
                        else -> DeviceReceiptPhase.BLOCKED
                    }
                    val copy = action == WorkspaceCandidateAction.SAVE_COPY ||
                        (receipt.state as? WorkspaceCandidateSaveState.CheckRequired)?.copy == true
                    val key = if (copy) "copy:$stagedId" else stagedId
                    repository.recordFileDevice(task, run, key, phase, generation)
                }
            }
            result
        } ?: WorkspaceCandidateActionResult.Rejected
    }

    private suspend fun compare(
        candidate: StagedArtifactStore.Candidate, receipt: WorkspaceCandidateReceipt, stillCurrent: () -> Boolean,
    ): WorkspaceCandidateActionResult {
        val source = receipt.state.copySource() ?: return WorkspaceCandidateActionResult.Rejected
        val preview = workspace.previewTextSave(source.path, receipt.owner.sessionId, source.ownerAssistantId)
            as? PreviewSnapshotResult.Captured ?: return WorkspaceCandidateActionResult.Rejected
        if (!stillCurrent() || preview.snapshot.resourceId != source.resourceId || preview.snapshot.path != source.path) {
            return WorkspaceCandidateActionResult.Rejected
        }
        return WorkspaceCandidateActionResult.Compared(
            UnifiedLineDiff.compute(preview.contentBytes?.toString(Charsets.UTF_8), candidate.content, source.path).unifiedText,
        )
    }

    private suspend fun saveCopy(
        stagedId: String,
        candidate: StagedArtifactStore.Candidate,
        receipt: WorkspaceCandidateReceipt,
        stillCurrent: () -> Boolean,
    ): WorkspaceCandidateActionResult {
        val source = receipt.state.copySource() ?: return WorkspaceCandidateActionResult.Rejected
        val path = workspaceCandidateCopyPath(source.path, stagedId)
        val missing = WorkspaceFileSnapshot.missing(source.resourceId, path, source.ownerAssistantId, source.sourceDevice)
        val pending = receipt.copy(state = WorkspaceCandidateSaveState.CheckRequired(missing, copy = true))
        if (!stillCurrent()) return WorkspaceCandidateActionResult.Rejected
        val recorded = store.recordWorkspaceReceipt(stagedId, candidate, pending)
            ?: return WorkspaceCandidateActionResult.Rejected
        val result = workspace.saveTextConflictCopy(source, path, candidate.content, receipt.owner.sessionId) {
            stillCurrent() && store.read(stagedId)?.workspaceReceipt == pending
        }
        return when (result) {
            is SaveCommitOutcome.Saved -> {
                val state = if (result.resultingSnapshot.path == path && result.resultingSnapshot.resourceId == source.resourceId) {
                    WorkspaceCandidateSaveState.Verified(result.resultingSnapshot, copy = true)
                } else {
                    pending.state
                }
                finish(stagedId, recorded, pending, state)
            }
            is SaveCommitOutcome.UnknownStatus -> WorkspaceCandidateActionResult.Updated(pending.state)
            is SaveCommitOutcome.Conflict, is SaveCommitOutcome.Refused,
            is SaveCommitOutcome.PermissionRevoked, is SaveCommitOutcome.Cancelled -> {
                if (store.recordWorkspaceReceipt(stagedId, recorded, receipt) == null) {
                    WorkspaceCandidateActionResult.Updated(pending.state)
                } else {
                    WorkspaceCandidateActionResult.Rejected
                }
            }
        }
    }

    private suspend fun check(
        stagedId: String,
        candidate: StagedArtifactStore.Candidate,
        receipt: WorkspaceCandidateReceipt,
    ): WorkspaceCandidateActionResult {
        val pending = receipt.state as? WorkspaceCandidateSaveState.CheckRequired
            ?: return WorkspaceCandidateActionResult.Rejected
        val state = when (val result = workspace.checkUnknownTextSave(pending.target, candidate.content, receipt.owner.sessionId)) {
            is PostUnknownCheckResult.ConfirmedApplied -> WorkspaceCandidateSaveState.Located(result.actualSnapshot)
            is PostUnknownCheckResult.ConfirmedUnchanged, is PostUnknownCheckResult.Missing ->
                WorkspaceCandidateSaveState.CheckedNotSaved
            is PostUnknownCheckResult.Diverged, is PostUnknownCheckResult.PermissionRevoked, is PostUnknownCheckResult.StillUnknown ->
                return WorkspaceCandidateActionResult.Rejected
        }
        return finish(stagedId, candidate, receipt, state)
    }

    private fun finish(
        stagedId: String, candidate: StagedArtifactStore.Candidate, receipt: WorkspaceCandidateReceipt, state: WorkspaceCandidateSaveState,
    ): WorkspaceCandidateActionResult {
        val saved = store.recordWorkspaceReceipt(stagedId, candidate, receipt.copy(state = state))
        return WorkspaceCandidateActionResult.Updated(saved?.workspaceReceipt?.state ?: receipt.state)
    }
}
