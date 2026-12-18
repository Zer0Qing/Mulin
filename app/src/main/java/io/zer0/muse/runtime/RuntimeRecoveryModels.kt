package io.zer0.muse.runtime

import kotlinx.serialization.Serializable

/**
 * 运行时安全启动的纯数据与策略（不触碰 Android API，便于单测）。
 *
 * 目标是把「环境/扩展启动失败」与普通业务失败分开：
 *  - 失败按阶段分类，连续失败走**有限退避**；
 *  - 连续失败达到阈值时，持久化进入**临时安全模式**：只隔离第三方插件与外部 MCP，聊天照常；
 *  - 退出安全模式只能由用户明确触发（并做一次试运行）；
 *  - 记录最近一次**实际成功**的环境/扩展配置清单（只存 id/版本/哈希/开关，不存 URL、凭据、环境变量）。
 */

@Serializable
enum class StartupStage { RUNTIME, PLUGIN, MCP, SERVICE, OTHER }

@Serializable
enum class StartupFailureKind {
    RUNTIME_NOT_INSTALLED,
    RUNTIME_BROKEN,
    EXTENSION_PLUGIN_FAILED,
    EXTENSION_MCP_FAILED,
    CONNECTION_LOST,
    WORKSPACE_PERMISSION,
    STORAGE_FULL,
    TIMEOUT,
    UNKNOWN,
}

@Serializable
data class StartupFailureRecord(
    val stage: StartupStage = StartupStage.OTHER,
    val kind: StartupFailureKind = StartupFailureKind.UNKNOWN,
    /** 已经过脱敏与截断的短说明（不含 URL、令牌、命令参数）。 */
    val detail: String = "",
    val atMs: Long = 0L,
)

/**
 * 最近一次实际成功的环境/扩展配置清单。
 *
 * 只保存定位所需的非敏感信息：运行环境版本指针、插件 id/版本/内容哈希、MCP id/名称/传输方式/开关。
 * 不保存 MCP 的 URL、命令、headers、环境变量或任何令牌；恢复时也不会写回这些字段。
 */
@Serializable
data class PluginFingerprint(
    val id: String,
    val version: String = "",
    val contentSha256: String = "",
    val kind: String = "",
    val enabled: Boolean = true,
)

@Serializable
data class McpFingerprint(
    val id: String,
    val name: String = "",
    val transport: String = "",
    val enabled: Boolean = true,
    /** 连接身份的单向摘要（由 URL/命令规范化后 SHA-256，不保存原始地址与命令）。 */
    val identitySha256: String = "",
)

@Serializable
data class LastKnownGoodManifest(
    val recordedAtMs: Long = 0L,
    val runtimeRevision: String = "",
    val runtimeDirectoryRevision: String = "",
    val runtimeReady: Boolean = false,
    val plugins: List<PluginFingerprint> = emptyList(),
    val mcpServers: List<McpFingerprint> = emptyList(),
) {
    fun enabledPluginIds(): List<String> = plugins.filter { it.enabled }.map { it.id }.distinct()
    fun enabledMcpIds(): List<String> = mcpServers.filter { it.enabled }.map { it.id }.distinct()
}

/** 持久化的临时安全模式。只由用户或连续失败策略写入；退出必须由用户明确触发。 */
@Serializable
data class SafeModeRecord(
    val active: Boolean = false,
    val enteredAtMs: Long = 0L,
    val reason: String = "",
    val trigger: String = "",
    /** 进入安全模式时被隔离的插件与 MCP（用于展示与恢复差异）。 */
    val isolatedPluginIds: List<String> = emptyList(),
    val isolatedMcpIds: List<String> = emptyList(),
)

