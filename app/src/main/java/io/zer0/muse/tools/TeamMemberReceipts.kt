package io.zer0.muse.tools

import io.zer0.ai.core.DelegationCallReceipt
import io.zer0.ai.core.DelegationCallState

internal fun DelegationContract.DelegationResult.memberReceipts(
    fallbackTask: String = "",
    fallbackName: String? = null,
    fallbackId: String? = null,
): List<DelegationCallReceipt> {
    val nodes = subResultTree.orEmpty().associateBy { it.requestId }
    return subResults.ifEmpty { listOf(this) }.map { result ->
        val node = nodes[result.requestId]
        val metadata = result.metadata
        DelegationCallReceipt(
            state = metadata.terminalState ?: when (node?.status) {
                "skipped" -> DelegationCallState.POLICY_BLOCKED
                "cancelled" -> DelegationCallState.CANCELLED
                else -> if (result.success) DelegationCallState.COMPLETED else DelegationCallState.FAILED
            },
            assistantId = metadata.assistantId ?: node?.assistantId ?: fallbackId,
            assistantName = metadata.assistantName ?: fallbackName,
            task = node?.task ?: fallbackTask,
            expectedModel = metadata.targetModelId,
            actualRequest = metadata.actualRequest,
            result = result.resultText.takeIf { result.success && it.isNotBlank() },
            error = result.error?.let(ToolDataPrivacy::redactText),
            httpCode = metadata.executionHttpCode,
            expectedProviderId = metadata.targetProviderId,
            retryNodeId = node?.requestId?.removePrefix("$requestId/")?.takeIf {
                !result.success && metadata.replayEvidence == TeamReplayEvidence.REQUEST_REJECTED
            },
            executionUncertain = metadata.replayEvidence == TeamReplayEvidence.UNKNOWN,
        )
    }
}
