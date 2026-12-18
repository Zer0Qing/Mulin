package io.zer0.muse.tools

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.common.Logger
import io.zer0.muse.mcp.McpToolName
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// v1.x 修复: DataStore delegate 必须定义在文件顶层(单例)。
// 定义在类内部时,每个实例都会注册独立 delegate;
// 多实例(Koin 注入 + 直接 new)会触发
// "multiple DataStores active for the same file" 崩溃。
private val Context.toolDataStore: androidx.datastore.core.DataStore<Preferences> by
    preferencesDataStore(name = "muse_tool_config")

/**
 * 工具审批策略持久化存储。
 *
 * 按工具名保存显式审批策略。未设置的工具由会话模式和风险等级判定。
 * 存储格式为 JSON 对象，DataStore key 固定为 `tool_policies`。
 */
class ToolConfigStore(private val context: Context) {

    companion object {
        internal const val UNREADABLE = "\u0000unreadable_policies"
        internal const val POLICY_CHANGE_ACTION = "tool_policy_change"
        private const val POLICY_CLEARED = "cleared"
        private val TOOL_POLICIES_KEY = stringPreferencesKey("tool_policies")
    }

    @Serializable
    data class ToolPolicies(
        val policies: Map<String, ToolApprovalPolicy> = emptyMap(),
    )

    internal val assistantPolicies by lazy { AssistantToolPolicyStore(context) }

    /** Flow of all tool policies. */
    val policiesFlow: Flow<Map<String, ToolApprovalPolicy>> =
        context.toolDataStore.data.map { prefs ->
            readToolPolicies(prefs[TOOL_POLICIES_KEY])
        }.catch { error ->
            if (error !is java.io.IOException) throw error
            Logger.w("ToolConfig", "Cannot access tool policies, blocking execution")
            emit(mapOf(UNREADABLE to ToolApprovalPolicy.ALWAYS_DENY))
        }

    /**
     * 用户**显式**配置的策略；未配置返回 null。
     *
     * 审批判定必须用这个方法：未配置 ≠ 用户允许。把「未配置」当成 [ToolApprovalPolicy.ALWAYS_ALLOW]
     * 会让 [ToolPermissionResolver] 认为用户已显式放行，从而跳过 ASK/STRICT 模式下按风险等级
     * 应有的审批（历史缺陷：ASK 模式下高风险工具实际不会弹审批卡）。
     */
    suspend fun getConfiguredPolicy(toolName: String): ToolApprovalPolicy? {
        val policies = policiesFlow.first()
        return policies[UNREADABLE] ?: policies[toolName]
    }

    /**
     * 兼容访问器：未配置时回退为 [ToolApprovalPolicy.ALWAYS_ALLOW]。
     *
     * 这个回落让「未配置」看起来像「用户已放行」，因此它只适合「只关心用户是否显式禁用」
     * 的调用点；任何要决定「能不能执行」的审批判定必须用 [getConfiguredPolicy] 并把 null
     * 交给 [ToolPermissionResolver] 按会话模式 + 风险等级判定（子 agent 的工具闸门也是这条规矩）。
     */
    suspend fun getPolicy(toolName: String): ToolApprovalPolicy = getConfiguredPolicy(toolName) ?: ToolApprovalPolicy.ALWAYS_ALLOW

    /**
     * 设置指定工具的审批策略。
     *
     * [ToolApprovalPolicy.ALWAYS_ALLOW] 会**照常写入**：它表示用户显式放行，
     * 必须与「从未配置」区分开，否则用户点过「始终允许」之后无法与默认状态共存。
     * 传入 null 会原子移除该工具的覆盖，恢复从会话模式和风险等级判定。
     */
    suspend fun setPolicy(toolName: String, policy: ToolApprovalPolicy?) {
        context.toolDataStore.edit { prefs ->
            prefs[TOOL_POLICIES_KEY] = updateToolPolicy(prefs[TOOL_POLICIES_KEY], toolName, policy)
            if (toolName == "delegate_agent") DelegationPermission.invalidate()
        }
        // 规则修改可回查：写一条审计，区分「清掉覆盖」与具体策略。
        auditPolicyChange(toolName, policy)
    }

