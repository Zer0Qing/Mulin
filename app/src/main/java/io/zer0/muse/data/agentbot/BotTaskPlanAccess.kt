package io.zer0.muse.data.agentbot

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.ui.taskcard.AgentPlan
import kotlinx.serialization.Serializable

class BotTaskPlanAccess internal constructor(
    internal val read: suspend (String) -> AgentPlan?,
    internal val save: suspend (AgentPlan, AgentPlan?) -> Boolean,
)

@Serializable
internal data class BotTaskPlanRecord(val contextRevision: Long, val plan: AgentPlan)

internal fun decodeBotTaskPlanRecord(payload: String): BotTaskPlanRecord? =
    resultOf { AppJson.decodeFromString(BotTaskPlanRecord.serializer(), payload) }
        .onError { _, error -> Logger.w("BotTaskPlan", "Could not read plan record", error) }
        .getOrNull()

internal fun decodeBotTaskPlan(payload: String, contextRevision: Long): AgentPlan? =
    decodeBotTaskPlanRecord(payload)?.takeIf { it.contextRevision == contextRevision }?.plan

internal fun botTaskPlanCardId(botId: String, sessionId: String, planId: String): String =
    "task-plan:$botId:$sessionId:$planId"
