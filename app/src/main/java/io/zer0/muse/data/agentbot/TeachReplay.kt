package io.zer0.muse.data.agentbot

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.tools.WorkflowJournal
import java.util.UUID

internal enum class TeachReplayStop {
    SERVICE,
    RECORDING,
    TARGET_APP,
    PAGE_CHANGED,
    VERSION_CHANGED,
    CONTROL_MISSING,
    CONTROL_AMBIGUOUS,
    CONTROL_CHANGED,
    MANUAL_STEP,
    RESULT_UNKNOWN,
    JOURNAL,
}

internal sealed interface TeachReplayCheck {
    data object Ready : TeachReplayCheck
    data class Stopped(val reason: TeachReplayStop) : TeachReplayCheck
}

internal fun interface TeachReplayPort {
    suspend fun check(step: TeachSkillTrial.Step, click: Boolean): TeachReplayCheck
}

internal data class TeachReplayPlan(val id: String, val steps: List<TeachSkillTrial.Step>) {
    companion object {
        fun saved(skill: SkillEntity, journal: WorkflowJournal): TeachReplayPlan? {
            if (!skill.enabled) return null
            val steps = TeachSkillCompatibility.trialSteps(skill)
            if (steps.size !in 1..TeachEventSanitizer.MAX_STEPS ||
                steps.withIndex().any { (index, step) -> step.index != index + 1 } ||
                steps.none { it.liveStop() == null }
            ) {
                return null
            }
            return TeachReplayPlan("teach-${journal.computeKey(skill.teachProfileJson, skill.id)}", steps)
        }
    }
}

internal fun TeachSkillTrial.Step.liveStop(): TeachReplayStop? {
    if (requiresConfirmation || actionKind !in setOf("click", "window_changed") ||
        TeachEventSanitizer.isSensitivePackage(targetPackage) ||
        TeachSkillCompiler.classifyRisk("$action $targetText $contentDescription", targetPackage) != null
    ) {
        return TeachReplayStop.MANUAL_STEP
    }
    if (appVersion?.packageName != targetPackage) return TeachReplayStop.VERSION_CHANGED
    if (activityName.isBlank() || !activityName.startsWith("$targetPackage.")) return TeachReplayStop.PAGE_CHANGED
    if (actionKind == "click" && !viewId.startsWith("$targetPackage:id/")) return TeachReplayStop.CONTROL_MISSING
    return null
}

internal data class TeachReplayProgress(
    val completed: Int,
    val total: Int,
    val stop: TeachReplayStop? = null,
) {
    val finished: Boolean get() = completed == total && stop == null
    val needsReview: Boolean get() = stop == TeachReplayStop.RESULT_UNKNOWN || stop == TeachReplayStop.MANUAL_STEP
}

internal class TeachReplay(private val journal: WorkflowJournal, private val port: TeachReplayPort) {
    suspend fun progress(plan: TeachReplayPlan): TeachReplayProgress = journal.withRunLock(plan.id) {
        read(plan).progress
    }

    suspend fun inspectNext(plan: TeachReplayPlan): TeachReplayProgress = journal.withRunLock(plan.id) {
        val state = read(plan)
        val next = plan.steps.getOrNull(state.progress.completed) ?: return@withRunLock state.progress
        if (state.progress.stop != null) return@withRunLock state.progress
        state.progress.copy(stop = (check(next, click = false) as? TeachReplayCheck.Stopped)?.reason)
    }