/** 启动耗时与首工具测量（均为相对进程启动的毫秒数；-1/0 表示尚未测到）。 */
@Serializable
data class StartupDiagnostics(
    val processStartedAtUptimeMs: Long = 0L,
    val startupEntryElapsedMs: Long = 0L,
    val runtimeReadyElapsedMs: Long = 0L,
    val firstToolElapsedMs: Long = 0L,
    val firstToolName: String = "",
    /** 进程峰值 RSS（/proc/self/status VmHWM，kB）；null 表示读取不到，显式未知。 */
    val peakRssKb: Long? = null,
    val lastUpdatedAtMs: Long = 0L,
)

@Serializable
data class RuntimeRecoveryState(
    val safeMode: SafeModeRecord = SafeModeRecord(),
    val consecutiveFailures: Int = 0,
    val nextAutoRetryAtMs: Long = 0L,
    val lastFailure: StartupFailureRecord? = null,
    val lastGood: LastKnownGoodManifest? = null,
    val diagnostics: StartupDiagnostics = StartupDiagnostics(),
    /** 恢复时因身份变化或无法确认同一身份而未自动启用、需要用户手动审查的扩展。 */
    val pendingManualReview: List<String> = emptyList(),
)

/** 配置差异预览：与最近成功清单相比的变化，以及安全模式会隔离哪些扩展。 */
data class ConfigDiff(
    val hasBaseline: Boolean = false,
    val pluginMissingSinceLastGood: List<String> = emptyList(),
    val pluginAddedSinceLastGood: List<String> = emptyList(),
    val pluginChangedSinceLastGood: List<String> = emptyList(),
    val mcpMissingSinceLastGood: List<String> = emptyList(),
    val mcpAddedSinceLastGood: List<String> = emptyList(),
    val mcpChangedSinceLastGood: List<String> = emptyList(),
    val wouldIsolatePlugins: List<String> = emptyList(),
    val wouldIsolateMcp: List<String> = emptyList(),
) {
    val hasChanges: Boolean
        get() = pluginMissingSinceLastGood.isNotEmpty() || pluginAddedSinceLastGood.isNotEmpty() ||
            pluginChangedSinceLastGood.isNotEmpty() || mcpMissingSinceLastGood.isNotEmpty() ||
            mcpAddedSinceLastGood.isNotEmpty() || mcpChangedSinceLastGood.isNotEmpty()

    val isEmpty: Boolean
        get() = !hasChanges && wouldIsolatePlugins.isEmpty() && wouldIsolateMcp.isEmpty()
}

object RuntimeRecoveryPolicy {

    /** 连续启动失败达到该次数后自动进入临时安全模式。 */
    const val MAX_FAILURES_BEFORE_SAFE_MODE = 3

    /** 有限退避的基数与上限：30s、60s、120s… 封顶 10 分钟。 */
    const val BASE_BACKOFF_MS = 30_000L
    const val MAX_BACKOFF_MS = 10 * 60_000L

    private const val MAX_BACKOFF_SHIFT = 5
    private const val MAX_DETAIL_CHARS = 160

    const val TRIGGER_USER = "user"
    const val TRIGGER_AUTO = "auto"

    /** 第 n 次连续失败后的自动重试等待（次数越大越久，封顶 [MAX_BACKOFF_MS]）。 */
    fun backoffMs(consecutiveFailures: Int): Long {
        if (consecutiveFailures <= 0) return 0L
        val shift = (consecutiveFailures - 1).coerceAtMost(MAX_BACKOFF_SHIFT)
        val raw = if (shift >= 62) Long.MAX_VALUE else BASE_BACKOFF_MS shl shift
        return if (raw <= 0L || raw > MAX_BACKOFF_MS) MAX_BACKOFF_MS else raw
    }

    fun shouldEnterSafeMode(consecutiveFailures: Int): Boolean =
        consecutiveFailures >= MAX_FAILURES_BEFORE_SAFE_MODE

    /** 插件能否自动重新启用：版本与内容哈希必须都存在且一致；已撤权由调用方另行排除。 */
    fun pluginIdentityConfirmed(
        expectedVersion: String,
        expectedSha: String,
        actualVersion: String,
        actualSha: String,
    ): Boolean = expectedSha.isNotBlank() && expectedVersion == actualVersion && expectedSha == actualSha

