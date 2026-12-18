package io.zer0.muse.data.agentbot

internal data class BotLiveTaskReceipt(val messageId: String, val text: String, val mood: String? = null)

internal data class BotLiveTaskAdmission(val task: BotTaskEntity, val receipt: BotLiveTaskReceipt?)

internal data class BotLiveTaskRequest(
    val goal: String,
    val recordReceipt: suspend (AgentTurnIdentity) -> BotLiveTaskReceipt,
)
