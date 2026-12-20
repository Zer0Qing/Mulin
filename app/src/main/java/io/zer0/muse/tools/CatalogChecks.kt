package io.zer0.muse.tools

import io.zer0.muse.computenode.ComputeTarget
import io.zer0.muse.computenode.ComputeTargetRouter
import io.zer0.muse.computenode.ExecutionReadiness
import io.zer0.muse.notification.ToolAlertPriority
import io.zer0.muse.tools.ToolRequirements.Channel
import io.zer0.muse.workspace.WorkspaceToolScope

internal data class CatalogChecks(
    val blocked: Map<String, String> = emptyMap(),
    val localRuntime: Map<String, String> = emptyMap(),
    val cloud: List<ExecutionReadiness>? = null,
) {
    fun runtimeBlock(name: String, hostTarget: String?): String? {
        val local = localRuntime[name] ?: return null
        val cloudBlocked = cloud != null && cloud.none { it == ExecutionReadiness.READY || it == ExecutionReadiness.UNKNOWN }
        val target = hostTarget.orEmpty().trim()
        val unavailable = when {
            target == ComputeTargetRouter.TARGET_LOCAL -> local != "已就绪"
            ComputeTargetRouter.requiresRemote(target) -> cloudBlocked
            else -> local != "已就绪" && cloudBlocked
        }
        return if (unavailable) runtimeHint(name) else null
    }

    fun needsCheck(def: ToolRegistry.ToolDef, skills: Set<String>, hostTarget: String?): Boolean = when {
        def.mcpOrigin != null -> true
        def.category == "skill" -> def.name !in skills
        def.name == NodeScriptTool.TOOL_NAME || def.name == PythonScriptTool.TOOL_NAME ->
            localRuntime[def.name] != "已就绪" || hostTarget.orEmpty().ifBlank { "local" } != "local"
        else -> false
    }

    fun runtimeHint(name: String): String? = localRuntime[name]?.let {
        val remote = when {
            cloud == null -> "未查"
            cloud.isEmpty() -> "未配置"
            ExecutionReadiness.READY in cloud -> "存在在线设备，脚本环境待复核"
            ExecutionReadiness.UNKNOWN in cloud -> "状态未确认"
            ExecutionReadiness.AUTHORIZATION_REQUIRED in cloud -> "未授权"
            ExecutionReadiness.OFFLINE in cloud -> "离线"
            else -> "不可用"
        }
        "本机 $it，云端$remote。执行位置需单独授权，不能用云端替代本机。"
    }
}

internal suspend fun ToolRegistry.checkCatalog(
    catalog: ToolRegistry.ToolCatalog,
    names: Set<String>,
    directoryRestricted: Boolean,
    execution: ToolExecutionContext,
): CatalogChecks {
    val skills = catalog.skills.filterKeys { it in names }
    val checks = catalogChecks?.invoke(skills, names) ?: CatalogChecks()
    val blocked = checks.blocked.toMutableMap()
    for (name in names) {
        val reason = when {
            ToolConfigStore.UNREADABLE in catalog.criteria?.deniedToolNames.orEmpty() -> "工具批准策略不可读。"
            name in catalog.criteria?.deniedToolNames.orEmpty() -> "已禁用。"
            else -> null
        } ?: WorkspaceToolScope.refusalForBoundDirectory(skills[name]?.implementationKotlin ?: name, directoryRestricted)
            ?: MemoryActions.blocked(name, execution.memoryUserText)
            ?: checks.runtimeBlock(name, execution.executionTarget)
        if (reason != null) blocked[name] = reason
    }
    return checks.copy(blocked = blocked)
}

internal fun ToolRegistry.postChannel(): Map<Channel, Boolean> {
    val states = ToolAlertPriority.entries.map { NotifyTool.available(it, toolAlertAvailable) }
    return when {
        true in states -> mapOf(Channel.NOTIFICATION_POST to true)
        null in states -> emptyMap()
        else -> mapOf(Channel.NOTIFICATION_POST to false)
    }
}

/** 只统计当前目录可追溯的交集，隐藏项和其他会话的名字不进入回执。 */
internal fun ToolRegistry.ToolCatalog.stages(visible: Set<String>): String {
    val local = visible.intersect(registered.keys)
    val hidden = registered.values.count { it.hiddenFromSchema }
    val sent = offered?.intersect(visible)?.size
    val excluded = registered.size - hidden - local.size
    val dispatch = if (sent == null) "本轮下发未记录" else "本轮下发 $sent，未下发 ${visible.size - sent}"
    return "已注册 ${registered.size}（隐藏 $hidden，策略、会话或版本排除 $excluded）" +
        "，另选技能 ${visible.size - local.size}。当前可发现 ${visible.size}，$dispatch。"
}

internal fun preferredCatalogTool(text: String): String? = when {
    "读取通知" in text || "最近通知" in text -> "get_recent_notifications"
    "发送通知" in text || "发布通知" in text -> "notify"
    "列出文件" in text || "目录列表" in text -> "workspace_list"
    "读取文件" in text || "工具输出" in text -> "workspace_read"
    "网页正文" in text || "读取网页" in text -> "web_fetch"
    "网页搜索" in text || "搜索网页" in text -> "web_search"
    "python" in text -> PythonScriptTool.TOOL_NAME
    else -> MemoryActions.preferred(text)
}

/** 无宿主位置授权时，不把缺省或模型给出的 auto 解释为云端优先。 */
internal fun scriptTarget(host: String, requested: String?): String? {
    val raw = host.ifBlank { requested?.takeUnless { it.isBlank() || it.trim().equals("auto", true) } ?: "local" }
    return ComputeTargetRouter.normalizeTarget(raw, allowNode = host.isNotBlank())
}

internal fun scriptTargetMatches(requested: String, target: ComputeTarget): Boolean = when (requested) {
    ComputeTargetRouter.TARGET_LOCAL -> target == ComputeTarget.LocalProot
    ComputeTargetRouter.TARGET_CLOUD -> target is ComputeTarget.RemoteNode
    ComputeTargetRouter.TARGET_AUTO -> true
    else -> target is ComputeTarget.RemoteNode && ComputeTargetRouter.nodeTarget(target.nodeId) == requested
}
