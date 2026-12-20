package io.zer0.muse.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.plugin.ProviderPlugin
import io.zer0.ai.plugin.ProviderPluginRegistry
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.LegacyDisplayText
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginCapabilityLedgers
import io.zer0.muse.data.plugin.runHistoryVersion
import io.zer0.muse.extension.ExtensionRunHistory
import io.zer0.muse.ui.common.form.MuseActionSheetRow
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.PluginSecurityGate
import io.zer0.muse.data.plugin.market.CatalogRefreshResult
import io.zer0.muse.data.plugin.market.CatalogSource
import io.zer0.muse.data.plugin.market.InstallPlanResult
import io.zer0.muse.data.plugin.market.PluginCatalogEntry
import io.zer0.muse.data.plugin.market.PluginCatalogRepository
import io.zer0.muse.data.plugin.market.PluginDownloadClient
import io.zer0.muse.data.plugin.market.PluginInstallCoordinator
import io.zer0.muse.data.plugin.market.PluginInstallPlan
import io.zer0.muse.data.plugin.market.PluginMarketDefaults
import io.zer0.muse.data.plugin.market.PluginMarketInstaller
import io.zer0.muse.data.plugin.market.PluginMarketTrustRoots
import io.zer0.muse.data.plugin.market.PluginMarketVersions
import io.zer0.muse.data.plugin.market.PluginSubmissionPreview
import io.zer0.muse.data.plugin.market.PluginSubmissionReceipts
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseFormDialog
import io.zer0.muse.ui.common.form.MusePageTabs
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.navigation.InstalledPluginRoute
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.util.launchSafely
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

private data class PluginImportError(
    val message: String,
    val title: Int = R.string.provider_plugins_import_failed_title,
)

/**
 * 统一「插件管理」页（v1.0.62）。
 *
 * 合并两类插件：
 *  - 外部插件（.muse-plugin / ZIP 包）：PluginManager 管理，工具注册进 skills 表由 SkillExecutor 执行
 *  - Provider 插件（JSON 配置）：ProviderPluginRegistry 管理，可转为供应商配置
 *
 * 导入入口统一：自动识别文件类型（ZIP 头 PK → 外部插件；JSON → Provider 插件）。
 */
