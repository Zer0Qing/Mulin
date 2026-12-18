@file:Suppress("ReturnCount", "CyclomaticComplexMethod")

package io.zer0.muse.ui.taskcard

import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private val PLAN_ID_PATTERN = Regex(
    """(?i)\b(?:planId|plan_id)\b\s*["'`]?\s*[:=]\s*["'`]?([A-Za-z0-9_-]+)""",
)

/**
 * 从已落库的工具展示消息重放计划状态。
 *
 * 计划消息可能早于聊天首屏分页窗口,所以调用方应传入会话全量历史。
 * 没有有效步骤的记录不会进入结果,避免 UI 恢复成空计划卡。
 */
internal fun restoreAgentPlansFromHistory(
    messages: List<UIMessage>,
    sessionId: String = "default",
    settleUnfinished: Boolean = true,
    defaultTitle: () -> String = { "任务计划" },
    defaultStepTitle: (Int) -> String = { "步骤 $it" },
): Map<String, AgentPlan> {
    val plans = linkedMapOf<String, AgentPlan>()
    val ambiguousPlanIds = mutableSetOf<String>()
    val processed = mutableSetOf<kotlin.uuid.Uuid>()
    messages.forEach { message ->
        val toolInfo = message.toolCallInfo ?: return@forEach
        if (!toolInfo.isSuccess || toolInfo.budgetBlocked || !processed.add(message.id)) return@forEach
        when (toolInfo.toolName) {
            "task_plan" -> {
                val plan = parseHistoricalPlan(message, toolInfo, sessionId, defaultTitle, defaultStepTitle)
                    ?: return@forEach
                plans[plan.id]?.let { previous ->
                    ambiguousPlanIds += plan.id
                    plans["history-plan-${previous.messageId}"] = previous.settleAsCancelled(now = 0L)
                }
                plans[plan.id] = plan
            }
            "update_plan_step" -> applyHistoricalPlanUpdate(plans, ambiguousPlanIds, message, toolInfo)
        }
    }
    // 历史缺少停止时刻时保留未知值。仍活跃的会话由调用方保留未结束状态。
    return if (settleUnfinished) plans.mapValues { (_, plan) -> plan.settleAsCancelled(now = 0L) } else plans
}

internal fun planIdFromCreationResult(result: String): String? =
    PLAN_ID_PATTERN.find(result.lineSequence().firstOrNull().orEmpty())?.groupValues?.getOrNull(1)

private fun parseHistoricalPlan(
    message: UIMessage,
    toolInfo: ToolCallInfo,
    sessionId: String,
    defaultTitle: () -> String,
    defaultStepTitle: (Int) -> String,
): AgentPlan? {
    val arguments = parseHistoricalToolArguments(toolInfo.arguments) ?: return null
    val steps = parseHistoricalPlanSteps(arguments["steps"], defaultStepTitle)
    if (steps.isEmpty()) return null

    val planId = planIdFromCreationResult(toolInfo.result) ?: "history-plan-${message.id}"
    val title = historicalJsonText(arguments["title"])
        ?.trim()
        ?.takeIf { it.isNotBlank() }
        ?: defaultTitle()

    return AgentPlan(
        id = planId,
        title = title,
        steps = steps,
        sessionId = sessionId,
        createdAt = message.createdAt,
        messageId = message.id.toString(),
    )
}

