package io.zer0.muse.ui.agentbot

import androidx.annotation.StringRes
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.BOT_LIVE_TERMINAL_START
import io.zer0.muse.data.agentbot.BotGoalControlCommand
import io.zer0.muse.data.agentbot.BotGoalControlState
import io.zer0.muse.data.agentbot.BotGoalPlanRun
import io.zer0.muse.data.agentbot.BotGoalStepState
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.StepExecutionStatus
import io.zer0.muse.ui.taskcard.ProgressStepState

internal data class BotPlanBarTarget(val taskId: String, val revision: Int, val runId: String? = null)

internal data class BotPlanBarAction(
    val target: BotPlanBarTarget,
    @StringRes val label: Int,
    val completed: Boolean = false,
    val stepTitle: String? = null,
)

@Stable
internal class BotPlanBarNavigation {
    var request by mutableStateOf<BotPlanBarTarget?>(null)
    var openTaskList by mutableStateOf(false)
    var openPlanList by mutableStateOf(false)
    var expandedInlineKey by mutableStateOf<String?>(null)
    var pickingInlinePlan by mutableStateOf(false)
    var hasInlinePlanDock by mutableStateOf(false)
    var visiblePlanTarget by mutableStateOf<BotPlanBarTarget?>(null)
    private val visibilityChanges = mutableStateMapOf<String, PlanVisibilityChange>()

    fun planIsOpen(key: String, persisted: Boolean): Boolean = visibilityChanges[key]?.open ?: persisted

    fun changePlanVisibility(key: String, open: Boolean, persist: ((Boolean) -> Unit) -> Unit) {
        val change = PlanVisibilityChange(open)
        visibilityChanges[key] = change
        persist { saved ->
            if (visibilityChanges[key] === change) {
                if (saved) visibilityChanges[key] = change.copy(saved = true)
                else visibilityChanges.remove(key)
            }
        }
    }

    fun reconcilePlanVisibility(persisted: Map<String, Boolean>) {
        // A progress emission can arrive before the visibility write. Keep the preview state until both agree.
        val confirmed = visibilityChanges.filter { (key, change) -> change.saved && persisted[key] == change.open }
        confirmed.keys.forEach { visibilityChanges.remove(it) }
    }

    fun closeInlinePlan() {
        expandedInlineKey = null
        pickingInlinePlan = false
        openPlanList = false
    }

    var action by mutableStateOf<BotPlanBarAction?>(null)
    var composerWidth by mutableIntStateOf(0)
        private set

    fun observeComposerWidth(width: Int) {
        composerWidth = width
    }
}

private data class PlanVisibilityChange(val open: Boolean, val saved: Boolean = false)

internal fun BotGoalPlanRun.dockKey(): String = "goal:${task.taskId}:${task.revision}"

internal sealed interface BotPlanBarTask {
    val target: BotPlanBarTarget
    val status: String
    val title: String

    data class Goal(val run: BotGoalPlanRun) : BotPlanBarTask {
        override val target = BotPlanBarTarget(run.task.taskId, run.task.revision, run.runId)
        override val status get() = run.task.status
        override val title get() = run.plan.title
    }

    data class Recorded(val row: AgentBotUiState.TaskRow) : BotPlanBarTask {
        override val target = BotPlanBarTarget(row.taskId, row.revision)
        override val status get() = row.status
        override val title get() = row.goal
    }
}

internal fun botPlanBarTasks(
    goalRuns: List<BotGoalPlanRun>,
    projectedTasks: List<AgentBotUiState.TaskRow>,
    nativeIds: Set<String>,
): List<BotPlanBarTask> {
    val claimed = nativeIds.toMutableSet()
    return buildList {
        goalRuns.forEach { run ->
            if (claimed.add(run.task.taskId)) add(BotPlanBarTask.Goal(run))
        }
        projectedTasks.forEach { task ->
            if (claimed.add(task.taskId)) add(BotPlanBarTask.Recorded(task))
        }
    }
}

internal fun BotLiveRow.planBarTarget() =
    BotPlanBarTarget(task.taskId, task.revision, state.binding.runId)