    /** MCP 能否自动恢复：传输方式与连接身份摘要必须都存在且一致。 */
    fun mcpIdentityConfirmed(
        expectedTransport: String,
        expectedIdentitySha: String,
        actualTransport: String,
        actualIdentitySha: String,
    ): Boolean = expectedIdentitySha.isNotBlank() && actualIdentitySha.isNotBlank() &&
        expectedTransport == actualTransport && expectedIdentitySha == actualIdentitySha

    /** 启动失败分类：阶段 + 现象文本（issue 为稳定枚举名，不含敏感信息）。 */
    fun classify(stage: StartupStage, detail: String = "", issue: String = ""): StartupFailureKind {
        val issueText = issue.trim().lowercase()
        val text = detail.trim().lowercase()
        return when {
            issueText == "runtime_required" -> StartupFailureKind.RUNTIME_NOT_INSTALLED
            issueText == "timed_out" || text.contains("timeout") || text.contains("timed out") ||
                text.contains("超时") -> StartupFailureKind.TIMEOUT
            text.contains("no space") || text.contains("enospc") || text.contains("空间不足") ->
                StartupFailureKind.STORAGE_FULL
            text.contains("permission") || text.contains("eacces") || text.contains("授权") ||
                text.contains("denied") -> StartupFailureKind.WORKSPACE_PERMISSION
            issueText.contains("dns") || issueText == "address_blocked" ||
                text.contains("dns") || text.contains("network") || text.contains("econnrefused") ||
                text.contains("连接断开") || text.contains("连接失败") -> StartupFailureKind.CONNECTION_LOST
            text.contains("未安装") || text.contains("not installed") -> StartupFailureKind.RUNTIME_NOT_INSTALLED
            text.contains("损坏") || text.contains("broken") || text.contains("缺失") ||
                text.contains("missing") -> StartupFailureKind.RUNTIME_BROKEN
            issueText == "invalid_address" || issueText == "protocol_unsupported" ->
                stageFallback(stage)
            issueText == "start_failed" || issueText == "handshake_failed" || issueText == "tools_failed" ->
                stageFallback(stage)
            else -> stageFallback(stage)
        }
    }

    private fun stageFallback(stage: StartupStage): StartupFailureKind = when (stage) {
        StartupStage.RUNTIME -> StartupFailureKind.RUNTIME_BROKEN
        StartupStage.PLUGIN, StartupStage.SERVICE -> StartupFailureKind.EXTENSION_PLUGIN_FAILED
        StartupStage.MCP -> StartupFailureKind.EXTENSION_MCP_FAILED
        StartupStage.OTHER -> StartupFailureKind.UNKNOWN
    }

    /** 截断并压平失败说明；URL 与文件路径一律替换掉，避免令牌、地址或隐私数据进入状态/日志。 */
    fun sanitizeDetail(detail: String): String {
        val flattened = detail.replace(Regex("\\s+"), " ").trim()
        if (flattened.isEmpty()) return ""
        val redacted = flattened
            .replace(Regex("(?i)https?://[^\\s]+|wss?://[^\\s]+"), "[url]")
            .replace(Regex("/(?:[A-Za-z0-9._-]+/)+[A-Za-z0-9._-]*"), "[path]")
            .replace(Regex("[A-Za-z]:\\\\[^\\s]+"), "[path]")
            .replace(Regex("(?i)(token|secret|password|authorization|api[_-]?key)\\s*[=:]\\s*[^\\s]+"), "$1=[redacted]")
        return redacted.take(MAX_DETAIL_CHARS)
    }
}

