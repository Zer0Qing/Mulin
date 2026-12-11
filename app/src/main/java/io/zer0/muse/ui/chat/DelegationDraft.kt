package io.zer0.muse.ui.chat

import io.zer0.ai.core.DelegationCallReceipt
import io.zer0.ai.core.DelegationCallState
import io.zer0.muse.data.groupchat.resolveGroupChatModel

internal fun ChatUiState.delegationDraft(assistantId: String, task: String): DelegationCallReceipt {
    val assistant = assistants.firstOrNull { it.id == assistantId && it.enabled }
    val route = assistant?.let {
        resolveGroupChatModel(
            it,
            providers,
            activeProviderId,
            selectedModelId,
            strictDefault = defaultChatBinding != null,
        )
    }
    return DelegationCallReceipt(
        state = DelegationCallState.AWAITING_APPROVAL,
        assistantId = assistant?.id,
        assistantName = assistant?.name,
        task = task,
        expectedModel = route?.model?.name,
        expectedProviderId = route?.provider?.id,
    )
}
