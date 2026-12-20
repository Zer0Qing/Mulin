package io.zer0.muse.tools

object DeleteMemoryTool {

    fun toolDef() = ToolRegistry.ToolDef(
        name = "delete_memory",
        description = "删除已选本地事实。先 get_memory 核对原文并传 id 和 version。match 仅列候选，不能删除。纠错用 update_memory。",
        parameters = mapOf(
            "id" to "Current local fact ID.",
            "version" to "Exact version from get_memory.",
            "match" to "Search only. Never selects or deletes a match.",
        ),
        required = emptySet(),
        category = "built-in",
        parameterTypes = mapOf("id" to "integer"),
        riskLevel = ToolRiskLevel.HIGH,
    )
}
