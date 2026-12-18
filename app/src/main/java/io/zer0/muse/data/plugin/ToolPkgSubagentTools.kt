package io.zer0.muse.data.plugin

import io.zer0.ai.core.ToolDefinition
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolRiskLevel
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal class ToolPkgSubagentTools(
    private val registry: ToolRegistry,
    private val bridge: PluginToolInvokeBridge,
    private val pluginId: String,
    private val origin: ToolExecutionContext,
    private val checkActive: suspend () -> Unit,
) {
    private val registrations = registry.listTools(PURE_TOOLS).filter {
        it.name in origin.toolPkgAllowedTools && it.category == "built-in" &&
            it.riskLevel == ToolRiskLevel.SAFE && it.mcpOrigin == null && !it.hiddenFromSchema
    }.associateBy { it.name }
    val definitions: List<ToolDefinition> = registry.listToolsAsToolDefinitions(registrations.keys.toList())
        .filter { it.name in registrations }

    suspend fun run(name: String, callId: String, args: JsonObject): ToolPkgSubagent.ToolReceipt {
        val registration = registrations[name]
        if (registration == null || registry.findCatalogTool(name) !== registration ||
            args.any { (key, value) -> key !in registration.parameters || value !is JsonPrimitive || !value.isString } ||
            !args.keys.containsAll(registration.required)
        ) {
            return refused("Tool or arguments outside delegated scope")
        }
        checkActive()
        return withContext(ToolPkgToolApproval(checkActive) + PluginToolCallMarker(pluginId)) {
            val approval = bridge.gate(name, "toolpkg:$callId", args.toString())
            if (!approval.allowed) return@withContext refused("Tool approval denied")
            checkActive()
            val result = registry.executeObject(
                name,
                args,
                ToolExecutionContext(
                    scope = origin.scope,
                    sessionId = origin.sessionId,
                    spaceId = origin.spaceId,
                    assistantId = origin.assistantId,
                    resourceScope = "",
                    isSubagentContext = true,
                    mayExecute = {
                        checkActive()
                        true
                    },
                    expectedRegistration = registration,
                ),
            )
            checkActive()
            // Execution failures carry a receipt without exposing native exception text.
            ToolPkgSubagent.ToolReceipt(
                true,
                !result.isError,
                result.content.takeUnless { result.isError }.orEmpty(),
                "Tool execution failed".takeIf { result.isError },
            )
        }
    }

    private fun refused(reason: String) = ToolPkgSubagent.ToolReceipt(false, false, error = reason)

    companion object {
        private val PURE_TOOLS = listOf("calculator", "echo")
    }
}