    /**
     * 服务身份变化或移除后作废该服务的持久审批。
     *
     * 只有显式拒绝（[ToolApprovalPolicy.ALWAYS_DENY]）保留，其余授权与待审批偏好一并清除，
     * 回到未配置状态由会话模式与风险等级重新判定（需要批准）。
     */
    internal suspend fun revokeMcpServerPolicies(serverIds: Collection<String>) {
        if (serverIds.isEmpty()) return
        context.toolDataStore.edit { prefs ->
            val raw = prefs[TOOL_POLICIES_KEY] ?: return@edit
            val next = revokeMcpPolicies(raw, serverIds)
            if (next != raw) prefs[TOOL_POLICIES_KEY] = next
        }
    }

    private fun auditPolicyChange(toolName: String, policy: ToolApprovalPolicy?) {
        val logger = runCatching {
            org.koin.core.context.GlobalContext.getOrNull()?.get<io.zer0.muse.data.audit.AuditLogger>()
        }.getOrNull() ?: return // Koin 未启动（单测 / 工具进程）时没有审计库可写
        logger.log(
            category = "system",
            action = POLICY_CHANGE_ACTION,
            target = toolName,
            detail = mapOf("policy" to (policy?.name ?: POLICY_CLEARED)),
        )
    }

    /**
     * 根据**已存储**的策略解析审批状态。
     *
     * 未配置与显式放行都返回 [ToolApprovalState.Auto]，即该方法只处理用户的显式否决
     * 与显式要求审批；模式/风险等级的默认判定由 [ToolPermissionResolver] 负责。
     */
    suspend fun resolveApprovalState(toolName: String): ToolApprovalState {
        return when (getConfiguredPolicy(toolName)) {
            null, ToolApprovalPolicy.ALWAYS_ALLOW -> ToolApprovalState.Auto
            ToolApprovalPolicy.ALWAYS_DENY -> ToolApprovalState.Denied(
                "Tool disabled by user",
                source = DenySource.POLICY,
            )
            ToolApprovalPolicy.ASK_EVERY_TIME -> ToolApprovalState.Pending
            // 这里没有工具参数，无法做边界复核；AUTO_REVIEW 在数据层只能保守地交给审批卡。
            // 真正的自动放行由 ToolPermissionResolver 带全量参数调用 ToolAutoReviewer 完成。
            ToolApprovalPolicy.AUTO_REVIEW -> ToolApprovalState.Pending
        }
    }
}

private fun policyDocument(raw: String?): JsonObject {
    if (raw == null) return JsonObject(emptyMap())
    val root = Json.parseToJsonElement(raw) as? JsonObject ?: throw IllegalArgumentException("Invalid policy document")
    require(root.isEmpty() || root["policies"] is JsonObject)
    require((root["policies"] as? JsonObject)?.containsKey(ToolConfigStore.UNREADABLE) != true)
    return root
}

/**
 * MCP 持久审批的身份绑定。
 *
 * 只有 MCP 工具（`mcp_...__...`）的显式审批带身份摘要；服务地址、命令、传输、认证配置
 * 或请求头发生变化后，旧绑定不再匹配，等同于未配置——必须重新批准。非 MCP 工具不受影响。
 * 解析不到当前身份时写空串，表示未绑定（不复用旧审批）；旧版本存下的无绑定 MCP 审批
 * 同样视为不匹配（显式拒绝除外），绝不把缺失当作匹配。
 */
internal object ToolIdentityBinding {
    @Volatile
    internal var mcpIdentityResolver: ((toolName: String) -> String?)? = null

    fun isMcpTool(toolName: String): Boolean = toolName.startsWith("mcp_") && "__" in toolName

    fun bindingFor(toolName: String, policy: ToolApprovalPolicy?): String? {
        if (policy == null || !isMcpTool(toolName)) return null
        return mcpIdentityResolver?.invoke(toolName) ?: ""
    }

