package io.zer0.muse.mcp

import android.content.Context
import io.zer0.muse.extension.ExtensionFailure
import io.zer0.muse.extension.ExtensionOperation
import io.zer0.muse.extension.ExtensionRunHistory
import io.zer0.muse.extension.ExtensionStage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.plugin.ToolPkgMcpStatus
import io.zer0.muse.data.plugin.ToolPkgSettingsCommit
import io.zer0.muse.data.plugin.ToolPkgSettingsRejection
import io.zer0.muse.runtime.MuseRuntime
import io.zer0.muse.runtime.RuntimeRecovery
import io.zer0.muse.runtime.RuntimeRecoveryPolicy
import io.zer0.muse.runtime.StartupStage
import io.zer0.muse.tools.ToolApprovalPolicy
import io.zer0.muse.tools.ToolConfigStore
import io.zer0.muse.tools.ToolIdentityBinding
import io.zer0.muse.tools.ToolOutcome
import io.zer0.muse.tools.ToolPermissionResolver
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.tools.ToolResultSemantics
import io.zer0.muse.tools.ToolSchemaRules
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * Phase 9.5 (M3): MCP server 注册表 + 持久化 + ToolRegistry 桥接。
 *
 * 职责:
 *  1. 持久化 MCP server 配置到 DataStore(JSON 整存整取)
 *  2. 管理多个 [McpClient] 实例(每个 [McpServerConfig] 对应一个)
 *  3. 连接成功后,把 server 暴露的 tools 注册到本地 [ToolRegistry],
 *     工具名加前缀 `mcp_{serverId}__{toolName}` 避免命名冲突
 *  4. 暴露 [serversState] StateFlow 供 UI 观察所有 server 的连接状态
 *  5. 断开连接时,从 ToolRegistry 注销对应工具
 *
 * 调用方:
 *  - [ChatViewModel] 启动时调用 [startAll] 连接所有启用的 server
 *  - [io.zer0.muse.ui.SettingsScreen] 通过 [addServer] / [removeServer] / [updateServer] 管理
 *  - [io.zer0.muse.tools.ToolRegistry] 收到 LLM tool call 时,通过 `mcp_` 前缀路由到 [McpClient.callTool]
 *
 * 持久化策略:
 *  - DataStore Preferences key="mcp_servers_json",值是 [McpServerConfig] 列表 JSON
 *  - 内存里 [servers] 是当前配置列表,[clients] 是对应的 client 实例 map
 *  - [serversState] 是 server id → 连接状态的快照,UI 实时刷新
 *
 * 独立编写(按 MCP 官方规范),Apache 2.0。
 */
/** v1.0.92 (B-6): server id 合法形态(与工具名 "mcp_{id}__{tool}" 前缀约定对齐)。 */
private val SERVER_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,64}$")

internal fun parseMcpRemoteAddress(url: String): java.net.URI? {
    val address = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return null
    val allowed = address.scheme?.lowercase() in setOf("http", "https")
    return address.takeIf {
        allowed && it.host != null && it.userInfo == null && it.fragment == null && (it.port == -1 || it.port in 1..65535)
    }
}

