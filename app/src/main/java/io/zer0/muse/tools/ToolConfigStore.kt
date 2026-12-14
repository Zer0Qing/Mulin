package io.zer0.muse.tools

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.zer0.common.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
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
        }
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

internal fun readToolPolicies(raw: String?): Map<String, ToolApprovalPolicy> = try {
    val entries = policyDocument(raw)["policies"] as? JsonObject
    entries.orEmpty().mapValues { (_, value) ->
        val name = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        ToolApprovalPolicy.entries.firstOrNull { it.name == name } ?: ToolApprovalPolicy.ALWAYS_DENY
    }
} catch (error: IllegalArgumentException) {
    Logger.w("ToolConfig", "Cannot read tool policies, blocking execution")
    mapOf(ToolConfigStore.UNREADABLE to ToolApprovalPolicy.ALWAYS_DENY)
}

internal fun updateToolPolicy(raw: String?, name: String, policy: ToolApprovalPolicy?): String {
    // 只改目标键，保留其他版本写入的未知字段。结构损坏时中断事务，避免覆盖原始策略。
    val root = policyDocument(raw)
    val entries = (root["policies"] as? JsonObject).orEmpty()
    val updated = if (policy == null) entries - name else entries + (name to JsonPrimitive(policy.name))
    return JsonObject(root + ("policies" to JsonObject(updated))).toString()
}
