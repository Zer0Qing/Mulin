package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.muse.data.AtomicFileStore
import kotlinx.serialization.Serializable
import java.io.File

/**
 * 插件能力授权账本（v2 重构 P0-1）。
 *
 * 核心约定：**清单里的 capabilities 只是"请求"，真正的授权是一条条记账的**。
 * 声明和授权混成一谈的话，用户看到的权限清单就和实际能做的事脱钩了 —— 那比没有权限系统更糟。
 * 之前我们只有"装/不装"两档，且声明与实际权限无关（见 [PluginCapabilityGateway] 注释）。
 *
 * 三档授权（[PluginPermissionTier]）：
 *  - [PluginPermissionTier.ALWAYS] 持久化到本文件；
 *  - [PluginPermissionTier.SESSION] / [PluginPermissionTier.ONCE] **只存在内存会话表**，
 *    进程重启即失效 —— 临时授权一旦落盘，就会变成"当时说临时、事后成永久"。
 *
 * 文件：`filesDir/plugin_permissions.json`，经 [AtomicFileStore] 原子写，避免进程被杀留下半个 JSON。
 */
@Serializable
data class PluginPermissionStore(
    val version: Int = CURRENT_VERSION,
    /** pluginId → 该插件的授权记录（只含 ALWAYS 档）。 */
    val plugins: Map<String, PluginPermissionRecord> = emptyMap(),
) {
    companion object {
        const val CURRENT_VERSION = 1

        const val FILE_NAME = "plugin_permissions.json"

        fun fromFile(file: File): PluginPermissionStore = if (!file.exists()) {
            PluginPermissionStore()
        } else {
            val loaded = AppJson.decodeFromString<PluginPermissionStore>(file.readText())
            // 重读旧账本时清掉已过期/已撤回的敏感授权：旧状态不能恢复敏感授权。
            val now = System.currentTimeMillis()
            loaded.copy(
                plugins = loaded.plugins.mapValues { (_, record) ->
                    PluginPermissionRevocations.sanitizeRestored(record, now)
                },
            )
        }

        fun toFile(file: File, store: PluginPermissionStore) {
            AtomicFileStore.writeText(file, AppJson.encodeToString(serializer(), store))
        }
    }
}

/**
 * 一个插件的授权记录。
 *
 * @property declaredCapabilities 这批授权**当时**清单声明的能力集合；插件升级后用它算出"新增了哪些能力"。
 * @property declarationHash [declaredCapabilities] 的哈希；只作展示与快速比较，判定新增以集合差为准。
 */
@Serializable
data class PluginPermissionRecord(
    val declaredCapabilities: List<String> = emptyList(),
    val declarationHash: String = "",
    val grants: Map<String, PluginCapabilityGrant> = emptyMap(),
    /** 已单站点撤回授权的站点（例如某个域名/资源），恢复旧状态时必须重新核对。 */
    val revokedSites: List<String> = emptyList(),
)

@Serializable
data class PluginCapabilityGrant(
    val allowed: Boolean,
    /** 谁批的：user / install-auto / agent。用户要知道这条权限是自己点的还是升级时自动落的。 */
    val decidedBy: String = DECIDED_BY_USER,
    val decidedAt: Long = 0L,
    val decisionId: String = "",
    val packageIdentity: String? = null,
    /** 过期时间（毫秒）；0 表示不过期。过期的敏感授权不随旧状态恢复。 */
    val expiresAt: Long = 0L,
    /** 撤回时间（毫秒）；0 表示未撤回。 */
    val revokedAt: Long = 0L,
) {
    companion object {
        const val DECIDED_BY_USER = "user"
        const val DECIDED_BY_INSTALL_AUTO = "install-auto"
    }
}

/**
 * 权限页一次性读取的账本视图。
 *
 * @property declaredCapabilities 账本记录的"上次批准时"的能力声明集合（与当前清单对比即知是否扩权）
 */
data class PluginPermissionView(
    val declaredCapabilities: List<String>,
    val grants: Map<String, PluginCapabilityGrant>,
)

/** 授权档位。持久化只写 [ALWAYS]，另两档在内存会话表里。 */
enum class PluginPermissionTier {
    /** 只放行一次，用完即失效。 */
    ONCE,

    /** 本次进程内一直放行，重启失效。 */
    SESSION,

    /** 永久放行，落盘。 */
    ALWAYS,
}

/**
 * 卡片/插件能力权限的撤回与过期处理（H56）。
 *
 * 回收站恢复旧卡或旧授权时不能把已撤回、已过期的敏感授权重新带上：
 * 回收站里的授权只能作为待重核对的提示。
 */
object PluginPermissionRevocations {
    private val SENSITIVE_HINTS = listOf(
        "network", "http", "web", "browser", "file", "storage", "clipboard",
        "location", "camera", "mic", "sms", "contact",
    )

    /** 能力是否涉及外部站点/资源或敏感数据。 */
    fun isSensitive(capability: String): Boolean =
        SENSITIVE_HINTS.any { capability.lowercase().contains(it) }

    /** 授权现在是否仍然有效：未撤回、未过期。 */
    fun isGrantActive(grant: PluginCapabilityGrant, now: Long): Boolean =
        grant.allowed && grant.revokedAt == 0L && (grant.expiresAt == 0L || grant.expiresAt > now)

    /**
     * 恢复/升级重读旧记录时清理不再有效的敏感授权；其它能力原样保留。
     */
    fun sanitizeRestored(record: PluginPermissionRecord, now: Long): PluginPermissionRecord = record.copy(
        grants = record.grants.mapValues { (capability, grant) ->
            if (grant.allowed && !isGrantActive(grant, now) && isSensitive(capability)) {
                grant.copy(allowed = false, revokedAt = if (grant.revokedAt == 0L) now else grant.revokedAt)
            } else {
                grant
            }
        },
    )

    /** 单站点撤权：只撤回该插件对这一站点的授权记录，其它能力/站点保留。 */
    fun revokeSite(
        store: PluginPermissionStore,
        pluginId: String,
        site: String,
        now: Long,
    ): PluginPermissionStore {
        val key = site.trim().lowercase()
        if (pluginId.isBlank() || key.isEmpty()) return store
        val record = store.plugins[pluginId] ?: return store
        val updated = record.copy(
            revokedSites = (record.revokedSites + key).distinct(),
            grants = record.grants.mapValues { (_, grant) ->
                if (grant.packageIdentity?.lowercase() == key) {
                    grant.copy(allowed = false, revokedAt = now)
                } else {
                    grant
                }
            },
        )
        return store.copy(plugins = store.plugins + (pluginId to updated))
    }

    /** 全部已撤回的站点（供卡片恢复时核对）。 */
    fun revokedSites(store: PluginPermissionStore): Set<String> =
        store.plugins.values.flatMap { it.revokedSites }.map { it.lowercase() }.toSet()
}
