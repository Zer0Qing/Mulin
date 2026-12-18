package io.zer0.muse.tools

import io.zer0.ai.core.ReasoningLevel
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.skill.SkillEntity
import kotlin.uuid.Uuid

/** 只保留本卡原有的执行范围，不保存模型请求、供应商配置或审批结论。 */
class ToolRetryOrigin internal constructor(
    val context: ToolExecutionContext,
    val turnId: String,
    val traceId: String,
    val round: Int,
    val snapshot: ToolRouteSnapshot,
    private val registrations: Map<String, ToolRegistry.ToolDef>,
) {
    val sessionId: String = requireNotNull(context.sessionId)
    private val generation = io.zer0.common.ProcessWriteGate.generation
    internal fun storageCurrent() = !io.zer0.common.ProcessWriteGate.restoring &&
        generation == io.zer0.common.ProcessWriteGate.generation

    internal fun registration(name: String) = registrations[name]

    internal suspend fun accepts(
        name: String,
        assistant: AssistantEntity,
        registry: ToolRegistry,
        loadSkill: suspend (String) -> SkillEntity?,
    ): Boolean {
        if (!assistant.enabled || assistant.id != (context.assistantId ?: "default")) return false
        if (listOf(assistant.toolIdsJson, assistant.skillIdsJson, assistant.mcpServerIdsJson).any { raw ->
                raw.isNotBlank() && runCatching { kotlinx.serialization.json.Json.decodeFromString<List<String>>(raw) }.isFailure
            }
        ) {
            return false
        }
        val criteria = ToolSchemaRules.applySavedSessionSkills(
            ToolSchemaRules.criteriaFor(assistant),
            registry.visibilityCriteria(toolScopeKey(sessionId, context)),
        )
        return when (val route = snapshot.routeFor(name)) {
            null -> false
            ToolRouteSnapshot.Route.Local -> {
                val original = registrations[name] ?: return false
                ToolSchemaRules.localSelected(name, criteria) &&
                    registry.findCatalogTool(name) === original &&
                    ToolRouteExecutionGuard(registry).validateLocal(name, snapshot) == null
            }
            is ToolRouteSnapshot.Route.Skill -> {
                route.skill.enabled && ToolSchemaRules.skillSelected(name, registry.listTools().mapTo(hashSetOf()) { it.name }, criteria) &&
                    loadSkill(name) == route.skill
            }
        }
    }

    internal fun parameters(cardId: String) = ToolLoopParams(
        sessionId = sessionId,
        traceId = traceId,
        initialAssistantId = Uuid.parse(cardId),
        baseHistorySize = 0,
        maxRounds = 1,
        tools = snapshot.definitions,
        skillMap = emptyMap(),
        routeSnapshot = snapshot,
        model = null,
        providerConfig = null,
        temperature = null,
        maxTokens = null,
        reasoningLevel = ReasoningLevel.OFF,
        turnId = turnId,
        toolExecutionContext = context,
    )

    internal companion object {
        fun capture(params: ToolLoopParams, round: Int, names: Set<String>, registry: ToolRegistry): ToolRetryOrigin? {
            val context = params.toolExecutionContext ?: return null
            val routes = params.routeSnapshot ?: return null
            if (!params.allowToolExecution || params.turnId.isBlank() || context.sessionId != params.sessionId) return null
            return ToolRetryOrigin(
                context,
                params.turnId,
                params.traceId,
                round,
                ToolRouteSnapshot(routes.definitions.filter { it.name in names }, routes.routes.filterKeys { it in names }),
                registry.listTools().filter { it.name in names }.associateBy { it.name },
            )
        }
    }
}
