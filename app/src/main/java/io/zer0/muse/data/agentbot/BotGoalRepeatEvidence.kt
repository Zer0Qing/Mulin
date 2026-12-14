package io.zer0.muse.data.agentbot

internal fun hasSettledRepeatStep(step: TaskStepEntity, reviewedTeamStep: Boolean): Boolean {
    if (step.finishedAt <= 0L) return false
    val executed = when (step.status) {
        StepExecutionStatus.SKIPPED -> return true
        StepExecutionStatus.SUCCEEDED -> true
        StepExecutionStatus.FAILED, StepExecutionStatus.CANCELLED -> false
        else -> return false
    }
    return when (step.sideEffect) {
        StepSideEffect.READ_ONLY -> true
        StepSideEffect.RETRY_SAFE -> executed
        // A validated team receipt can settle the synthetic delegation wrapper.
        StepSideEffect.NO_BLIND_REPLAY -> executed && reviewedTeamStep &&
            step.toolName == "delegate_agent" && step.nodeId.isNotBlank() && step.assigneeBotId.isNotBlank()
        else -> false
    }
}