class McpRegistry(
    private val toolRegistry: ToolRegistry,
    private val settings: io.zer0.muse.data.SettingsRepository,
    private val context: Context,
    private val assistantRepository: io.zer0.muse.data.assistant.AssistantRepository? = null,
    private val toolConfigStore: ToolConfigStore? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + GlobalCoroutineExceptionHandler)

    /** 当前所有 MCP server 配置(内存 + 持久化)。 */
    private val _servers = MutableStateFlow<List<McpServerConfig>>(emptyList())
    private var lastReadableServers = emptyList<McpServerConfig>()
    val servers: StateFlow<List<McpServerConfig>> = _servers.asStateFlow()
    private val _readFailed = MutableStateFlow(false)
    internal val readFailed = _readFailed.asStateFlow()

    /** 每个 server 的连接状态快照(server id → state)。 */
    private val _serversState = MutableStateFlow<Map<String, McpConnectionState>>(emptyMap())
    val serversState: StateFlow<Map<String, McpConnectionState>> = _serversState.asStateFlow()

    enum class ConnectionIssue {
        INVALID_ADDRESS,
        DnsFailed,
        ADDRESS_BLOCKED,
        RUNTIME_REQUIRED,
        START_FAILED,
        HANDSHAKE_FAILED,
        PROTOCOL_UNSUPPORTED,
        TIMED_OUT,
        TOOLS_FAILED,
    }

    data class ServerStatus(
        val connection: McpConnectionState = McpConnectionState.DISCONNECTED,
        val tools: List<McpTool>? = null,
        val issue: ConnectionIssue? = null,
        val lastConnectedAt: Long = 0,
        val lastSuccessfulToolAt: Long = 0,
        val protocolVersion: String? = null,
        val catalogRevision: Long = 0L,
    )

    private val _serverStatuses = MutableStateFlow<Map<String, ServerStatus>>(emptyMap())
    val serverStatuses: StateFlow<Map<String, ServerStatus>> = _serverStatuses.asStateFlow()
    private val clients = ConcurrentHashMap<String, McpClient>()
    internal val login = McpLogin(this, settings, assistantRepository) { clients[it] }
    private val grantVersions = ConcurrentHashMap<String, String>()
    private val freshApprovals = ConcurrentHashMap<String, Boolean>()
    private val catalogSerial = ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private val clientConfigs = mutableMapOf<String, McpServerConfig>()
    private val clientJobs = mutableMapOf<String, Job>()
    internal val runHistory = ExtensionRunHistory.get(context, ExtensionRunHistory.Domain.MCP)
    private val connectionLock = Any()
    private val configLock = Mutex()

    data class ServerReadiness(
        val connected: Boolean,
        val toolsReady: Boolean,
        val assistantBound: Boolean,
    )

    suspend fun readiness(serverId: String, assistantId: String = "default"): ServerReadiness {
        val status = serverStatuses.value[serverId]
        val repo = assistantRepository
        val assistantBound = repo?.getById(assistantId)?.let { assistant ->
            repo.parseMcpServerIds(assistant).contains(serverId)
        } ?: false
        return ServerReadiness(status?.connection == McpConnectionState.CONNECTED, status?.tools != null, assistantBound)
    }

    internal suspend fun assistantGeneration(id: String): Long? =
        assistantRepository?.getById(id)?.takeIf { it.enabled }?.createdAt

    /** Use the live, decoded assistant selection before discovery and again at the network boundary. */
    internal suspend fun permitsMcp(assistantId: String, serverId: String, tool: String?): Boolean {
        val repo = assistantRepository ?: return false
        val assistant = repo.getById(assistantId) ?: return false
        if (!assistant.enabled || assistant.id != assistantId) return false
        val selected = io.zer0.muse.data.assistant.DefaultAssistantTools.parseSelection(assistant.toolIdsJson) ?: return false
        if (serverId !in repo.parseMcpServerIds(assistant) || settings.chatPreferencesFlow.first().pauseToolExecution) return false
        val store = toolConfigStore ?: return false
        val global = store.policiesFlow.first()
        val local = store.assistantPolicies.observe(assistant).first()
        val denied = global.filterValues { it == ToolApprovalPolicy.ALWAYS_DENY }.keys +
            local.filterValues { it == ToolApprovalPolicy.ALWAYS_DENY || it == ToolApprovalPolicy.AUTO_REVIEW }.keys
        val criteria = ToolSchemaRules.criteriaFor(assistant, denied)
        if (tool != null) {
            val name = McpToolName.registeredName(serverId, tool)
            return ToolSchemaRules.localSelected(name, criteria) && McpToolName.legacyName(serverId, tool) !in denied
        }
        if (!ToolSchemaRules.localSelected("mcp_login", criteria)) return false
        val candidates = selected.filter { McpToolName.belongsTo(it, serverId) }
        if (candidates.isNotEmpty()) return candidates.any { ToolSchemaRules.localSelected(it, criteria) }
        return selected.isEmpty() || "mcp_login" in selected
    }

    internal suspend fun offersLogin(assistantId: String, text: String): Boolean {
        if (text.isBlank() || io.zer0.muse.tools.ToolExposurePolicy.shouldDisableTools(text)) return false
        val assistant = assistantRepository?.getById(assistantId)?.takeIf { it.enabled } ?: return false
        val policy = toolConfigStore ?: return false
        val denied = policy.policiesFlow.first().filterValues { it == ToolApprovalPolicy.ALWAYS_DENY }.keys
        val pool = toolRegistry.captureDefinitions()
        val visible = ToolSchemaRules.selectLocalTools(pool.definitions, ToolSchemaRules.criteriaFor(assistant, denied))
        return io.zer0.muse.tools.ToolExposurePolicy.filterToolsForRequest(text, visible).any { it.name == "mcp_login" }
    }

    private fun approvalIdentity(name: String): String? {
        val config = servers.value.singleOrNull { McpToolName.belongsTo(name, it.id) } ?: return null
        val tool = serverStatuses.value[config.id]?.tools?.singleOrNull {
            McpToolName.registeredName(config.id, it.name) == name
        } ?: return null
        val client = clients[config.id] ?: return null
        val identity = client.grantIdentity + grantVersions[config.id].orEmpty()
        return McpApprovalIdentity.forRegistration(config, tool, identity)
    }

    init {
        ToolIdentityBinding.mcpIdentityResolver = ::approvalIdentity
        registerManagementTools()
        scope.launch {
            settings.mcpServerSnapshot.collect {
                configLock.withLock { reloadServers() }
            }
        }
    }

    private suspend fun reloadServers() {
        val fresh = settings.mcpServerSnapshot.first()
        _readFailed.value = fresh == null
        reconcile(fresh.orEmpty(), readable = fresh != null)
    }

    suspend fun addServer(config: McpServerConfig): Boolean = addServers(listOf(config))

    suspend fun addServers(configs: List<McpServerConfig>): Boolean = configLock.withLock {
        val current = settings.mcpServerSnapshot.first() ?: return@withLock false
        val ids = configs.map { it.id }
        if (ids.isEmpty() || ids.any { !SERVER_ID_REGEX.matches(it) } || configs.any { !canSave(it) } ||
            ids.distinct().size != ids.size || current.any { it.id in ids }
        ) {
            return@withLock false
        }
        val updated = current + configs
        persist(updated, current)
        reconcile(updated)
        true
    }

    suspend fun updateServer(config: McpServerConfig, expected: McpServerConfig? = null): Boolean = configLock.withLock {
        val current = settings.mcpServerSnapshot.first() ?: return@withLock false
        val prior = current.firstOrNull { it.id == config.id } ?: return@withLock false
        if (!canSave(config) || expected != null && prior.copy(lastConnectedAt = expected.lastConnectedAt) != expected) {
            return@withLock false
        }
        val next = if (expected != null && prior.sameTokenTarget(config) && prior.command == config.command) {
            config.copy(lastConnectedAt = prior.lastConnectedAt)
        } else {
            config
        }
        val updated = current.map { if (it.id == config.id) next else it }
        if (updated != current) persist(updated, current)
        reconcile(updated)
        true
    }

    internal fun canSave(config: McpServerConfig): Boolean = if (config.transportType == McpTransportType.STDIO) {
        config.command.isNotBlank() && McpStdioCommand.syntaxError(config.command) == null
    } else {
        parseMcpRemoteAddress(config.url) != null
    }

    suspend fun setEnabled(id: String, enabled: Boolean) = configLock.withLock {
        val current = settings.mcpServersFlow.first()
        check(current.any { it.id == id })
        val updated = current.map { if (it.id == id) it.copy(enabled = enabled) else it }
        if (updated != current) persist(updated, current)
        reconcile(updated)
    }

    private fun reconcile(configs: List<McpServerConfig>, readable: Boolean = true) = synchronized(connectionLock) {
        var identityChangedIds: List<String> = emptyList()
        if (readable) {
            val configured = configs.associateBy(McpServerConfig::id)
            identityChangedIds = lastReadableServers.filter { old ->
                val next = configured[old.id]
                next == null || McpApprovalIdentity.of(next) != McpApprovalIdentity.of(old)
            }.map { it.id }
            lastReadableServers.forEach { old ->
                val replacement = configured[old.id]?.copy(enabled = old.enabled, lastConnectedAt = old.lastConnectedAt)
                if (replacement != old) runHistory.forget(ExtensionRunHistory.key(old.id))
            }
            lastReadableServers = configs
        }
        _servers.value = configs
        // 临时安全模式或退避窗口内不连接外部 MCP；已连接的会被断开（下方 changed 为空映射时命中）。
        val blocked = RuntimeRecovery.isExtensionStartBlocked(context)
        val enabled = if (blocked) emptyMap() else configs.filter { it.isConnectable() }.associateBy { it.id }
        val changed = clientConfigs.filter { (id, old) -> enabled[id]?.copy(lastConnectedAt = 0) != old }.keys.toList()
        changed.forEach(::disconnectServer)
        if (identityChangedIds.isNotEmpty() && toolConfigStore != null) {
            val ids = identityChangedIds
            scope.launch { revokeMcpApprovals(ids) }
        }
        enabled.values.forEach(::connectServer)
    }

    /** 服务身份变化或移除后，旧服务工具的持久审批作废（显式拒绝保留），必须重新批准。 */
    private suspend fun revokeMcpApprovals(serverIds: List<String>) {
        val store = toolConfigStore ?: return
        runCatching {
            store.revokeMcpServerPolicies(serverIds)
        }.onFailure { error ->
            Logger.w(TAG, "无法清理变更 MCP 服务的旧审批", error)
        }
    }

    /** 配置工具使用的幂等写入：同 id 时更新，否则新增。 */
    suspend fun upsertServer(config: McpServerConfig): String {
        // G2: 入口 SSRF 校验 — 拒绝把新 MCP 指向内网/RFC1918/169.254/metadata 等地址
        // (loopback 除外,Ollama/本地 MCP host 开发场景)。已存在的 server 允许重连原配置
        // (loopback 放行由 isSsrfBlocked 内置,非 loopback 的存量内网配置保持可用,
        //  仅在重新 upsert 时被拦)。
        if (withContext(Dispatchers.IO) { config.isSsrfBlocked() }) {
            return "MCP 服务器 ${config.name}(${config.id}) URL 指向内网/保留地址,已被 SSRF 防护拒绝(仅允许 http/https 公网地址或 localhost)。"
        }
        val existing = _servers.value.firstOrNull { it.id == config.id }
        val saved = if (existing != null) updateServer(config, existing) else addServer(config)
        if (!saved) return "MCP 服务器写入失败。"
        val status = if (config.enabled) "正在连接" else "已停用"
        return "已保存 MCP 服务器 " + config.name + "，" + status + "。"
    }

    suspend fun bindServerToAssistant(serverId: String, assistantId: String = "default"): String = configLock.withLock {
        if (_servers.value.none { it.id == serverId }) return@withLock "找不到 MCP 服务器: $serverId"
        val repo = assistantRepository ?: return@withLock "助手仓库未就绪，无法绑定 MCP。"
        var message = "找不到助手: $assistantId"
        repo.withMcpBindingsTransaction {
            val assistant = repo.getById(assistantId) ?: return@withMcpBindingsTransaction
            val ids = repo.parseMcpServerIds(assistant)
            if (serverId !in ids) {
                repo.updateMcpServerIds(assistant.id, repo.serializeStringList(ids + serverId))
                message = "已将 MCP $serverId 绑定到助手 " + assistant.name + "。"
            } else {
                message = "MCP $serverId 已经绑定到助手 " + assistant.name + "。"
            }
        }
        message
    }

    suspend fun setAssistantBindings(serverId: String, assistantIds: Set<String>, expected: Set<String>? = null) = configLock.withLock {
        val repo = checkNotNull(assistantRepository)
        check(_servers.value.any { it.id == serverId })
        repo.withMcpBindingsTransaction { applyBindings(repo, serverId, assistantIds, expected) }
    }

    private suspend fun applyBindings(
        repo: io.zer0.muse.data.assistant.AssistantRepository,
        serverId: String,
        assistantIds: Set<String>,
        expected: Set<String>?,
    ) {
        val assistants = repo.getAll()
        val current = assistants.filter { serverId in repo.parseMcpServerIds(it) }.map { it.id }.toSet()
        check(expected == null || current == expected)
        check(assistants.map { it.id }.containsAll(assistantIds))
        assistants.forEach { assistant ->
            val before = repo.parseMcpServerIds(assistant).toSet()
            val after = if (assistant.id in assistantIds) before + serverId else before - serverId
            if (after != before) repo.updateMcpServerIds(assistant.id, repo.serializeStringList(after.toList()))
        }
    }

    internal sealed interface TrialAccess {
        data object Unavailable : TrialAccess
        data object Ready : TrialAccess
        data class NeedsTools(val toolIds: Set<String>) : TrialAccess
    }

    internal fun trialAccess(serverId: String, assistant: AssistantEntity, deniedToolIds: Set<String>): TrialAccess {
        val status = serverStatuses.value[serverId] ?: return TrialAccess.Unavailable
        if (!assistant.enabled || status.connection != McpConnectionState.CONNECTED) return TrialAccess.Unavailable
        val candidates = status.tools.orEmpty().mapTo(linkedSetOf()) { McpToolName.registeredName(serverId, it.name) } - deniedToolIds
        if (candidates.isEmpty()) return TrialAccess.Unavailable

        val criteria = ToolSchemaRules.criteriaFor(assistant, deniedToolIds).copy(mcpServerIds = setOf(serverId))
        return if (candidates.any { ToolSchemaRules.localSelected(it, criteria) }) {
            TrialAccess.Ready
        } else {
            TrialAccess.NeedsTools(candidates)
        }
    }

    internal suspend fun canOpenAssistantTrial(serverId: String, assistantId: String): Boolean = configLock.withLock {
        val repo = assistantRepository ?: return@withLock false
        val assistant = repo.getById(assistantId) ?: return@withLock false
        if (serverId !in repo.parseMcpServerIds(assistant)) return@withLock false
        val denied = toolConfigStore?.policiesFlow?.first()
            ?.filterValues { it == ToolApprovalPolicy.ALWAYS_DENY }?.keys.orEmpty()
        trialAccess(serverId, assistant, denied) == TrialAccess.Ready
    }

    suspend fun removeServer(id: String) = configLock.withLock {
        val current = settings.mcpServersFlow.first()
        val updated = current.filterNot { it.id == id }
        if (updated != current) persist(updated, current)
        reconcile(updated)
        assistantRepository?.removeMcpServerBinding(id)
    }

    /** The settings collector owns start-up. An explicit refresh also serves consumers starting on the first turn. */
    fun startAll() {
        scope.launch { RuntimeRecovery.markStartupEntry(context) }
        if (_servers.value.isNotEmpty()) return
        scope.launch { configLock.withLock { reloadServers() } }
    }

    /** 退出临时安全模式后，按当前配置重新评估并连接外部 MCP。 */
    fun resumeAfterSafeMode() {
        scope.launch { configLock.withLock { reconcile(_servers.value) } }
    }

    fun reconnect(id: String): Boolean = synchronized(connectionLock) {
        if (RuntimeRecovery.isSafeModeActive(context)) {
            Logger.i(TAG, "临时安全模式已开启，跳过 MCP 重连: $id")
            return@synchronized false
        }
        val config = _servers.value.firstOrNull { it.id == id && it.isConnectable() } ?: return@synchronized false
        disconnectServer(id)
        connectServer(config)
        true
    }

    internal fun toolPkgReconnectTargets(): List<McpServerConfig> = synchronized(connectionLock) {
        if (RuntimeRecovery.isExtensionStartBlocked(context)) return@synchronized emptyList()
        _servers.value.filter { config ->
            val address = parseMcpRemoteAddress(config.url)
            config.isConnectable() && config.transportType == McpTransportType.STREAMABLE_HTTP &&
                address?.scheme.equals("https", ignoreCase = true) && address?.userInfo == null &&
                !config.oauthConfig.enabled && !config.feishuAuth.enabled &&
                _serverStatuses.value[config.id]?.let {
                    it.connection == McpConnectionState.CONNECTED && it.tools != null
                } == true
        }
    }

    internal suspend fun reconnectToolPkgTarget(
        expected: McpServerConfig,
        timeoutMs: Long,
        authorize: suspend () -> Unit,
    ): ToolPkgMcpStatus {
        val lease = requireNotNull(coroutineContext[ToolPkgSettingsCommit])
        val accepted = AtomicBoolean(false)
        val id = expected.id
        fun matches(config: McpServerConfig?) = config?.copy(lastConnectedAt = 0) == expected.copy(lastConnectedAt = 0)
        suspend fun mayStart(): Boolean {
            return try {
                lease.check()
                matches(settings.mcpServerSnapshot.first()?.singleOrNull { it.id == id })
            } catch (error: ToolPkgSettingsRejection) {
                false
            }
        }
        val client = configLock.withLock {
            if (!matches(settings.mcpServerSnapshot.first()?.singleOrNull { it.id == id })) return ToolPkgMcpStatus.CHANGED
            lease.check()
            synchronized(connectionLock) {
                val current = toolPkgReconnectTargets().singleOrNull { it.id == id }
                if (!matches(current)) return ToolPkgMcpStatus.CHANGED
                lease.checkNow()
                disconnectServer(id)
                connectServer(requireNotNull(current), ::mayStart, allowAutomaticReconnect = accepted::get)
                requireNotNull(clients[id])
            }
        }
        try {
            val observed = withTimeoutOrNull(timeoutMs) {
                serverStatuses.first { states ->
                    val status = states[id]
                    clients[id] !== client || status?.tools != null || status?.issue != null ||
                        status?.connection in setOf(McpConnectionState.FAILED, McpConnectionState.NEEDS_AUTH)
                }
            } ?: return ToolPkgMcpStatus.TIMED_OUT
            authorize()
            return synchronized(connectionLock) {
                if (clients[id] !== client) return@synchronized ToolPkgMcpStatus.CHANGED
                if (observed[id]?.tools == null || serverStatuses.value[id]?.tools == null) return@synchronized ToolPkgMcpStatus.FAILED
                accepted.set(true)
                ToolPkgMcpStatus.READY
            }
        } finally {
            if (!accepted.get()) {
                synchronized(connectionLock) {
                    if (clients[id] === client) disconnectServer(id)
                }
            }
        }
    }

    // ── Phase 10.4: OAuth 2.1 PKCE 代理(供 UI 调用) ──────────────────────────

    /**
     * Phase 10.4: 启动指定 server 的 OAuth 授权流程。
     * @return 授权 URL(UI 用 Intent.ACTION_VIEW 打开);null 表示 server 不存在或 OAuth 未启用
     */
    internal suspend fun authorize(
        serverId: String,
        confirm: suspend (String, String) -> Boolean,
    ): String? = login.settingsUrl(serverId, confirm)

    /** Route a deep link to the pending MCP client whose PKCE state matches it. */
    suspend fun completeOAuthCallback(redirectUri: String): Boolean {
        val state = McpOAuthFlow.callbackState(redirectUri, McpLoginPolicy.REDIRECT) ?: return false
        val match = clients.entries.firstOrNull { (_, client) -> client.hasPendingOAuthState(state) } ?: return false
        if (!match.value.matchesPendingIssuer(redirectUri)) {
            match.value.failOAuthCallback(state, "Invalid authorization response")
            return true
        }
        val denied = runCatching {
            android.net.Uri.parse(redirectUri).getQueryParameter("error")
        }.getOrNull()
        if (!denied.isNullOrBlank()) {
            match.value.failOAuthCallback(state, "Authorization was denied or cancelled")
            return true
        }
        completeOAuthFlow(match.key, redirectUri)
        return true
    }

    /**
     * Phase 10.4: 完成 OAuth 授权流程(浏览器回调后调用)。
     * 成功后自动重连 server。
     * @return true 成功;false 失败(state 不匹配 / 交换失败 / server 不存在)
     */
    suspend fun completeOAuthFlow(serverId: String, redirectUri: String): Boolean {
        val client = clients[serverId] ?: return false
        val result = client.loginResult
        if (!client.completeOAuthFlow(redirectUri)) return false
        val resumed = synchronized(connectionLock) {
            if (clients[serverId] !== client || client.oauthStatus.value != McpOAuthStatus.AUTHORIZED) return@synchronized false
            grantVersions.remove(serverId)
            freshApprovals[serverId] = true
            if (!reconnect(serverId)) return@synchronized false
            client.resumeConnectionId = clients[serverId]?.connectionId
            true
        }
        result.complete(resumed)
        return resumed
    }

    /** Mark a cancelled browser flow so the server remains available for retry. */
    fun cancelOAuthFlow(serverId: String) {
        val client = clients[serverId] ?: return
        client.cancelOAuthFlow()
    }

    /** Phase 10.4: 撤销指定 server 的 OAuth 授权。 */
    suspend fun revokeOAuth(serverId: String) {
        val client = checkNotNull(clients[serverId])
        grantVersions[serverId] = java.util.UUID.randomUUID().toString()
        freshApprovals[serverId] = true
        client.revokeOAuth()
        runHistory.forget(ExtensionRunHistory.key(serverId))
    }

    /** Phase 10.4: 指定 server 是否需要 OAuth 授权。 */
    fun needsOAuth(serverId: String): Boolean {
        val client = clients[serverId] ?: return false
        return client.needsOAuth()
    }

    /** Authorization lifecycle for settings and recovery prompts. */
    fun oauthStatus(serverId: String): kotlinx.coroutines.flow.StateFlow<McpOAuthStatus>? = clients[serverId]?.oauthStatus

    /** Sanitized explanation for the latest authorization state. */
    fun oauthFailure(serverId: String): String? = clients[serverId]?.authFailure

    sealed interface QueryResult<out T> {
        data class Success<T>(val value: T) : QueryResult<T>
        enum class Failure : QueryResult<Nothing> { DISCONNECTED, UNSUPPORTED, REQUEST_FAILED }
    }

    suspend fun listResources(serverId: String, expected: McpServerConfig? = null): QueryResult<List<McpResource>> =
        query(serverId, "resources", expected, ExtensionOperation.RESOURCE_LIST) { listResourcesOrNull() }

    suspend fun readResource(serverId: String, uri: String, expected: McpServerConfig? = null): QueryResult<List<McpResourceContent>> =
        query(serverId, "resources", expected, ExtensionOperation.RESOURCE_READ) { readResourceOrNull(uri) }

    suspend fun listPrompts(serverId: String, expected: McpServerConfig? = null): QueryResult<List<McpPrompt>> =
        query(serverId, "prompts", expected, ExtensionOperation.PROMPT_LIST) { listPromptsOrNull() }

    suspend fun getPrompt(
        serverId: String,
        name: String,
        arguments: Map<String, String>,
        expected: McpServerConfig? = null,
    ): QueryResult<McpPromptResult> = query(serverId, "prompts", expected, ExtensionOperation.PROMPT_READ) { getPromptOrNull(name, arguments) }

    private suspend fun <T> query(
        serverId: String,
        capability: String,
        expected: McpServerConfig?,
        operation: ExtensionOperation,
        read: suspend McpClient.() -> T?,
    ): QueryResult<T> = runHistory.start(ExtensionRunHistory.key(serverId), operation).track {
        step(ExtensionStage.ACCESS)
        fun failure(reason: QueryResult.Failure, recorded: ExtensionFailure): QueryResult<T> {
            finish(recorded)
            return reason
        }
        val client = synchronized(connectionLock) {
            if (expected != null && clientConfigs[serverId] != expected.copy(lastConnectedAt = 0)) {
                return@track failure(QueryResult.Failure.DISCONNECTED, ExtensionFailure.DISCONNECTED)
            }
            clients[serverId]
        } ?: return@track failure(QueryResult.Failure.DISCONNECTED, ExtensionFailure.DISCONNECTED)
        if (client.state.value != McpConnectionState.CONNECTED) {
            return@track failure(QueryResult.Failure.DISCONNECTED, ExtensionFailure.DISCONNECTED)
        }
        if (client.serverCapabilities.value?.containsKey(capability) == false) {
            return@track failure(QueryResult.Failure.UNSUPPORTED, ExtensionFailure.UNSUPPORTED)
        }
        step(ExtensionStage.DISPATCH)
        step(ExtensionStage.RESPONSE)
        val response = resultOf { client.read() }
            .onError { _, _ -> Logger.w(TAG, "[$serverId] MCP $capability request failed") }
            .getOrNull() ?: return@track failure(QueryResult.Failure.REQUEST_FAILED, ExtensionFailure.REMOTE_ERROR)
        if (clients[serverId] !== client) {
            return@track failure(QueryResult.Failure.DISCONNECTED, ExtensionFailure.DISCONNECTED)
        }
        finish()
        QueryResult.Success(response)
    }

    /**
     * 连接到指定 server,握手成功后注册 tools 到 [ToolRegistry]。
     */
    private fun connectServer(
        config: McpServerConfig,
        mayStart: (suspend () -> Boolean)? = null,
        allowAutomaticReconnect: () -> Boolean = { true },
    ) {
        if (RuntimeRecovery.isSafeModeActive(context)) {
            Logger.i(TAG, "[${config.id}] 临时安全模式已开启，跳过外部 MCP 连接")
            return
        }
        if (config.id in clientConfigs) return
        val id = config.id
        val permit = mayStart?.let(::McpInitialConnectPermit)
        val client = McpClient(config, settings = settings, appContext = context, allowAutomaticReconnect = allowAutomaticReconnect)
        clients[id] = client
        clientConfigs[id] = config.copy(lastConnectedAt = 0)
        setStatus(id, ServerStatus(connection = McpConnectionState.CONNECTING))
        client.onToolsListChanged = { scope.launch { refreshTools(id, client) } }
        client.onExternalAuthorization = {
            // Invalidate route receipts before any suspending work, even if discovery later fails.
            val valid = synchronized(connectionLock) {
                if (clients[id] !== client) return@synchronized false
                grantVersions[id] = java.util.UUID.randomUUID().toString()
                freshApprovals[id] = true
                unregisterTools(id)
                setStatus(id, ServerStatus(connection = client.state.value))
                true
            }
            if (valid) {
                revokeMcpApprovals(listOf(id))
                refreshTools(id, client)
            }
        }
        val owner = ExtensionRunHistory.key(id)
        val initial = runHistory.start(owner, ExtensionOperation.CONNECTION)
        clientJobs[id] = scope.launch {
            var run = initial
            run.step(ExtensionStage.CONFIGURATION)
            if (permit != null && !permit.beforeLookup()) {
                permit.clear()
                run.finish(ExtensionFailure.DENIED)
                synchronized(connectionLock) {
                    if (clients[id] === client) setStatus(id, ServerStatus(McpConnectionState.FAILED, issue = ConnectionIssue.START_FAILED))
                }
                return@launch
            }
            val issue = connectionIssue(config)
            if (issue != null) {
                permit?.clear()
                run.finish(issue.runFailure())
                synchronized(connectionLock) {
                    if (clients[id] === client) setStatus(id, ServerStatus(McpConnectionState.FAILED, issue = issue))
                }
                RuntimeRecovery.recordStartupFailure(
                    context = context,
                    stage = StartupStage.MCP,
                    kind = RuntimeRecoveryPolicy.classify(StartupStage.MCP, detail = config.id, issue = issue.name),
                    detail = "$id / ${issue.name}",
                )
                return@launch
            }
            run.step(ExtensionStage.CONNECTION)
            if (permit == null) client.start() else client.startGuarded(permit::consume)
            client.state.dropWhile { it == McpConnectionState.DISCONNECTED }.collectLatest { state ->
                val active = synchronized(connectionLock) {
                    if (clients[id] !== client) return@synchronized false
                    if (state != McpConnectionState.CONNECTED) unregisterTools(id)
                    val issueForState = if (state == McpConnectionState.FAILED) {
                        when {
                            client.protocolUnsupported -> ConnectionIssue.PROTOCOL_UNSUPPORTED
                            client.lastConnectTimedOut -> ConnectionIssue.TIMED_OUT
                            config.transportType == McpTransportType.STDIO -> ConnectionIssue.START_FAILED
                            else -> ConnectionIssue.HANDSHAKE_FAILED
                        }
                    } else {
                        null
                    }
                    when (state) {
                        McpConnectionState.RECONNECTING -> {
                            run.finish(ExtensionFailure.DISCONNECTED)
                            run = runHistory.start(owner, ExtensionOperation.CONNECTION)
                            run.step(ExtensionStage.CONNECTION)
                        }
                        McpConnectionState.FAILED -> {
                            run.finish(issueForState?.runFailure() ?: ExtensionFailure.HANDSHAKE)
                            scope.launch {
                                RuntimeRecovery.recordStartupFailure(
                                    context = context,
                                    stage = StartupStage.MCP,
                                    kind = RuntimeRecoveryPolicy.classify(StartupStage.MCP, detail = id, issue = issueForState?.name.orEmpty()),
                                    detail = "$id / ${issueForState?.name ?: "FAILED"}",
                                )
                            }
                        }
                        McpConnectionState.NEEDS_AUTH -> run.finish(ExtensionFailure.AUTHORIZATION)
                        McpConnectionState.CONNECTED -> Unit
                        McpConnectionState.CONNECTING, McpConnectionState.DISCONNECTED -> Unit
                    }
                    setStatus(
                        id,
                        ServerStatus(
                            state,
                            issue = issueForState,
                            protocolVersion = client.negotiatedProtocolVersion.takeIf { state == McpConnectionState.CONNECTED },
                        ),
                    )
                    true
                }
                if (active && state == McpConnectionState.CONNECTED) refreshTools(id, client, run)
            }
        }
    }

    private fun ConnectionIssue.runFailure(): ExtensionFailure = when (this) {
        ConnectionIssue.INVALID_ADDRESS -> ExtensionFailure.CONFIGURATION
        ConnectionIssue.DnsFailed -> ExtensionFailure.DNS
        ConnectionIssue.ADDRESS_BLOCKED -> ExtensionFailure.ADDRESS_BLOCKED
        ConnectionIssue.RUNTIME_REQUIRED, ConnectionIssue.START_FAILED -> ExtensionFailure.RUNTIME
        ConnectionIssue.HANDSHAKE_FAILED -> ExtensionFailure.HANDSHAKE
        ConnectionIssue.PROTOCOL_UNSUPPORTED -> ExtensionFailure.PROTOCOL
        ConnectionIssue.TIMED_OUT -> ExtensionFailure.TIMEOUT
        ConnectionIssue.TOOLS_FAILED -> ExtensionFailure.DISCOVERY
    }

    private class McpInitialConnectPermit(check: suspend () -> Boolean) {
        private val check = AtomicReference<(suspend () -> Boolean)?>(check)
        suspend fun beforeLookup(): Boolean = check.get()?.invoke() == true
        suspend fun consume(): Boolean = check.getAndSet(null)?.invoke() == true
        fun clear() {
            check.set(null)
        }
    }

    private fun connectionIssue(config: McpServerConfig): ConnectionIssue? {
        if (config.transportType == McpTransportType.STDIO) {
            return if (MuseRuntime.isReady(context)) null else ConnectionIssue.RUNTIME_REQUIRED
        }
        val address = parseMcpRemoteAddress(config.url) ?: return ConnectionIssue.INVALID_ADDRESS
        val resolved = resolveRemoteAddress(config.id, address.host) ?: return ConnectionIssue.DnsFailed
        return addressIssue(config, resolved)
    }

    private fun resolveRemoteAddress(serverId: String, host: String): Array<java.net.InetAddress>? = try {
        java.net.InetAddress.getAllByName(host)
    } catch (error: java.net.UnknownHostException) {
        Logger.w(TAG, "[$serverId] MCP address lookup failed", error)
        null
    }

    private fun addressIssue(config: McpServerConfig, addresses: Array<java.net.InetAddress>): ConnectionIssue? =
        if (config.isSsrfBlocked(addresses)) ConnectionIssue.ADDRESS_BLOCKED else null

    private fun disconnectServer(id: String) {
        clientJobs.remove(id)?.cancel()
        clientConfigs.remove(id)
        clients.remove(id)?.close()
        unregisterTools(id)
        _serversState.update { it - id }
        _serverStatuses.update { it - id }
    }

    private fun setStatus(id: String, status: ServerStatus) {
        _serverStatuses.update { it + (id to status) }
        _serversState.update { it + (id to status.connection) }
    }

    private suspend fun registerTools(
        serverId: String,
        client: McpClient,
        discovery: ExtensionRunHistory.Recording,
    ) {
        val version = grantVersions[serverId]
        var tools: List<McpTool>? = null
        for (attempt in 0 until 3) {
            discovery.step(ExtensionStage.DISCOVERY)
            val toolsResult = resultOf { client.listToolsOrNull() }
            tools = toolsResult
                .onError { _, _ -> Logger.w(TAG, "[$serverId] tools/list failed (attempt=${attempt + 1})") }
                .getOrNull()
            if (tools != null) break
            if (attempt < 2) delay(if (attempt == 0) 250L else 1_000L)
        }
        synchronized(connectionLock) {
            if (clients[serverId] !== client || client.state.value != McpConnectionState.CONNECTED) return
            if (version != grantVersions[serverId]) return
            val previous = serverStatuses.value[serverId] ?: ServerStatus(McpConnectionState.CONNECTED)
            val resolvedTools = tools?.filterNot { tool ->
                McpLoginPolicy.sensitive(tool.name) || McpLoginPolicy.sensitive(tool.description.orEmpty()) ||
                    McpLoginPolicy.sensitive(tool.inputSchema.toString())
            }
            if (resolvedTools == null) {
                // 已无法核对服务器目录，旧工具不能继续接收调用。
                unregisterTools(serverId)
                discovery.finish(ExtensionFailure.DISCOVERY)
                setStatus(serverId, previous.copy(tools = null, issue = ConnectionIssue.TOOLS_FAILED))
                return
            }
            unregisterTools(serverId)
            val revision = catalogSerial.getOrPut(serverId) { java.util.concurrent.atomic.AtomicLong() }.incrementAndGet()
            val published = mutableListOf<McpTool>()
            resolvedTools.forEach { tool ->
                val registeredName = McpToolName.registeredName(serverId, tool.name)
                val description = tool.description ?: context.getString(R.string.mcp_tool_no_description)
                // 从 inputSchema 解析参数名(JSON Schema properties 的 key)
                val params = parseInputSchema(tool.inputSchema)
                val required = parseRequired(tool.inputSchema)
                val parameterTypes = parseInputSchemaTypes(tool.inputSchema)
                val registered = toolRegistry.registerScopedJson(
                    ToolRegistry.ToolDef(
                        name = registeredName,
                        description = "[MCP server=$serverId tool=${tool.name}] $description",
                        parameters = params,
                        required = required,
                        category = "mcp",
                        parameterTypes = parameterTypes,
                        rawParametersJsonSchema = tool.inputSchema?.toString(),
                        mcpOrigin = ToolRegistry.McpToolOrigin(
                            serverId, tool.name, description,
                            requiresFreshApproval = freshApprovals[serverId] == true || client.grantIdentity.isNotEmpty(),
                        ),
                        // 对端工具名是第三方自取的 — `get_diagnostics` 也可以是外发调用。
                        // 不拿名字推风险，统一走动态工具判据（保守 NORMAL，ASK 模式下弹审批）。
                        riskLevel = ToolPermissionResolver.riskLevelFor(registeredName),
                    ),
                ) { args, execution ->
                    suspend fun refuseBeforeDispatch(message: String): String {
                        ToolResultSemantics.recordNotDispatched(registeredName)
                        return "Error: $message"
                    }
                    if (RuntimeRecovery.isSafeModeActive(context)) {
                        return@registerScopedJson refuseBeforeDispatch(RuntimeRecovery.SAFE_MODE_MESSAGE)
                    }
                    val run = synchronized(connectionLock) {
                        if (clients[serverId] !== client) return@synchronized null
                        runHistory.start(
                            ExtensionRunHistory.key(serverId),
                            ExtensionOperation.MCP_CALL,
                            execution = execution,
                            target = ExtensionRunHistory.key(tool.name),
                        )
                    } ?: return@registerScopedJson refuseBeforeDispatch("MCP 连接已更改，请重新选择工具。")
                    run.step(ExtensionStage.ACCESS)
                    if (client.state.value != McpConnectionState.CONNECTED) {
                        run.finish(ExtensionFailure.DISCONNECTED)
                        return@registerScopedJson refuseBeforeDispatch("MCP 连接已更改，请重新选择工具。")
                    }
                    val legacyName = McpToolName.legacyName(serverId, tool.name)
                    if (registeredName != legacyName &&
                        toolConfigStore?.getConfiguredPolicy(legacyName) == ToolApprovalPolicy.ALWAYS_DENY &&
                        toolConfigStore.getConfiguredPolicy(registeredName) == null
                    ) {
                        run.finish(ExtensionFailure.DENIED)
                        return@registerScopedJson refuseBeforeDispatch("MCP 工具已被旧工具策略禁用。请在工具设置中确认新的工具名。")
                    }
                    val timeoutMs = _servers.value.firstOrNull { it.id == serverId }
                        ?.requestTimeoutMs
                        ?.coerceIn(1_000L, 120_000L)
                        ?: 30_000L
                    try {
                        val result = when (val call = login.call(serverId, client, tool, args, execution, timeoutMs, revision)) {
                            is McpLogin.CallOutcome.NotDispatched -> {
                                run.finish(ExtensionFailure.DENIED)
                                return@registerScopedJson refuseBeforeDispatch(call.reason)
                            }
                            is McpLogin.CallOutcome.Response -> call.result
                        }
                        run.step(ExtensionStage.DISPATCH)
                        run.step(ExtensionStage.RESPONSE)
                        if (result == null) {
                            run.finish(ExtensionFailure.TIMEOUT)
                            // 超时不再静默：使用 server 配置的 requestTimeoutMs 回传失败原因
                            // (v2.2.1: 附带 server 名与超时秒数,模型可直接定位是哪个 server 慢)。
                            Logger.w(TAG, "[$serverId] 工具 ${tool.name} 调用超时(${timeoutMs}ms)")
                            "Error: MCP tool outcome unknown. " + context.getString(
                                R.string.mcp_tool_call_timeout,
                                "$serverId / ${tool.name} (${timeoutMs / 1000}s)",
                            )
                        } else if (result.isError) {
                            ToolResultSemantics.recordMcpReceipt(registeredName, result)
                            run.finish(ExtensionFailure.REMOTE_ERROR)
                            Logger.w(TAG, "MCP tool returned an error")
                            "Error: " + McpToolResultPresentation.formatToolResult(result)
                        } else {
                            run.finish()
                            synchronized(connectionLock) {
                                val current = serverStatuses.value[serverId]
                                if (clients[serverId] === client && current?.connection == McpConnectionState.CONNECTED) {
                                    val protocol = client.negotiatedProtocolVersion
                                    setStatus(
                                        serverId,
                                        current.copy(
                                            lastSuccessfulToolAt = System.currentTimeMillis(),
                                            protocolVersion = protocol,
                                        ),
                                    )
                                }
                            }
                            scope.launch {
                                RuntimeRecovery.recordMinimalToolSuccess(context, "mcp:$serverId/${tool.name}")
                            }
                            ToolResultSemantics.recordMcpReceipt(registeredName, result)
                            McpToolResultPresentation.formatToolResult(result)
                        }
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        run.finish(ExtensionFailure.CANCELLED)
                        throw ce
                    } catch (e: Exception) {
                        run.finish(ExtensionFailure.EXECUTION)
                        // v2.2.1: 调用抛异常(连接断开/协议错误等)不再落到通用兜底,带 server/工具名回传。
                        Logger.w(TAG, "[$serverId] MCP tool ${tool.name} failed (${e.javaClass.simpleName})")
                        "Error: [MCP $serverId] 工具 '${tool.name}' 调用异常(${e.javaClass.simpleName})"
                    }
                }
                if (registered) published += tool else Logger.w(TAG, "MCP tool alias already has a different owner")
            }
            discovery.finish()
            val connectedAt = System.currentTimeMillis()
            setStatus(
                serverId,
                previous.copy(
                    tools = published,
                    catalogRevision = revision,
                    issue = null,
                    lastConnectedAt = connectedAt,
                    protocolVersion = client.negotiatedProtocolVersion,
                ),
            )
            if (previous.lastConnectedAt == 0L) rememberLastConnection(serverId, client, connectedAt)
        }
    }

    private fun rememberLastConnection(serverId: String, client: McpClient, connectedAt: Long) {
        scope.launch {
            configLock.withLock {
                if (clients[serverId] !== client) return@withLock
                val current = settings.mcpServerSnapshot.first() ?: return@withLock
                val saved = current.firstOrNull { it.id == serverId } ?: return@withLock
                if (_servers.value.none { it.copy(lastConnectedAt = saved.lastConnectedAt) == saved }) return@withLock
                resultOf {
                    persist(current.map { if (it.id == serverId) it.copy(lastConnectedAt = connectedAt) else it }, current)
                }.onError { _, _ -> Logger.w(TAG, "MCP 最近连接时间未保存") }
            }
        }
    }

    private fun unregisterTools(serverId: String) {
        toolRegistry.unregisterMcpTools(serverId)
    }

    private suspend fun refreshTools(
        serverId: String,
        client: McpClient,
        connectionRun: ExtensionRunHistory.Recording? = null,
    ) {
        if (clients[serverId] !== client) return
        client.discoveryMutex.withLock {
            if (clients[serverId] !== client) return
            val discovery = connectionRun ?: runHistory.start(ExtensionRunHistory.key(serverId), ExtensionOperation.TOOLS)
            discovery.track {
                if (client.state.value == McpConnectionState.CONNECTED) registerTools(serverId, client, this)
                else finish(ExtensionFailure.DISCONNECTED)
            }
        }
    }

    private fun parseInputSchema(schema: kotlinx.serialization.json.JsonElement?): Map<String, String> {
        if (schema == null) return emptyMap()
        val obj = schema as? JsonObject ?: return emptyMap()
        val props = obj["properties"] as? JsonObject ?: return emptyMap()
        return props.entries.associate { (name, def) ->
            val defObj = def as? JsonObject
            val desc = (defObj?.get("description") as? JsonPrimitive)?.content
                ?: (defObj?.get("type") as? JsonPrimitive)?.content
                ?: "any"
            name to desc
        }
    }

    /** 从 inputSchema 解析 required 字段。 */
    private fun parseRequired(schema: kotlinx.serialization.json.JsonElement?): Set<String> {
        if (schema == null) return emptySet()
        val obj = schema as? JsonObject ?: return emptySet()
        val required = obj["required"] ?: return emptySet()
        return runCatching {
            // required 是 JSON 数组 of string
            val arr = required as? kotlinx.serialization.json.JsonArray ?: return emptySet()
            arr.mapNotNull { (it as? JsonPrimitive)?.content }.toSet()
        }.getOrDefault(emptySet())
    }

    /**
     * 等待助手绑定的 MCP server 完成握手并注册工具。
     *
     * 应用刚启动时 MCP 连接和用户发送消息可能并发发生;如果只读取一次 ToolRegistry,
     * 首条消息会在 tools/list 返回前看不到 MCP 工具。超时后仍允许聊天继续,但会记录未就绪状态。
     */
    suspend fun awaitToolsForServers(serverIds: Set<String>, timeoutMs: Long? = null): Boolean =
        unavailableForTurn(serverIds, timeoutMs).isEmpty()

    suspend fun unavailableForTurn(serverIds: Set<String>, timeoutMs: Long? = null): List<McpServerConfig> {
        if (serverIds.isEmpty()) return emptyList()
        val blocked = RuntimeRecovery.isExtensionStartBlocked(context)
        val targets = configLock.withLock {
            val saved = settings.mcpServerSnapshot.first().orEmpty()
            if (blocked) {
                return@withLock saved.filter { it.id in serverIds && it.isConnectable() }
            }
            reconcile(saved)
            saved.filter { it.id in serverIds && it.isConnectable() }
        }
        if (targets.isEmpty()) return emptyList()
        // 安全模式/退避窗口内不等待外部 MCP：立即按不可用返回，聊天继续。
        if (blocked) return targets
        val limit = timeoutMs ?: targets.maxOf { it.toolsReadyTimeoutMs }
        withTimeoutOrNull(limit) {
            serverStatuses.first { states ->
                targets.all {
                    val status = states[it.id]
                    status?.tools != null || status?.issue != null ||
                        status?.connection == McpConnectionState.NEEDS_AUTH
                }
            }
        }
        return targets.filter { serverStatuses.value[it.id]?.tools == null }
    }

    private fun parseInputSchemaTypes(schema: JsonElement?): Map<String, String> {
        val obj = schema as? JsonObject ?: return emptyMap()
        val props = obj["properties"] as? JsonObject ?: return emptyMap()
        return props.mapValues { (_, definition) ->
            ((definition as? JsonObject)?.get("type") as? JsonPrimitive)?.content ?: "string"
        }
    }

    /** 把 ToolRegistry 的字符串参数恢复为 MCP inputSchema 声明的 JSON 值。 */
    private fun registerManagementTools() {
        fun def(
            name: String,
            description: String,
            parameters: Map<String, String>,
            required: Set<String> = emptySet(),
            risk: io.zer0.muse.tools.ToolRiskLevel = io.zer0.muse.tools.ToolRiskLevel.NORMAL,
        ) = io.zer0.muse.tools.ToolRegistry.ToolDef(name, description, parameters, required, "mcp", riskLevel = risk)
        toolRegistry.registerMcpLogin(
            def(
                "mcp_login",
                "引导用户在系统浏览器登录当前助手已绑定的 MCP 服务。不要询问凭据、验证码或登录网址。",
                mapOf("server_id" to "已绑定的服务 ID。只有一个待处理服务时可省略。"),
                risk = io.zer0.muse.tools.ToolRiskLevel.SAFE,
            ),
            login::guide,
        )
        toolRegistry.register(
            def("mcp_mgmt_list", "列出当前已配置的 MCP 服务器及连接状态。", emptyMap(), risk = io.zer0.muse.tools.ToolRiskLevel.SAFE),
        ) { _ ->
            val current = _servers.value
            if (_readFailed.value) {
                "MCP 配置读取失败，请重试。"
            } else if (current.isEmpty()) {
                "当前没有配置 MCP 服务器。"
            } else {
                current.joinToString("\\n") { cfg ->
                    val state = _serversState.value[cfg.id] ?: McpConnectionState.DISCONNECTED
                    val enabledText = if (cfg.enabled) "enabled" else "disabled"
                    val name = cfg.name.takeUnless(McpLoginPolicy::sensitive).orEmpty()
                    "${cfg.id} | $name | ${cfg.transportType.name} | $enabledText | $state"
                }
            }
        }
        toolRegistry.register(
            def(
                "mcp_mgmt_configure",
                "创建或更新 MCP 服务器配置（远程 SSE / Streamable HTTP，或本地 STDIO），并自动连接、握手、发现工具。" +
                    "STDIO 模式在已安装的 Node 运行时中执行 command（支持 node / npm / npx 命令），例如 " +
                    "npx -y @modelcontextprotocol/server-filesystem .。",
                mapOf(
                    "id" to "稳定唯一 ID，可省略",
                    "name" to "服务器显示名",
                    "transport" to "SSE / STREAMABLE_HTTP / STDIO，默认 STREAMABLE_HTTP",
                    "url" to "网络传输的 endpoint（http/https）；STDIO 模式不需要",
                    "command" to "STDIO 模式的启动命令（node / npm / npx），例如 npx -y @modelcontextprotocol/server-memory",
                    "enabled" to "可选 true/false，默认 true",
                ),
                setOf("name"),
                io.zer0.muse.tools.ToolRiskLevel.HIGH,
            ),
        ) { args -> configureFromTool(args) }
        toolRegistry.register(
            def(
                "mcp_mgmt_remove",
                "删除已配置的 MCP 服务器并注销其工具。",
                mapOf("id" to "MCP server id"),
                setOf("id"),
                io.zer0.muse.tools.ToolRiskLevel.HIGH,
            ),
        ) { args ->
            val id = args["id"].orEmpty().trim()
            if (id.isBlank()) {
                "缺少 MCP server id。"
            } else if (_servers.value.none { it.id == id }) {
                "找不到 MCP 服务器: $id"
            } else {
                removeServer(id)
                "已删除 MCP 服务器 $id。"
            }
        }
        toolRegistry.register(
            def(
                "mcp_mgmt_bind_assistant",
                "把已配置的 MCP 服务器绑定到指定助手，使其工具进入该助手对话能力。",
                mapOf("server_id" to "MCP server id", "assistant_id" to "助手 id，省略时为 default"),
                setOf("server_id"),
            ),
        ) { args ->
            bindServerToAssistant(args["server_id"].orEmpty().trim(), args["assistant_id"].orEmpty().trim().ifBlank { "default" })
        }
        toolRegistry.registerOutcome(
            def("mcp_mgmt_reconnect", "重新连接已配置的 MCP 服务器并刷新工具列表。", mapOf("id" to "MCP server id"), setOf("id")),
        ) { args ->
            val id = args["id"].orEmpty().trim()
            val exists = _servers.value.any { it.id == id }
            if (exists && reconnect(id)) {
                return@registerOutcome ToolOutcome.ok("已开始重连 MCP 服务器 $id。")
            }
            ToolResultSemantics.recordNotDispatched("mcp_mgmt_reconnect")
            if (!exists) {
                ToolOutcome.error("找不到 MCP 服务器: $id")
            } else {
                ToolOutcome.error("无法重连 MCP 服务器 $id，请先启用并检查配置。")
            }
        }
    }

    private suspend fun configureFromTool(args: Map<String, String>): String {
        if (args.keys.any { it !in setOf("id", "name", "url", "command", "transport", "enabled") } ||
            args.values.any(McpLoginPolicy::sensitive)
        ) return "请在 MCP 连接设置中填写凭据。"
        val name = args["name"].orEmpty().trim()
        val url = args["url"].orEmpty().trim()
        val command = args["command"].orEmpty().trim()
        val transport = when (args["transport"].orEmpty().trim().uppercase()) {
            "SSE" -> McpTransportType.SSE
            "STDIO" -> McpTransportType.STDIO
            "", "STREAMABLE_HTTP", "STREAMABLEHTTP", "HTTP" -> McpTransportType.STREAMABLE_HTTP
            else -> return "transport 只能是 SSE / STREAMABLE_HTTP / STDIO。"
        }
        // P1-A: stdio 用 command 校验;网络传输走 url 校验
        if (transport == McpTransportType.STDIO) {
            if (name.isBlank() || command.isBlank()) return "stdio 模式下 name 和 command 都不能为空。"
            McpStdioCommand.syntaxError(command)?.let { return it.message + "。" }
        } else {
            if (name.isBlank() || url.isBlank()) return "name 和 url 都不能为空。"
            val parsedUrl = runCatching { java.net.URI(url) }.getOrNull()
            val badUrl = parsedUrl == null ||
                parsedUrl.scheme !in setOf("http", "https") ||
                parsedUrl.host.isNullOrBlank()
            if (badUrl) return "MCP url 必须是合法的 http/https 地址。"
        }
        val id = args["id"].orEmpty().trim().ifBlank {
            name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
                .ifBlank { "mcp_${System.currentTimeMillis()}" }
        }
        // v1.0.92 (B-6): 显式传入的 id 同样受形态约束,防止特殊字符破坏工具名前缀。
        if (!SERVER_ID_REGEX.matches(id)) {
            return "id 只能含字母、数字、下划线和连字符(最长 64 字符)。"
        }
        if (_servers.value.any { it.id == id && (it.headers.isNotEmpty() || it.authToken.isNotEmpty() ||
                it.oauthConfig.enabled || it.feishuAuth.enabled || it.environment.isNotEmpty()) }
        ) return "请在 MCP 连接设置中修改已有凭据的服务。"
        val enabled = when (args["enabled"]?.trim()?.lowercase()) {
            null -> _servers.value.firstOrNull { it.id == id }?.enabled ?: true
            "true", "1" -> true
            "false", "0" -> false
            else -> return "enabled 必须为 true 或 false。"
        }
        return upsertServer(
            McpServerConfig(
                id = id,
                name = name,
                transportType = transport,
                url = url,
                command = command,
                enabled = enabled,
            ),
        )
    }

    /** 持久化 server 列表到 DataStore。 */
    private suspend fun persist(servers: List<McpServerConfig>, expected: List<McpServerConfig>) {
        settings.saveMcpServers(servers, expected)
        _readFailed.value = false
    }

    /**
     * v1.113: 关闭 registry,释放线程池资源。
     *
     * McpRegistry 是 Koin 单例,App 退出时调用。关闭专用线程池和 scope,
     * 避免线程泄漏。
     */
    fun shutdown() {
        scope.cancel()
        synchronized(connectionLock) { clients.keys.toList().forEach(::disconnectServer) }
    }

    private companion object {
        const val TAG = "McpRegistry"
    }
}