internal fun BotLiveRow.planBarAction(enabled: Boolean, recorded: AgentBotUiState.TaskRow?): BotPlanBarAction? {
    if (!enabled || state.revoked || state.hasPendingControl || state.unresolvedActions > 0) return null
    if (task.status == BotTaskStatus.REVIEWING && !state.phase.terminal) {
        return BotPlanBarAction(planBarTarget(), R.string.bot98_planbar_action_review)
    }
    if (task.status != BotTaskStatus.RUNNING || state.phase != BotLivePhase.RUNNING) return null
    val label = confirmedPlanBarStepLabel(recorded) ?: return null
    return BotPlanBarAction(planBarTarget(), label, completed = true)
}

@StringRes
internal fun BotLiveRow.confirmedPlanBarStepLabel(recorded: AgentBotUiState.TaskRow?): Int? {
    val stepId = state.lastConfirmedStepId ?: return null
    if (state.revoked || state.confirmedSteps <= 0 || recorded == null || recorded.taskId != task.taskId || recorded.revision != task.revision) {
        return null
    }
    val step = recorded.steps.firstOrNull { it.stepId == stepId && it.status == StepExecutionStatus.SUCCEEDED }
        ?: return null
    return when (step.toolName) {
        "web" -> R.string.ux91_botfront_web
        "read" -> R.string.ux91_botfront_read
        "file_work" -> R.string.ux91_botfront_manage_files
        "download" -> R.string.bot_live_approval_kind_download
        BOT_LIVE_TERMINAL_START -> R.string.ux91_botfront_submit
        else -> null
    }
}

internal val BotPlanBarTask.active: Boolean
    get() = status in BotTaskStatus.NON_TERMINAL

internal fun BotPlanBarTask.planBarAction(): BotPlanBarAction? {
    if (this is BotPlanBarTask.Goal && run.control != BotGoalControlState.RUNNING) return null
    if (status == BotTaskStatus.REVIEWING) return BotPlanBarAction(target, R.string.bot98_planbar_action_review)
    if (status != BotTaskStatus.RUNNING || this !is BotPlanBarTask.Goal || run.runId == null) return null
    val step = run.steps.firstOrNull { it.state == BotGoalStepState.RUNNING } ?: return null
    return BotPlanBarAction(target, R.string.bot98_planbar_action_plan, stepTitle = step.title)
}

internal fun BotGoalPlanRun.availablePlanBarControls(): Set<BotGoalControlCommand> {
    if (task.status !in BotTaskStatus.NON_TERMINAL || task.status == BotTaskStatus.CANCEL_REQUESTED) {
        return emptySet()
    }
    return buildSet {
        add(BotGoalControlCommand.STOP)
        when (control) {
            BotGoalControlState.PAUSE_REQUESTED -> Unit
            BotGoalControlState.PAUSED -> add(BotGoalControlCommand.RESUME)
            BotGoalControlState.RUNNING -> if (
                task.status == BotTaskStatus.QUEUED || task.status == BotTaskStatus.RUNNING ||
                task.status == BotTaskStatus.WAITING_RESOURCE
            ) {
                add(BotGoalControlCommand.PAUSE)
            }
        }
    }
}

internal fun BotGoalStepState.planBarStepState(): ProgressStepState = when (this) {
    BotGoalStepState.PENDING -> ProgressStepState.PENDING
    BotGoalStepState.RUNNING -> ProgressStepState.RUNNING
    BotGoalStepState.REVIEWING -> ProgressStepState.NEEDS_REVIEW
    BotGoalStepState.REWORK -> ProgressStepState.NEEDS_REVIEW
    BotGoalStepState.VERIFIED -> ProgressStepState.DONE
    BotGoalStepState.SKIPPED -> ProgressStepState.SKIPPED
    BotGoalStepState.FAILED -> ProgressStepState.FAILED
    BotGoalStepState.NEEDS_USER -> ProgressStepState.WAITING
    BotGoalStepState.STOPPED -> ProgressStepState.CANCELLED
}

internal fun recordedPlanBarStepState(status: String, running: Boolean): ProgressStepState = when (status) {
    StepExecutionStatus.RUNNING -> if (running) ProgressStepState.RUNNING else ProgressStepState.UNKNOWN
    // A successful operation has returned a result. Only a goal verification receipt can count it as verified.
    StepExecutionStatus.SUCCEEDED -> ProgressStepState.DONE
    StepExecutionStatus.SKIPPED -> ProgressStepState.SKIPPED
    StepExecutionStatus.FAILED -> ProgressStepState.FAILED
    StepExecutionStatus.CANCELLED -> ProgressStepState.CANCELLED
    else -> ProgressStepState.UNKNOWN
}