@Composable
fun PluginManagePage(
    onBack: () -> Unit,
    onOpenSkills: (() -> Unit)? = null,
    onOpenMcp: (() -> Unit)? = null,
    onOpenRuntime: (() -> Unit)? = null,
    initialFocus: InstalledPluginRoute? = null,
) {
    val pluginManager: PluginManager = koinInject()
    val registry: ProviderPluginRegistry = koinInject()
    val skillRepository: io.zer0.muse.data.skill.SkillRepository = koinInject()
    val settings: SettingsRepository = koinInject()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)
    val uriHandler = LocalUriHandler.current
    val skillImporter = remember(context, skillRepository) { io.zer0.muse.data.skill.SkillPackageImporter(context, skillRepository) }
    var pendingSkill by remember { mutableStateOf<Pair<Uri, io.zer0.muse.data.skill.SkillPackageImporter.Preview>?>(null) }
    val runtimeState by io.zer0.muse.runtime.RuntimeInstallStatus.state.collectAsStateWithLifecycle()
    var runtimeAvailable by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(runtimeState, context) {
        runtimeAvailable = withContext(Dispatchers.IO) { io.zer0.muse.runtime.NodeLauncher.isAvailable(context) }
    }

    var externalPlugins by remember { mutableStateOf(pluginManager.list()) }
    val providerPlugins = registry.list()
    var showFocusedPlugin by rememberSaveable { mutableStateOf(initialFocus != null) }
    val focus = initialFocus.takeIf { showFocusedPlugin }
    val visibleExternalPlugins = if (focus == null) {
        externalPlugins
    } else {
        externalPlugins.filter { !focus.provider && it.id == focus.pluginId }
    }
    val visibleProviderPlugins = if (focus == null) {
        providerPlugins
    } else {
        registry.listImported().filter { focus.provider && it.id == focus.pluginId }
    }
    var importing by remember { mutableStateOf(false) }
    // 导入失败必须留在屏幕上。之前只弹 3.5s 的 toast，而失败原因往往是
    // 一长串反序列化信息 —— 用户抬头时它已经消失，看起来就像「导入没反应」。
    var importError by remember { mutableStateOf<PluginImportError?>(null) }

    /** UI-FIX: 插件页三档层级 —— 0 已安装 / 1 市场 / 2 信任管理。 */
    val openMarket = initialFocus == null && LocalSettingsSearchFocus.current == SettingsSearchFocus.Market
    var pluginTab by rememberSaveable { mutableIntStateOf(if (openMarket) 1 else 0) }
    // v2.6.13: 插件总开关。关闭后所有插件工具/Hook/激活都不执行，但安装与配置保留。
    val pluginsEnabled by settings.pluginsGloballyEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    var pendingExternalInstall by remember { mutableStateOf<PendingExternalInstall?>(null) }
    var pendingDeleteExternal by remember { mutableStateOf<PluginManager.InstalledPlugin?>(null) }
    var pendingDeleteProvider by remember { mutableStateOf<ProviderPlugin?>(null) }

    /** 待用户确认“签名并启用”的助手自写草稿；确认前不会签名、不会写信任根。 */
    var pendingSignDraft by remember { mutableStateOf<PluginManager.InstalledPlugin?>(null) }

    // ── Phase 5: 插件市场（签名目录浏览 + 一键安装）──
    // 目录 URL / 信任根保存在 DataStore；仓库缓存目录与已接受 sequence，拒绝回退与过期。
    // v2.0.1: 市场组件改注入 Koin 单例 — 与后台工具(plugin_market_search/install)共享
    // 同一份目录缓存与已接受 sequence，避免双实例导致回退防护出现分叉。
    val marketTrustRoots: PluginMarketTrustRoots = koinInject()
    val marketSettings = marketTrustRoots.settings
    val marketRepository: PluginCatalogRepository = koinInject()
    val catalogRootKeys by marketTrustRoots.keys.collectAsStateWithLifecycle()
    // 信任根变更后重建协调器：目录验签必须始终使用当前配置的信任根。
    val marketCoordinator = remember(marketRepository, catalogRootKeys) {
        PluginInstallCoordinator(
            trustRootKeys = catalogRootKeys,
            lastAcceptedSequence = { catalogId -> marketRepository.lastAcceptedSequence(catalogId) },
        )
    }
    // 下载只写入应用私有缓存 staging，绝不直接写入插件目录。
    val marketDownloadClient = remember(context) {
        PluginDownloadClient(stagingDir = File(context.cacheDir, "plugin_market_staging"))
    }
    val marketInstaller = remember(pluginManager) { PluginMarketInstaller(pluginManager) }

    /** null = 设置读取中；空串 = 明确未配置。 */
    var catalogUrl by remember { mutableStateOf<String?>(null) }

    /** 用户自定义的目录地址；空表示正在使用内置官方目录。 */
    var catalogUrlOverride by remember { mutableStateOf("") }
    var marketEntries by remember { mutableStateOf<List<PluginCatalogEntry>>(emptyList()) }
    var marketEntryIssues by remember { mutableStateOf<List<io.zer0.muse.data.plugin.market.CatalogEntryIssue>>(emptyList()) }
    var marketSource by remember { mutableStateOf(CatalogSource.UNAVAILABLE) }
    var marketQuery by rememberSaveable { mutableStateOf("") }
    var marketUninstalledOnly by rememberSaveable { mutableStateOf(false) }
    var marketRefreshing by remember { mutableStateOf(false) }
    var marketLoadError by remember { mutableStateOf<String?>(null) }
    var marketPlanInvalidated by remember { mutableStateOf(false) }
    var marketIssuesExpanded by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var showMarketSettings by remember { mutableStateOf(false) }
    var marketInstall by remember { mutableStateOf<MarketInstallJob?>(null) }
    var marketInstallJob by remember { mutableStateOf<Job?>(null) }
    var submissionPreview by remember { mutableStateOf<PluginSubmissionPreview?>(null) }
    var submissionJob by remember { mutableStateOf<Job?>(null) }
    fun cancelSubmission() {
        submissionJob?.cancel()
        submissionJob = null
    }
    var submissionError by remember { mutableStateOf<String?>(null) }
    var showSubmissionReviews by rememberSaveable { mutableStateOf(false) }
    val submissionReceipts = remember(context) { PluginSubmissionReceipts(File(context.filesDir, "plugin-submissions.json")) }
    val submissionStorageFailed = stringResource(R.string.plugin_submission_open_failed)
    DisposableEffect(Unit) {
        onDispose {
            if (marketInstall?.phase != MarketInstallPhase.Installing) {
                marketInstallJob?.cancel()
                marketInstall?.plan?.let(marketInstaller::discard)
            }
        }
    }
    // 市场网格里点开的那张卡（null = 未打开详情）
    var marketDetailEntry by remember { mutableStateOf<PluginCatalogEntry?>(null) }

    /** 待确认的回滚请求：插件 id 与目标版本。 */
    var rollbackRequest by remember { mutableStateOf<Pair<String, String>?>(null) }

    // ── P0-9: 信任管理(撤销入口)──
    /** 信任的发行者列表(与安装校验同一 trust store 实例)。 */
    val trustedPublishers by pluginManager.publisherFlow.collectAsStateWithLifecycle()
    val currentConfigs by pluginManager.configFlow.collectAsStateWithLifecycle()
    val pluginRevision by pluginManager.revisionFlow.collectAsStateWithLifecycle()
    LaunchedEffect(pluginRevision) { externalPlugins = pluginManager.list() }

    /** 待确认撤销的发行者 id。 */
    var revokePublisherId by remember { mutableStateOf<String?>(null) }

    /** P4 调试台：最近桥接调用（拒绝原因在这里看，不用去翻日志）。 */
    var debugVisible by remember { mutableStateOf(false) }
    if (debugVisible) {
        PluginDebugDialog(onDismiss = { debugVisible = false })
    }

    fun refreshMarketCatalog() {
        val url = catalogUrl.orEmpty()
        if (url.isBlank() || marketRefreshing) return
        marketRefreshing = true
        scope.launch {
            try {
                when (val result = marketRepository.refresh(url)) {
                    CatalogRefreshResult.NotConfigured -> Unit
                    is CatalogRefreshResult.Updated -> {
                        marketEntries = result.signedCatalog.payload.installableEntries
                        marketEntryIssues = result.signedCatalog.payload.entryIssues
                        marketSource = CatalogSource.FRESH
                        marketLoadError = null
                        marketPlanInvalidated = false
                        // 目录升级换包或新增权限后，旧的安装确认必须失效并重新提案。
                        val pendingInstall = marketInstall
                        val pendingEntry = pendingInstall?.plan?.entry
                        if (pendingInstall != null && pendingEntry != null && pendingInstall.phase != MarketInstallPhase.Installing) {
                            val currentEntry = marketEntries.firstOrNull { it.id == pendingInstall.entryId }
                            if (currentEntry == null || !pendingInstall.plan.matchesCatalogEntry(currentEntry)) {
                                marketInstallJob?.cancel()
                                marketInstallJob = null
                                pendingInstall.plan?.let(marketInstaller::discard)
                                marketInstall = null
                                marketPlanInvalidated = true
                            }
                        }
                    }
                    is CatalogRefreshResult.Rejected -> marketLoadError =
                        if (result.reason == LegacyDisplayText.catalogExpired) {
                            localizedResources.getString(R.string.audit_plugin_market_expired)
                        } else result.reason
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                marketLoadError = error.message ?: context.getString(R.string.plugin_market_load_failed)
            } finally {
                marketRefreshing = false
            }
        }
    }

    /** 丢弃尚未确认的 staged 包；已提交安装的包不在这里删除。 */
    fun discardMarketPlan() {
        marketInstall?.plan?.let { marketInstaller.discard(it) }
    }

    /** 仅当 [entryId] 仍是当前安装任务时更新阶段；旧协程不得覆盖新任务状态。 */
    fun updateMarketInstall(
        entryId: String,
        phase: MarketInstallPhase,
        plan: PluginInstallPlan? = null,
        trustPublisher: Boolean = false,
    ): Boolean {
        val current = marketInstall ?: return false
        if (current.entryId != entryId) return false
        marketInstall = current.copy(
            phase = phase,
            plan = plan ?: current.plan,
            trustPublisher = if (plan != null) trustPublisher else current.trustPublisher,
        )
        return true
    }

    fun dismissMarketInstall() {
        if (marketInstall?.phase == MarketInstallPhase.Installing) return
        marketInstallJob?.cancel()
        marketInstallJob = null
        discardMarketPlan()
        marketInstall = null
    }

    /** 下载 → 安全审查 → 生成安装计划；此时只展示预览，尚未写入插件目录。 */
    fun startMarketInstall(entry: PluginCatalogEntry) {
        if (marketInstall?.phase == MarketInstallPhase.Installing) return
        marketInstallJob?.cancel()
        discardMarketPlan()
        marketInstall = MarketInstallJob(entry.id, MarketInstallPhase.Downloading)
        marketInstallJob = scope.launch {
            var staged: File? = null
            var planCreated = false
            try {
                val catalog = marketRepository.currentCatalog()
                    ?: throw IllegalStateException(context.getString(R.string.plugin_market_state_invalid))
                val download = withContext(Dispatchers.IO) {
                    marketDownloadClient.download(entry).also { staged = it.artifact?.file }
                }
                val artifact = download.artifact
                    ?: throw IllegalStateException(download.error ?: context.getString(R.string.plugin_download_failed))
                updateMarketInstall(entry.id, MarketInstallPhase.Preparing)
                val review = withContext(Dispatchers.IO) { pluginManager.reviewFromFile(artifact.file) }
                    .getOrElse { error ->
                        throw IllegalStateException(error.message ?: context.getString(R.string.plugin_review_failed))
                    }
                if (!review.allowed) {
                    throw IllegalStateException(
                        review.reason ?: context.getString(R.string.muse_plugins_security_rejected),
                    )
                }
                if (review.signature.status == PluginSecurityGate.SignatureStatus.UNSIGNED) {
                    throw IllegalStateException(context.getString(R.string.muse_plugins_market_unsigned_package))
                }
                val plan = when (
                    val planResult = marketCoordinator.preparePlan(
                        signedCatalog = catalog,
                        entryId = entry.id,
                        stagedFile = artifact.file,
                        artifactSha256 = artifact.sha256,
                        reviewedPackage = PluginInstallCoordinator.PluginPackageReview(
                            preview = review.preview,
                            contentSha256 = review.preview.contentSha256,
                        ),
                        installedBaseline = pluginManager.captureMarketInstallBaseline(entry.id),
                    )
                ) {
                    is InstallPlanResult.Ready -> planResult.plan
                    is InstallPlanResult.Rejected -> throw IllegalStateException(planResult.reason)
                }
                planCreated = true
                val shown = updateMarketInstall(
                    entryId = entry.id,
                    phase = MarketInstallPhase.AwaitingConfirm,
                    plan = plan,
                    // 未知发行者必须由用户在确认框里显式点“信任发行者并安装”。
                    trustPublisher = plan.preview.signatureStatus ==
                        PluginSecurityGate.SignatureStatus.VALID_UNTRUSTED,
                )
                // 该任务已被新的安装请求取代：计划不会展示，立即清理 staged 包。
                if (!shown) marketInstaller.discard(plan)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Exception) {
                updateMarketInstall(
                    entry.id,
                    MarketInstallPhase.Failed(
                        error.message ?: context.getString(R.string.plugin_install_failed),
                    ),
                )
            } finally {
                // 未生成计划（下载/审查/校验失败或取消）时清理 staged 包。
                if (!planCreated) staged?.let { PluginDownloadClient.discardStagedArtifact(it) }
            }
        }
    }

    /** 用户确认后二次校验并原子提交；未知发行者的信任标志在计划生成时就已固定。 */
    fun confirmMarketInstall(reviewed: PluginInstallPlan) {
        val pending = marketInstall ?: return
        if (pending.plan !== reviewed) return
        val plan = pending.plan ?: return
        if (pending.phase != MarketInstallPhase.AwaitingConfirm) return
        marketInstall = pending.copy(phase = MarketInstallPhase.Installing)
        marketInstallJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            val result = try {
                withContext(Dispatchers.IO) {
                    if (plan.matchesCatalog(marketRepository.loadCache().signedCatalog)) {
                        marketInstaller.confirmAndInstall(plan, pending.trustPublisher)
                    } else {
                        Result.failure(IllegalStateException(context.getString(R.string.plugin_market_plan_invalidated)))
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                marketInstaller.discard(plan)
            }
            result
                .onSuccess {
                    externalPlugins = pluginManager.list()
                    if (marketInstall?.entryId == plan.entry.id) marketInstall = null
                    MuseToast.show(context.getString(R.string.muse_plugins_confirmed))
                }
                .onFailure { error ->
                    updateMarketInstall(
                        plan.entry.id,
                        MarketInstallPhase.Failed(
                            if (error is PluginManager.MarketInstallBaselineChanged) {
                                context.getString(R.string.plugin_market_install_baseline_changed)
                            } else {
                                error.message ?: context.getString(R.string.plugin_install_failed)
                            },
                        ),
                    )
                }
        }
    }

    LaunchedEffect(Unit) {
        // 先读取信任根再加载缓存：缓存校验必须使用当前配置的信任根。
        marketTrustRoots.reload()
        val url = marketSettings.catalogUrl()
        catalogUrl = url
        catalogUrlOverride = marketSettings.catalogUrlOverride()
        val cached = marketRepository.loadCache()
        marketEntries = cached.entries
        marketEntryIssues = cached.entryIssues
        marketSource = cached.source
        marketLoadError = cached.error
        if (url.isNotBlank()) refreshMarketCatalog()
    }

    /** 统一导入：PK 头 → 外部插件包；否则按 JSON Provider 插件处理。 */
    suspend fun importFromUri(uri: Uri) {
        withContext(Dispatchers.IO) {
            // P2-28: 大小限流 — 外部插件包由 PluginManager.withTempPluginFile 的
            // copyLimited(MAX_PLUGIN_PACKAGE_BYTES) 限流;Provider JSON 由下方复制阶段
            // 1MB 限流 + registry.loadFromFile 内置上限双保险,杜绝 OOM。
            val header = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    byteArrayOf(input.read().toByte(), input.read().toByte())
                }
            }.getOrNull() ?: error(context.getString(R.string.plugin_file_read_failed))
            val isZip = header.size == 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
            if (isZip) {
                val skillPreview = skillImporter.previewUri(uri)
                if (skillPreview != null) {
                    withContext(Dispatchers.Main) { pendingSkill = uri to skillPreview }
                    return@withContext
                }
                pluginManager.reviewFromUri(uri)
                    .onSuccess { decision ->
                        withContext(Dispatchers.Main) {
                            if (decision.allowed) {
                                pendingExternalInstall = PendingExternalInstall(
                                    uri, decision.preview, pluginManager.captureMarketInstallBaseline(decision.preview.id),
                                )
                            } else {
                                MuseToast.show(
                                    context.getString(
                                        R.string.muse_plugins_review_failed,
                                        decision.reason ?: context.getString(R.string.muse_plugins_security_rejected),
                                    ),
                                    3500,
                                )
                            }
                        }
                    }
                    .onFailure { e ->
                        val msg = e.message ?: e::class.simpleName ?: "unknown"
                        withContext(Dispatchers.Main) {
                            val toolPkgMessage = toolPkgImportMessage(localizedResources, e)
                            importError = if (toolPkgMessage == null) {
                                PluginImportError(context.getString(R.string.provider_plugins_import_failed, msg))
                            } else {
                                PluginImportError(toolPkgMessage, R.string.toolpkg_import_failed_title)
                            }
                        }
                    }
                return@withContext
            }
            val tempFile = File(context.cacheDir, "plugin_import_${System.nanoTime()}.json")
            try {
                // P2-28: 复制阶段同样限流,超大 JSON 在写盘前就拒绝,避免缓存被灌爆 + OOM
                val maxJsonBytes = io.zer0.ai.plugin.ProviderPluginRegistry.MAX_PROVIDER_JSON_BYTES
                var total = 0L
                context.contentResolver.openInputStream(uri)?.use { input ->
                    tempFile.outputStream().use { output ->
                        val buf = ByteArray(8 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > maxJsonBytes) {
                                tempFile.delete()
                                error(context.getString(R.string.plugin_json_too_large, maxJsonBytes / 1024))
                            }
                            output.write(buf, 0, n)
                        }
                    }
                } ?: error(context.getString(R.string.plugin_file_read_failed))
                registry.loadFromFile(tempFile)
                    .onSuccess {
                        withContext(Dispatchers.Main) {
                            MuseToast.show(context.getString(R.string.provider_plugins_import_success))
                        }
                    }
                    .onFailure { e ->
                        val msg = e.message ?: e::class.simpleName ?: "unknown"
                        withContext(Dispatchers.Main) {
                            importError = PluginImportError(context.getString(R.string.provider_plugins_import_failed, msg))
                        }
                    }
            } finally {
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }

    fun convertToProvider(plugin: ProviderPlugin) {
        scope.launch {
            val config = registry.toProviderConfig(plugin)
            settings.addProvider(config)
            MuseToast.show(context.getString(R.string.provider_plugins_import_success))
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            importing = true
            resultOf { importFromUri(uri) }
                .onError { msg, t ->
                    // 读取失败 / 超限 / 解析失败都抛异常，这里必须转成用户看得见的弹窗。
                    // 只记日志的话，用户选完文件页面毫无变化，只能以为“导入没反应”。
                    Logger.w("PluginManagePage", "importFromUri failed: $msg", t)
                    importError = PluginImportError(context.getString(R.string.provider_plugins_import_failed, msg))
                }
            importing = false
        }
    }

    val submissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        cancelSubmission()
        submissionError = null
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val result = pluginManager.prepareSubmission(uri)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            submissionJob = null
            result.onSuccess { submissionPreview = it }
                .onFailure { error ->
                    Logger.w("PluginManagePage", "投稿预检失败", error)
                    submissionError = toolPkgImportMessage(localizedResources, error) ?: error.message
                        ?: context.getString(R.string.plugin_submission_unknown_error)
                }
        }
        submissionJob = job
        job.start()
    }

    // 导入入口从悬浮按钮移到页首操作区：悬浮按钮会盖住列表最后一项的操作菜单，
    // 而它本身是一次性动作 —— 常驻遮挡与"偶尔导入"的频率不匹配。
    SettingsSubPageScaffold(
        title = stringResource(R.string.muse_plugins_manage),
        onBack = onBack,
        headerActions = {
            MuseTactileButton(
                icon = MuseIcons.bug,
                onClick = { debugVisible = true },
                contentDescription = stringResource(R.string.plugin_debug_title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                compact = true,
            )
            MuseTactileButton(
                icon = MuseIcons.plus,
                onClick = {
                    importLauncher.launchSafely(
                        // Document providers often label a custom plugin extension as generic binary.
                        arrayOf("application/json", "application/zip", "application/x-zip-compressed", "application/octet-stream"),
                        context,
                    )
                },
                contentDescription = stringResource(R.string.provider_plugins_import),
                tint = MaterialTheme.colorScheme.primary,
                compact = true,
            )
        },
    ) {
        // 安全模式总闸：插件全停时，页面顶部必须说清"为什么什么都不执行"，
        // 并给出唯一的恢复入口 —— 总闸刻意不自动恢复。
        if (io.zer0.muse.data.plugin.PluginKillSwitch.isDisabled(context)) {
            item(key = "plugin_kill_switch") {
                CardGroup {
                    content(key = "kill_switch_body") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MusePaddings.itemGap),
                            verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                        ) {
                            Text(
                                text = stringResource(R.string.plugin_kill_switch_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Text(
                                text = stringResource(R.string.plugin_kill_switch_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            MuseCapsuleButton(
                                text = stringResource(R.string.plugin_kill_switch_restore),
                                onClick = {
                                    io.zer0.muse.data.plugin.PluginKillSwitch.setDisabled(context, false)
                                    externalPlugins = pluginManager.list()
                                },
                            )
                        }
                    }
                }
            }
        }
        // UI-FIX: 顶部分档 —— 已安装 / 市场 / 信任管理，不再把三块竖堆成一条长列表
        item(key = "plugin_tabs") {
            MusePageTabs(
                tabs = listOf(
                    stringResource(R.string.muse_plugins_tab_installed),
                    stringResource(R.string.muse_plugins_market_title),
                    stringResource(R.string.muse_plugins_trust_title),
                ),
                selectedIndex = pluginTab,
                modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Market),
                onSelect = {
                    pluginTab = it
                    showFocusedPlugin = false
                },
            )
        }
        if (pluginTab == 0) {
            val updates = ui106ExtensionPluginUpdates(marketEntries, visibleExternalPlugins)
            if (updates.isNotEmpty()) {
                item(key = "plugin_available_updates") {
                    CardGroup(title = { Text(stringResource(R.string.ui106_extension_update_count, updates.size)) }) {
                        updates.forEach { entry ->
                            navigationItem(
                                key = "update_${entry.id}",
                                title = entry.name.ifBlank { entry.id },
                                subtitle = entry.version,
                                onClick = { marketDetailEntry = entry },
                            )
                        }
                    }
                }
            }
        }
        // v2.6.13: 插件总开关。放在分档上方而不是埋在某个 tab 里 ——
        // 它的作用是「插件出问题时能一键止损」，用户不该先找到对的页签才能用。
        if (pluginTab != 1 || !pluginsEnabled) item(key = "plugin_global_switch") {
            CardGroup {
                switchItem(
                    key = "plugins_globally_enabled",
                    title = stringResource(R.string.muse_plugins_global_switch_title),
                    checked = pluginsEnabled,
                    onCheckedChange = { enabled ->
                        scope.launch { settings.savePluginsGloballyEnabled(enabled) }
                    },
                )
            }
        }
        if (pluginTab == 0 && onOpenRuntime != null && runtimeAvailable == false) {
            item(key = "plugin_runtime_missing") {
                CardGroup {
                    navigationItem(
                        key = "plugin_runtime_setup",
                        title = stringResource(R.string.runtime_card_title),
                        onClick = onOpenRuntime,
                    )
                }
            }
        }
        if (pluginTab == 1) {
            val installedById = externalPlugins.associateBy { it.id }
            val query = marketQuery.trim()
            val visibleMarketEntries = marketEntries.filter { entry ->
                (!marketUninstalledOnly || entry.id !in installedById) &&
                    (query.isEmpty() || entry.matchesMarketQuery(query))
            }
            if (marketEntries.isNotEmpty()) {
                item(key = "market_filters") {
                    CardGroup {
                        content(key = "market_search") {
                            MuseTextField(
                                value = marketQuery,
                                onValueChange = { marketQuery = it },
                                label = { Text(stringResource(R.string.plugin_market_search)) },
                                modifier = Modifier.fillMaxWidth().padding(MusePaddings.itemGap),
                                singleLine = true,
                            )
                        }
                        switchItem(
                            key = "market_uninstalled_only",
                            title = stringResource(R.string.plugin_market_uninstalled_only),
                            checked = marketUninstalledOnly,
                            onCheckedChange = { marketUninstalledOnly = it },
                        )
                    }
                }
            }
            if (catalogUrl?.isNotBlank() == true && marketSource == CatalogSource.CACHE) {
                item(key = "market_source_cache") {
                    Text(
                        text = stringResource(R.string.plugin_market_source_cache),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (catalogUrl?.isNotBlank() == true && marketPlanInvalidated) {
                item(key = "market_plan_invalidated") {
                    Text(
                        text = stringResource(R.string.plugin_market_plan_invalidated),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            when {
                // 设置读取中：既不显示“未配置”，也不假装目录可用。
                catalogUrl == null -> item(key = "market_loading") { MarketLoadingRow() }
                catalogUrl.isNullOrBlank() -> item(key = "market_unconfigured") {
                    MuseEmptyState(
                        icon = MuseIcons.puzzle,
                        title = stringResource(R.string.muse_plugins_market_not_configured),
                        actionText = stringResource(R.string.muse_plugins_market_configure),
                        onAction = { showMarketSettings = true },
                    )
                }
                marketEntries.isEmpty() && marketRefreshing -> item(key = "market_refreshing") { MarketLoadingRow() }
                marketEntries.isEmpty() -> {
                    if (marketLoadError != null || marketEntryIssues.isEmpty()) item(key = "market_empty") {
                        val failure = marketLoadError
                        MuseEmptyState(
                            icon = if (failure != null) MuseIcons.alertCircle else MuseIcons.puzzle,
                            title = failure ?: stringResource(R.string.muse_plugins_market_empty),
                            subtitle = if (failure != null) {
                                stringResource(R.string.muse_plugins_market_error_hint)
                            } else {
                                null
                            },
                            actionText = if (failure != null) stringResource(R.string.common_retry) else null,
                            onAction = if (failure != null) ({ refreshMarketCatalog() }) else null,
                        )
                    }
                }
                else -> {
                    marketLoadError?.let { reason ->
                        item(key = "market_error") {
                            MarketErrorRow(reason = reason, onRetry = { refreshMarketCatalog() })
                        }
                    }
                    if (visibleMarketEntries.isEmpty()) {
                        item(key = "market_no_matches") {
                            MuseEmptyState(
                                icon = MuseIcons.puzzle,
                                title = stringResource(R.string.plugin_market_no_matches),
                                actionText = stringResource(R.string.plugin_market_reset_filters),
                                onAction = {
                                    marketQuery = ""
                                    marketUninstalledOnly = false
                                },
                            )
                        }
                    }
                    items(visibleMarketEntries, key = { "market_row_${it.id}" }) { entry ->
                        MarketEntryCell(
                            entry = entry,
                            installedVersion = installedById[entry.id]?.version,
                            phase = marketInstall?.takeIf { it.entryId == entry.id }?.phase,
                            onClick = { marketDetailEntry = entry },
                            modifier = Modifier.fillMaxWidth(),
                            retainedVersions = pluginManager.listRetainedVersions(entry.id).map { it.record.version },
                        )
                    }
                }
            }

            if (catalogUrl?.isNotBlank() == true) {
                val expanded = marketIssuesExpanded ?: marketEntries.isEmpty()
                marketCatalogIssues(marketEntryIssues, expanded, onToggle = { marketIssuesExpanded = !expanded })
            }

            item(key = "market_actions") {
                CardGroup(title = { Text(stringResource(R.string.ui106_extension_market_manage)) }) {
                    actionItem(
                        key = "market_refresh",
                        title = stringResource(R.string.muse_plugins_market_refresh),
                        enabled = catalogUrl?.isNotBlank() == true,
                        loading = marketRefreshing,
                        onClick = { refreshMarketCatalog() },
                    )
                    navigationItem(
                        key = "market_settings",
                        title = stringResource(R.string.muse_plugins_market_configure),
                        onClick = { showMarketSettings = true },
                    )
                    navigationItem(
                        key = "market_submit",
                        title = stringResource(R.string.plugin_market_submit),
                        onClick = {
                            try {
                                uriHandler.openUri("https://github.com/Zer0Qing/Mulin/issues/new?template=plugin-submission.yml")
                            } catch (error: IllegalArgumentException) {
                                Logger.w("PluginMarket", "无法打开插件投稿表单", error)
                                MuseToast.show(context.getString(R.string.plugin_market_submit_failed))
                            }
                        },
                    )
                    navigationItem(
                        key = "market_submit_precheck",
                        title = stringResource(R.string.plugin_submission_precheck),
                        onClick = {
                            submissionLauncher.launchSafely(
                                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream"),
                                context,
                            )
                        },
                    )
                    navigationItem(
                        key = "market_submission_status",
                        title = stringResource(R.string.plugin_market_submission_status),
                        onClick = { showSubmissionReviews = true },
                    )
                }
            }
            if (onOpenSkills != null && onOpenMcp != null) {
                item(key = "market_compatible_formats") {
                    CardGroup {
                        navigationItem(
                            key = "market_skill_packages",
                            title = stringResource(R.string.connection_skills_title),
                            onClick = onOpenSkills,
                        )
                        navigationItem(
                            key = "market_mcp_servers",
                            title = stringResource(R.string.mcp_market_title),
                            onClick = onOpenMcp,
                        )
                    }
                }
            }
        }
        if (pluginTab == 2) {
            item(key = "trust_publishers") {
                CardGroup(
                    title = { Text(stringResource(R.string.muse_plugins_trust_publishers_title)) },
                ) {
                    if (trustedPublishers.isEmpty()) {
                        content(key = "trust_publishers_empty") {
                            Text(
                                text = stringResource(R.string.muse_plugins_trust_publishers_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(
                                    horizontal = MusePaddings.screen,
                                    vertical = MusePaddings.inputPadding,
                                ),
                            )
                        }
                    } else {
                        trustedPublishers.forEach { publisher ->
                            content(key = "trust_${publisher.publisherId}") {
                                TrustedPublisherRow(
                                    publisherId = publisher.publisherId,
                                    fingerprint = publisher.fingerprint,
                                    onRevoke = { revokePublisherId = publisher.publisherId },
                                )
                            }
                        }
                    }
                }
            }
            item(key = "trust_catalog_roots") {
                // 内置官方信任根不计入"可移除"清单，所以空态是常态而不是异常 —— 文案只说事实。
                val userRootKeys = catalogRootKeys.keys - PluginMarketDefaults.catalogRootKeys.keys
                CardGroup(
                    title = { Text(stringResource(R.string.muse_plugins_trust_catalog_title)) },
                ) {
                    if (userRootKeys.isEmpty()) {
                        content(key = "catalog_roots_empty") {
                            Text(
                                text = stringResource(R.string.muse_plugins_trust_catalog_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(
                                    horizontal = MusePaddings.screen,
                                    vertical = MusePaddings.inputPadding,
                                ),
                            )
                        }
                    } else {
                        userRootKeys.forEach { keyId ->
                            content(key = "root_$keyId") {
                                CatalogRootKeyRow(
                                    keyId = keyId,
                                    onRemove = {
                                        scope.launch {
                                            runCatching { marketSettings.removeCatalogRootKey(keyId) }.onFailure {
                                                MuseToast.show(context.getString(R.string.plugin_change_failed))
                                                return@launch
                                            }
                                            // P0-9: 目录根撤销后清空市场缓存条目,避免旧信任根验证的条目残留
                                            marketTrustRoots.reload()
                                            dismissMarketInstall()
                                            marketRepository.clearCache()
                                            marketEntries = emptyList()
                                            catalogUrl = marketSettings.catalogUrl()
                                            MuseToast.show(context.getString(R.string.muse_plugins_trust_catalog_removed))
                                            refreshMarketCatalog()
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        if (pluginTab == 0 && focus != null) {
            item(key = "view_all_installed") {
                val selectedName = visibleExternalPlugins.singleOrNull()?.name
                    ?: visibleProviderPlugins.singleOrNull()?.displayName
                Text(
                    text = selectedName ?: stringResource(R.string.settings141_search_removed),
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.InstalledPlugin, requestKeyboardFocus = false)
                        .padding(MusePaddings.cardInner),
                    style = MaterialTheme.typography.titleMedium,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.search_library_view_all_plugins),
                    onClick = { showFocusedPlugin = false },
                )
            }
        }
        if (pluginTab == 0 && focus?.provider != true) {
            // ── 外部插件区 ──
            item(key = "external_section_label") {
                PluginSectionLabel(stringResource(R.string.muse_plugins_external))
            }
            if (importing && visibleExternalPlugins.isEmpty()) {
                item(key = "external_importing") {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        MuseSpinner(
                            size = MuseIconSizes.iconMedium,
                        )
                    }
                }
            } else if (visibleExternalPlugins.isEmpty()) {
                item(key = "external_empty") {
                    MuseEmptyState(
                        icon = MuseIcons.puzzle,
                        title = stringResource(R.string.muse_plugins_empty_hint),
                    )
                }
            } else {
                items(visibleExternalPlugins, key = { "ext_${it.id}" }) { plugin ->
                    val verified = pluginManager.loadVerifiedPlugin(plugin.id)
                    val configEntries = remember(plugin, verified?.manifest, currentConfigs) {
                        verified?.let { pluginManager.getPluginConfigsWithDefaults(it.manifest) }
                    }
                    val panelHtml = rememberPluginPanel(plugin, verified != null, pluginManager::loadPluginPanel)
                    // 插件行自己就是一张卡（自带圆角与底色），页面不再套一层分组容器：
                    // 权限面板展开时它内部还有分组卡，外面再包一层就变成"卡里套卡"。
                    InstalledPluginRow(
                        plugin = plugin,
                        configEntries = configEntries,
                        panelHtml = panelHtml,
                        onConfigChanged = { key, value ->
                            scope.launch {
                                runCatching { pluginManager.setPluginConfig(plugin.id, key, value, plugin) }
                                    .onFailure { MuseToast.show(context.getString(R.string.plugin_change_failed)) }
                            }
                        },
                        onToggle = {
                            scope.launch {
                                pluginManager.setEnabled(plugin.id, !plugin.enabled).onFailure {
                                    MuseToast.show(context.getString(R.string.muse_plugins_operation_failed, it.message.orEmpty()))
                                }
                                externalPlugins = pluginManager.list()
                            }
                        },
                        onConfirm = if (
                            plugin.signatureStatus == PluginSecurityGate.SignatureStatus.VALID_TRUSTED ||
                            plugin.signatureStatus == PluginSecurityGate.SignatureStatus.VALID_UNTRUSTED
                        ) {
                            {
                                scope.launch {
                                    pluginManager.confirmInstallation(
                                        plugin.id,
                                        trustPublisher = plugin.signatureStatus ==
                                            PluginSecurityGate.SignatureStatus.VALID_UNTRUSTED,
                                    )
                                        .onSuccess {
                                            externalPlugins = pluginManager.list()
                                            MuseToast.show(context.getString(R.string.muse_plugins_confirmed))
                                        }
                                        .onFailure { error ->
                                            val msg = error.message ?: error::class.simpleName ?: "unknown"
                                            MuseToast.show(
                                                localizedResources.getString(R.string.provider_plugins_import_failed, msg),
                                                3500,
                                            )
                                        }
                                }
                            }
                        } else {
                            null
                        },
                        onDelete = { pendingDeleteExternal = plugin },
                        // 助手起草的未签名草稿：只有本机作者密钥签名并启用后才可执行。
                        onSignAndEnable = if (
                            plugin.signatureStatus == PluginSecurityGate.SignatureStatus.UNSIGNED &&
                            !plugin.installationConfirmed
                        ) {
                            { pendingSignDraft = plugin }
                        } else {
                            null
                        },
                        rollbackVersion = pluginManager.listRetainedVersions(plugin.id)
                            .firstOrNull { it.version != plugin.version }
                            ?.version,
                        onRollback = { version -> rollbackRequest = plugin.id to version },
                    )
                    // D4：声明式界面（宿主原生渲染）优先；HTML 面板仍在行内保留作逃生口。
                    // 做成兄弟组件而不是给 InstalledPluginRow 加参数：那个函数的多个告警
                    // 由 detekt 基线**按签名**压制，加参数会让它们集体复活。
                    val declarativeView = remember(plugin.id, plugin.version, plugin.enabled) {
                        if (plugin.enabled) pluginManager.loadUiView(plugin.id) else null
                    }
                    // 提交链路：账本判「交互界面」是否已批准，执行走 SkillMediaToolsImpl 的同一个入口
                    // （与工具路径共用桥接路由器，不另建第二条）。koinInject 必须在组合作用域取。
                    val mediaTools: io.zer0.muse.tools.SkillMediaToolsImpl = koinInject()
                    io.zer0.muse.ui.plugin.PluginDeclarativeViewEntry(
                        pluginName = plugin.name,
                        loaded = declarativeView,
                        assetsRoot = if (plugin.enabled) pluginManager.pluginDirFor(plugin.id) else null,
                        interactiveEnabled = declarativeView != null && PluginCapabilityGateway.UI_INTERACTIVE in
                            PluginCapabilityLedgers.shared(context).grantedCapabilities(plugin.id, plugin.capabilities),
                        disabledReason = stringResource(R.string.plugin_ui_needs_interactive),
                        onSubmit = { handler, values ->
                            when (
                                val outcome = mediaTools.invokeUiSubmitHandler(plugin.id, handler, values)
                            ) {
                                is io.zer0.muse.tools.SkillMediaToolsImpl.UiSubmitResult.Tree ->
                                    io.zer0.muse.ui.plugin.PluginUiSubmitOutcome.Rendered(outcome.parsed)
                                is io.zer0.muse.tools.SkillMediaToolsImpl.UiSubmitResult.Rejected ->
                                    io.zer0.muse.ui.plugin.PluginUiSubmitOutcome.Rejected(outcome.reason)
                            }
                        },
                    )
                    // P0-3: 能力与权限。P0-2 之后声明真的会拦请求，这里必须给用户出口：
                    // 看得到授予了什么、最近被拒过什么、升级新增能力要重新批准。
                    if (verified != null) io.zer0.muse.ui.plugin.ToolPkgEntry(plugin)
                    io.zer0.muse.ui.plugin.ToolPkgPackageOptions(plugin, pluginManager)
                    if (plugin.installationConfirmed) {
                        ExtensionRunHistorySection(
                            ExtensionRunHistory.get(context, ExtensionRunHistory.Domain.PLUGIN),
                            ExtensionRunHistory.key(plugin.id),
                            plugin.runHistoryVersion(),
                        )
                    }
                    val update = ui106ExtensionPluginUpdates(marketEntries, listOf(plugin)).firstOrNull()
                    if (update != null && focus != null) {
                        MuseActionSheetRow(
                            text = stringResource(R.string.ui107_mcp_review_update, update.version),
                            onClick = { marketDetailEntry = update },
                        )
                    }
                    PluginPermissionDisclosure(
                        pluginId = plugin.id,
                        declaredCapabilities = verified?.manifest?.capabilities.orEmpty(),
                        runtime = verified?.manifest?.runtime.orEmpty(),
                    )
                }
            }
        }
        if (pluginTab == 0 && focus?.provider != false) {
            // ── Provider 插件区 ──
            item(key = "provider_section_label") {
                PluginSectionLabel(stringResource(R.string.provider_plugins_title))
            }
            if (visibleProviderPlugins.isEmpty()) {
                item(key = "provider_empty") {
                    MuseEmptyState(
                        icon = MuseIcons.puzzle,
                        title = stringResource(R.string.provider_plugins_empty),
                    )
                }
            } else {
                items(visibleProviderPlugins, key = { "prov_${it.id}" }) { plugin ->
                    PluginCard(
                        plugin = plugin,
                        canDelete = registry.isImported(plugin.id),
                        onDelete = { pendingDeleteProvider = plugin },
                        onConvert = { convertToProvider(plugin) },
                    )
                }
            }
        }
    }

    // 外部插件安装确认：展示能力、工具和摘要后才能提交安装。
    pendingExternalInstall?.let { pending ->
        val preview = pending.preview
        val reviewedInstalled = pending.baseline.reviewedInstalled
        MuseDialog(
            onDismissRequest = { pendingExternalInstall = null },
            title = stringResource(R.string.muse_plugins_install_confirm_title, preview.name),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    if (reviewedInstalled != null && preview.signatureStatus != PluginSecurityGate.SignatureStatus.UNSIGNED) {
                        Ui106ExtensionPluginUpdateDisclosure(reviewedInstalled, preview)
                    }
                    PluginInstallPreviewContent(preview)
                }
            },
            confirmText = stringResource(
                when {
                    preview.signatureStatus == PluginSecurityGate.SignatureStatus.UNSIGNED ->
                        R.string.muse_plugins_install_save_draft
                    preview.signatureStatus == PluginSecurityGate.SignatureStatus.VALID_UNTRUSTED ->
                        R.string.muse_plugins_install_trust_publisher_action
                    reviewedInstalled != null -> R.string.ui107_mcp_confirm_update
                    else -> R.string.muse_plugins_install_confirm_action
                },
            ),
            onConfirm = {
                if (pendingExternalInstall != pending) return@MuseDialog
                pendingExternalInstall = null
                scope.launch {
                    val result = if (
                        preview.signatureStatus == PluginSecurityGate.SignatureStatus.UNSIGNED
                    ) {
                        pluginManager.installDraftFromUri(pending.uri, preview)
                    } else {
                        pluginManager.installConfirmedFromUri(
                            pending.uri,
                            preview,
                            trustPublisher = preview.signatureStatus ==
                                PluginSecurityGate.SignatureStatus.VALID_UNTRUSTED,
                            installedBaseline = pending.baseline,
                        )
                    }
                    result
                        .onSuccess {
                            externalPlugins = pluginManager.list()
                            MuseToast.show(
                                localizedResources.getString(
                                    if (preview.signatureStatus == PluginSecurityGate.SignatureStatus.UNSIGNED) {
                                        R.string.muse_plugins_draft_saved
                                    } else {
                                        R.string.muse_plugins_imported
                                    },
                                ),
                            )
                        }
                        .onFailure { error ->
                            if (error is PluginManager.MarketInstallBaselineChanged) {
                                MuseToast.show(localizedResources.getString(R.string.plugin_market_install_baseline_changed))
                                return@onFailure
                            }
                            val toolPkgMessage = toolPkgImportMessage(localizedResources, error)
                            if (toolPkgMessage != null) {
                                importError = PluginImportError(toolPkgMessage, R.string.toolpkg_import_failed_title)
                                return@onFailure
                            }
                            val msg = error.message ?: error::class.simpleName ?: "unknown"
                            MuseToast.show(
                                localizedResources.getString(R.string.provider_plugins_import_failed, msg),
                                3500,
                            )
                        }
                }
            },
        )
    }

    // 助手自写草稿的「签名并启用」确认：展示插件身份与工具清单，用户点头才签名并写信任根。
    pendingSignDraft?.let { target ->
        val noTools = stringResource(R.string.muse_plugins_none)
        MuseDialog(
            onDismissRequest = { pendingSignDraft = null },
            title = stringResource(R.string.muse_plugins_sign_enable_title),
            content = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap),
                ) {
                    Text(
                        text = stringResource(
                            R.string.muse_plugins_sign_enable_summary,
                            target.name,
                            target.id,
                            target.version,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(
                            R.string.muse_plugins_sign_enable_tools,
                            target.tools.joinToString(", ") { it.name }.ifBlank { noTools },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.muse_plugins_sign_enable_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            confirmText = stringResource(R.string.muse_plugins_sign_enable_action),
            onConfirm = {
                pendingSignDraft = null
                scope.launch {
                    pluginManager.signAndEnableDraft(target.id)
                        .onSuccess {
                            externalPlugins = pluginManager.list()
                            MuseToast.show(localizedResources.getString(R.string.muse_plugins_sign_enable_success))
                        }
                        .onFailure { error ->
                            val msg = error.message ?: error::class.simpleName ?: "unknown"
                            MuseToast.show(
                                localizedResources.getString(R.string.muse_plugins_sign_enable_failed, msg),
                                3500,
                            )
                        }
                }
            },
        )
    }

    // 市场安装确认：预览能力/工具/发行者/指纹后，才进行二次校验与原子提交。
    val marketPlan = marketInstall?.plan
    if (marketPlan != null && marketInstall?.phase == MarketInstallPhase.AwaitingConfirm) {
        val preview = marketPlan.preview
        val reviewedInstalled = marketPlan.installedBaseline?.reviewedInstalled
        MuseDialog(
            onDismissRequest = { dismissMarketInstall() },
            title = stringResource(R.string.muse_plugins_install_confirm_title, preview.name),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    preview.marketInstalledVersion?.let { version ->
                        Text(
                            text = stringResource(R.string.plugin_market_installed_version, version),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (reviewedInstalled != null) {
                        Ui106ExtensionPluginUpdateDisclosure(reviewedInstalled, preview)
                    }
                    PluginInstallPreviewContent(preview)
                }
            },
            confirmText = stringResource(
                when {
                    preview.signatureStatus == PluginSecurityGate.SignatureStatus.VALID_UNTRUSTED ->
                        R.string.muse_plugins_install_trust_publisher_action
                    reviewedInstalled != null -> R.string.ui107_mcp_confirm_update
                    else -> R.string.muse_plugins_install_confirm_action
                },
            ),
            onConfirm = { confirmMarketInstall(marketPlan) },
            onDismiss = { dismissMarketInstall() },
        )
    }

    // 市场安装进度：提交阶段禁用关闭，避免把原子提交误报成取消。
    if (marketInstall?.phase == MarketInstallPhase.Installing) {
        MuseDialog(
            onDismissRequest = {},
            title = stringResource(R.string.muse_plugins_market_installing),
            content = {
                MuseIndeterminateProgressBar(
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            dismissText = null,
        )
    }

    // 市场目录设置：默认使用安装包内置的官方目录，这里只处理“自定义覆盖”。
    marketDetailEntry?.let { entry ->
        val detailId = entry.id
        val detailInstalled = externalPlugins.firstOrNull { it.id == detailId }?.version
        MarketEntryDetailSheet(
            entry = entry,
            installedVersion = detailInstalled,
            phase = marketInstall?.takeIf { it.entryId == detailId }?.phase,
            onInstall = { startMarketInstall(entry) },
            onCancel = { dismissMarketInstall() },
            onRetry = { startMarketInstall(entry) },
            onDismissFailure = { dismissMarketInstall() },
            onDismiss = { marketDetailEntry = null },
            versionView = PluginMarketVersions.view(
                catalogVersion = entry.version,
                installedVersion = detailInstalled,
                retainedVersions = pluginManager.listRetainedVersions(detailId).map { it.record.version },
                appVersion = io.zer0.muse.BuildConfig.VERSION_NAME,
            ),
        )
    }

    if (showMarketSettings) {
        var urlInput by remember { mutableStateOf(catalogUrlOverride) }
        var keyIdInput by remember {
            // 内置官方信任根不可覆盖，因此 keyId 初值只取用户自己追加的那把。
            mutableStateOf(
                (catalogRootKeys.keys - PluginMarketDefaults.catalogRootKeys.keys)
                    .firstOrNull()
                    .orEmpty(),
            )
        }
        var publicKeyInput by remember { mutableStateOf("") }
        var settingsError by remember { mutableStateOf<String?>(null) }
        var saving by remember { mutableStateOf(false) }
        MuseFormDialog(
            onDismissRequest = { if (!saving) showMarketSettings = false },
            confirmEnabled = !saving && !marketRefreshing && marketInstall?.phase != MarketInstallPhase.Installing,
            dismissText = if (saving) null else stringResource(R.string.common_cancel),
            title = stringResource(R.string.muse_plugins_market_settings_title),
            onConfirm = {
                if (!saving) {
                    saving = true
                    scope.launch {
                        try {
                            val saved = marketSettings.saveSettings(urlInput, keyIdInput, publicKeyInput)
                            val failure = saved.exceptionOrNull()
                            if (failure != null) {
                                settingsError = if (failure is IllegalArgumentException) {
                                    failure.message
                                } else {
                                    localizedResources.getString(R.string.plugin_change_failed)
                                }
                                return@launch
                            }
                            dismissMarketInstall()
                            catalogUrlOverride = urlInput.trim()
                            catalogUrl = marketSettings.catalogUrl()
                            marketTrustRoots.reload()
                            marketRepository.clearCache()
                            marketEntries = emptyList()
                            showMarketSettings = false
                            MuseToast.show(localizedResources.getString(R.string.muse_plugins_market_settings_saved))
                            refreshMarketCatalog()
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            Logger.w("PluginManagePage", "目录更新失败", error)
                            settingsError = localizedResources.getString(R.string.plugin_market_load_failed)
                        } finally {
                            saving = false
                        }
                    }
                }
            },
        ) {
            MuseTextField(
                value = urlInput,
                enabled = !saving,
                onValueChange = { urlInput = it },
                label = { Text(stringResource(R.string.muse_plugins_market_url_label)) },
                singleLine = true,
            )
            MuseTextField(
                value = keyIdInput,
                enabled = !saving,
                onValueChange = { keyIdInput = it },
                label = { Text(stringResource(R.string.muse_plugins_market_key_id_label)) },
                singleLine = true,
            )
            MuseTextField(
                value = publicKeyInput,
                enabled = !saving,
                onValueChange = { publicKeyInput = it },
                label = { Text(stringResource(R.string.muse_plugins_market_public_key_label)) },
                minLines = 2,
                maxLines = 4,
            )
            settingsError?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    // 回滚确认：回滚会重新校验历史副本的签名与内容摘要，失败不会改变当前版本。
    rollbackRequest?.let { (pluginId, version) ->
        MuseDialog(
            onDismissRequest = { rollbackRequest = null },
            title = stringResource(R.string.muse_plugins_rollback_title),
            content = {
                Text(
                    text = stringResource(R.string.muse_plugins_rollback_confirm, pluginId, version),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.muse_plugins_rollback_action, version),
            onConfirm = {
                if (rollbackRequest != (pluginId to version)) return@MuseDialog
                rollbackRequest = null
                scope.launch {
                    pluginManager.rollbackTo(pluginId, version)
                        .onSuccess {
                            externalPlugins = pluginManager.list()
                            MuseToast.show(localizedResources.getString(R.string.muse_plugins_rollback_done))
                        }
                        .onFailure { error ->
                            MuseToast.show(
                                error.message ?: localizedResources.getString(R.string.plugin_rollback_failed),
                                3500,
                            )
                        }
                }
            },
        )
    }

    // P0-9: 撤销发行者信任确认 — 撤销后该发行者的插件将被自动禁用,须再次明确信任才能恢复。
    revokePublisherId?.let { publisherId ->
        MuseDialog(
            onDismissRequest = { revokePublisherId = null },
            title = stringResource(R.string.muse_plugins_trust_revoke_title),
            content = {
                Text(
                    text = stringResource(R.string.muse_plugins_trust_revoke_confirm, publisherId),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.muse_plugins_trust_revoke_action),
            onConfirm = {
                if (revokePublisherId != publisherId) return@MuseDialog
                revokePublisherId = null
                scope.launch {
                    val message = try {
                        pluginManager.revokePublisher(publisherId)
                        R.string.muse_plugins_trust_revoke_done
                    } catch (error: PluginManager.PartialRevocation) {
                        R.string.plugin_revoke_partial
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Logger.w("PluginManagePage", "撤销发行者失败", error)
                        R.string.plugin_change_failed
                    }
                    externalPlugins = pluginManager.list()
                    MuseToast.show(localizedResources.getString(message))
                }
            },
        )
    }

    // 外部插件删除确认
    pendingDeleteExternal?.let { target ->
        MuseDialog(
            onDismissRequest = { pendingDeleteExternal = null },
            title = stringResource(R.string.provider_plugins_delete),
            content = {
                Text(
                    // ST-02: 点名 + 后果 + 可撤销(重新导入)
                    text = stringResource(R.string.provider_plugins_delete_confirm_named, target.name.ifBlank { target.id }),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.provider_plugins_delete),
            onConfirm = {
                if (pendingDeleteExternal != target) return@MuseDialog
                scope.launch {
                    pluginManager.uninstall(target.id).onFailure {
                        MuseToast.show(localizedResources.getString(R.string.muse_plugins_operation_failed, it.message.orEmpty()))
                    }
                    externalPlugins = pluginManager.list()
                }
                pendingDeleteExternal = null
            },
            destructive = true,
        )
    }
    // Provider 插件删除确认
    pendingDeleteProvider?.let { target ->
        var deleting by remember(target) { mutableStateOf(false) }
        MuseDialog(
            onDismissRequest = { if (!deleting) pendingDeleteProvider = null },
            confirmEnabled = !deleting,
            dismissText = if (deleting) null else stringResource(R.string.common_cancel),
            title = stringResource(R.string.provider_plugins_delete),
            content = {
                Text(
                    // ST-02: 点名 + 后果 + 可撤销(重新导入)
                    text = stringResource(R.string.provider_plugins_delete_confirm_named, target.displayName.ifBlank { target.id }),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.provider_plugins_delete),
            onConfirm = {
                if (deleting || pendingDeleteProvider != target) return@MuseDialog
                deleting = true
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { registry.unregister(target.id) } }
                        .onSuccess { if (pendingDeleteProvider == target) pendingDeleteProvider = null }
                        .onFailure {
                            deleting = false
                            MuseToast.show(localizedResources.getString(R.string.plugin_delete_failed))
                        }
                }
            },
            destructive = true,
        )
    }

    pendingSkill?.let { (uri, preview) ->
        MuseDialog(
            title = stringResource(R.string.connection_skills_title),
            content = { Text(preview.names.joinToString("\n")) },
            onDismissRequest = { pendingSkill = null },
            confirmText = stringResource(R.string.plugin_import_skills_action),
            onConfirm = {
                if (pendingSkill != (uri to preview)) return@MuseDialog
                pendingSkill = null
                scope.launch {
                    when (val result = skillImporter.importConfirmed(uri, preview)) {
                        is io.zer0.muse.data.skill.SkillPackageImporter.Outcome.Failed ->
                            importError = PluginImportError(result.reason)
                        is io.zer0.muse.data.skill.SkillPackageImporter.Outcome.Installed -> {
                            MuseToast.show(localizedResources.getString(R.string.skill_imported, result.skill.name))
                            onOpenSkills?.invoke()
                        }
                        is io.zer0.muse.data.skill.SkillPackageImporter.Outcome.InstalledGroup -> {
                            MuseToast.show(localizedResources.getString(R.string.skill_recipe_imported, result.skills.size))
                            onOpenSkills?.invoke()
                        }
                    }
                }
            },
        )
    }

    if (showSubmissionReviews) {
        PluginSubmissionReviewDialog(submissionReceipts, marketRepository) { showSubmissionReviews = false }
    }
    submissionPreview?.let { preview ->
        MuseDialog(
            onDismissRequest = { submissionPreview = null },
            title = stringResource(R.string.plugin_submission_preview_title),
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.tightGap)) {
                    Text(
                        text = stringResource(R.string.plugin_submission_state_draft),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = preview.name + " " + preview.version + " · " + preview.id,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = stringResource(R.string.plugin_submission_public_fields),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    preview.publicFields.forEach { (key, value) ->
                        if (value.isNotBlank()) {
                            Text(text = key + ": " + value, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    if (preview.warnings.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.plugin_submission_warnings),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        preview.warnings.forEach { warning ->
                            Text(text = "· " + warning, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            },
            confirmText = stringResource(R.string.plugin_submission_copy_open),
            onConfirm = {
                submissionPreview = null
                scope.launch {
                    resultOf {
                        submissionReceipts.recordDraft(preview)
                        val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
                        clipboard.setPrimaryClip(ClipData.newPlainText("plugin-submission", preview.toIssueBody()))
                        uriHandler.openUri("https://github.com/Zer0Qing/Mulin/issues/new?template=plugin-submission.yml")
                    }.onError { _, error ->
                        Logger.w("PluginMarket", "无法准备插件投稿", error)
                        submissionError = submissionStorageFailed
                    }
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { submissionPreview = null },
        )
    }
    submissionError?.let { message ->
        MuseDialog(
            onDismissRequest = { submissionError = null },
            title = stringResource(R.string.plugin_submission_failed),
            content = { Text(message, style = MaterialTheme.typography.bodyMedium) },
            confirmText = stringResource(R.string.common_confirm),
            onConfirm = { submissionError = null },
        )
    }
    if (submissionJob != null) {
        MuseDialog(
            onDismissRequest = ::cancelSubmission,
            title = stringResource(R.string.plugin_submission_precheck),
            content = { Text(stringResource(R.string.settings_backup_preview_reading)) },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = ::cancelSubmission,
        )
    }

    importError?.let { error ->
        MuseDialog(
            onDismissRequest = { importError = null },
            title = stringResource(error.title),
            content = {
                Text(
                    text = error.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.common_confirm),
            onConfirm = { importError = null },
        )
    }
}

private fun PluginCatalogEntry.matchesMarketQuery(query: String): Boolean =
    sequenceOf(name, id, description, publisherId).plus(capabilities.asSequence())
        .any { it.contains(query, ignoreCase = true) }

@Composable
internal fun rememberPluginPanel(plugin: PluginManager.InstalledPlugin, verified: Boolean, load: (String) -> String?): String? =
    remember(plugin, verified) {
        if (verified && plugin.enabled && plugin.installationConfirmed) load(plugin.id) else null
    }
