package io.zer0.muse.tools

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// 同一进程内每个权限文件只允许一个 DataStore，临时授权仍由各自的会话存储管理。
private val Context.permissionDataStore by preferencesDataStore(name = "muse_session_permission")

/**
 * 会话级权限模式持久化。
 *
 * 按 sessionId 存储当前会话的工具权限模式,切换会话时自动恢复。
 *
 * v1.x: 新增"本会话允许"临时缓存([sessionAllowedTools])— 内存态,不持久化,
 * 会话切换/结束时自动失效。提供"始终允许"(持久)与"批准本次"(单次)之间的中间地带:
 * 用户在审批卡片点击"本会话允许"后,该工具在本会话内不再弹审批卡片,
 * 切换会话或冷启动后自动回到询问状态。
 */
class SessionPermissionStore(
    private val context: Context,
    private val ownerFor: (suspend (String) -> SessionPermissionOwner?)? = null,
) {
    private val lastOwners = java.util.concurrent.ConcurrentHashMap<String, SessionPermissionOwner>()

    private suspend fun currentOwner(id: String): SessionPermissionOwner? {
        val owner = try {
            ownerFor?.invoke(id)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            io.zer0.common.Logger.w("SessionPermission", "Cannot verify session scope", error)
            null
        }
        if (owner == null || lastOwners.put(id, owner) != owner) clearSession(id)
        return owner
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /**
     * 会话级临时允许缓存:sessionId → 已允许工具名集合。
     *
     * 纯内存态([Volatile] + [Synchronized] 保护),不持久化到 DataStore,
     * App 进程死亡自然丢失。切换会话时由调用方(ChatViewModel)显式清除旧会话条目。
     */
    @Volatile
    private var sessionAllowedTools: Map<String, Map<String, ToolRegistry.SessionGrant?>> = emptyMap()

    @Volatile
    internal var resolveGrant: ((String, String) -> ToolRegistry.SessionGrant?)? = null

    companion object {
        private val PERMISSION_MODES_KEY = stringPreferencesKey("session_permission_modes")
    }

    /**
     * 会话权限模式所属的上下文。
     *
     * [workspaceId] 为目标会话的目录授权版本。创建时间区分同名重建的助手和会话。
     * 切换工作区或助手后旧模式不再命中，读取回退默认模式。
     */
    @Serializable
    data class SessionPermissionOwner(
        val workspaceId: String,
        val assistantId: String,
        val assistantCreatedAt: Long = 0L,
        val sessionCreatedAt: Long = 0L,
    )

    @Serializable
    data class StoredModes(
        val modes: Map<String, SessionPermissionMode> = emptyMap(),
        val owners: Map<String, SessionPermissionOwner> = emptyMap(),
    )

    /** 应用入口在每次审批前读取目标会话。归属不可读时禁止沿用放行决定。 */
    suspend fun getMode(sessionId: String, defaultMode: SessionPermissionMode = SessionPermissionMode.ASK): SessionPermissionMode {
        val stored = parseModes(context.permissionDataStore.data.first())
        if (ownerFor == null) return stored.modes[sessionId] ?: defaultMode
        val owner = currentOwner(sessionId) ?: return restricted(defaultMode)
        val mode = resolveStoredMode(stored, sessionId, defaultMode, owner, null)
        if (sessionId in stored.modes && stored.owners[sessionId] != owner) {
            // 只覆盖刚刚核实为过期的记录，不覆盖用户并发保存的新授权。
            context.permissionDataStore.edit { prefs ->
                val latest = parseModes(prefs)
                if (latest.owners[sessionId] == stored.owners[sessionId] && latest.modes[sessionId] == stored.modes[sessionId]) {
                    prefs[PERMISSION_MODES_KEY] = json.encodeToString(StoredModes(
                        latest.modes + (sessionId to mode), latest.owners + (sessionId to owner),
                    ))
                }
            }
        }
        return mode
    }

    private fun restricted(mode: SessionPermissionMode): SessionPermissionMode =
        if (mode == SessionPermissionMode.STRICT) mode else SessionPermissionMode.ASK

    suspend fun getMode(
        sessionId: String,
        defaultMode: SessionPermissionMode,
        owner: SessionPermissionOwner?,
        parentSessionId: String? = null,
    ): SessionPermissionMode = resolveStoredMode(parseModes(context.permissionDataStore.data.first()), sessionId, defaultMode, owner, parentSessionId)

    internal fun resolveStoredMode(
        stored: StoredModes,
        sessionId: String,
        defaultMode: SessionPermissionMode,
        owner: SessionPermissionOwner?,
        parentSessionId: String?,
    ): SessionPermissionMode {
        val ownMode = stored.modes[sessionId]
        if (ownMode != null) {
            return if (owner != null && stored.owners[sessionId] == owner) ownMode else restricted(defaultMode)
        }
        if (owner != null && parentSessionId != null && parentSessionId != sessionId) {
            val parentMode = stored.modes[parentSessionId] ?: return defaultMode
            return if (stored.owners[parentSessionId] == owner) parentMode else restricted(defaultMode)
        }
        return defaultMode
    }

    /** 由应用注入归属解析器，不能用调用方提供的身份替换实际会话。 */
    suspend fun setMode(sessionId: String, mode: SessionPermissionMode, owner: SessionPermissionOwner? = null) {
        val actual = if (ownerFor == null) owner else currentOwner(sessionId)
        val effective = if (ownerFor != null && actual == null) restricted(mode) else mode
        context.permissionDataStore.edit { prefs ->
            val stored = parseModes(prefs)
            val modes = stored.modes.toMutableMap().apply { put(sessionId, effective) }
            val owners = stored.owners.toMutableMap()
            if (actual != null) owners[sessionId] = actual else owners.remove(sessionId)
            prefs[PERMISSION_MODES_KEY] = json.encodeToString(StoredModes(modes, owners))
        }
    }

    /** 清除指定会话的权限设置(会话删除时调用)。 */
    suspend fun clearMode(sessionId: String) = clearModes(setOf(sessionId))

    internal suspend fun clearModes(sessionIds: Set<String>) {
        sessionIds.forEach { id -> lastOwners.remove(id); clearSession(id) }
        context.permissionDataStore.edit { prefs ->
            if (prefs[PERMISSION_MODES_KEY] == null) return@edit
            val stored = parseModes(prefs)
            val current = stored.modes.toMutableMap()
            current.keys.removeAll(sessionIds)
            val owners = stored.owners.toMutableMap()
            owners.keys.removeAll(sessionIds)
            prefs[PERMISSION_MODES_KEY] = json.encodeToString(StoredModes(current, owners))
        }
    }

    // ══════════════════════════════════════════════════════════════════════
    // v1.x: 会话级临时允许缓存(内存态,不持久化)
    // ══════════════════════════════════════════════════════════════════════

    /**
     * 判断某工具在当前会话是否已临时允许(本会话不再问)。
     *
     * @return true 表示用户此前在本会话内点过"本会话允许",应直接 Auto 执行不再弹审批卡片
     */
    fun isAllowedThisSession(sessionId: String, toolName: String): Boolean {
        val grants = sessionAllowedTools[sessionId] ?: return false
        if (toolName !in grants) return false
        if (!isMcpTool(toolName)) return true
        // MCP 会话授权必须绑定到当前注册与选择；解析器未就绪时直接拒绝，不沿用旧审批。
        val resolver = resolveGrant ?: return false
        val binding = grants[toolName] ?: return false
        return binding == resolver(sessionId, toolName)
    }

    /**
     * 读取指定会话的临时允许工具名集合(工具暴露分层用);无记录时为空集。
     *
     * v2.x 工具瘦身阶段1:已授权的工具(GLOBAL 类)在后续请求中维持可见。
     */
    fun allowedToolsThisSession(sessionId: String): Set<String> =
        sessionAllowedTools[sessionId].orEmpty().keys.filterTo(mutableSetOf()) { isAllowedThisSession(sessionId, it) }

    private fun isMcpTool(name: String): Boolean = name.startsWith("mcp_") && name.contains("__")

    /**
     * 把工具加入当前会话的临时允许集合。
     *
     * 由 ChatViewModel 在用户点击"本会话允许"按钮时调用。
     * 仅影响本会话,切换会话/冷启动后自动失效(由 [clearSession] 或进程死亡清理)。
     */
    @Synchronized
    fun allowToolForSession(sessionId: String, toolName: String) {
        val resolver = resolveGrant
        val binding = if (isMcpTool(toolName) && resolver != null) {
            resolver(sessionId, toolName) ?: return
        } else {
            null
        }
        sessionAllowedTools = sessionAllowedTools + (sessionId to (sessionAllowedTools[sessionId].orEmpty() + (toolName to binding)))
    }

    /**
     * 只收回指定工具，保留同一会话内其他临时允许。
     *
     * @return 本次确实移除了记录时为 true；重复撤回不改变状态。
     */
    @Synchronized
    fun revokeToolForSession(sessionId: String, toolName: String): Boolean {
        val current = sessionAllowedTools.toMutableMap()
        val set = current[sessionId] ?: return false
        if (toolName !in set) return false
        val next = set - toolName
        if (next.isEmpty()) current.remove(sessionId) else current[sessionId] = next
        sessionAllowedTools = current
        return true
    }

    /**
     * 清除指定会话的临时允许集合。
     *
     * 由 ChatViewModel 在切换会话/新建会话时对旧会话调用,实现"会话结束自动失效"。
     */
    @Synchronized
    fun clearSession(sessionId: String) {
        if (sessionAllowedTools.isEmpty()) return
        val current = sessionAllowedTools.toMutableMap()
        current.remove(sessionId)
        sessionAllowedTools = current
    }

    /**
     * 清除全部会话的临时允许集合(应用进程级清理用,通常不需要,进程死亡自然丢失)。
     */
    @Synchronized
    fun clearAllSessions() {
        sessionAllowedTools = emptyMap()
    }

    private fun parseModes(prefs: Preferences): StoredModes {
        val raw = prefs[PERMISSION_MODES_KEY] ?: return StoredModes()
        return try {
            json.decodeFromString<StoredModes>(raw)
        } catch (error: Exception) {
            io.zer0.common.Logger.w("SessionPermission", "Invalid saved modes", error)
            StoredModes()
        }
    }
}
