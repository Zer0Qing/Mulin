package io.zer0.muse.data.agentbot

internal data class InquiryMission(
    val task: BotTaskEntity,
    val live: BotLiveState?,
    val steps: Int = 0,
    val total: Int = 0,
)
