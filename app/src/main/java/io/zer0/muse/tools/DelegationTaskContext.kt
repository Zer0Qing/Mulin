package io.zer0.muse.tools

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class DelegationTaskContext(
    private val taskId: String,
    private val runId: String,
    private val revision: Int,
    private val sessionId: String,
    val mayDelegateTo: suspend (String?) -> Boolean = { true },
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<DelegationTaskContext>

    fun bind(request: DelegationContract.DelegationRequest): DelegationContract.DelegationRequest =
        request.copy(
            parentSessionId = sessionId.ifBlank { request.parentSessionId },
            metadata = request.metadata.copy(parentTaskId = taskId, parentRunId = runId, taskRevision = revision),
        )
}