    suspend fun advance(plan: TeachReplayPlan, expectedIndex: Int): TeachReplayProgress = journal.withRunLock(plan.id) {
        val state = read(plan)
        val progress = state.progress
        if (progress.completed != expectedIndex || progress.stop != null) return@withRunLock progress
        val step = plan.steps.getOrNull(expectedIndex) ?: return@withRunLock progress
        val generation = ProcessWriteGate.generation
        if (ProcessWriteGate.restoring) return@withRunLock progress.copy(stop = TeachReplayStop.JOURNAL)
        val prepared = check(step, click = false)
        if (prepared is TeachReplayCheck.Stopped) return@withRunLock progress.copy(stop = prepared.reason)

        if (step.actionKind == "click") {
            write(plan, expectedIndex, state.epoch, STARTED)
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
                return@withRunLock progress.copy(stop = TeachReplayStop.RESULT_UNKNOWN)
            }
            when (val action = check(step, click = true)) {
                TeachReplayCheck.Ready -> Unit
                is TeachReplayCheck.Stopped -> {
                    if (action.reason != TeachReplayStop.RESULT_UNKNOWN) write(plan, expectedIndex, state.epoch, BLOCKED)
                    return@withRunLock progress.copy(stop = action.reason)
                }
            }
        }
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != generation) {
            return@withRunLock progress.copy(stop = TeachReplayStop.RESULT_UNKNOWN)
        }
        write(plan, expectedIndex, state.epoch, DONE)
        progress.copy(completed = expectedIndex + 1)
    }

    suspend fun acknowledge(plan: TeachReplayPlan, expectedIndex: Int, manualConfirmed: Boolean = false): TeachReplayProgress =
        journal.withRunLock(plan.id) {
            val state = read(plan)
            val progress = state.progress
            if (progress.completed != expectedIndex || ProcessWriteGate.restoring) return@withRunLock progress
            val step = plan.steps.getOrNull(expectedIndex) ?: return@withRunLock progress
            if (!progress.needsReview && !manualConfirmed && step.liveStop() != TeachReplayStop.MANUAL_STEP) return@withRunLock progress
            write(plan, expectedIndex, state.epoch, DONE)
            progress.copy(completed = expectedIndex + 1, stop = null)
        }

    suspend fun restartFinished(plan: TeachReplayPlan): TeachReplayProgress = journal.withRunLock(plan.id) {
        val state = read(plan)
        if (!state.progress.finished || ProcessWriteGate.restoring) return@withRunLock state.progress
        record(plan, plan.steps.size, EPOCH_KEY, UUID.randomUUID().toString(), DONE)
        TeachReplayProgress(0, plan.steps.size)
    }

    private suspend fun check(step: TeachSkillTrial.Step, click: Boolean): TeachReplayCheck =
        step.liveStop()?.let { TeachReplayCheck.Stopped(it) } ?: port.check(step, click)

    private data class JournalState(val epoch: String, val progress: TeachReplayProgress)

    private suspend fun read(plan: TeachReplayPlan): JournalState {
        val rows = journal.loadForDeviceResume(plan.id)
        val marker = rows[plan.steps.size]
        require(marker == null || marker.key == EPOCH_KEY && marker.result.isNotBlank())
        val epoch = marker?.result ?: "first"
        val entries = rows.filter { (index, row) -> index < plan.steps.size && row.key == stepKey(epoch, index) }
        val finished = plan.steps.indices.firstOrNull { entries[it]?.status != DONE } ?: plan.steps.size
        check(entries.keys.none { it > finished }) { "Replay journal is missing a preceding step" }
        val stop = when (entries[finished]?.status) {
            STARTED -> TeachReplayStop.RESULT_UNKNOWN
            null, BLOCKED -> null
            else -> TeachReplayStop.JOURNAL
        }
        return JournalState(epoch, TeachReplayProgress(finished, plan.steps.size, stop))
    }

    private suspend fun write(plan: TeachReplayPlan, index: Int, epoch: String, status: String) =
        record(plan, index, stepKey(epoch, index), "", status)

    private suspend fun record(plan: TeachReplayPlan, index: Int, key: String, value: String, status: String) =
        journal.recordRequired(plan.id, index, key, value, status, WorkflowJournal.NODE_KIND_TOOL_ONLY)

    private fun stepKey(epoch: String, index: Int): String = "$epoch/$index"

    private companion object {
        const val EPOCH_KEY = "teach-replay-epoch"
        const val STARTED = "started"
        const val DONE = "done"
        const val BLOCKED = "blocked"
    }
}