private fun applyHistoricalPlanUpdate(
    plans: MutableMap<String, AgentPlan>,
    ambiguousPlanIds: Set<String>,
    message: UIMessage,
    toolInfo: ToolCallInfo,
) {
    val arguments = parseHistoricalToolArguments(toolInfo.arguments) ?: return
    val planId = historicalJsonText(arguments["planId"])?.trim()?.takeIf { it.isNotBlank() } ?: return
    // 旧更新只携带计划 ID。存在多个创建版本时，无法把其结果归给最新版本。
    if (planId in ambiguousPlanIds) return
    val plan = plans[planId] ?: return
    val stepIndex = historicalJsonText(arguments["stepIndex"])?.trim()?.toIntOrNull() ?: return
    val status = parseHistoricalPlanStatus(historicalJsonText(arguments["status"])) ?: return
    if (message.createdAt < plan.createdAt) return

    val stepId = "step-$stepIndex"
    val result = historicalJsonText(arguments["result"]).orEmpty()
    val updatedSteps = plan.steps.map { step ->
        if (step.id != stepId || message.createdAt < maxOf(step.startedAt, step.finishedAt)) {
            step
        } else {
            step.copy(
                status = status,
                result = result,
                startedAt = if (status == AgentPlanStepStatus.IN_PROGRESS) message.createdAt else step.startedAt,
                finishedAt = when (status) {
                    AgentPlanStepStatus.PENDING, AgentPlanStepStatus.IN_PROGRESS -> 0L
                    AgentPlanStepStatus.DONE, AgentPlanStepStatus.FAILED, AgentPlanStepStatus.SKIPPED,
                    AgentPlanStepStatus.TIMED_OUT, AgentPlanStepStatus.CANCELLED,
                    -> message.createdAt
                },
            )
        }
    }
    plans[planId] = plan.copy(steps = updatedSteps)
}

private fun parseHistoricalToolArguments(arguments: String): JsonObject? = runCatching {
    AppJson.decodeFromString(JsonObject.serializer(), arguments)
}.getOrNull()

private fun parseHistoricalPlanSteps(value: JsonElement?, defaultStepTitle: (Int) -> String): List<AgentPlanStep> {
    val array = when (value) {
        is JsonArray -> value
        is JsonPrimitive -> runCatching {
            AppJson.decodeFromString(JsonArray.serializer(), value.content)
        }.getOrNull()
        null, is JsonObject -> return emptyList()
    } ?: return emptyList()

    return array.mapIndexedNotNull { index, element ->
        val obj = element as? JsonObject ?: return@mapIndexedNotNull null
        AgentPlanStep(
            id = "step-$index",
            title = historicalJsonText(obj["title"])
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: defaultStepTitle(index + 1),
            description = historicalJsonText(obj["description"])
                ?.trim()
                .orEmpty(),
        )
    }
}

private fun historicalJsonText(value: JsonElement?): String? = when (value) {
    null, JsonNull -> null
    is JsonPrimitive -> value.content
    else -> AppJson.encodeToString(JsonElement.serializer(), value)
}

private val HISTORICAL_PLAN_STATUSES = mapOf(
    "pending" to AgentPlanStepStatus.PENDING,
    "todo" to AgentPlanStepStatus.PENDING,
    "in_progress" to AgentPlanStepStatus.IN_PROGRESS,
    "in-progress" to AgentPlanStepStatus.IN_PROGRESS,
    "running" to AgentPlanStepStatus.IN_PROGRESS,
    "done" to AgentPlanStepStatus.DONE,
    "complete" to AgentPlanStepStatus.DONE,
    "completed" to AgentPlanStepStatus.DONE,
    "success" to AgentPlanStepStatus.DONE,
    "failed" to AgentPlanStepStatus.FAILED,
    "error" to AgentPlanStepStatus.FAILED,
    "skipped" to AgentPlanStepStatus.SKIPPED,
    "skip" to AgentPlanStepStatus.SKIPPED,
    "cancelled" to AgentPlanStepStatus.CANCELLED,
    "canceled" to AgentPlanStepStatus.CANCELLED,
    "timed_out" to AgentPlanStepStatus.TIMED_OUT,
    "timed-out" to AgentPlanStepStatus.TIMED_OUT,
    "timeout" to AgentPlanStepStatus.TIMED_OUT,
)

private fun parseHistoricalPlanStatus(raw: String?): AgentPlanStepStatus? = raw?.trim()?.lowercase()?.let(HISTORICAL_PLAN_STATUSES::get)