/** MCP 连接身份摘要：只保留单向哈希，不落原始 URL/命令。 */
object McpIdentity {
    fun fingerprint(transport: String, url: String, command: String): String {
        val normalized = if (transport.equals("STDIO", ignoreCase = true)) {
            "stdio:" + command.trim()
        } else {
            "url:" + url.trim().trimEnd('/')
        }
        if (normalized == "stdio:" || normalized == "url:") return ""
        return sha256Hex(normalized)
    }

    private fun sha256Hex(value: String): String = try {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        buildString(digest.size * 2) {
            digest.forEach { byte ->
                val unsigned = byte.toInt() and 0xff
                append("0123456789abcdef"[unsigned shr 4])
                append("0123456789abcdef"[unsigned and 0x0f])
            }
        }
    } catch (_: java.security.NoSuchAlgorithmException) {
        // SHA-256 在 Android/JVM 上始终存在；缺失时返回空串，恢复逻辑会把它当无法确认身份。
        ""
    }
}

object RuntimeRecoveryDiff {

    fun pluginLabel(plugin: PluginFingerprint): String =
        if (plugin.version.isBlank()) plugin.id else "${plugin.id}@${plugin.version}"

    fun mcpLabel(mcp: McpFingerprint): String = mcp.name.ifBlank { mcp.id }

    /**
     * 当前实际配置与最近成功清单的差异。
     *
     * @param lastGood 最近一次实际成功的清单；null 表示没有基线
     * @param current 当前配置（插件含未启用项，MCP 含未启用项）
     */
    fun compute(lastGood: LastKnownGoodManifest?, current: LastKnownGoodManifest): ConfigDiff {
        val isolatedPlugins = current.enabledPluginIds()
        val isolatedMcp = current.enabledMcpIds()
        if (lastGood == null) {
            return ConfigDiff(
                hasBaseline = false,
                wouldIsolatePlugins = isolatedPlugins,
                wouldIsolateMcp = isolatedMcp,
            )
        }
        val goodPlugins = lastGood.plugins.associateBy { it.id }
        val currentPlugins = current.plugins.associateBy { it.id }
        val goodMcp = lastGood.mcpServers.associateBy { it.id }
        val currentMcp = current.mcpServers.associateBy { it.id }

        val pluginMissing = goodPlugins.values
            .filter { it.enabled && it.id !in currentPlugins }
            .map { pluginLabel(it) }
        val pluginAdded = currentPlugins.values
            .filter { it.enabled && it.id !in goodPlugins }
            .map { pluginLabel(it) }
        val pluginChanged = currentPlugins.values
            .mapNotNull { now ->
                val before = goodPlugins[now.id] ?: return@mapNotNull null
                if (before.version == now.version && before.contentSha256 == now.contentSha256 &&
                    before.enabled == now.enabled
                ) {
                    null
                } else {
                    pluginLabel(now)
                }
            }

        val mcpMissing = goodMcp.values
            .filter { it.enabled && it.id !in currentMcp }
            .map { mcpLabel(it) }
        val mcpAdded = currentMcp.values
            .filter { it.enabled && it.id !in goodMcp }
            .map { mcpLabel(it) }
        val mcpChanged = currentMcp.values
            .mapNotNull { now ->
                val before = goodMcp[now.id] ?: return@mapNotNull null
                if (before.transport == now.transport && before.enabled == now.enabled &&
                    before.name == now.name && before.identitySha256 == now.identitySha256
                ) {
                    null
                } else {
                    mcpLabel(now)
                }
            }

        return ConfigDiff(
            hasBaseline = true,
            pluginMissingSinceLastGood = pluginMissing,
            pluginAddedSinceLastGood = pluginAdded,
            pluginChangedSinceLastGood = pluginChanged,
            mcpMissingSinceLastGood = mcpMissing,
            mcpAddedSinceLastGood = mcpAdded,
            mcpChangedSinceLastGood = mcpChanged,
            wouldIsolatePlugins = isolatedPlugins,
            wouldIsolateMcp = isolatedMcp,
        )
    }
}
