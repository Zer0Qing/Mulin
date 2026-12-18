package io.zer0.muse.data.session

import io.zer0.ai.core.MessageRole
import io.zer0.muse.tools.DelegationOrigin

internal fun DelegationOrigin.acceptsReceiptAnchor(agentSession: Boolean, anchor: MessageEntity): Boolean {
    if (sessionId != anchor.sessionId || anchor.id != anchorMessageId || runId.isBlank() || turnId.isBlank() ||
        anchor.deletedAt != null || anchor.superseded || branchId.isBlank()
    ) {
        return false
    }
    return when (surface) {
        DelegationOrigin.Surface.GROUP -> false
        DelegationOrigin.Surface.CHAT ->
            !agentSession &&
                (anchor.role == MessageRole.ASSISTANT.name || anchor.role == MessageRole.USER.name) &&
                (branchId == anchor.id || branchId == anchor.variantGroupId || branchId == anchor.parentGroupId)
        DelegationOrigin.Surface.AGENT ->
            agentSession && anchor.role == MessageRole.USER.name &&
                (branchId == anchor.id || branchId == anchor.variantGroupId)
    }
}

internal data class DeferredReceiptState(val owner: String?, val removed: Boolean)