    fun bindingCurrent(toolName: String, binding: String?): Boolean {
        if (!isMcpTool(toolName)) return binding == null
        // 无绑定（旧版本数据）、空绑定或解析不到当前身份都不能算匹配。
        if (binding.isNullOrEmpty()) return false
        val current = mcpIdentityResolver?.invoke(toolName) ?: return false
        return current == binding
    }
}

private fun stringField(value: JsonElement?, key: String): String? =
    (value as? JsonObject)?.get(key)?.let { element ->
        (element as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

private fun storedPolicy(value: JsonElement?): ToolApprovalPolicy {
    val policyName = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
    return ToolApprovalPolicy.entries.firstOrNull { it.name == policyName } ?: ToolApprovalPolicy.ALWAYS_DENY
}

internal fun readToolPolicies(raw: String?): Map<String, ToolApprovalPolicy> = try {
    val root = policyDocument(raw)
    val entries = root["policies"] as? JsonObject
    val bindings = root["mcpApprovalBindings"] as? JsonObject
    entries.orEmpty().mapNotNull { (name, value) ->
        val policy = storedPolicy(value)
        val binding = stringField(bindings, name)
        // 无绑定、未知或已变的身份：显式拒绝保留，其余回到未配置（按模式与风险重新判定审批）。
        if (!ToolIdentityBinding.bindingCurrent(name, binding) && policy != ToolApprovalPolicy.ALWAYS_DENY) {
            return@mapNotNull null
        }
        name to policy
    }.toMap()
} catch (error: IllegalArgumentException) {
    Logger.w("ToolConfig", "Cannot read tool policies, blocking execution")
    mapOf(ToolConfigStore.UNREADABLE to ToolApprovalPolicy.ALWAYS_DENY)
}

/** 移除指定服务的持久审批，保留显式拒绝；其余字段原样保留。 */
internal fun revokeMcpPolicies(raw: String?, serverIds: Collection<String>): String {
    val root = policyDocument(raw)
    val entries = (root["policies"] as? JsonObject).orEmpty()
    val bindings = (root["mcpApprovalBindings"] as? JsonObject).orEmpty()
    val revoked = (entries.keys + bindings.keys).filter { name ->
        serverIds.any { id -> McpToolName.belongsTo(name, id) } &&
            !(name in entries && storedPolicy(entries[name]) == ToolApprovalPolicy.ALWAYS_DENY)
    }.toSet()
    if (revoked.isEmpty()) return raw ?: JsonObject(emptyMap()).toString()
    val updatedEntries = entries - revoked
    val updatedBindings = bindings - revoked
    val base = root + ("policies" to JsonObject(updatedEntries))
    val withBindings = if (updatedBindings.isEmpty()) base - "mcpApprovalBindings"
    else base + ("mcpApprovalBindings" to JsonObject(updatedBindings))
    return JsonObject(withBindings).toString()
}

internal fun updateToolPolicy(raw: String?, name: String, policy: ToolApprovalPolicy?): String {
    // 只改目标键，保留其他版本写入的未知字段。结构损坏时中断事务，避免覆盖原始策略。
    val root = policyDocument(raw)
    val entries = (root["policies"] as? JsonObject).orEmpty()
    val currentBindings = (root["mcpApprovalBindings"] as? JsonObject).orEmpty()
    val updated = if (policy == null) entries - name else entries + (name to JsonPrimitive(policy.name))
    val binding = ToolIdentityBinding.bindingFor(name, policy)
    val updatedBindings = when {
        policy == null -> currentBindings - name
        binding != null -> currentBindings + (name to JsonPrimitive(binding))
        else -> currentBindings - name
    }
    val base = root + ("policies" to JsonObject(updated))
    val withBindings = if (updatedBindings.isEmpty()) base - "mcpApprovalBindings"
    else base + ("mcpApprovalBindings" to JsonObject(updatedBindings))
    return JsonObject(withBindings).toString()
}
