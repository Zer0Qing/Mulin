package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.AgentTurnIdentity
import io.zer0.muse.data.agentbot.BotPlanChatCommandParser
import io.zer0.muse.data.agentbot.BotPlanIntentCommand

internal enum class BotPlanChatCommand {
    HIDE, SHOW, VIEW, STOP, PAUSE, START;

    companion object {
        fun targetsPlanBar(text: String): Boolean = BotPlanChatCommandParser.targetsPlanBar(text)

        fun parse(text: String): BotPlanChatCommand? = when (BotPlanChatCommandParser.parse(text)) {
            null -> null
            BotPlanIntentCommand.HIDE -> HIDE
            BotPlanIntentCommand.SHOW -> SHOW
            BotPlanIntentCommand.VIEW -> VIEW
            BotPlanIntentCommand.STOP -> STOP
            BotPlanIntentCommand.PAUSE -> PAUSE
            BotPlanIntentCommand.START -> START
        }
    }
}

internal data class BotPlanChatRequest(
    val command: BotPlanChatCommand,
    val source: AgentTurnIdentity,
    val generation: Long,
    val screenGeneration: Long,
    val spaceId: String,
    val selection: String?,
    val quotedMessageId: String?,
    val targetsPlanBar: Boolean = false,
)
