package io.zer0.muse.data.plugin

import android.content.Context
import io.zer0.muse.extension.ExtensionRunHistory
import android.net.Uri
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.BuildConfig
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.plugin.market.MarketInstallBaseline
import io.zer0.muse.data.plugin.market.PluginSubmissionPreparer
import io.zer0.muse.data.plugin.market.PluginSubmissionPreview
import io.zer0.muse.data.skill.SkillEntity
import io.zer0.muse.data.skill.SkillRepository
import io.zer0.muse.tools.script.ToolDeclaration
import io.zer0.muse.ui.theme.BubbleSkinValidator
import io.zer0.muse.ui.theme.InstalledSkin
import io.zer0.muse.ui.theme.PluginSkinSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import java.io.File
import java.io.InputStream
import java.util.Base64

/**
 * 插件配置存储：按插件 id 存储用户自定义配置值。
 *
 * 存储在 `filesDir/plugin_configs.json`，格式为 `{"pluginId": {"key": value}}`。
 * 使用 AtomicFileStore 保证写入原子性，避免进程被杀留下半个 JSON。
 */
@Serializable
data class PluginConfigStore(val configs: Map<String, Map<String, JsonElement>> = emptyMap()) {
    companion object {
        fun fromFile(file: File): PluginConfigStore {
            if (!file.exists()) return PluginConfigStore()
            return AppJson.decodeFromString<PluginConfigStore>(file.readText())
        }
        fun toFile(file: File, store: PluginConfigStore) {
            AtomicFileStore.writeText(file, AppJson.encodeToString(PluginConfigStore.serializer(), store))
        }
    }
}

/**
 * B6-01: 外部插件管理器。
 *
 * 插件包安装到 `filesDir/plugins/<id>/`，注册表保存在 `filesDir/plugin_registry.json`；
 * 插件工具以 `plugin_<pluginId>_<toolName>` 写入 skills 表，执行时由 SkillExecutor
 * 按 `plugin:<pluginId>:<functionName>` 路由到 JS 沙盒。
 *
 * 同时作为 [PluginSkinSource] 暴露 `kind == "ui-skin"` 的声明式皮肤；皮肤读取复用
 * 已安装包的重新校验路径，不执行任何插件代码。
 */
