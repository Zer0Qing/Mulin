package io.zer0.muse.tools

import java.util.concurrent.ConcurrentHashMap

/**
 * v2.x 工具瘦身阶段3:会话级"动态装载"工具名注册表。
 *
 * find_tools 命中工具后把工具名记在这里(键 = 会话作用域 id,见 [toolScopeKey]);后续请求的工具暴露
 * 过滤会把已装载工具并入 dynamicAllowed,让它们对模型持续可见。
 *
 * 注意:装载 ≠ 放行 — 只影响"可见性",审批/权限/风险链路完全不变。
 * 纯内存态,进程死亡自然丢失;不与 SessionPermissionStore(用户"本会话允许")混用。
 */
object SessionToolLoadRegistry {

    /** 单会话装载上限,防 find_tools 反复检索把工具面撑回全量。 */
    private const val MAX_LOADED_PER_SESSION = 64

    private val loaded = ConcurrentHashMap<String, Set<String>>()

    /** 记录某会话已装载的工具名(幂等;达到上限后不再新增)。 */
    fun markLoaded(sessionId: String, toolNames: Collection<String>) {
        if (sessionId.isBlank() || toolNames.isEmpty()) return
        loaded.compute(sessionId) { _, current ->
            val set = (current ?: emptySet()).toMutableSet()
            toolNames.forEach { name -> if (name.isNotBlank() && set.size < MAX_LOADED_PER_SESSION) set.add(name) }
            set
        }
    }

    /** 读取某会话已装载的工具名(无记录时为空集)。 */
    fun loadedFor(sessionId: String): Set<String> = loaded[sessionId].orEmpty()

    internal fun unregisterTool(name: String) {
        loaded.keys.forEach { key ->
            loaded.computeIfPresent(key) { _, names -> (names - name).takeIf { it.isNotEmpty() } }
        }
    }

    /** 清除某会话的装载记录(会话删除时调用);同一会话的后台任务作用域一并清除。 */
    fun clear(sessionId: String) {
        if (sessionId.isBlank()) return
        loaded.keys
            .filter { it == sessionId || it.startsWith("${sessionId}${TOOL_SCOPE_SEPARATOR}") }
            .forEach { loaded.remove(it) }
    }

    /**
     * 只保留仍属于当前会话目录的装载记录。
     *
     * 切换助手或撤回工具授权后，旧目录里的名字不能继续占据装载位，
     * 也不能在重新切回时被误当成已装载。
     */
    fun retain(sessionId: String, allowed: Set<String>) {
        if (sessionId.isBlank()) return
        loaded.computeIfPresent(sessionId) { _, current ->
            val kept = current.filterTo(mutableSetOf()) { it in allowed }
            if (kept.isEmpty()) null else kept
        }
    }
}

/** 会话作用域键的分隔符；后台任务与宿主会话共享 sessionId 时用任务作用域隔离。 */
internal const val TOOL_SCOPE_SEPARATOR = "#task:"

/**
 * 工具可见集与按需装载的归属键。
 *
 * 前台会话与后台任务会共享 originSessionId，带任务标识的调用必须分开存放，
 * 避免同名工具的可见集、技能目录和装载记录互相覆盖。
 */
internal fun toolScopeKey(sessionId: String?, executionContext: ToolExecutionContext?): String? {
    val id = sessionId?.takeIf { it.isNotBlank() } ?: return null
    val taskId = executionContext?.taskId?.takeIf { it.isNotBlank() } ?: return id
    return "${id}${TOOL_SCOPE_SEPARATOR}${taskId}"
}
