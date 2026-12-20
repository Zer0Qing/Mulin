package io.zer0.muse.tools

import io.zer0.ai.core.ToolDefinition

/**
 * Lightweight boundary for resumed/background tool calls.
 * A turn may outlive dynamic MCP/skill registration, so callers must validate
 * the current registry before invoking ToolRegistry directly.
 */
class ToolRouteExecutionGuard(private val registry: ToolRegistry) {
    fun validateLocal(name: String, snapshot: ToolRouteSnapshot? = null): String? {
        val current = registry.listTools().firstOrNull { it.name == name }
            ?: return "工具不存在或已注销: $name"
        if (snapshot != null) {
            val registration = snapshot.registrations[name]
            if (registration != null && !registry.registrationIsCurrent(name, registration)) {
                return "工具已重新登记，请重新查找工具。"
            }
            when (val route = snapshot.routeFor(name)) {
                null -> return "工具未在当前路由中暴露: $name"
                is ToolRouteSnapshot.Route.Skill -> return "工具路由已变更为 skill: $name"
                ToolRouteSnapshot.Route.Local -> {
                    val expected = snapshot.definitions.firstOrNull { it.name == name }
                    // Compare against the same normalized ToolDefinition that was exposed to the model.
                    // ToolDef.rawParametersJsonSchema is null for built-in tools whose schema is generated
                    // from parameters/required/parameterTypes; comparing it directly would reject every
                    // such tool as "definition changed" on resumed execution.
                    val currentDefinition = registry.listToolsAsToolDefinitions(includeAppUiVisibility = name == AppUiVisibilityTool.NAME)
                        .firstOrNull { it.name == name }
                    if (expected != null &&
                        (currentDefinition == null || !definitionMatches(expected, currentDefinition))
                    ) {
                        return "工具定义已变更，拒绝执行: $name"
                    }
                }
            }
        }
        return null
    }

    internal suspend fun executeHostCall(
        call: io.zer0.ai.core.ToolCall,
        argumentsJson: String,
        snapshot: ToolRouteSnapshot,
        executionContext: ToolExecutionContext,
        confirmed: Boolean,
    ): String {
        val registration = snapshot.registrations[call.name]
        if (registration?.definition?.mcpOrigin?.requiresFreshApproval != true) {
            return executeFromJson(call.name, argumentsJson, snapshot, executionContext)
        }
        if (!confirmed || call.arguments != argumentsJson || !registry.registrationIsCurrent(call.name, registration)) {
            return "Error: Fresh MCP confirmation required."
        }
        return kotlinx.coroutines.withContext(McpCallApproval(call, registration, executionContext)) {
            executeFromJson(call.name, argumentsJson, snapshot, executionContext)
        }
    }

    suspend fun executeFromJson(
        name: String,
        argumentsJson: String,
        snapshot: ToolRouteSnapshot? = null,
        executionContext: ToolExecutionContext? = null,
    ): String {
        if (snapshot != null && !registry.currentSnapshotRoute(snapshot, name, executionContext)) {
            return "Error: 工具或权限已变化。请重新查找工具。"
        }
        validateLocal(name, snapshot)?.let { return "Error: $it" }
        val registration = snapshot?.registrations?.get(name)
        val execution = if (registration != null) {
            val scope = executionContext
            if (scope == null || (name in MemoryActions.all || name == "mcp_login") && scope.mayExecute == null) {
                return "Error: Original tool authorization is missing."
            }
            val route = checkNotNull(snapshot)
            scope.copy(
                expectedRouteRegistration = registration,
                mayExecute = {
                    scope.mayExecute?.invoke() != false && registry.currentSnapshotRoute(route, name, scope)
                },
            )
        } else {
            executionContext
        }
        return if (execution == null) {
            registry.executeFromJson(name, argumentsJson)
        } else {
            registry.executeFromJson(name, argumentsJson, execution)
        }
    }

    private fun definitionMatches(expected: ToolDefinition, current: ToolDefinition): Boolean = expected.name == current.name &&
        expected.description == current.description &&
        expected.parametersJsonSchema == current.parametersJsonSchema
}