@Suppress("TooGenericExceptionCaught", "FunctionParameterNaming")
class PluginManager(
    private val context: Context,
    private val skillRepository: SkillRepository,
    /** 发行者信任根只允许来自 Android 私有存储；测试可注入临时文件实现。 */
    private val trustStore: PluginTrustStore = PluginTrustStore(context),
    /** 历史版本库：保留最近若干已校验版本，供用户主动回滚；刻意放在插件目录之外。 */
    private val versionStore: PluginVersionStore =
        PluginVersionStore(File(context.filesDir, "plugin_versions")),
    /** 当前 App 版本，用于强制 manifest 的 minAppVersion。 */
    private val appVersionName: String = BuildConfig.VERSION_NAME,
    /**
     * 本机作者密钥：助手起草的插件只有在用户明确确认后，才由它签名并启用。
     *
     * 与信任根一样放在 Android 私有存储；测试可注入临时文件实现。
     */
    private val localAuthorKeyStore: LocalAuthorKeyStore = LocalAuthorKeyStore(context),
) : PluginSkinSource {

    @Serializable
    data class InstalledPlugin(
        val id: String,
        val name: String,
        val version: String,
        val author: String = "",
        val description: String = "",
        val entry: String = "main.js",
        val kind: String = "tool",
        val trust: String = "sandboxed",
        val capabilities: List<String> = emptyList(),
        val permissions: List<String> = emptyList(),
        val tools: List<ToolDeclaration> = emptyList(),
        /**
         * 是否启用。外部插件首次安装固定为 false，必须由用户确认后显式启用。
         * 旧注册表缺少该字段时保持旧值 true，避免破坏既有导入兼容性。
         */
        val enabled: Boolean = true,
        /** 已安装插件内容的 SHA-256，用于检测插件文件被替换。旧注册表缺失时为空。 */
        val contentSha256: String = "",
        val installedAt: Long = System.currentTimeMillis(),
        /**
         * 是否完成过本次插件内容的明确安装确认。
         * 缺失该字段的旧注册表按“未确认”处理，避免在无法证明用户确认时静默执行；
         * 旧包仍会保留在注册表中，用户可重新查看摘要后确认，不破坏导入数据兼容性。
         * 放在已有参数之后，保持旧的按位置构造调用兼容。
         */
        val installationConfirmed: Boolean = false,
        /** 最近一次安装/审查得到的签名状态；执行前仍会重新验证，不信任此缓存字段。 */
        val signatureStatus: PluginSecurityGate.SignatureStatus =
            PluginSecurityGate.SignatureStatus.UNSIGNED,
        val publisherId: String = "",
        val publisherKeyFingerprint: String = "",
        /**
         * 本插件历次安装/确认注册过的 skill id 全集（含长度前缀编码前的旧格式 id）。
         *
         * 卸载/更新时按该集合清理，避免只依赖当前 manifest 而残留旧版本 skill。
         * 旧注册表缺失该字段时为空列表，此时回退到当前 manifest 推导清理目标。
         */
        val registeredSkillIds: List<String> = emptyList(),
        val userDisabled: Boolean = installationConfirmed && !enabled,
        val toolPkgApi: String? = null,
        val toolPkgMain: Boolean = false,
        val toolPkgFeatures: List<String> = emptyList(),
        val toolPkgSubpackageOverrides: Map<String, Boolean> = emptyMap(),
    )

    /**
     * 重新验证后的插件运行视图。
     *
     * [capabilities]/[tools]/[entryCode] 全部来自磁盘上重新读取并通过安全门复核的
     * manifest，而不是 [InstalledPlugin] 的注册表缓存字段；执行路径必须使用本视图。
     */
    data class VerifiedPlugin(
        val id: String,
        val manifest: PluginManifest,
        val capabilities: List<String>,
        val tools: List<ToolDeclaration>,
        val entryCode: String,
        val extraFiles: Map<String, String> = emptyMap(),
        val contentIdentity: String = "",
        val toolPkgArchive: File? = null,
        internal val enabledToolPkgSubpackages: Set<String> = emptySet(),
        val publisherKeyFingerprint: String = "",
    )

    @Serializable
    private data class PluginRegistry(val plugins: List<InstalledPlugin> = emptyList())

    private val ENV_PREFIX = "@toolpkg/"
    private val pluginsDir = File(context.filesDir, "plugins")
    private val registryFile = File(context.filesDir, "plugin_registry.json")
    private val updateRecovery = PluginInstallRecovery(pluginsDir, File(context.filesDir, "plugin_update_recovery"))
    private val configStoreFile = File(context.filesDir, "plugin_configs.json")
    private val configMutex = Mutex()
    private val configs = MutableStateFlow(
        runCatching { PluginConfigStore.fromFile(configStoreFile) }
            .onFailure { Logger.w(TAG, "无法读取配置，保留原文件", it) }.getOrNull(),
    )
    val configFlow: StateFlow<PluginConfigStore?> = configs.asStateFlow()
    val publisherFlow get() = trustStore.changes

    @Volatile
    private var cached: List<InstalledPlugin> = loadRegistry()

    /** R-SVC-07: registry 读改写互斥,避免并发安装/卸载写坏 JSON。 */
    private val registryMutex = Mutex()
    private val publisherInstallMutex = Mutex()

    /** P2-26: 按插件 id 的提交互斥 — 同插件并发安装/卸载串行化,消除 staging 交错覆盖。 */
    private val installLocks = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    /** In-memory cache of tool card HTML keyed by trimmed toolNameOrSkillId (sentinel marks misses). */
    private val toolCardHtmlCache = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * 读取并审查外部插件包，返回不含源码的安全决策和安装预览。
     */
    suspend fun reviewFromUri(uri: Uri): Result<PluginSecurityGate.Decision> =
        withTempPluginFile(uri, allowToolPkg = true) { file -> reviewFromFile(file, allowToolPkg = true) }

    /**
     * 投稿前离线预检：只解析包并生成公开字段，不安装、不写注册表、不发起网络请求。
     *
     * 返回的预览只含白名单字段；本机 URI、目录路径和用户输入不会进入投稿正文。
     */
    suspend fun prepareSubmission(uri: Uri): Result<PluginSubmissionPreview> = withTempPluginFile(uri, allowToolPkg = true) { file ->
        val loaded = loadPackage(file, allowToolPkg = true)
            .getOrElse { error -> return@withTempPluginFile Result.failure(error) }
        val packageSha = ToolPkgBinaryArchive.digest(file)
        Result.success(
            PluginSubmissionPreparer.prepare(
                pluginPackage = loaded,
                fileName = file.name,
                packageSha256 = packageSha,
                contentSha256 = PluginSecurityGate.catalogSha256(loaded),
            ),
        )
    }

    /**
     * 将预览绑定的无签名包保存为禁用草稿。
     *
     * 该路径不会写入信任根、不会注册为可执行插件，并会重新比较内容摘要，避免用户确认
     * 预览后 URI 被替换成另一份包。有效签名包应使用 [installConfirmedFromUri]。
     */
    suspend fun installDraftFromUri(uri: Uri, expectedPreview: PluginSecurityGate.InstallPreview): Result<InstalledPlugin> =
        withTempPluginFile(uri, allowToolPkg = true) { file ->
            installDraftFromFile(file, expectedPreview, allowToolPkg = true)
        }

    suspend fun installDraftFromFile(
        file: File,
        expectedPreview: PluginSecurityGate.InstallPreview,
        allowToolPkg: Boolean = false,
    ): Result<InstalledPlugin> = withContext(Dispatchers.IO) {
        val loaded = loadPackage(file, allowToolPkg)
            .getOrElse { error -> return@withContext Result.failure(error) }
        val decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
        if (!decision.allowed) {
            return@withContext Result.failure(
                IllegalStateException(decision.reason ?: "插件安全审查未通过"),
            )
        }
        if (!PluginSecurityGate.hasSameContentIdentity(expectedPreview, decision.preview)) {
            return@withContext Result.failure(
                IllegalStateException("插件内容在确认后发生变化，请重新预览"),
            )
        }
        commitInstall(
            loaded,
            installationConfirmed = false,
            signature = decision.signature,
        )
    }

    /** 读取文件并返回纯逻辑安全门的决策，供确认 UI 和单测使用。 */
    suspend fun reviewFromFile(file: File, allowToolPkg: Boolean = false): Result<PluginSecurityGate.Decision> =
        withContext(Dispatchers.IO) {
            val loaded = loadPackage(file, allowToolPkg)
                .getOrElse { error -> return@withContext Result.failure(error) }
            Result.success(PluginSecurityGate.review(loaded, trustedPublisherKeys()))
        }

    /** 当前 Android 私有信任根的只读公钥映射；不把私钥或存储路径暴露给调用方。 */
    private fun trustedPublisherKeys(): Map<String, String> = trustStore.list().associate { it.publisherId to it.publicKey }

    /**
     * 在用户已查看 [expectedPreview] 后确认并安装外部插件。
     *
     * 包会重新读取、解析并重新计算摘要；如果 URI/文件在预览后被替换，确认会失败而不会
     * 写入插件目录或注册表，避免“预览 A、执行 B”的 TOCTOU 绕过。
     */
    suspend fun installConfirmedFromUri(
        uri: Uri,
        expectedPreview: PluginSecurityGate.InstallPreview,
        trustPublisher: Boolean = false,
        installedBaseline: MarketInstallBaseline? = null,
    ): Result<InstalledPlugin> = withTempPluginFile(uri) { file ->
        installConfirmedFromFile(file, expectedPreview, trustPublisher, installedBaseline)
    }

    /**
     * 确认并安装一个与预览摘要一致的外部插件文件。
     *
     * [trustPublisher] 只在用户明确点击“信任发行者并安装”时传 true；未知发行者的
     * 公钥会先经过签名校验，再原子写入 Android 私有信任根，随后用同一份已加载包重新验签。
     * 未签名/无效签名包永远不能通过此路径成为可执行插件。
     */
    suspend fun installConfirmedFromFile(
        file: File,
        expectedPreview: PluginSecurityGate.InstallPreview,
        trustPublisher: Boolean = false,
        installedBaseline: MarketInstallBaseline? = null,
    ): Result<InstalledPlugin> = withContext(Dispatchers.IO) {
        withConfirmedFileInstallLock(expectedPreview.id.takeIf { installedBaseline != null }) {
            if (installedBaseline != null && !installedBaseline.matches(expectedPreview.id, cached)) {
                return@withConfirmedFileInstallLock Result.failure(MarketInstallBaselineChanged())
            }
            var newlyTrusted: String? = null
            var committed = false
            try {
                val loaded = loadPackage(file)
                    .getOrElse { error -> return@withConfirmedFileInstallLock Result.failure(error) }
                if (updateRecovery.pending(loaded.manifest.id)) {
                    val error = if (installedBaseline != null) {
                        MarketInstallBaselineChanged()
                    } else {
                        IllegalStateException("插件更新尚未恢复")
                    }
                    return@withConfirmedFileInstallLock Result.failure(error)
                }
                var decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
                if (!decision.allowed) {
                    return@withConfirmedFileInstallLock Result.failure(
                        IllegalStateException(decision.reason ?: "插件安全审查未通过"),
                    )
                }
                if (!PluginSecurityGate.hasSameContentIdentity(expectedPreview, decision.preview)) {
                    return@withConfirmedFileInstallLock Result.failure(
                        IllegalStateException("插件内容在确认后发生变化，请重新预览"),
                    )
                }
                if (decision.requiresPublisherTrust) {
                    if (!trustPublisher) {
                        return@withConfirmedFileInstallLock Result.failure(
                            IllegalStateException("发行者尚未受信，请明确选择信任发行者后再安装"),
                        )
                    }
                    val signature = loaded.manifest.signature
                        ?: return@withConfirmedFileInstallLock Result.failure(IllegalStateException("插件缺少发行者签名"))
                    val alreadyTrusted = trustStore.find(signature.publisherId) != null
                    trustStore.trust(signature.publisherId, signature.publicKey)
                        .getOrElse { error -> return@withConfirmedFileInstallLock Result.failure(error) }
                    if (!alreadyTrusted) newlyTrusted = signature.publisherId
                    // 信任根写入成功后，用同一份包重新计算决策；不能仅凭 UI 的 preview 状态放行。
                    decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
                }
                if (!decision.isInstallable) {
                    return@withConfirmedFileInstallLock Result.failure(
                        IllegalStateException(decision.reason ?: "插件必须具有受本机信任根信任的有效签名"),
                    )
                }
                val installed = if (installedBaseline == null) {
                    commitInstall(loaded, installationConfirmed = true, signature = decision.signature)
                } else {
                    commitInstallLocked(
                        loaded,
                        installationConfirmed = true,
                        signature = decision.signature,
                        installedBaseline = installedBaseline,
                    )
                }
                committed = installed.isSuccess
                installed
            } finally {
                if (!committed) {
                    newlyTrusted?.let { publisher ->
                        runCatching { trustStore.revoke(publisher) }
                            .onFailure { Logger.w(TAG, "安装失败后无法移除新增信任", it) }
                    }
                }
            }
        }
    }

    internal class MarketInstallBaselineChanged : IllegalStateException("插件安装状态已变化，请重新预览")

    internal suspend fun captureMarketInstallBaseline(id: String): MarketInstallBaseline =
        installLocks.getOrPut(id) { Mutex() }.withLock { MarketInstallBaseline(id, cached) }

    private suspend fun <T> withConfirmedFileInstallLock(marketId: String?, action: suspend () -> T): T = publisherInstallMutex.withLock {
        if (marketId == null) {
            action()
        } else {
            installLocks.getOrPut(marketId) { Mutex() }.withLock { action() }
        }
    }

    /**
     * 显式确认已安装的草稿插件。
     *
     * [trustPublisher] 只在用户明确确认发行者时传 true。确认前重新读取完整包、验证
     * manifest 策略、ECDSA 签名、本机信任根和内容摘要；未签名/未知发行者/篡改包一律
     * 不能变成可执行插件。
     */
    suspend fun confirmInstallation(id: String, trustPublisher: Boolean = false): Result<InstalledPlugin> = withContext(Dispatchers.IO) {
        publisherInstallMutex.withLock {
            installLocks.getOrPut(id) { Mutex() }.withLock {
                if (!recoverPluginUpdateLocked(id)) {
                    return@withContext Result.failure(IllegalStateException("插件更新尚未恢复"))
                }
                val plugin = findPlugin(id)
                    ?: return@withContext Result.failure(IllegalStateException("插件未安装: $id"))
                if (plugin.contentSha256.isBlank()) {
                    return@withContext Result.failure(IllegalStateException("插件缺少内容摘要，无法确认"))
                }
                val directory = File(pluginsDir, plugin.id)
                val loaded = loadInstalledPackage(directory)
                    ?: return@withContext Result.failure(IllegalStateException("插件内容无法完整读取，无法确认"))
                var decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
                if (!decision.allowed) {
                    return@withContext Result.failure(
                        IllegalStateException(decision.reason ?: "插件安全审查未通过"),
                    )
                }
                val actual = PluginSecurityGate.contentSha256(loaded)
                if (actual != plugin.contentSha256) {
                    return@withContext Result.failure(IllegalStateException("插件内容摘要不匹配，请重新导入"))
                }
                var newlyTrusted: String? = null
                var committed = false
                try {
                    if (decision.requiresPublisherTrust) {
                        if (!trustPublisher) {
                            return@withContext Result.failure(
                                IllegalStateException("发行者尚未受信，请明确选择信任发行者后再安装"),
                            )
                        }
                        val signature = loaded.manifest.signature
                            ?: return@withContext Result.failure(IllegalStateException("插件缺少发行者签名"))
                        val alreadyTrusted = trustStore.find(signature.publisherId) != null
                        trustStore.trust(signature.publisherId, signature.publicKey)
                            .getOrElse { error -> return@withContext Result.failure(error) }
                        if (!alreadyTrusted) newlyTrusted = signature.publisherId
                        decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
                    }
                    if (!decision.isInstallable) {
                        return@withContext Result.failure(
                            IllegalStateException(decision.reason ?: "插件必须具有受本机信任根信任的有效签名"),
                        )
                    }
                    if (loaded.manifest.isToolPkgHost() && loaded.manifest.enabled) {
                        runCatching { checkDependencies(ToolPkgBundle.decode(loaded.extraFiles)) }
                            .exceptionOrNull()?.let { return@withContext Result.failure(it) }
                    }
                    val confirmed = plugin.copy(
                        installationConfirmed = true,
                        // A revalidation call must not turn a deliberately disabled plugin back on.
                        enabled = if (plugin.installationConfirmed) {
                            plugin.enabled
                        } else {
                            // P2-29: 确认时尊重 manifest.enabled — 声明禁用的包确认后仍保持禁用,
                            // 由用户手动启用,不再一律强制启用
                            loaded.manifest.enabled && !plugin.userDisabled
                        },
                        signatureStatus = decision.signature.status,
                        publisherId = decision.signature.publisherId,
                        publisherKeyFingerprint = decision.signature.fingerprint,
                        // 确认即激活：同步记录当前 manifest 的 skill id，并清理旧格式/已移除的 skill。
                        registeredSkillIds = collectRegisteredSkillIds(plugin, loaded.manifest),
                    )
                    try {
                        syncSkills(plugin, confirmed)
                        writeRegistry { current -> current.map { if (it.id == id) confirmed else it } }
                    } catch (error: Exception) {
                        withContext(kotlinx.coroutines.NonCancellable) {
                            runCatching { syncSkills(confirmed, plugin) }.onFailure { error.addSuppressed(it) }
                        }
                        if (error is CancellationException) throw error
                        return@withContext Result.failure(error)
                    }
                    committed = true
                    markRegistryChanged()
                    Result.success(confirmed)
                } finally {
                    if (!committed) {
                        newlyTrusted?.let { publisher ->
                            runCatching { trustStore.revoke(publisher) }
                                .onFailure { Logger.w(TAG, "确认失败后无法移除新增信任", it) }
                        }
                    }
                }
            }
        }
    }

    /**
     * 用宿主构建 ZIP，写出一份**未签名草稿**。
     *
     * 助手（大模型）只能走到这里：manifest 由宿主按 [PluginAuthoringRules] 生成，
     * 草稿入库固定 `installationConfirmed=false`、`enabled=false`，[loadVerifiedPlugin]
     * 对其始终返回 null，因此这份代码在用户点头之前不可能被执行。
     *
     * 校验先于写盘：id/名称/版本/代码大小/工具形状/函数是否存在/能力白名单任何一条
     * 不通过都直接返回中文原因，不在插件目录或注册表留下半成品。
     */
    suspend fun createAuthoredDraft(request: AuthoredPluginRequest): Result<InstalledPlugin> = withContext(Dispatchers.IO) {
        PluginAuthoringRules.validate(request)?.let { reason ->
            Logger.w(TAG, "助手插件草稿被拒: ${request.id} ($reason)")
            return@withContext Result.failure(IllegalArgumentException(reason))
        }
        val manifest = PluginAuthoringRules.manifestOf(request)
        val zipBytes = runCatching {
            PluginAuthoringRules.buildZip(manifest, request.code)
        }.getOrElse { error ->
            return@withContext Result.failure(
                IllegalStateException("插件包构建失败: ${error.message}", error),
            )
        }
        val temp = File(context.cacheDir, "authored_draft_${System.nanoTime()}.muse-plugin")
        try {
            temp.writeBytes(zipBytes)
            val decision = reviewFromFile(temp)
                .getOrElse { error -> return@withContext Result.failure(error) }
            if (!decision.allowed) {
                return@withContext Result.failure(
                    IllegalStateException(decision.reason ?: "插件安全审查未通过"),
                )
            }
            // 复用既有草稿落库路径：内容摘要与预览绑定，且不写信任根、不启用。
            installDraftFromFile(temp, decision.preview)
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            Logger.e(TAG, "助手插件草稿写入失败: ${request.id}", error)
            Result.failure(error)
        } finally {
            runCatching { if (temp.exists()) temp.delete() }
        }
    }

    /**
     * 用本机作者密钥签名并启用一份已安装的未签名草稿。
     *
     * 调用方必须已经拿到用户的明确同意（UI 确认对话框展示插件名/id/版本/工具清单），
     * 因此这里会按需把本机作者公钥写入信任根 [PluginTrustStore.trust]；写入信任根本身
     * 不代表放行——签名包仍要重新经过 [PluginSecurityGate.review] 且
     * `isInstallable == true` 才会提交。
     *
     * 顺序是安全边界的一部分：先复核草稿身份与内容摘要，任何一步失败都在写盘之前返回，
     * 现有安装（含已确认的签名版本）保持不变。版本策略不绕过：同版本重装由
     * [PluginVersionPolicy] 放行，降级仍会被它拦下。
     */
    suspend fun signAndEnableDraft(id: String): Result<InstalledPlugin> = withContext(Dispatchers.IO) {
        val plugin = findPlugin(id)
            ?: return@withContext Result.failure(IllegalStateException("插件未安装: $id"))
        if (plugin.installationConfirmed || plugin.signatureStatus != PluginSecurityGate.SignatureStatus.UNSIGNED) {
            return@withContext Result.failure(
                IllegalStateException("只有未签名的禁用草稿可以签名启用: $id"),
            )
        }
        if (plugin.contentSha256.isBlank()) {
            return@withContext Result.failure(IllegalStateException("插件缺少内容摘要，无法签名"))
        }
        val loaded = readInstalledPackage(File(pluginsDir, plugin.id)).getOrElse { cause ->
            return@withContext Result.failure(IllegalStateException("插件内容无法完整读取，无法签名", cause))
        }
        if (loaded.manifest.id != plugin.id) {
            return@withContext Result.failure(IllegalStateException("插件目录与注册表 id 不一致，拒绝签名"))
        }
        // 草稿可能在生成后被改动：内容摘要不一致说明这份代码不再是被审阅的那份。
        if (PluginSecurityGate.contentSha256(loaded) != plugin.contentSha256) {
            return@withContext Result.failure(
                IllegalStateException("插件内容在签名前已被修改，请重新生成草稿"),
            )
        }
        val publicKey = localAuthorKeyStore.publicKeyBase64()
            .getOrElse { error -> return@withContext Result.failure(error) }
        val envelope = PluginSignature(
            publisherId = localAuthorKeyStore.publisherId,
            publicKey = publicKey,
            signature = "",
            algorithm = PluginSecurityGate.SIGNATURE_ALGORITHM,
        )
        val packageForSigning = loaded.copy(manifest = loaded.manifest.copy(signature = envelope))
        val signatureBytes = localAuthorKeyStore.sign(PluginSecurityGate.signaturePayload(packageForSigning))
            .getOrElse { error -> return@withContext Result.failure(error) }
        val signedManifest = packageForSigning.manifest.copy(
            signature = envelope.copy(signature = Base64.getEncoder().encodeToString(signatureBytes)),
        )
        if (loaded.toolPkgArchive != null) {
            return@withContext installSignedToolPkgDraft(plugin, loaded.copy(manifest = signedManifest))
        }
        val zipBytes = runCatching {
            PluginAuthoringRules.buildZip(signedManifest, packageForSigning.entryCode, packageForSigning.extraFiles)
        }.getOrElse { error ->
            return@withContext Result.failure(IllegalStateException("签名包构建失败: ${error.message}", error))
        }
        val temp = File(context.cacheDir, "authored_signed_${System.nanoTime()}.muse-plugin")
        try {
            temp.writeBytes(zipBytes)
            val decision = reviewFromFile(temp).getOrElse { error -> return@withContext Result.failure(error) }
            if (!decision.allowed) {
                return@withContext Result.failure(
                    IllegalStateException(decision.reason ?: "签名后的插件安全审查未通过"),
                )
            }
            installConfirmedFromFile(temp, decision.preview, trustPublisher = true)
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            throw cancellation
        } catch (error: Exception) {
            Logger.e(TAG, "助手插件草稿签名启用失败: $id", error)
            Result.failure(error)
        } finally {
            runCatching { if (temp.exists()) temp.delete() }
        }
    }

    private suspend fun installSignedToolPkgDraft(
        draft: InstalledPlugin,
        signed: PluginPackageLoader.LoadedPluginPackage,
    ): Result<InstalledPlugin> = publisherInstallMutex.withLock {
        installLocks.getOrPut(draft.id) { Mutex() }.withLock signing@{
            val publisher = requireNotNull(signed.manifest.signature)
            var newlyTrusted = false
            var committed = false
            try {
                if (findPlugin(draft.id) != draft) return@signing Result.failure(IllegalStateException("ToolPkg draft changed"))
                val review = PluginSecurityGate.review(signed, trustedPublisherKeys())
                if (!review.allowed || !review.signature.isCryptographicallyValid) {
                    return@signing Result.failure(IllegalStateException(review.reason ?: "ToolPkg signature verification failed"))
                }
                if (review.requiresPublisherTrust) {
                    trustStore.trust(publisher.publisherId, publisher.publicKey).getOrElse { return@signing Result.failure(it) }
                    newlyTrusted = true
                }
                val trusted = PluginSecurityGate.review(signed, trustedPublisherKeys())
                if (!trusted.isInstallable) return@signing Result.failure(IllegalStateException(trusted.reason ?: "ToolPkg signing failed"))
                commitInstallLocked(signed, installationConfirmed = true, signature = trusted.signature, enableToolPkg = true)
                    .also { committed = it.isSuccess }
            } finally {
                if (newlyTrusted && !committed) {
                    runCatching { trustStore.revoke(publisher.publisherId) }
                        .onFailure { Logger.w(TAG, "无法移除签名失败的发行者信任", it) }
                }
            }
        }
    }

    private suspend fun <T> withTempPluginFile(
        uri: Uri,
        allowToolPkg: Boolean = false,
        operation: suspend (File) -> Result<T>,
    ): Result<T> = withContext(Dispatchers.IO) {
        var temp: File? = null
        try {
            val incoming = File.createTempFile("plugin_import_", ".muse-plugin", context.cacheDir)
            temp = incoming
            val limit = if (allowToolPkg) ToolPkgBinaryArchive.MAX_ARCHIVE_BYTES else MAX_PLUGIN_PACKAGE_BYTES
            context.contentResolver.openInputStream(uri)?.use { input ->
                incoming.outputStream().use { output -> copyLimited(input, output, limit) }
            } ?: return@withContext Result.failure(IllegalStateException("无法打开所选文件"))
            operation(incoming)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (error: Exception) {
            Result.failure(error)
        } finally {
            if (temp?.delete() == false) Logger.w(TAG, "无法清理插件导入暂存文件")
        }
    }

    private fun loadPackage(file: File, allowToolPkg: Boolean = false): Result<PluginPackageLoader.LoadedPluginPackage> {
        if (allowToolPkg && file.length() > ToolPkgBinaryArchive.MAX_ARCHIVE_BYTES) {
            return Result.failure(IllegalArgumentException("ToolPkg archive exceeds its size limit"))
        }
        val loaded = (if (allowToolPkg) PluginPackageLoader.loadToolPkgFile(file) else null) ?: run {
            val bytes = readPluginPackage(file).getOrElse { error -> return Result.failure(error) }
            PluginPackageLoader.loadFromZip(bytes, allowToolPkg)
        }
        return when (loaded) {
            is PluginPackageLoader.Result.Err -> Result.failure(loaded.toolPkgError ?: IllegalStateException(loaded.reason))
            is PluginPackageLoader.Result.Ok -> Result.success(loaded.package_)
        }
    }

    /**
     * P2-26: 按插件 id 串行化提交 — 并发安装同一插件(市场刷新 + 手动导入同时触发)时,
     * staging/目录切换/注册表互不交错,失败不再遗留半安装状态。
     */
    private suspend fun commitInstall(
        loaded: PluginPackageLoader.LoadedPluginPackage,
        installationConfirmed: Boolean,
        signature: PluginSecurityGate.SignatureVerification =
            PluginSecurityGate.SignatureVerification(
                status = PluginSecurityGate.SignatureStatus.UNSIGNED,
            ),
        /** 仅回滚入口传 true：用户主动回退到历史版本时放行降级。 */
        allowDowngrade: Boolean = false,
    ): Result<InstalledPlugin> {
        val lockId = loaded.manifest.id
        return installLocks.getOrPut(lockId) { Mutex() }.withLock {
            commitInstallLocked(loaded, installationConfirmed, signature, allowDowngrade)
        }
    }

    private suspend fun commitInstallLocked(
        loaded: PluginPackageLoader.LoadedPluginPackage,
        installationConfirmed: Boolean,
        signature: PluginSecurityGate.SignatureVerification =
            PluginSecurityGate.SignatureVerification(
                status = PluginSecurityGate.SignatureStatus.UNSIGNED,
            ),
        /** 仅回滚入口传 true：用户主动回退到历史版本时放行降级。 */
        allowDowngrade: Boolean = false,
        enableToolPkg: Boolean = false,
        installedBaseline: MarketInstallBaseline? = null,
    ): Result<InstalledPlugin> {
        val manifest = loaded.manifest
        if (!recoverPluginUpdateLocked(manifest.id)) {
            return Result.failure(IllegalStateException("插件更新尚未恢复"))
        }
        val bundle = if (manifest.isToolPkgHost()) ToolPkgBundle.decode(loaded.extraFiles) else null
        val subpackages = bundle?.let { ToolPkgSubpackages.from(it, loaded.entryCode, manifest.tools) }
        if (installationConfirmed && bundle != null) {
            runCatching { checkDependencies(bundle) }.exceptionOrNull()?.let { return Result.failure(it) }
        }
        val contentSha256 = PluginSecurityGate.contentSha256(loaded)
        val previous = cached.firstOrNull { it.id == manifest.id }
        if (installedBaseline != null && !installedBaseline.matches(manifest.id, cached)) {
            return Result.failure(MarketInstallBaselineChanged())
        }
        // 版本策略：降级安装、发行者换人、未签名包覆盖已签名安装、minAppVersion 高于当前 App
        // 都在写盘之前拦下。放在这里是因为它是所有安装路径（草稿/导入/市场/回滚）的唯一收口。
        val versionDecision = PluginVersionPolicy.evaluate(
            candidate = PluginInstallCandidate(
                id = manifest.id,
                version = manifest.version,
                publisherId = signature.publisherId,
                publisherKeyFingerprint = signature.fingerprint,
                signed = signature.isCryptographicallyValid,
                minAppVersion = manifest.minAppVersion,
            ),
            installed = previous?.let { installed ->
                InstalledPluginIdentity(
                    version = installed.version,
                    publisherId = installed.publisherId,
                    publisherKeyFingerprint = installed.publisherKeyFingerprint,
                    signed = installed.signatureStatus == PluginSecurityGate.SignatureStatus.VALID_TRUSTED,
                )
            },
            appVersion = appVersionName,
            allowDowngrade = allowDowngrade,
            // 本机作者签名的插件允许被新草稿覆盖，助手才能迭代自己写的插件。
            localAuthorPublisherId = localAuthorKeyStore.publisherId,
        )
        if (versionDecision is PluginVersionDecision.Reject) {
            Logger.w(TAG, "插件安装被版本策略拒绝: ${manifest.id} (${versionDecision.reason})")
            return Result.failure(IllegalStateException(versionDecision.reason))
        }
        // P0: 安装前先检测 skill id 冲突（用户/内置 skill 占用，或 manifest 内工具名重复），
        // 拒绝而不是静默覆盖不属于本插件的既有 skill。
        val conflict = runCatching { findSkillConflict(manifest) }.getOrElse { error ->
            return Result.failure(
                IllegalStateException("插件 skill 冲突检测失败: ${error.message}", error),
            )
        }
        if (conflict != null) {
            Logger.w(TAG, "插件安装被拒绝: ${manifest.id} ($conflict)")
            return Result.failure(IllegalStateException(conflict))
        }
        val affectedIds = skillIdsOwnedBy(previous) + manifest.tools.map { skillId(manifest.id, it.name) }
        val previousSkills = runCatching { affectedIds.mapNotNull { ownedSkill(manifest.id, it) } }
            .getOrElse { return Result.failure(it) }
        // 旧版卸载或上次清理中断可能留下同 ID 的授权。
        if (previous == null) {
            runCatching {
                clearPrivateState(manifest.id)
                if (bundle != null) {
                    ToolPkgStorage.removePackage(context.filesDir, manifest.id)
                    ToolPkgFiles(toolPkgPrivateDir(manifest.id)).clear()
                }
            }.getOrElse { return Result.failure(it) }
        }
        if (previous?.installationConfirmed == true && installationConfirmed) {
            runCatching {
                PluginCapabilityLedgers.shared(context).prepareUpdatePermissions(
                    manifest.id,
                    (previous.capabilities - PluginCapabilityGateway.RUNTIME_PYTHON) + listOfNotNull(
                        PluginCapabilityGateway.RUNTIME_PYTHON.takeIf { previous.entry.endsWith(".py", ignoreCase = true) },
                    ),
                    (manifest.capabilities - PluginCapabilityGateway.RUNTIME_PYTHON) + listOfNotNull(
                        PluginCapabilityGateway.RUNTIME_PYTHON.takeIf { PluginFunctionInvoker.isPython(manifest) },
                    ),
                )
            }.getOrElse { return Result.failure(it) }
        }
        val targetDir = File(pluginsDir, manifest.id)
        val token = updateRecovery.newToken()
        val stagingDir = updateRecovery.staging(manifest.id, token)
        val transactionBackup = updateRecovery.backup(manifest.id, token)
        var backupDir: File? = null
        var journal: PluginInstallRecovery.Update? = null
        fun retainPrevious() {
            val installed = previous ?: return
            if (installed.toolPkgApi != null && !installed.installationConfirmed) return
            if (targetDir.isDirectory) {
                versionStore.retain(
                    pluginId = installed.id,
                    version = installed.version,
                    sourceDirectory = targetDir,
                    record = RetainedVersionRecord(
                        version = installed.version,
                        publisherId = installed.publisherId,
                        publisherKeyFingerprint = installed.publisherKeyFingerprint,
                        contentSha256 = installed.contentSha256,
                        retainedAtEpochMs = 0L,
                    ),
                ).onFailure { error ->
                    if ((loaded.toolPkgArchive != null || File(targetDir, ToolPkgBinaryArchive.FILE_NAME).exists()) &&
                        installed.installationConfirmed
                    ) {
                        throw error
                    }
                    Logger.w(TAG, "保留历史版本失败(不影响安装): ${installed.id}@${installed.version}", error)
                }
            }
        }
        val installed = InstalledPlugin(
            id = manifest.id,
            name = manifest.name,
            version = manifest.version,
            author = manifest.author,
            description = manifest.description,
            entry = manifest.entry,
            kind = manifest.kind,
            trust = manifest.trust,
            capabilities = manifest.capabilities,
            toolPkgApi = bundle?.api,
            toolPkgMain = bundle?.main != null,
            toolPkgFeatures = bundle?.features.orEmpty(),
            toolPkgSubpackageOverrides = previous?.toolPkgSubpackageOverrides.orEmpty(),
            permissions = manifest.permissions,
            tools = manifest.tools,
            // 未确认的外部包永远禁用；manifest.enabled 只有在明确确认后才可生效。
            enabled = installationConfirmed && (manifest.enabled || enableToolPkg || (bundle != null && previous?.enabled == true)) &&
                previous?.userDisabled != true,
            userDisabled = previous?.userDisabled == true,
            installationConfirmed = installationConfirmed,
            signatureStatus = signature.status,
            publisherId = signature.publisherId,
            publisherKeyFingerprint = signature.fingerprint,
            contentSha256 = contentSha256,
            installedAt = System.currentTimeMillis(),
            // 累积记录历次注册过的 skill id（含旧格式 id），卸载时据此删除全部属于本插件的
            // skill，而不只依赖当前 manifest。
            registeredSkillIds = collectRegisteredSkillIds(previous, manifest),
        )
        val recoverable = previous != null && previous.installationConfirmed && installationConfirmed &&
            previous.contentSha256 != contentSha256
        val installResult = runCatching {
            writePluginDirectory(stagingDir, manifest, loaded)
            if (recoverable) {
                val update = PluginInstallRecovery.Update(
                    token,
                    previous.recoveryIdentity(),
                    installed.recoveryIdentity(),
                    previousSkills.associate { it.id to it.enabled },
                    affectedIds.toSet(),
                )
                requireTrustedUpdatePackage(targetDir, previous.id, update.previous)
                requireTrustedUpdatePackage(stagingDir, installed.id, update.next)
                retainPrevious()
                updateRecovery.begin(installed.id, update)
                journal = update
            } else {
                retainPrevious()
            }
            backupDir = replacePluginDirectory(stagingDir, targetDir, transactionBackup)
        }
        if (installResult.isFailure) {
            if (journal == null && stagingDir.exists()) stagingDir.deleteRecursively()
            val failure = installResult.exceptionOrNull() ?: IllegalStateException("插件安装提交失败")
            if (journal != null) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    recoverPluginUpdateLocked(installed.id)
                }
            }
            if (failure is CancellationException) throw failure
            Logger.e(TAG, "插件安装提交失败: ${manifest.id}", failure)
            return Result.failure(failure)
        }

        try {
            syncSkills(previous, installed, subpackages)
            writeRegistry { current -> current.filterNot { it.id == installed.id } + installed }
        } catch (error: Exception) {
            withContext(kotlinx.coroutines.NonCancellable) {
                if (journal != null) {
                    recoverPluginUpdateLocked(installed.id)
                } else {
                    runCatching {
                        affectedIds.forEach { deleteSkillIfOwned(installed.id, it) }
                        previousSkills.forEach { skillRepository.upsert(it) }
                    }.onFailure { rollbackError -> error.addSuppressed(rollbackError) }
                    runCatching {
                        rollbackActivatedPlugin(targetDir, backupDir)
                    }.onFailure { rollbackError -> error.addSuppressed(rollbackError) }
                }
            }
            if (error is CancellationException) throw error
            Logger.e(TAG, "插件安装失败，已尝试恢复旧工具与版本: ${manifest.id}", error)
            return Result.failure(error)
        }
        if (installed.installationConfirmed && installed.toolPkgApi != null) {
            PluginCapabilityLedgers.shared(context).seedFromDeclaration(installed.id, installed.capabilities)
        }
        val committedUpdate = journal
        if (committedUpdate == null) {
            backupDir?.deleteRecursively()
        } else {
            runCatching { updateRecovery.finish(installed.id, committedUpdate) }.getOrElse { error ->
                Logger.w(TAG, "插件注册已提交，更新收尾待恢复", error)
                return Result.failure(error)
            }
        }
        // 保留刚装好的版本：回滚方向是可逆的（回退后还能再切回来）。
        if (bundle == null || installed.installationConfirmed) {
            versionStore.retain(
                pluginId = installed.id,
                version = installed.version,
                sourceDirectory = targetDir,
                record = RetainedVersionRecord(
                    version = installed.version,
                    publisherId = installed.publisherId,
                    publisherKeyFingerprint = installed.publisherKeyFingerprint,
                    contentSha256 = installed.contentSha256,
                    retainedAtEpochMs = 0L,
                ),
            ).onFailure { error ->
                Logger.w(TAG, "保留已安装版本失败(不影响安装): ${installed.id}@${installed.version}", error)
            }
        }
        // P0: 更新时删除新 manifest 已移除的旧 skill，再注册当前声明的 skill。
        markRegistryChanged()
        Logger.i(
            TAG,
            "插件已安装: ${installed.id} v${installed.version}, " +
                "confirmed=${installed.installationConfirmed} enabled=${installed.enabled}",
        )
        return Result.success(installed)
    }

    private fun InstalledPlugin.recoveryIdentity(): PluginInstallRecovery.Identity =
        PluginInstallRecovery.Identity(version, contentSha256, publisherId, publisherKeyFingerprint)

    private fun requireTrustedUpdatePackage(
        directory: File,
        id: String,
        expected: PluginInstallRecovery.Identity,
    ): PluginPackageLoader.LoadedPluginPackage {
        check(java.nio.file.Files.isDirectory(directory.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS))
        val loaded = readInstalledPackage(directory).getOrThrow()
        val decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
        check(
            decision.isInstallable && loaded.manifest.id == id && loaded.manifest.version == expected.version &&
                decision.signature.publisherId == expected.publisher && decision.signature.fingerprint == expected.fingerprint &&
                PluginSecurityGate.contentSha256(loaded) == expected.digest,
        ) { "插件更新恢复无法验证包的身份" }
        return loaded
    }

    internal suspend fun recoverPendingPluginUpdates() = withContext(Dispatchers.IO) {
        publisherInstallMutex.withLock {
            for (id in updateRecovery.pendingIds()) {
                installLocks.getOrPut(id) { Mutex() }.withLock { recoverPluginUpdateLocked(id) }
            }
        }
    }

    private suspend fun recoverPluginUpdateLocked(id: String): Boolean {
        if (!updateRecovery.pending(id)) return true
        if (ProcessWriteGate.restoring) return false
        val generation = ProcessWriteGate.generation
        try {
            val update = updateRecovery.read(id)
            val installed = registryMutex.withLock {
                AppJson.decodeFromString<PluginRegistry>(registryFile.readText()).plugins.single { it.id == id }
            }
            check(installed.installationConfirmed)
            val side = updateRecovery.side(update, installed.recoveryIdentity())
            val active = updateRecovery.recoverActive(id, update, side) { dir, identity ->
                runCatching { requireTrustedUpdatePackage(dir, id, identity) }.isSuccess
            }
            val verified = requireTrustedUpdatePackage(active, id, installed.recoveryIdentity())
            val parts = if (verified.manifest.isToolPkgHost()) {
                ToolPkgSubpackages.from(ToolPkgBundle.decode(verified.extraFiles), verified.entryCode, verified.manifest.tools)
            } else {
                null
            }
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            val currentIds = skillIdsOwnedBy(installed)
            val retainedSkills = if (side == PluginInstallRecovery.Side.PREVIOUS) update.previousEnabledSkills else null
            val targetIds = retainedSkills?.keys ?: installed.tools.map { skillId(id, it.name) }.toSet()
            check(currentIds.containsAll(targetIds))
            for (skillId in targetIds) {
                val existing = skillRepository.getById(skillId)
                check(existing == null || existing.implementationKotlin.startsWith("plugin:$id:"))
            }
            for (staleId in (currentIds + update.affectedSkillIds) - targetIds) {
                if (ownedSkill(id, staleId) != null) skillRepository.delete(staleId)
            }
            registerSkills(installed, parts, retainedSkills)
            requireTrustedUpdatePackage(active, id, installed.recoveryIdentity())
            check(!ProcessWriteGate.restoring && ProcessWriteGate.generation == generation)
            registryMutex.withLock { cached = cached.map { if (it.id == id) installed else it } }
            updateRecovery.finish(id, update)
            markRegistryChanged()
            return true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "插件更新待恢复，暂不加载: ${error.javaClass.simpleName}")
            return false
        }
    }

    suspend fun uninstall(id: String): Result<Unit> = mutateInstalledPlugin(id) { plugin ->
        writeRegistry { plugins -> plugins.filterNot { it.id == id } }
        try {
            clearPrivateState(id)
        } catch (error: Exception) {
            writeRegistry { it + plugin }
            throw error
        }
        try {
            var cleanupFailure: Exception? = null
            for (skillId in skillIdsOwnedBy(plugin)) {
                try {
                    if (ownedSkill(id, skillId) != null) skillRepository.delete(skillId)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Logger.w(TAG, "插件工具清理失败: $skillId", error)
                    cleanupFailure = error
                }
            }
            val removedFiles = File(pluginsDir, id).deleteRecursively()
            val removedVersions = versionStore.deleteAll(id)
            if (plugin.toolPkgApi != null) {
                ToolPkgStorage.removePackage(context.filesDir, id)
                ToolPkgFiles(toolPkgPrivateDir(id)).clear()
                toolPkgMemoryStore.clear(id)
            }
            if (!removedFiles || !removedVersions || cleanupFailure != null) {
                throw IllegalStateException("插件已移除，部分本地数据未能清理", cleanupFailure)
            }
        } finally {
            markRegistryChanged()
        }
    }

    internal val toolPkgMemoryStore by lazy { ToolPkgMemorySqliteStore(context) }

    internal suspend fun <T> withToolPkgMemoryWrite(id: String, write: suspend () -> T): T =
        installLocks.getOrPut(id) { Mutex() }.withLock { write() }

    internal suspend fun clearToolPkgMemory(id: String) = withContext(Dispatchers.IO) {
        withToolPkgMemoryWrite(id) {
            require(findPlugin(id)?.toolPkgApi != null) { "ToolPkg unavailable" }
            toolPkgMemoryStore.clear(id)
        }
    }

    suspend fun setEnabled(id: String, enabled: Boolean): Result<Unit> = mutateInstalledPlugin(id, disablePending = !enabled) { plugin ->
        check(!enabled || plugin.installationConfirmed) { "请先确认安装，再启用插件" }
        check(!enabled || plugin.publisherId.isBlank() || trustStore.find(plugin.publisherId) != null) {
            "请重新确认发行者后再启用插件"
        }
        val subpackages = if (enabled && plugin.toolPkgApi != null) {
            val loaded = requireNotNull(loadInstalledPackage(File(pluginsDir, id)))
            check(verifyInstalledPackage(plugin, loaded))
            val bundle = ToolPkgBundle.decode(loaded.extraFiles)
            checkDependencies(bundle)
            ToolPkgSubpackages.from(bundle, loaded.entryCode, loaded.manifest.tools)
        } else {
            null
        }
        writeRegistry { plugins -> plugins.map { if (it.id == id) it.copy(enabled = enabled, userDisabled = !enabled) else it } }
        try {
            val active = (subpackages?.available(plugin.tools, plugin.toolPkgSubpackageOverrides) ?: plugin.tools)
                .flatMap { listOf(skillId(id, it.name), legacySkillId(id, it.name)) }.toSet()
            skillIdsOwnedBy(plugin).forEach { skillId ->
                if (ownedSkill(id, skillId) != null) skillRepository.setEnabled(skillId, enabled && skillId in active)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            throw IllegalStateException("插件开关已保存，工具状态未能全部同步", error)
        } finally {
            markRegistryChanged()
        }
    }

    internal fun toolPkgSubpackages(id: String): List<Pair<ToolPkgSubpackage, Boolean>> {
        val installed = findPlugin(id) ?: return emptyList()
        val parts = signedToolPkgMetadata(installed)?.second ?: return emptyList()
        return parts.definitions.map { it to parts.enabled(it.id, installed.toolPkgSubpackageOverrides) }
    }

    internal suspend fun setToolPkgSubpackageEnabled(id: String, child: String, enabled: Boolean, expectedIdentity: String): Result<Unit> =
        mutateInstalledPlugin(id) { plugin ->
            check(plugin.contentSha256 == expectedIdentity) { "ToolPkg changed while editing" }
            val parts = requireNotNull(signedToolPkgMetadata(plugin)?.second)
            val selected = parts.definitions.single { it.id.equals(child, true) }
            if (enabled) check(loadVerifiedPlugin(id) != null) { "Enable the signed container and its dependencies first" }
            val updated = plugin.copy(toolPkgSubpackageOverrides = plugin.toolPkgSubpackageOverrides + (selected.id.lowercase() to enabled))
            val previous = selected.tools.flatMap { tool ->
                listOf(skillId(id, tool.alias), legacySkillId(id, tool.alias))
            }.mapNotNull { ownedSkill(id, it) }
            try {
                if (!enabled) writeRegistry { entries -> entries.map { if (it.id == id) updated else it } }
                previous.forEach { skillRepository.setEnabled(it.id, plugin.enabled && enabled) }
                if (enabled) writeRegistry { entries -> entries.map { if (it.id == id) updated else it } }
            } catch (error: Exception) {
                if (enabled) previous.forEach { skillRepository.upsert(it) }
                throw error
            } finally {
                markRegistryChanged()
            }
        }

    private suspend fun mutateInstalledPlugin(
        id: String,
        disablePending: Boolean = false,
        mutate: suspend (InstalledPlugin) -> Unit,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        installLocks.getOrPut(id) { Mutex() }.withLock {
            try {
                checkToolPkgSettingsCommit()
                if (disablePending && updateRecovery.pending(id)) {
                    writeRegistry { plugins ->
                        plugins.map { if (it.id == id) it.copy(enabled = false, userDisabled = true) else it }
                    }
                    markRegistryChanged()
                    return@withLock Result.success(Unit)
                }
                if (!recoverPluginUpdateLocked(id)) return@withLock Result.failure(IllegalStateException("插件更新尚未恢复"))
                val plugin = findPlugin(id) ?: return@withLock Result.failure(IllegalStateException("插件未安装"))
                withContext(kotlinx.coroutines.NonCancellable) { mutate(plugin) }
                Result.success(Unit)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Logger.w(TAG, "插件管理操作失败: $id", error)
                Result.failure(error)
            }
        }
    }

    private suspend fun writeRegistry(transform: (List<InstalledPlugin>) -> List<InstalledPlugin>) {
        registryMutex.withLock {
            val updated = transform(cached)
            checkToolPkgSettingsCommit()
            try {
                persistRegistryOrThrow(updated)
            } catch (error: Exception) {
                throw IllegalStateException("无法保存插件状态，请检查可用存储空间后重试", error)
            }
            cached = updated
        }
    }

    fun list(): List<InstalledPlugin> = cached.map(::maskPendingUpdate)

    fun findPlugin(id: String): InstalledPlugin? = cached.firstOrNull { it.id == id }?.let(::maskPendingUpdate)

    private fun maskPendingUpdate(plugin: InstalledPlugin): InstalledPlugin =
        if (updateRecovery.pending(plugin.id)) plugin.copy(enabled = false) else plugin

    /** P0-9: 当前信任的发行者列表(与安装校验共用同一 trust store 实例)。 */
    fun trustedPublishers(): List<PluginTrustStore.TrustedPublisher> = trustStore.list()

    class PartialRevocation : IllegalStateException("部分插件未能停用")

    /**
     * P0-9: 撤销一个发行者的信任根。
     *
     * 撤销后该发行者签名的插件不再可通过校验(下次执行/更新前重新验证),并同步禁用
     * 该发行者所有已安装且处于启用状态的插件,避免"插件执行正常但信任已回收"的错觉。
     *
     * @return 被撤销的发行者 id;发行者不存在返回 null
     */
    suspend fun revokePublisher(publisherId: String): String? = withContext(Dispatchers.IO) {
        publisherInstallMutex.withLock {
            withContext(kotlinx.coroutines.NonCancellable) revoke@{
                if (!trustStore.revoke(publisherId)) return@revoke null
                val failures = cached.filter { it.publisherId == publisherId && it.enabled }.mapNotNull {
                    setEnabled(it.id, false).exceptionOrNull()
                }
                if (failures.isNotEmpty()) throw PartialRevocation().apply { failures.forEach(::addSuppressed) }
                publisherId
            }
        }
    }

    /** 注册表变更信号:安装/卸载/确认/启停成功后自增,驱动皮肤列表重新读取。 */
    private val revision = MutableStateFlow(0)
    override val revisionFlow: StateFlow<Int> = revision.asStateFlow()

    /** 已保留的历史版本（含当前生效版本），新版本优先。 */
    fun listRetainedVersions(id: String): List<RetainedPluginVersion> = versionStore.list(id)

    /**
     * 回滚到已保留的历史版本。
     *
     * 回滚不是「信任旧文件」：历史副本会重新走一遍包读取、清单策略、发行者信任与签名校验，
     * 并比对保留时记录的内容摘要，任何一步不通过都不会写盘。校验通过后复用安装提交路径
     * （显式允许降级），因此技能注册、活跃目录切换与失败恢复都与正常安装完全一致。
     */
    suspend fun rollbackTo(id: String, version: String): Result<InstalledPlugin> = withContext(Dispatchers.IO) {
        publisherInstallMutex.withLock {
            installLocks.getOrPut(id) { Mutex() }.withLock {
                if (findPlugin(id) == null) return@withContext Result.failure(IllegalStateException("插件未安装"))
                val retained = versionStore.find(id, version)
                    ?: return@withContext Result.failure(
                        IllegalStateException("没有可回滚的版本: $id@$version"),
                    )
                val loaded = loadInstalledPackage(retained.directory)
                    ?: return@withContext Result.failure(IllegalStateException("历史版本内容不可读"))
                if (loaded.manifest.id != id) {
                    return@withContext Result.failure(IllegalStateException("历史版本插件 id 与目标不一致"))
                }
                if (PluginSecurityGate.contentSha256(loaded) != retained.record.contentSha256) {
                    return@withContext Result.failure(IllegalStateException("历史版本内容已被改动，拒绝回滚"))
                }
                val decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
                if (!decision.isInstallable) {
                    return@withContext Result.failure(
                        IllegalStateException(decision.reason ?: "历史版本签名校验失败，拒绝回滚"),
                    )
                }
                val signature = decision.signature
                if (signature.publisherId != retained.record.publisherId ||
                    !signature.fingerprint.equals(retained.record.publisherKeyFingerprint, ignoreCase = true)
                ) {
                    return@withContext Result.failure(IllegalStateException("历史版本发行者与保留记录不一致"))
                }
                commitInstallLocked(
                    loaded,
                    installationConfirmed = true,
                    signature = signature,
                    allowDowngrade = true,
                )
            }
        }
    }

    /**
     * 已安装插件提供的声明式气泡皮肤。
     *
     * 与 [loadVerifiedPlugin] 同级的安全路径:每次都重新从插件目录重建包、复核清单策略与
     * 发行者信任、比对内容摘要,并且只接受 `kind == "ui-skin"` 的包;皮肤本身还要通过
     * [BubbleSkinValidator] 才算合法。任一环节失败都不会返回可用条目,消费侧因此回退内置
     * default;皮肤始终只是声明式数据,插件代码不可能进入 Compose。
     *
     * @param includeDisabled true 时同时返回已安装但当前不可用(未确认/已禁用/信任失效)的皮肤,
     * 其 [InstalledSkin.enabled] 为 false;渲染路径必须使用默认值,只消费可用皮肤。
     */
    override fun listInstalledSkins(includeDisabled: Boolean): List<InstalledSkin> = cached.asSequence()
        .filter { it.kind == PluginSecurityGate.UI_SKIN_KIND }
        .mapNotNull { plugin -> skinEntry(plugin, includeDisabled) }
        // 同一皮肤 ID 先保留可用来源，保证目录与渲染走到同一条目。
        .sortedByDescending { it.enabled }
        .distinctBy { it.skin.id }
        .toList()

    /**
     * 读取单个插件的皮肤条目。
     *
     * 读取只走 [loadInstalledPackage] 的路径约束(清单/资源都在插件目录内,拒绝越界与
     * 不支持的文件类型);[includeDisabled] 只影响可用性标记,不影响格式与校验严格度。
     */
    private fun skinEntry(plugin: InstalledPlugin, includeDisabled: Boolean): InstalledSkin? {
        if (updateRecovery.pending(plugin.id)) return null
        val loaded = loadInstalledPackage(File(pluginsDir, plugin.id)) ?: run {
            Logger.w(TAG, "插件皮肤读取失败,无法重建插件包: ${plugin.id}")
            return null
        }
        if (loaded.manifest.id != plugin.id) {
            Logger.w(TAG, "插件目录与注册表 id 不一致,拒绝皮肤: ${plugin.id}")
            return null
        }
        val skin = PluginPackageLoader.extractUiSkin(loaded) ?: return null
        if (!BubbleSkinValidator.isValid(skin)) {
            Logger.w(TAG, "插件皮肤未通过校验,已忽略: ${plugin.id}/${skin.id}")
            return null
        }
        val usable = plugin.installationConfirmed && plugin.enabled && verifyInstalledPackage(plugin, loaded)
        if (!usable && !includeDisabled) return null
        return InstalledSkin(
            pluginId = plugin.id,
            pluginName = plugin.name,
            version = plugin.version,
            enabled = usable,
            skin = skin,
        )
    }

    /**
     * 复核已安装插件的信任链与内容摘要,与 [loadVerifiedPlugin] 使用同一套判定。
     *
     * 不在这里检查 [InstalledPlugin.enabled]/[InstalledPlugin.installationConfirmed],
     * 由调用方区分「不可用但仍可展示」与「拒绝加载」。
     */
    private fun verifyInstalledPackage(plugin: InstalledPlugin, loaded: PluginPackageLoader.LoadedPluginPackage): Boolean = runCatching {
        val decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
        check(decision.isInstallable) {
            decision.reason ?: "插件必须具有受本机信任根信任的有效签名"
        }
        check(PluginSecurityGate.contentSha256(loaded) == plugin.contentSha256) {
            "插件内容摘要不匹配"
        }
    }.onFailure { error ->
        Logger.w(TAG, "插件皮肤包复核失败,已标记为不可用: ${plugin.id}", error)
    }.isSuccess

    private fun markRegistryChanged() {
        toolCardHtmlCache.clear()
        revision.update { it + 1 }
    }

    /**
     * 兼容旧调用方的薄包装：等价于 [loadVerifiedPlugin] 的入口代码。
     *
     * 新的执行路径应直接使用 [loadVerifiedPlugin]/[loadVerifiedFunction]，以便同时拿到
     * 重新验证后的 capabilities 与工具声明。
     */
    fun loadEntryCode(id: String): String? = loadVerifiedPlugin(id)?.entryCode

    /**
     * P0: 重新验证插件并返回可执行视图。
     *
     * 每次调用都重新读取磁盘上的完整包、复核安全门（签名/信任根/清单策略）和内容摘要；
     * 返回的 [VerifiedPlugin.capabilities] 与 [VerifiedPlugin.tools] 来自该次复核的
     * manifest，而不是 [InstalledPlugin.capabilities] 等注册表缓存字段。
     */
    fun loadVerifiedPlugin(id: String): VerifiedPlugin? = runCatching { verify(id, emptySet(), linkedMapOf(), dependencyResolver()) }
        .onFailure { Logger.w(TAG, "Plugin verification rejected: $id", it) }.getOrNull()

    internal suspend fun <T> withToolPkgFiles(id: String, operation: suspend () -> T): T =
        installLocks.getOrPut(id) { Mutex() }.withLock { operation() }

    private fun checkDependencies(
        bundle: ToolPkgBundle,
        active: Set<String> = setOf(ToolPkgBundle.pluginId(bundle.packageId)),
        validated: MutableMap<String, VerifiedPlugin> = mutableMapOf(),
        resolver: ToolPkgSubpackageDependencies = dependencyResolver(),
    ) {
        for (dep in bundle.dependencies) {
            val target = checkNotNull(resolver.resolve(dep.id)) { "Missing ToolPkg dependency: ${dep.id}" }
            val id = target.installation.id
            check(id !in active) { "ToolPkg dependency cycle: ${(active + dep.id).joinToString(" → ")}" }
            check(active.size <= 16 && (id in validated || validated.size < 64)) { "ToolPkg dependency graph exceeds its budget" }
            val loaded = validated[id] ?: verify(id, active, validated, resolver)
            check(
                loaded != null && dep.accepts(loaded.manifest.version) &&
                    (target.subpackage == null || target.subpackage in loaded.enabledToolPkgSubpackages),
            ) { "ToolPkg requires an enabled, signed package: ${dep.id} (${dep.minimum ?: "*"} – ${dep.maximum ?: "*"})" }
        }
    }

    private fun dependencyResolver() = ToolPkgSubpackageDependencies(list()) { signedToolPkgMetadata(it, includeUntrusted = true) }

    private fun signedToolPkgMetadata(
        plugin: InstalledPlugin,
        includeUntrusted: Boolean = false,
    ): Pair<ToolPkgBundle, ToolPkgSubpackages>? {
        if (!plugin.installationConfirmed || plugin.toolPkgApi == null) return null
        val loaded = loadInstalledPackage(File(pluginsDir, plugin.id)) ?: return null
        if (loaded.manifest.id != plugin.id) return null
        return runCatching {
            val decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
            check(decision.isInstallable || (includeUntrusted && decision.allowed && decision.signature.isCryptographicallyValid))
            check(PluginSecurityGate.contentSha256(loaded) == plugin.contentSha256)
            val bundle = ToolPkgBundle.decode(loaded.extraFiles)
            bundle to ToolPkgSubpackages.from(bundle, loaded.entryCode, loaded.manifest.tools)
        }.onFailure { Logger.w(TAG, "Invalid ToolPkg metadata: ${plugin.id}", it) }.getOrNull()
    }

    internal fun toolPkgDependencyOrder(plugins: List<InstalledPlugin>): List<InstalledPlugin> {
        if (plugins.none { it.toolPkgApi != null }) return plugins
        val resolver = dependencyResolver()
        val verified = linkedMapOf<String, VerifiedPlugin>()
        val selected = plugins.associateBy { it.id }
        for (plugin in plugins) {
            if (plugin.id in verified) continue
            val graph = linkedMapOf<String, VerifiedPlugin>()
            runCatching { verify(plugin.id, emptySet(), graph, resolver) }
                .onSuccess { if (it != null) verified.putAll(graph) }
                .onFailure { Logger.w(TAG, "ToolPkg registration skipped: ${plugin.id}", it) }
        }
        return verified.keys.mapNotNull(selected::get)
    }

    internal suspend fun availableToolPkgSkills(skills: List<SkillEntity>): List<SkillEntity> = withContext(Dispatchers.IO) {
        val active = mutableMapOf<String, Set<String>>()
        skills.filter { skill ->
            val route = skill.implementationKotlin
            if (!route.startsWith("plugin:toolpkg-")) return@filter true
            val id = route.substringAfter(':').substringBefore(':')
            val function = route.substringAfterLast(':')
            val allowed = active.getOrPut(id) {
                if (PluginKillSwitch.isDisabled(context)) {
                    emptySet()
                } else {
                    loadVerifiedPlugin(id)?.tools.orEmpty()
                        .flatMap { tool ->
                            listOf(
                                "${skillId(id, tool.name)}:${tool.functionName}",
                                "${legacySkillId(id, tool.name)}:${tool.functionName}",
                            )
                        }.toSet()
                }
            }
            "${skill.id}:$function" in allowed
        }
    }

    internal fun resolveToolPkgTool(caller: VerifiedPlugin, reference: String): String {
        val segments = reference.split(':')
        require(segments.size in 2..3 && segments.all(ToolPkgBundle.idPattern::matches)) { "Invalid ToolPkg tool reference" }
        val owner = segments.dropLast(1).joinToString(":")
        val resolver = dependencyResolver()
        val target = checkNotNull(resolver.resolve(owner)) { "Unknown ToolPkg tool owner: $owner" }
        val verified = checkNotNull(loadVerifiedPlugin(target.installation.id)) { "ToolPkg tool owner is unavailable" }
        val tool = if (target.subpackage != null) {
            val parts = ToolPkgSubpackages.from(ToolPkgBundle.decode(verified.extraFiles), verified.entryCode, verified.manifest.tools)
            val binding = parts.resolve(target.subpackage, segments.last())
            verified.tools.singleOrNull { it.functionName == binding?.function }
        } else {
            verified.tools.singleOrNull { it.name == segments.last() }
        }
        val available = checkNotNull(tool) { "ToolPkg tool is unavailable: $reference" }
        checkToolPkgToolAccess(caller, verified, available.name, resolver)
        return skillId(verified.id, available.name)
    }

    internal fun requireToolPkgToolId(caller: VerifiedPlugin, reference: String): String {
        val (id, name) = checkNotNull(parsePluginToolId(reference)) { "Invalid plugin tool ID" }
        check(reference == skillId(id, name)) { "Invalid plugin tool ID" }
        val target = checkNotNull(loadVerifiedPlugin(id)) { "Tool owner is unavailable" }
        checkToolPkgToolAccess(caller, target, name, dependencyResolver())
        return reference
    }

    private fun checkToolPkgToolAccess(
        caller: VerifiedPlugin,
        target: VerifiedPlugin,
        name: String,
        resolver: ToolPkgSubpackageDependencies,
    ) {
        check(target.tools.any { it.name == name }) { "Tool is unavailable: $name" }
        if (caller.id == target.id) return
        val bundle = ToolPkgBundle.decode(caller.extraFiles)
        val owner = if (target.manifest.isToolPkgHost()) {
            ToolPkgSubpackages.from(ToolPkgBundle.decode(target.extraFiles), target.entryCode, target.manifest.tools)
                .definitions.singleOrNull { part -> part.tools.any { it.alias == name } }?.id
        } else {
            null
        }
        check(
            bundle.dependencies.any { dependency ->
                resolver.resolve(dependency.id)?.let {
                    it.installation.id == target.id && (it.subpackage == null || it.subpackage == owner)
                } == true
            },
        ) { "ToolPkg tool owner must be a declared dependency" }
    }

    private fun verify(
        id: String,
        active: Set<String>,
        validated: MutableMap<String, VerifiedPlugin>,
        resolver: ToolPkgSubpackageDependencies,
    ): VerifiedPlugin? {
        val plugin = findPlugin(id) ?: return null
        if (!plugin.installationConfirmed || !plugin.enabled) {
            Logger.w(TAG, "拒绝加载未确认或已禁用的外部插件: $id")
            return null
        }
        val directory = File(pluginsDir, plugin.id)
        val loaded = loadInstalledPackage(directory)
            ?: error("插件内容无法完整读取")
        val decision = PluginSecurityGate.review(loaded, trustedPublisherKeys())
        check(decision.isInstallable) {
            decision.reason ?: "插件必须具有受本机信任根信任的有效签名"
        }
        val actual = PluginSecurityGate.contentSha256(loaded)
        check(actual == plugin.contentSha256) { "插件内容摘要或完整性规则已变化，请重新导入" }
        check(loaded.manifest.id == id)
        val parts = if (loaded.manifest.isToolPkgHost()) {
            val bundle = ToolPkgBundle.decode(loaded.extraFiles)
            checkDependencies(bundle, active + id, validated, resolver)
            ToolPkgSubpackages.from(bundle, loaded.entryCode, loaded.manifest.tools)
        } else {
            null
        }
        return VerifiedPlugin(
            id = plugin.id,
            manifest = loaded.manifest,
            capabilities = loaded.manifest.capabilities,
            tools = parts?.available(loaded.manifest.tools, plugin.toolPkgSubpackageOverrides) ?: loaded.manifest.tools,
            entryCode = loaded.entryCode,
            extraFiles = loaded.extraFiles,
            contentIdentity = actual,
            toolPkgArchive = loaded.toolPkgArchive,
            publisherKeyFingerprint = decision.signature.fingerprint,
            enabledToolPkgSubpackages = parts?.definitions.orEmpty()
                .filter { parts?.enabled(it.id, plugin.toolPkgSubpackageOverrides) == true }.map { it.id }.toSet(),
        ).also { validated[id] = it }
    }

    /**
     * P0: 执行前验证被调用的 [functionName] 仍存在于当前磁盘 manifest。
     *
     * 旧 skill 记录可能在插件更新后指向已被移除/改名的函数，必须在进入 JS 沙盒前拒绝。
     */
    fun loadVerifiedFunction(id: String, functionName: String): VerifiedPlugin? {
        val verified = loadVerifiedPlugin(id) ?: return null
        if (verified.tools.none { it.functionName == functionName }) {
            Logger.w(TAG, "拒绝执行 manifest 未声明的函数: $id/$functionName")
            return null
        }
        return verified
    }

    /** 从已安装目录重建完整包，仅读取 loader 支持的安全相对路径。 */
    private fun loadInstalledPackage(directory: File): PluginPackageLoader.LoadedPluginPackage? =
        readInstalledPackage(directory).getOrNull()

    private fun readInstalledPackage(directory: File): Result<PluginPackageLoader.LoadedPluginPackage> = runCatching {
        require(directory.isDirectory && !java.nio.file.Files.isSymbolicLink(directory.toPath())) { "插件目录不可用" }
        val canonicalRoot = directory.canonicalFile
        val manifestFile = File(canonicalRoot, "manifest.json").canonicalFile
        require(manifestFile.parentFile == canonicalRoot) { "插件清单路径非法" }
        val manifest = AppJson.decodeFromString<PluginManifest>(manifestFile.readText())
        val entryFile = File(canonicalRoot, manifest.entry).canonicalFile
        require(isWithin(canonicalRoot, entryFile)) { "插件入口路径越界" }
        // ui-skin 皮肤包没有 JS 入口(包内不得包含任何 .js,只分发 skin.json),
        // 入口内容与 zip 载入时一致固定为空串;其它类型缺少入口文件仍是错误,不能放行。
        val entryCode = if (entryFile.isFile) {
            entryFile.readText()
        } else {
            require(manifest.kind == PluginSecurityGate.UI_SKIN_KIND) {
                "插件缺少入口文件: ${manifest.entry}"
            }
            ""
        }
        val extraFiles = linkedMapOf<String, String>()
        var toolPkgArchive: File? = null
        // Compare paths from one canonical root so Android's app-storage aliases do not reject a real archive.
        canonicalRoot.walkTopDown()
            .filter { it.isFile }
            .forEach { file ->
                val canonicalFile = file.canonicalFile
                require(isWithin(canonicalRoot, canonicalFile)) { "插件文件路径越界" }
                if (canonicalFile == manifestFile || canonicalFile == entryFile) return@forEach
                val relative = canonicalFile.relativeTo(canonicalRoot).invariantSeparatorsPath
                require(relative.isNotBlank() && !relative.contains("..") && !relative.contains('\\')) {
                    "插件额外文件路径非法"
                }
                if (manifest.isToolPkgHost() && relative == ToolPkgBinaryArchive.FILE_NAME) {
                    require(file == canonicalFile && file.length() in 1..ToolPkgBinaryArchive.MAX_ARCHIVE_BYTES) {
                        "插件归档必须是大小有效的普通文件"
                    }
                    toolPkgArchive = canonicalFile
                    return@forEach
                }
                require(
                    relative.endsWith(".js") || relative.endsWith(".json") ||
                        relative.endsWith(".md") || relative.endsWith(".py"),
                ) {
                    "插件包含不支持的文件类型"
                }
                extraFiles[relative] = canonicalFile.readText()
            }
        PluginPackageLoader.LoadedPluginPackage(
            manifest = manifest,
            entryCode = entryCode,
            extraFiles = extraFiles,
            toolPkgArchive = toolPkgArchive,
        )
    }

    private fun isWithin(root: File, file: File): Boolean = file == root || file.path.startsWith(root.path + File.separator)

    private suspend fun registerSkills(
        plugin: InstalledPlugin,
        subpackages: ToolPkgSubpackages?,
        retainedSkills: Map<String, Boolean>? = null,
    ) {
        val active = subpackages?.available(plugin.tools, plugin.toolPkgSubpackageOverrides)?.toSet()
        plugin.tools.forEach { tool ->
            val canonicalId = skillId(plugin.id, tool.name)
            val ids = if (retainedSkills == null) {
                listOf(canonicalId)
            } else {
                listOf(canonicalId, legacySkillId(plugin.id, tool.name)).distinct().filter(retainedSkills::containsKey)
            }
            for (id in ids) {
                val enabled = plugin.enabled && (active == null || tool in active) && retainedSkills?.get(id) != false
                skillRepository.upsert(
                    SkillEntity(
                        id = id,
                        name = "${plugin.name} · ${tool.name}",
                        description = tool.description,
                        parametersJson = tool.parametersJson.ifBlank { "{}" },
                        requiredJson = tool.requiredJson.ifBlank { "[]" },
                        implementationKotlin = "plugin:${plugin.id}:${tool.functionName}",
                        enabled = enabled,
                        category = "plugin",
                    ),
                )
            }
        }
    }

    /**
     * P0 安装/更新 skill 对账：
     * 1. 删除旧版本注册过、但新 manifest 已移除的 skill（含长度前缀编码前的旧格式 id）；
     * 2. 重新注册当前 manifest 声明的 skill。
     */
    private suspend fun syncSkills(
        previous: InstalledPlugin?,
        installed: InstalledPlugin,
        subpackages: ToolPkgSubpackages? = signedToolPkgMetadata(installed)?.second,
    ) {
        val currentIds = installed.tools.map { skillId(installed.id, it.name) }.toSet()
        (skillIdsOwnedBy(previous) - currentIds).forEach { staleId ->
            if (ownedSkill(installed.id, staleId) != null) skillRepository.delete(staleId)
        }
        registerSkills(installed, subpackages)
    }

    /**
     * 推导某个插件可能拥有过的全部 skill id：注册表记录 ∪ 当前/历史 manifest 工具
     * （含旧格式 id）。卸载与状态切换据此覆盖历史版本残留。
     */
    private fun skillIdsOwnedBy(plugin: InstalledPlugin?): Set<String> {
        if (plugin == null) return emptySet()
        return buildSet {
            addAll(plugin.registeredSkillIds)
            plugin.tools.forEach { tool ->
                add(skillId(plugin.id, tool.name))
                add(legacySkillId(plugin.id, tool.name))
            }
        }
    }

    /**
     * 只删除确属该插件的 skill：实现路由必须指向 `plugin:<pluginId>:`。
     *
     * 长度前缀编码已消除跨插件 id 碰撞，但用户/内置 skill 仍可能恰好占用同一 id；
     * 所有权校验保证卸载不会误删非本插件数据。
     */
    private suspend fun deleteSkillIfOwned(pluginId: String, skillId: String) {
        runCatching {
            if (ownedSkill(pluginId, skillId) != null) skillRepository.delete(skillId)
        }.onFailure { error -> Logger.w(TAG, "插件 skill 清理失败: $skillId", error) }
    }

    private suspend fun ownedSkill(pluginId: String, skillId: String): SkillEntity? =
        skillRepository.getById(skillId)?.takeIf { it.implementationKotlin.startsWith("plugin:$pluginId:") }

    /**
     * 计算本次安装后注册表应记录的 skill id 集合（累积历史，供卸载兜底清理）。
     */
    private fun collectRegisteredSkillIds(previous: InstalledPlugin?, manifest: PluginManifest): List<String> = buildList {
        if (previous != null) {
            addAll(previous.registeredSkillIds)
            previous.tools.forEach { tool ->
                add(skillId(previous.id, tool.name))
                add(legacySkillId(previous.id, tool.name))
            }
        }
        manifest.tools.forEach { add(skillId(manifest.id, it.name)) }
    }.distinct()

    /**
     * 安装前检测 skill id 冲突。
     *
     * 返回拒绝原因；null 表示无冲突。包含两类：
     * 1. 同一 manifest 内工具名重复（会映射到同一 skill id）；
     * 2. 既有 skill 占用了同一 id 且不属于本插件（用户/内置 skill 或损坏数据）。
     */
    private suspend fun findSkillConflict(manifest: PluginManifest): String? {
        val ids = manifest.tools.map { skillId(manifest.id, it.name) }
        if (ids.size != ids.toSet().size) {
            return "插件工具名重复，无法映射唯一 skill id: ${manifest.id}"
        }
        ids.forEach { id ->
            val existing = skillRepository.getById(id) ?: return@forEach
            if (!existing.implementationKotlin.startsWith("plugin:${manifest.id}:")) {
                return "插件 skill id 与既有 skill 冲突: $id"
            }
        }
        return null
    }

    private fun writePluginDirectory(directory: File, manifest: PluginManifest, pluginPackage: PluginPackageLoader.LoadedPluginPackage) {
        check(directory.mkdirs() || directory.isDirectory) { "无法创建插件 staging 目录" }
        File(directory, "manifest.json").writeText(
            AppJson.encodeToString(PluginManifest.serializer(), manifest),
        )
        val canonicalRoot = directory.canonicalFile
        val entryFile = File(directory, manifest.entry).canonicalFile
        require(isWithin(canonicalRoot, entryFile)) { "插件入口路径越界" }
        entryFile.parentFile?.mkdirs()
        entryFile.writeText(pluginPackage.entryCode)
        pluginPackage.extraFiles.forEach { (relative, content) ->
            val out = File(directory, relative).canonicalFile
            require(isWithin(canonicalRoot, out)) { "插件额外文件路径越界" }
            out.parentFile?.mkdirs()
            out.writeText(content)
        }
        pluginPackage.toolPkgArchive?.let { source ->
            val expected = requireNotNull(ToolPkgBundle.decode(pluginPackage.extraFiles).archiveSha256)
            val out = File(directory, ToolPkgBinaryArchive.FILE_NAME)
            check(out.parentFile?.isDirectory == true)
            out.outputStream().use { stream ->
                require(ToolPkgBinaryArchive.digest(source, stream) == expected) { "ToolPkg archive changed before installation" }
                stream.fd.sync()
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun replacePluginDirectory(stagingDir: File, targetDir: File, backupDir: File): File? {
        var oldMoved = false
        try {
            if (targetDir.exists()) {
                check(targetDir.renameTo(backupDir)) { "无法保留旧插件版本" }
                oldMoved = true
            }
            check(stagingDir.renameTo(targetDir)) { "无法激活插件 staging 目录" }
            // 保留旧目录直到注册表原子提交成功，由调用方完成最终清理。
            return backupDir.takeIf { oldMoved }
        } catch (error: Exception) {
            if (oldMoved && !backupDir.renameTo(targetDir)) {
                error.addSuppressed(IllegalStateException("无法恢复旧插件目录"))
            }
            throw error
        } finally {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
        }
    }

    private fun rollbackActivatedPlugin(targetDir: File, backupDir: File?) {
        if (targetDir.exists()) targetDir.deleteRecursively()
        if (backupDir != null && backupDir.exists()) {
            check(backupDir.renameTo(targetDir)) { "无法恢复旧插件版本" }
        }
    }

    private fun persistRegistryOrThrow(plugins: List<InstalledPlugin> = cached) {
        val json = AppJson.encodeToString(PluginRegistry.serializer(), PluginRegistry(plugins))
        // 注册表属于可恢复状态：写入、flush、fsync、同目录原子替换，避免进程被杀留下半个 JSON。
        AtomicFileStore.writeText(registryFile, json)
        // 替换后回读验证，失败时让调用方执行目录/内存回滚。
        AppJson.decodeFromString<PluginRegistry>(registryFile.readText())
    }

    @Suppress("TooGenericExceptionCaught")
    private fun loadRegistry(): List<InstalledPlugin> {
        if (!registryFile.exists()) return emptyList()
        return runCatching {
            AppJson.decodeFromString<PluginRegistry>(registryFile.readText()).plugins
        }.getOrElse { e ->
            // 隔离损坏注册表，避免每次启动重复解析同一坏文件；插件目录仍保留供诊断/人工恢复。
            AtomicFileStore.quarantine(registryFile, "plugin_registry_parse")
            Logger.w(TAG, "插件注册表解析失败,已隔离损坏文件", e)
            emptyList()
        }
    }

    private fun readPluginPackage(file: File): Result<ByteArray> = runCatching {
        require(file.isFile) { "插件包不是普通文件" }
        require(file.length() <= MAX_PLUGIN_PACKAGE_BYTES) {
            "插件包压缩后大小超过限制(${MAX_PLUGIN_PACKAGE_BYTES / 1024 / 1024}MB)"
        }
        file.readBytes()
    }

    private fun copyLimited(input: InputStream, output: java.io.OutputStream, maxBytes: Long) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var copied = 0L
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            copied += read
            require(copied <= maxBytes) {
                "插件包压缩后大小超过限制(${maxBytes / 1024 / 1024}MB)"
            }
            output.write(buffer, 0, read)
        }
    }

    companion object {
        private const val TAG = "PluginManager"
        private const val NO_TOOL_CARD_SENTINEL = "\u0000__NO_TOOL_CARD__"

        /** 压缩包原始大小上限；与 loader 的解压后上限配合，防止 readBytes/copyTo 无界增长。 */
        internal const val MAX_PLUGIN_PACKAGE_BYTES = 20L * 1024 * 1024

        /**
         * P0: 生成插件 skill id。
         *
         * 使用长度前缀而不是裸下划线拼接：`pluginId` 与 `toolName` 都允许包含下划线，
         * 旧的 `plugin_<id>_<tool>` 会让不同 (pluginId, toolName) 组合碰撞（例如
         * `a_b`+`c` 与 `a`+`b_c`）。长度前缀让 id 可无歧义解码，任何组合都不会碰撞。
         */
        internal fun skillId(pluginId: String, toolName: String): String = "plugin_${pluginId.length}_${pluginId}_$toolName"

        /**
         * 长度前缀编码引入前的旧格式 id。
         *
         * 仅用于迁移清理历史安装留下的 skill，不再用于注册新 skill。
         */
        internal fun legacySkillId(pluginId: String, toolName: String): String = "plugin_${pluginId}_$toolName"

        /**
         * v2.0: 解析插件 skill id(`plugin_<len>_<pluginId>_<toolName>`)。
         *
         * 与 [skillId] 的编码互为逆操作;非插件工具(不含前缀/长度段非法)返回 null。
         */
        internal fun parsePluginToolId(id: String): Pair<String, String>? {
            if (!id.startsWith("plugin_")) return null
            val rest = id.removePrefix("plugin_")
            val sep = rest.indexOf('_')
            if (sep <= 0) return null
            val len = rest.substring(0, sep).toIntOrNull() ?: return null
            val after = rest.substring(sep + 1)
            if (len <= 0 || after.length <= len) return null
            val pluginId = after.substring(0, len)
            val toolName = after.substring(len).removePrefix("_")
            if (pluginId.isBlank() || toolName.isBlank()) return null
            return pluginId to toolName
        }
    }

    /**
     * v1.0.92: 读取插件声明的 UI 面板(manifest.uiPanel 指向的 HTML 文件)。
     *
     * 路径经 canonical 越界校验;未确认安装/未启用/无声明/文件缺失均返回 null。
     */
    fun loadPluginPanel(pluginId: String): String? {
        val plugin = findPlugin(pluginId) ?: return null
        if (!plugin.installationConfirmed || !plugin.enabled) return null
        return runCatching {
            val root = File(pluginsDir, pluginId).canonicalFile
            val manifest = AppJson.decodeFromString<PluginManifest>(
                File(root, "manifest.json").readText(),
            )
            val rel = manifest.uiPanel?.trim().orEmpty()
            if (rel.isBlank()) return null
            val panelFile = File(root, rel).canonicalFile
            if (!isWithin(root, panelFile) || !panelFile.isFile) return null
            panelFile.readText()
        }.onFailure { error ->
            Logger.w(TAG, "读取插件面板失败: $pluginId — ${error.message}")
        }.getOrNull()
    }

    /**
     * 插件包目录。**只用来定位包内资源**（声明式界面里的 `assetImage`）。
     *
     * 返回的目录不做写操作；调用方拼相对路径时必须再过 [io.zer0.muse.util.SafePaths]，
     * 因为那串路径来自插件 JSON，属于外部输入。
     */
    fun pluginDirFor(pluginId: String): File = File(pluginsDir, pluginId)

    internal fun toolPkgPrivateDir(pluginId: String): File = File(context.filesDir, "workspace/plugins/$pluginId/toolpkg")

    /**
     * 读取插件声明的**声明式界面**（`manifest.uiView` 指向的 JSON）。
     *
     * 这是插件 UI 的默认形态（D4）；[loadPluginPanel] 的 HTML 面板仍是逃生口。
     * 路径同样过 canonical 越界校验，字节上限由 [PluginUiTree.parse] 自己把关。
     * 解析失败时把原因一起返回 —— 作者要能在页面上看到"为什么没渲染出来"。
     */
    fun loadUiView(pluginId: String): PluginUiTree.Parsed? {
        val plugin = findPlugin(pluginId)?.takeIf { it.installationConfirmed && it.enabled } ?: return null
        val source = runCatching { declaredViewSource(pluginId) }
            .onFailure { error -> Logger.w(TAG, "读取声明式界面失败: $pluginId — ${error.message}") }
            .getOrNull() ?: return null
        return PluginUiTree.parse(source)
    }

    /** 槽位里要渲染的一段界面：哪个插件提供的、叫什么、界面树是什么。 */
    data class SlotView(
        val pluginId: String,
        val pluginName: String,
        val tree: PluginUiTree.Parsed,
    )

    /**
     * 收集某个槽位里所有插件的界面片段。
     *
     * 三道过滤，缺一不可：插件已启用且安装已确认、声明了该槽位、**拿到了 `ui.slot` 授权**。
     * 授权判定放在这里而不是渲染层：渲染层只该关心"画什么"，不该再判一次权限 ——
     * 两处各判一次，迟早有一处先松动。
     */
    fun loadSlotViews(slot: PluginSlot.Id, isAuthorized: (String) -> Boolean): List<SlotView> = list().asSequence()
        .filter { it.enabled && it.installationConfirmed }
        .filter { isAuthorized(it.id) }
        .mapNotNull { plugin -> slotViewOf(plugin, slot) }
        .take(PluginSlot.MAX_SLOT_PLUGINS)
        .toList()

    /** 单个插件在某槽位的片段；没有贡献、文件缺失、解析失败都返回 null（不抛）。 */
    private fun slotViewOf(plugin: InstalledPlugin, slot: PluginSlot.Id): SlotView? {
        val root = File(pluginsDir, plugin.id).canonicalFile
        val manifest = runCatching {
            AppJson.decodeFromString<PluginManifest>(File(root, "manifest.json").readText())
        }.getOrNull()
        val relative = manifest?.contributes?.slots
            ?.firstOrNull { it.slot.trim() == slot.wire }
            ?.view
            ?.trim()
        val file = relative
            ?.takeIf { it.isNotBlank() }
            ?.let { File(root, it).canonicalFile }
            ?.takeIf { candidate ->
                val ok = isWithin(root, candidate) && candidate.isFile
                if (!ok) Logger.w(TAG, "槽位界面文件不存在或越界: ${plugin.id} — $relative")
                ok
            }
        return file
            ?.let { runCatching { PluginUiTree.parse(it.readText()) }.getOrNull() }
            ?.let { tree -> SlotView(pluginId = plugin.id, pluginName = plugin.name, tree = tree) }
    }

    /** 越界与存在性检查都收在这一步；null 表示"没有可渲染的声明式界面"。 */
    private fun declaredViewSource(pluginId: String): String? {
        val root = File(pluginsDir, pluginId).canonicalFile
        val manifest = AppJson.decodeFromString<PluginManifest>(File(root, "manifest.json").readText())
        val rel = manifest.uiView?.trim().orEmpty()
        if (rel.isBlank()) return null
        val viewFile = File(root, rel).canonicalFile
        return if (isWithin(root, viewFile) && viewFile.isFile) viewFile.readText() else null
    }

    /**
     * v2.0: 读取插件工具卡 HTML(工具名 → manifest.toolCards 声明)。
     *
     * [toolNameOrSkillId] 支持两种形式:插件 skill id(`plugin_<len>_<id>_<tool>`,
     * 见 [skillId])或裸工具名(遍历全部已启用插件匹配)。
     * 路径经 canonical 越界校验;未确认安装/未启用/无声明/文件缺失均返回 null。
     */
    /** Returns cached HTML for [toolNameOrSkillId] if known, or null on miss/uncached. */
    fun getCachedToolCardHtml(toolNameOrSkillId: String): String? {
        val key = toolNameOrSkillId.trim()
        if (key.isBlank()) return null
        val cachedValue = toolCardHtmlCache[key] ?: return null
        return if (cachedValue == NO_TOOL_CARD_SENTINEL) null else cachedValue
    }

    /** Returns true if [toolNameOrSkillId] already has a resolved hit or negative miss in cache. */
    fun isToolCardHtmlCached(toolNameOrSkillId: String): Boolean {
        val key = toolNameOrSkillId.trim()
        return key.isBlank() || toolCardHtmlCache.containsKey(key)
    }

    fun loadToolCardHtml(toolNameOrSkillId: String): String? {
        val key = toolNameOrSkillId.trim()
        if (key.isBlank()) return null
        toolCardHtmlCache[key]?.let { hit ->
            return if (hit == NO_TOOL_CARD_SENTINEL) null else hit
        }
        val parsed = parsePluginToolId(key)
        val toolName = parsed?.second ?: key
        val candidates = if (parsed != null) {
            listOfNotNull(findPlugin(parsed.first))
        } else {
            cached.filter { it.installationConfirmed && it.enabled }
        }
        for (plugin in candidates) {
            if (!plugin.installationConfirmed || !plugin.enabled) continue
            val html = runCatching {
                val root = File(pluginsDir, plugin.id).canonicalFile
                val manifest = AppJson.decodeFromString<PluginManifest>(
                    File(root, "manifest.json").readText(),
                )
                val rel = manifest.toolCards[toolName]?.trim().orEmpty()
                if (rel.isBlank()) return@runCatching null
                val cardFile = File(root, rel).canonicalFile
                if (!isWithin(root, cardFile) || !cardFile.isFile) return@runCatching null
                cardFile.readText()
            }.onFailure { error ->
                Logger.w(TAG, "读取插件工具卡失败: ${plugin.id}/$toolName — ${error.message}")
            }.getOrNull()
            if (html != null) {
                toolCardHtmlCache[key] = html
                return html
            }
        }
        toolCardHtmlCache[key] = NO_TOOL_CARD_SENTINEL
        return null
    }

    // ── 插件配置 API ──────────────────────────────────────────────────

    /**
     * 读取插件配置项的值。
     *
     * @param pluginId 插件 id
     * @param key      配置项 key
     * @param defaultVal 默认值（来自 manifest 声明）
     * @return 用户配置值或默认值
     */
    fun getPluginConfig(pluginId: String, key: String, defaultVal: JsonElement? = null): JsonElement? {
        val pluginConfigs = configs.value?.configs?.get(pluginId) ?: return defaultVal
        return pluginConfigs[key] ?: defaultVal
    }

    /**
     * 保存插件配置项的值。
     *
     * @param pluginId 插件 id
     * @param key      配置项 key
     * @param value    用户配置值
     */
    suspend fun setPluginConfig(pluginId: String, key: String, value: JsonElement?, expected: InstalledPlugin? = findPlugin(pluginId)) {
        installLocks.getOrPut(pluginId) { Mutex() }.withLock {
            check(expected != null && findPlugin(pluginId) == expected) { "插件已变化，请重新打开设置" }
            withContext(Dispatchers.IO) {
                editConfigs { current ->
                    val fields = current[pluginId].orEmpty()
                    current + (pluginId to if (value == null) fields - key else fields + (key to value))
                }
            }
        }
    }

    private suspend fun editConfigs(edit: suspend (Map<String, Map<String, JsonElement>>) -> Map<String, Map<String, JsonElement>>) {
        configMutex.withLock {
            val current = PluginConfigStore.fromFile(configStoreFile)
            val next = PluginConfigStore(edit(current.configs))
            if (current != next) {
                checkToolPkgSettingsCommit()
                PluginConfigStore.toFile(configStoreFile, next)
            }
            configs.value = next
        }
    }

    internal suspend fun toolPkgWorkflows(plugin: VerifiedPlugin, args: JsonObject, authorize: suspend () -> Unit): JsonObject {
        val id = plugin.id
        require(plugin.manifest.isToolPkgHost())
        val storeKey = "@workflows"
        val initial = buildJsonObject {
            put("revision", kotlinx.serialization.json.JsonPrimitive(0))
            put("flows", kotlinx.serialization.json.JsonArray(emptyList()))
        }
        return installLocks.getOrPut(id) { Mutex() }.withLock {
            require(findPlugin(id)?.let { it.enabled && it.contentSha256 == plugin.contentIdentity } == true)
            var result = initial
            editConfigs { configs ->
                authorize()
                val nested = configs[id].orEmpty()
                val current = nested[storeKey]?.let { requireNotNull(it as? JsonObject) } ?: initial
                when (args.string("op")) {
                    "read" -> {
                        result = current
                        configs
                    }
                    "write", "record" -> {
                        val next = if (args.string("op") == "write") {
                            check(current["revision"] == args["revision"]) { "Workflow changed; reload before saving" }
                            requireNotNull(args["flows"] as? kotlinx.serialization.json.JsonArray)
                        } else {
                            val target = requireNotNull(args.string("id"))
                            val success = args.bool("success")
                            val key = if (success) "successfulExecutions" else "failedExecutions"
                            val flows = requireNotNull(current["flows"] as? kotlinx.serialization.json.JsonArray)
                            check(flows.any { (it as? JsonObject)?.string("id") == target }) { "Workflow was deleted during execution" }
                            buildJsonArray {
                                for (item in flows) {
                                    val flow = requireNotNull(item as? JsonObject)
                                    if (flow.string("id") != target) {
                                        add(flow)
                                    } else {
                                        add(
                                            buildJsonObject {
                                                flow.forEach { (name, value) -> put(name, value) }
                                                put(key, kotlinx.serialization.json.JsonPrimitive((flow.int(key) ?: 0) + 1))
                                                put(
                                                    "totalExecutions",
                                                    kotlinx.serialization.json.JsonPrimitive((flow.int("totalExecutions") ?: 0) + 1),
                                                )
                                                put(
                                                    "lastExecutionTime",
                                                    kotlinx.serialization.json.JsonPrimitive(System.currentTimeMillis()),
                                                )
                                                put(
                                                    "lastExecutionStatus",
                                                    kotlinx.serialization.json.JsonPrimitive(if (success) "SUCCESS" else "FAILED"),
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        require(next.size <= 32 && next.toString().length <= 131072)
                        val identities = mutableSetOf<String>()
                        for (entry in next) {
                            require(entry is JsonObject && identities.add(requireNotNull(entry.string("id"))))
                        }
                        result = buildJsonObject {
                            put("revision", kotlinx.serialization.json.JsonPrimitive(requireNotNull(current.int("revision")) + 1))
                            put("flows", next)
                        }
                        configs + (id to (nested + (storeKey to result)))
                    }
                    else -> error("Unknown workflow operation")
                }
            }
            result
        }
    }

    internal fun importedToolPkgWorkflows(id: String): List<JsonObject> =
        ((configs.value?.configs?.get(id)?.get("@workflows") as? JsonObject)?.get("flows") as? kotlinx.serialization.json.JsonArray)
            .orEmpty().filterIsInstance<JsonObject>().filter { it.string("templateId") != null }

    // The caller holds the installation lock until the confirmed copy has been saved.
    internal suspend fun importToolPkgWorkflow(plugin: VerifiedPlugin, workflow: JsonObject, checkActive: suspend () -> Unit) {
        editConfigs { current ->
            checkActive()
            val nested = current[plugin.id].orEmpty()
            val existing = nested["@workflows"] as? JsonObject
            val flows = (existing?.get("flows") as? kotlinx.serialization.json.JsonArray).orEmpty()
            val next = kotlinx.serialization.json.JsonArray(flows + workflow)
            require(next.size <= 32 && next.toString().length <= 131072) { "Remove a saved workflow before importing another" }
            val data = buildJsonObject {
                put("revision", kotlinx.serialization.json.JsonPrimitive((existing?.int("revision") ?: 0) + 1))
                put("flows", next)
            }
            current + (plugin.id to (nested + ("@workflows" to data)))
        }
    }

    internal suspend fun setToolPkgEnvironment(plugin: VerifiedPlugin, updates: JsonObject, authorize: suspend () -> Unit) {
        val id = plugin.id
        require(plugin.manifest.isToolPkgHost() && updates.size in 1..128)
        val schema = plugin.manifest.contributes?.configuration.orEmpty().associateBy { it.key }
        val values = updates.entries.associate { (key, value) ->
            require(Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}").matches(key))
            require(
                value == kotlinx.serialization.json.JsonNull ||
                    (value is kotlinx.serialization.json.JsonPrimitive && value.isString && value.content.length <= 16384),
            )
            val declared = schema[key]
            require(declared?.secret != true && !Regex("(?i)key|token|secret|pass(word)?|credential|cookie|auth").containsMatchIn(key)) {
                "Change sensitive values in plugin settings"
            }
            (if (declared != null) key else ENV_PREFIX + key) to value
        }
        installLocks.getOrPut(id) { Mutex() }.withLock {
            require(findPlugin(id)?.let { it.enabled && it.contentSha256 == plugin.contentIdentity } == true)
            editConfigs { configs ->
                authorize()
                val fields = (configs[id].orEmpty() + values).filterValues { it != kotlinx.serialization.json.JsonNull }
                require(fields.size <= 256 && JsonObject(fields).toString().length <= 256 * 1024)
                configs + (id to fields)
            }
        }
    }

    internal fun toolPkgSettingsEnvironmentValue(plugin: VerifiedPlugin, key: String): String? {
        val schema = plugin.manifest.contributes?.configuration.orEmpty().firstOrNull { it.key == key }
        require(
            Regex("[A-Za-z_][A-Za-z0-9_.-]{0,63}").matches(key) && schema?.secret != true &&
                !Regex("(?i)key|token|secret|pass(word)?|credential|cookie|auth").containsMatchIn(key),
        ) { "This environment setting is unavailable" }
        val current = getPluginConfig(plugin.id, if (schema == null) ENV_PREFIX + key else key)
        return (current as? kotlinx.serialization.json.JsonPrimitive)?.takeIf {
            it != kotlinx.serialization.json.JsonNull && it.isString
        }?.content
    }

    private suspend fun clearPrivateState(id: String) {
        configMutex.withLock {
            val current = PluginConfigStore.fromFile(configStoreFile)
            val next = PluginConfigStore(current.configs - id)
            if (next != current) PluginConfigStore.toFile(configStoreFile, next)
            try {
                PluginCapabilityLedgers.shared(context).revokeAll(id)
            } catch (error: Exception) {
                if (next != current) PluginConfigStore.toFile(configStoreFile, current)
                throw error
            }
            configs.value = next
        }
        ExtensionRunHistory.get(context, ExtensionRunHistory.Domain.PLUGIN).forget(ExtensionRunHistory.key(id))
    }

    /**
     * 获取插件的所有配置项（含默认值）。
     *
     * 用于 UI 渲染配置表单：遍历 manifest 中的 configuration 列表，
     * 对每个 key 调用 [getPluginConfig] 得到当前值。
     */
    fun getPluginConfigsWithDefaults(manifest: PluginManifest): List<Pair<ConfigItem, JsonElement?>> {
        val configList = manifest.contributes?.configuration ?: return emptyList()
        return configList.map { item ->
            item to getPluginConfig(manifest.id, item.key, item.defaultVal)
        }
    }

    /**
     * 获取插件的完整配置（含 schema 和当前值），供 JS 桥接使用。
     *
     * 返回 JSON 字符串，格式：{"key": value, ...}
     */
    fun getPluginConfigJson(manifest: PluginManifest): String {
        val configList = manifest.contributes?.configuration.orEmpty()
        val obj = buildJsonObject {
            if (manifest.isToolPkgHost()) {
                configs.value?.configs?.get(manifest.id)?.forEach { (key, value) ->
                    if (key.startsWith(ENV_PREFIX)) put(key.removePrefix(ENV_PREFIX), value)
                }
            }
            for (item in configList) {
                val value = getPluginConfig(manifest.id, item.key, item.defaultVal)
                if (value != null) put(item.key, value)
            }
        }
        return AppJson.encodeToString(JsonObject.serializer(), obj)
    }
}
