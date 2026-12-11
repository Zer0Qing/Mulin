package io.zer0.muse.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.muse.BuildConfig
import io.zer0.muse.R
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.provider.ProviderConnectionProbe
import io.zer0.muse.data.provider.ProviderProbeResult
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.data.routing.ModelCallRole
import io.zer0.muse.perf.MemoryBudget
import io.zer0.muse.ui.chat.usableProviderPresent
import io.zer0.muse.ui.common.feedback.MuseAlertDialog
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.findActivity
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseCompactTitleHeader
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.museSafeTopInsetPadding
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.update.UpdateCheckResult
import io.zer0.muse.update.UpdateChecker
import io.zer0.muse.update.UpdateNotifier
import io.zer0.muse.util.ShareIntentHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/** Keeps navigation above the scroll viewport so text stays clear of the back button. */
@Composable
fun SettingsSubPageScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    /** 搜索直达时先滚到的 item 下标(null 表示普通进组,保持顶部)。 */
    focusItemIndex: Int? = null,
    headerActions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
    itemSpacing: Dp = MuseSettingsSizes.groupGap,
    modifier: Modifier = Modifier,
    body: (@Composable () -> Unit)? = null,
    content: LazyListScope.() -> Unit = {},
) {
    val listState = rememberLazyListState()
    LaunchedEffect(focusItemIndex) {
        focusItemIndex?.let { listState.scrollToItem(it) }
    }

    io.zer0.muse.ui.common.surface.MusePageScaffold(
        modifier = modifier,
        topBar = {
            MuseCompactTitleHeader(
                title = title,
                onBack = onBack,
                modifier = Modifier.museSafeTopInsetPadding(),
                horizontalPadding = MuseSettingsSizes.horizontalPadding,
                titleMaxLines = SETTINGS_DIRECTORY_TITLE_LINES,
                actions = headerActions,
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
        enableAutoBackdrop = false,
    ) { innerPadding ->
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            // P1-4: Box 包裹 LazyColumn,Expanded 模式下用 contentAlignment 居中限宽后的列表。
            // P0: 先把窗口/父布局的有限高度传给唯一滚动容器,避免某些 Android 16 / ROM
            // edge-to-edge 测量路径把 LazyColumn 放在无界高度约束下,触发 Compose 的
            // "Vertically scrollable component was measured with an infinity maximum height"。
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = innerPadding.calculateTopPadding())
                    // 普通设置页只避让键盘和导航栏，不把 system gestures inset 叠加到整个滚动容器。
                    // OPPO 全面屏手势兼容层可能回报异常的横向手势区，导致页面看起来整体缩小。
                    .imePadding()
                    .navigationBarsPadding(),
                contentAlignment = Alignment.TopCenter,
            ) {
                val boundedHeight = boundedSettingsScrollHeight(
                    parentMaxHeight = maxHeight,
                    windowHeight = LocalConfiguration.current.screenHeightDp.dp,
                )
                if (body != null) {
                    Box(Modifier.fillMaxWidth().heightIn(max = boundedHeight)) { body() }
                    return@BoxWithConstraints
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = boundedHeight)
                        .testTag(SETTINGS_SCROLL_CONTAINER_TAG)
                        .padding(horizontal = MuseSettingsSizes.horizontalPadding),
                    contentPadding = PaddingValues(
                        // 保持 top 恒定，避免惯性滑动中途扩张顶部 padding 把末项顶回屏外。
                        top = 0.dp,
                        bottom = innerPadding.calculateBottomPadding() + MusePaddings.screen,
                    ),
                    verticalArrangement = Arrangement.spacedBy(itemSpacing),
                ) {
                    content()
                }
            }
        }
    }
}

/**
 * 返回设置页滚动容器的有限最大高度。
 *
 * 正常测量时优先使用父布局的 maxHeight；如果父布局传入无界约束(Compose 的
 * Infinity),回退到当前窗口高度，确保 LazyColumn 永远不会在无界高度下测量。
 */
internal const val SETTINGS_SCROLL_CONTAINER_TAG = "settings-scroll-container"

internal fun boundedSettingsScrollHeight(parentMaxHeight: Dp, windowHeight: Dp): Dp {
    val fallback = windowHeight.takeIf { it.value.isFinite() && it.value > 0f } ?: 1.dp
    return parentMaxHeight.takeIf { it.value.isFinite() && it.value > 0f } ?: fallback
}

/**
 * 二级页:模型与服务(供应商列表)
 *
 * v1.133: 拆分重构 — 只保留供应商列表。其他原内嵌 section 已拆为独立二级页:
 *  - [SettingsWebSearchPage] 联网搜索
 *  - [SettingsAsrPage] 语音识别 ASR
 *  - [SettingsMcpPage] MCP 服务器
 *  - [SettingsAssistantResourcesPage] 助手资源(收藏夹/世界书/快捷消息/模式注入/Skills/记忆开关)
 *  图像生成/视频生成配置已回收入供应商页(ImageGenSection/VideoGenSection)。
 *  用户画像入口已在顶级"通用"分组,无需在此重复。
 */
@Composable
fun SettingsModelPage(
    onBack: () -> Unit,
    onOpenProviderPicker: () -> Unit,
    /** v1.x: 语音识别引擎设置入口(供应商页 → ASR 页)。 */
    onOpenAsr: () -> Unit = {},
) {
    val settings: SettingsRepository = koinInject()
    // v1.48: h13 initialValue 用 null,首次进入显示加载态而非闪空状态
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = null)
    val visibleProviders = providers?.filterNot { it.hiddenFromSettings }
    val activeProviderId by settings.activeProviderIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val sheet: ProviderEditorSelectionState = viewModel(key = "settings-provider-selection")
    var editingConfig by sheet::config
    var isNewProvider by sheet::isNew
    var isFromPreset by sheet::fromPreset
    var beginDefaultSelection by remember { mutableStateOf(false) }
    // v1.97: 扫描二维码导入 Provider
    var showQrScanDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current

    // v1.133: 供应商批量健康检测状态(列表头部"全部检测"按钮触发)
    //  - testStatuses: 按 provider.id 索引的单测状态(Testing / Success(latency) / Failed(error))
    //  - isTestingAllProviders: 全局检测进行中(用于禁用按钮 + 显示头部转圈)
    // 用 mutableStateMapOf 而非 mutableStateOf<Map> 是为了让并发 async 各自更新自己的 key,
    // 避免读-改-写竞态丢失(每条 async 完成后独立 set 自己的 key,SnapshotStateMap 保证原子)。
    val providerTestStatuses = remember {
        mutableStateMapOf<String, ProviderTestStatus>().apply {
            ModelCallHealthStore.entries.value.values
                .filter { it.role == ModelCallRole.PROVIDER_TEST.name }
                .mapNotNull { ModelCallHealthStore.providerTestSummary(it.providerId) }
                .forEach { record ->
                    val failed = (record.lastFailureAt ?: Long.MIN_VALUE) >= (record.lastSuccessAt ?: Long.MIN_VALUE)
                    if (failed) {
                        put(
                            record.providerId,
                            ProviderTestStatus.Failed(
                                record.lastErrorText ?: record.lastErrorKind
                                    ?: context.getString(R.string.settings_provider_test_error_failed, ""),
                            ),
                        )
                    } else {
                        put(
                            record.providerId,
                            ProviderTestStatus.Success(
                                latencyMs = record.lastLatencyMs ?: 0L,
                                modelCount = record.lastModelCount ?: 0,
                                checkedBy = if (record.lastCheckKind == "CHAT") ProviderCheckKind.CHAT else ProviderCheckKind.LIST,
                            ),
                        )
                    }
                }
        }
    }
    var isTestingAllProviders by remember { mutableStateOf(false) }

    // v1.133: "全部检测" — 并发测试所有已配置供应商,各 provider 独立显示 loading/结果
    //  - 复用 ProviderEditPage.testConnection 的轻量测试逻辑(只调 /models 端点,不发真实 chat)
    //  - 协程并发:async + awaitAll,每个 async 独立更新自己的状态(支持快慢 provider 异步完成)
    //  - 错误分级复用 settings_provider_test_error_* 字符串,保持与单测一致
    val onTestAllProviders: () -> Unit = {
        val list = visibleProviders
        when {
            // 正在检测中或列表未加载完成,忽略重复触发
            isTestingAllProviders || list == null -> Unit
            list.isEmpty() -> {
                io.zer0.muse.ui.common.feedback.MuseToast.show(
                    context.getString(R.string.settings_provider_test_all_no_providers),
                )
            }
            else -> {
                scope.launch {
                    isTestingAllProviders = true
                    // 重置:所有 provider 标记为 Testing
                    providerTestStatuses.clear()
                    list.forEach { providerTestStatuses[it.id] = ProviderTestStatus.Testing }
                    // 并发测试:每个 provider 一个 async,完成后独立更新状态
                    coroutineScope {
                        list.map { config ->
                            async(Dispatchers.IO) {
                                val status: ProviderTestStatus = if (!config.enabled || !config.hasProviderCredentials()) {
                                    ProviderTestStatus.Failed(
                                        context.getString(if (config.enabled) R.string.settings_provider_test_skip_no_key else R.string.settings_provider_status_disabled),
                                    )
                                } else {
                                    val start = System.currentTimeMillis()
                                    // 只读 /models，不发 chat；批量检测默认不应产生 token 费用。
                                    val result = ProviderConnectionProbe().checkLight(config)
                                    val latency = System.currentTimeMillis() - start
                                    val probeModelId = config.models.firstOrNull()?.id ?: "*"
                                    when (result) {
                                        is ProviderProbeResult.Listed -> {
                                            ModelCallHealthStore.recordSuccess(
                                                providerId = config.id,
                                                modelId = probeModelId,
                                                role = ModelCallRole.PROVIDER_TEST,
                                                latencyMs = latency,
                                                modelCount = result.count,
                                                checkKind = "LIST",
                                            )
                                            ProviderTestStatus.Success(
                                                latencyMs = latency,
                                                modelCount = result.count,
                                                checkedBy = ProviderCheckKind.LIST,
                                            )
                                        }
                                        is ProviderProbeResult.Failed -> {
                                            val message = context.getString(result.reason.messageRes())
                                            ModelCallHealthStore.recordFailure(
                                                providerId = config.id,
                                                modelId = probeModelId,
                                                role = ModelCallRole.PROVIDER_TEST,
                                                errorKind = result.reason.name,
                                                errorText = message,
                                                latencyMs = latency,
                                                checkKind = "LIST",
                                            )
                                            ProviderTestStatus.Failed(message)
                                        }
                                        is ProviderProbeResult.Replied,
                                        is ProviderProbeResult.Alternative,
                                        -> ProviderTestStatus.Success(
                                            latencyMs = latency,
                                            modelCount = config.models.size,
                                            checkedBy = ProviderCheckKind.CHAT,
                                        )
                                    }
                                }
                                // 单条完成 — 独立更新自己的 key(原子,无竞态)
                                providerTestStatuses[config.id] = status
                            }
                        }.awaitAll()
                    }
                    isTestingAllProviders = false
                    // 汇总:成功 / 失败计数,Toast 通知用户最终结果
                    val successCount = providerTestStatuses.values.count { it is ProviderTestStatus.Success }
                    val failedCount = providerTestStatuses.values.count { it is ProviderTestStatus.Failed }
                    io.zer0.muse.ui.common.feedback.MuseToast.show(
                        context.getString(R.string.settings_provider_test_all_done, successCount, failedCount),
                    )
                }
            }
        }
    }

    // v1.97: 扫描二维码弹窗
    if (showQrScanDialog) {
        io.zer0.muse.ui.qrcode.QrCodeScanDialog(
            onDismiss = { showQrScanDialog = false },
            onResult = { content ->
                showQrScanDialog = false
                val provider = io.zer0.muse.ui.qrcode.QrCodeGenerator.parseProviderQr(content)
                if (provider != null) {
                    // 生成新 id 避免与原配置冲突,把 models 的 providerId 也一并更新。
                    // 用 UUID 而非时间戳 —— 预设/二维码连续导入时同毫秒会撞 id。
                    val newId = "provider-" + java.util.UUID.randomUUID()
                    val imported = provider.copy(
                        id = newId,
                        builtIn = false,
                        models = provider.models.map { it.copy(providerId = newId) },
                    )
                    scope.launch {
                        settings.addProvider(imported)
                        io.zer0.muse.ui.common.feedback.MuseToast.show(
                            context.getString(R.string.qr_import_success, imported.displayName),
                        )
                    }
                } else {
                    io.zer0.muse.ui.common.feedback.MuseToast.show(
                        context.getString(R.string.qr_import_invalid),
                    )
                }
            },
        )
    }

    // v1.35: 编辑供应商时直接渲染全屏页面(不用 Dialog,避免系统导航栏遮挡底部按钮)
    // v2.6.1: 用 key(config.id) 包裹 —— ProviderEditPage 内部大量 rememberSaveable
    // 默认按组合位置保存/恢复,连续编辑不同供应商时会把上一个供应商的 apiKey 等
    // 状态带到下一个(用户实测:测试连接报旧密钥里的非 ASCII 字符)。按配置 id 分隔后,
    // 切换编辑对象会重建该子树的全部状态,不再残留。
    ProviderEditorMotionHost(
        provider = editingConfig,
        editor = { config ->
            key(config.id) {
                ProviderEditPage(
                    config = config,
                    isNew = isNewProvider,
                    isFromPreset = isFromPreset,
                    isActive = !isNewProvider && config.id == activeProviderId,
                    beginDefaultSelection = beginDefaultSelection,
                    settings = settings,
                    onDismiss = { editingConfig = null },
                    onDelete = {
                        scope.launch {
                            settings.deleteProvider(config.id)
                            editingConfig = null
                        }
                    },
                )
            }
        },
    ) {
        SettingsSubPageScaffold(
            title = stringResource(R.string.common_provider),
            onBack = onBack,
            headerActions = {
                io.zer0.muse.ui.common.navigation.MuseTopBarIconButton(
                    icon = MuseIcons.qrcode,
                    contentDescription = stringResource(R.string.qr_scan_btn),
                    onClick = { showQrScanDialog = true },
                    solid = true,
                )
                io.zer0.muse.ui.common.navigation.MuseTopBarIconButton(
                    icon = MuseIcons.plus,
                    contentDescription = stringResource(R.string.settings_provider_add),
                    onClick = onOpenProviderPicker,
                    solid = true,
                )
            },
        ) {
            val providersList = visibleProviders
            if (providersList == null) {
                // v1.48: h13 首次加载显示居中加载指示器,避免 providers 列表闪空状态
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 64.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        MuseSpinner()
                    }
                }
            } else {
                // Provider 列表(同包 internal LazyListScope 扩展,直接调用)
                providerListSection(
                    providers = providersList,
                    hasUsableProvider = usableProviderPresent(providers.orEmpty()),
                    activeProviderId = activeProviderId,
                    onActivate = { id ->
                        editingConfig = providersList.firstOrNull { it.id == id }
                        isNewProvider = false
                        isFromPreset = false
                        beginDefaultSelection = true
                    },
                    onEdit = { config ->
                        editingConfig = config
                        isNewProvider = false
                        isFromPreset = false
                        beginDefaultSelection = false
                    },
                    onDelete = { id ->
                        scope.launch {
                            settings.deleteProvider(id)
                        }
                    },
                    onAddProvider = onOpenProviderPicker,
                    onScanQr = { showQrScanDialog = true },
                    testStatuses = providerTestStatuses,
                    isTestingAll = isTestingAllProviders,
                    onTestAll = onTestAllProviders,
                )
            }
        }
    }
}

/** 二级页：生图与生视频模型供应商配置（与创作台分离）。 */
@Composable
fun SettingsMediaGenPage(onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val scope = rememberCoroutineScope()
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_media_gen_models_title),
        onBack = onBack,
    ) {
        item(key = "media_gen_image") { ImageGenSection(settings = settings, scope = scope) }
        item(key = "media_gen_video") { VideoGenSection(settings = settings, scope = scope) }
    }
}

/**
 * v1.133: 二级页 — 联网搜索(从 SettingsModelPage 拆出)。
 *
 * 仅渲染 [WebSearchSection],让"模型与服务"页只保留供应商列表。
 */
@Composable
fun SettingsWebSearchPage(onBack: () -> Unit, onOpenProviderList: () -> Unit = {}) {
    val settings: SettingsRepository = koinInject()
    val webSearchConfig by settings.webSearchConfigFlow.collectAsStateWithLifecycle(
        initialValue = io.zer0.muse.web.WebSearchConfig(),
    )
    SettingsSubPageScaffold(title = stringResource(R.string.settings_web_search_section), onBack = onBack) {
        item {
            WebSearchSection(
                webSearchConfig = webSearchConfig,
                settings = settings,
                onOpenProviderList = onOpenProviderList,
            )
        }
    }
}

/**
 * v1.133: 二级页 — 助手资源(从 SettingsModelPage 拆出)。
 *
 * 容纳 [AssistantEntriesSection]:助手管理 / 收藏夹 / 世界书 / 快捷消息 / 模式注入 / Skills / 长期记忆开关。
 * 让"模型与服务"页只保留供应商列表。
 */
@Composable
fun SettingsAssistantResourcesPage(
    onBack: () -> Unit,
    onOpenAssistants: () -> Unit = {},
    onOpenFavorites: () -> Unit = {},
    onOpenLorebooks: () -> Unit = {},
    onOpenWorldbook: () -> Unit = {},
    onOpenQuickMessages: () -> Unit = {},
    onOpenPromptInjections: () -> Unit = {},
    onOpenPromptTemplates: (() -> Unit)? = null,
    onOpenSkills: () -> Unit = {},
) {
    SettingsSubPageScaffold(title = stringResource(R.string.settings_assistant_resources_title), onBack = onBack) {
        item {
            AssistantEntriesSection(
                onOpenAssistants = onOpenAssistants,
                onOpenFavorites = onOpenFavorites,
                onOpenLorebooks = onOpenLorebooks,
                onOpenWorldbook = onOpenWorldbook,
                onOpenQuickMessages = onOpenQuickMessages,
                onOpenPromptInjections = onOpenPromptInjections,
                onOpenPromptTemplates = onOpenPromptTemplates,
                onOpenSkills = onOpenSkills,
            )
        }
    }
}

/**
 * v1.133: 二级页 — 语音识别 ASR(从 SettingsModelPage 拆出)。
 */
@Composable
fun SettingsAsrPage(onBack: () -> Unit, onOpenProviderSettings: () -> Unit = {}, onOpenLocalModel: () -> Unit = {}) {
    val settings: SettingsRepository = koinInject()
    val asrConfig by settings.asrConfigFlow.collectAsStateWithLifecycle(
        initialValue = io.zer0.muse.asr.AsrConfig(),
    )
    SettingsSubPageScaffold(title = stringResource(R.string.section_asr), onBack = onBack) {
        item {
            AsrSection(
                asrConfig = asrConfig,
                settings = settings,
                onOpenProviderSettings = onOpenProviderSettings,
                onOpenLocalModel = onOpenLocalModel,
            )
        }
    }
}

/**
 * v1.133: 二级页 — MCP 服务器(从 SettingsModelPage 拆出)。
 */
@Composable
fun SettingsMcpPage(
    onBack: () -> Unit,
    onOpenRuntime: () -> Unit,
    onOpenChatDraft: (String, String) -> Unit,
    focusServerId: String? = null,
    onOpenMarket: () -> Unit,
) {
    var openAddTrigger by remember { mutableIntStateOf(0) }
    SettingsSubPageScaffold(
        title = stringResource(R.string.section_mcp),
        onBack = onBack,
        headerActions = {
            MuseTactileButton(
                icon = MuseIcons.plus,
                onClick = { openAddTrigger++ },
                contentDescription = stringResource(R.string.settings_mcp_add_action),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        },
    ) {
        item(key = "mcp_market") {
            CardGroup {
                navigationItem(
                    key = "browse_mcp_market",
                    title = stringResource(R.string.mcp_market_title),
                    onClick = onOpenMarket,
                )
            }
        }
        item(key = "mcp_section") {
            McpSection(openAddTrigger, focusServerId, onOpenRuntime, onOpenChatDraft)
        }
    }
}

/**
 * 二级页：数据与备份。
 *
 * 云备份配置通过独立的 CloudBackupPage 管理；本页保留状态、上传/恢复和自动同步快捷入口。
 */
@Composable
fun SettingsDataPage(
    onBack: () -> Unit,
    onOpenCloudBackup: (Boolean) -> Unit = {},
) {
    val settings: SettingsRepository = koinInject()
    val sessionRepository: io.zer0.muse.data.session.SessionRepository = koinInject()
    val backupService: io.zer0.muse.backup.BackupService = koinInject()
    val sessionCount by sessionRepository.observeSessionCount().collectAsStateWithLifecycle(initialValue = 0)
    val messageCount by sessionRepository.observeMessageCount().collectAsStateWithLifecycle(initialValue = 0)

    SettingsSubPageScaffold(title = stringResource(R.string.settings_sub_data_backup), onBack = onBack) {
        item(key = "backup_scope") {
            Text(
                text = stringResource(R.string.backup_portable_scope),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item(key = "data_backup") {
            BackupSection(
                sessionCount = sessionCount,
                messageCount = messageCount,
                backupService = backupService,
                settings = settings,
                sessionRepository = sessionRepository,
                autoBackupLogDao = koinInject(),
                onOpenCloudBackup = onOpenCloudBackup,
            )
        }
    }
}

/**
 * 二级页:关于
 * AboutSection 原为 private,此处内联重写(版本号 + 开源许可入口)。
 *
 * P3-14:新增"反馈"入口 — 调起邮件 Intent(预填收件地址/主题/设备信息),无邮件应用时
 *       fallback 到复制反馈内容到剪贴板 + Toast 提示。
 * P3-15:新增"检查更新"按钮 — 异步请求 GitHub Releases API,与本地 versionName 比较,
 *       有新版本用 MuseDialog 提示(确认后浏览器打开 release 页),最新用 MuseAlertDialog 提示,
 *       网络错误用 Toast 提示。
 */
@Composable
fun SettingsAboutPage(
    onBack: () -> Unit,
    onOpenLicenses: () -> Unit = {},
    onOpenAuthorSupport: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onOpenCrashReport: () -> Unit = {},
) {
    val context = LocalContext.current
    val settings: SettingsRepository = koinInject()
    val updateNotifier: UpdateNotifier = koinInject()
    val scope = rememberCoroutineScope()
    val updateCheckEnabled by settings.updateCheckEnabledFlow.collectAsStateWithLifecycle(initialValue = true)
    val versionName = remember {
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0),
                ).versionName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }
        }.getOrNull() ?: "0.26"
    }
    val versionCode = remember {
        runCatching {
            val packageInfo = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            // 用 PackageInfoCompat.getLongVersionCode 替代 PackageInfo.longVersionCode
            // (longVersionCode 字段需 API 28,但 minSdk=26;PackageInfoCompat 内部做版本兼容)
            PackageInfoCompat.getLongVersionCode(packageInfo)
        }.getOrNull() ?: 26L
    }

    // 两个手动更新入口共用同一个 notifier，确保首页 Banner 缓存、通知与检查结果口径一致。
    var checking by remember { mutableStateOf(false) }
    var newVersion by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }
    var upToDate by remember { mutableStateOf(false) }

    SettingsSubPageScaffold(title = stringResource(R.string.section_about), onBack = onBack) {
        item(key = "about_app_info") {
            CardGroup(title = { Text(stringResource(R.string.settings_about_app_info)) }) {
                content(key = "app_info_body") {
                    Column(
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                    ) {
                        SettingsBrandMark(Modifier.size(MuseIconSizes.iconEmpty))
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = stringResource(R.string.settings_about_version_full, versionName, versionCode),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "Build: ${if (BuildConfig.DEBUG) "debug" else "release"}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                R.string.settings_about_memory_limit,
                                MemoryBudget.heapMaxMb,
                                if (MemoryBudget.isLowHeap) {
                                    stringResource(R.string.settings_about_memory_low_heap)
                                } else {
                                    stringResource(R.string.settings_about_memory_normal_heap)
                                },
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item(key = "about_contributors") {
            CardGroup(title = { Text(stringResource(R.string.settings_about_contributors)) }) {
                item(
                    key = "contributor_jose",
                    headlineContent = { Text("joselofarias-byte") },
                    supportingContent = {
                        Text(
                            stringResource(
                                R.string.settings_about_contributors_subtitle,
                                "José Luis Farías",
                            ),
                        )
                    },
                )
            }
        }
        item(key = "about_feedback") {
            CardGroup(title = { Text(stringResource(R.string.settings_about_feedback_section)) }) {
                navigationItem(
                    key = "feedback_email",
                    title = stringResource(R.string.settings_about_feedback),
                    onClick = { sendFeedback(context, versionName) },
                )
                navigationItem(
                    key = "feedback_qq",
                    title = stringResource(R.string.settings_about_join_qq_group),
                    onClick = { openQQGroup(context) },
                )
                navigationItem(
                    key = "author_support",
                    title = stringResource(R.string.author_support_title),
                    onClick = onOpenAuthorSupport,
                )
            }
        }
        item(key = "about_update") {
            CardGroup(title = { Text(stringResource(R.string.settings_about_update_section)) }) {
                item(
                    key = "check_update",
                    onClick = if (!checking) {
                        {
                            checking = true
                            scope.launch {
                                val result = try {
                                    updateNotifier.checkManually(context)
                                } finally {
                                    checking = false
                                }
                                when (result) {
                                    is UpdateCheckResult.NewVersion -> newVersion = result.release
                                    UpdateCheckResult.UpToDate -> upToDate = true
                                    is UpdateCheckResult.Failed -> MuseToast.show(
                                        context.getString(R.string.settings_about_update_check_failed, result.message),
                                    )
                                    UpdateCheckResult.Skipped -> Unit
                                }
                            }
                        }
                    } else {
                        null
                    },
                    headlineContent = { Text(stringResource(R.string.settings_about_check_update)) },
                    trailingContent = {
                        if (checking) {
                            MuseSpinner(size = MuseIconSizes.iconMedium)
                        } else {
                            ChevronRight()
                        }
                    },
                )
                switchItem(
                    key = "auto_update",
                    title = stringResource(R.string.settings_about_auto_update),
                    checked = updateCheckEnabled,
                    onCheckedChange = { v -> scope.launch { settings.saveUpdateCheckEnabled(v) } },
                )
            }
        }
        item(key = "about_legal") {
            CardGroup(title = { Text(stringResource(R.string.settings_about_legal_section)) }) {
                navigationItem(
                    key = "oss_licenses",
                    title = stringResource(R.string.about_oss_licenses),
                    onClick = onOpenLicenses,
                )
            }
        }
        item(key = "about_repo") {
            CardGroup(title = { Text(stringResource(R.string.settings_about_repo_section)) }) {
                navigationItem(
                    key = "repo_home",
                    title = stringResource(R.string.settings_about_repo_home),
                    onClick = { openUrl(context, "https://github.com/Zer0Qing/Muse") },
                )
                navigationItem(
                    key = "repo_star",
                    title = stringResource(R.string.settings_about_star),
                    onClick = { openUrl(context, "https://github.com/Zer0Qing/Muse") },
                )
                navigationItem(
                    key = "repo_issues",
                    title = stringResource(R.string.settings_about_issues),
                    onClick = { openUrl(context, "https://github.com/Zer0Qing/Muse/issues") },
                )
            }
        }
    }

    // P3-15: 发现新版本弹窗 — 确认后用浏览器打开官网下载页
    newVersion?.let { version ->
        MuseDialog(
            onDismissRequest = { newVersion = null },
            title = stringResource(R.string.settings_about_new_version_title),
            content = {
                Text(
                    text = stringResource(R.string.settings_about_new_version_desc, version.tagName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            },
            confirmText = stringResource(R.string.settings_about_download),
            onConfirm = {
                val browserIntent = Intent(Intent.ACTION_VIEW, Uri.parse(UpdateNotifier.OFFICIAL_DOWNLOAD_PAGE))
                runCatching { context.startActivity(browserIntent) }
                newVersion = null
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { newVersion = null },
        )
    }

    // P3-15: 已是最新版本提示
    if (upToDate) {
        MuseAlertDialog(
            onDismissRequest = { upToDate = false },
            title = stringResource(R.string.settings_about_check_update),
            message = stringResource(R.string.settings_about_up_to_date),
            confirmText = stringResource(R.string.common_got_it),
        )
    }
}

/**
 * v1.119: 打开外部 URL — 用 ACTION_VIEW 启动浏览器,失败时 Toast 提示。
 */
private fun openUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        if (intent.resolveActivity(context.packageManager) == null) {
            error("No activity can handle URL")
        }
        context.startActivity(intent)
    }.onFailure {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(
            ClipData.newPlainText(context.getString(R.string.settings_about_repo_home), url),
        )
        MuseToast.show(context.getString(R.string.settings_about_url_copied))
    }
}

/**
 * 打开 QQ 群卡片;未安装 QQ 时把群号复制到剪贴板并提示。
 */
private fun openQQGroup(context: Context) {
    val uri = Uri.parse(
        "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=905451314" +
            "&card_type=group&source=external&jump_from=webapi",
    )
    val intent = Intent(Intent.ACTION_VIEW, uri).apply {
        setPackage("com.tencent.mobileqq")
        if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching {
        if (intent.resolveActivity(context.packageManager) == null) {
            error("QQ is not installed")
        }
        context.startActivity(intent)
    }.onFailure {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(
            ClipData.newPlainText(
                context.getString(R.string.settings_about_join_qq_group),
                "905451314",
            ),
        )
        MuseToast.show(context.getString(R.string.settings_about_qq_not_installed))
    }
}

/**
 * P3-14: 发送反馈 — 调起邮件 Intent 预填收件地址/主题/设备信息,
 * 无邮件应用时 fallback 到复制反馈内容到剪贴板 + Toast 提示。
 */
private fun sendFeedback(context: Context, versionName: String) {
    val deviceInfo = buildString {
        appendLine(
            context.getString(
                R.string.settings_feedback_android_version,
                android.os.Build.VERSION.RELEASE,
                android.os.Build.VERSION.SDK_INT,
            ),
        )
        appendLine(context.getString(R.string.settings_feedback_device_model, android.os.Build.MANUFACTURER, android.os.Build.MODEL))
        appendLine(context.getString(R.string.settings_feedback_app_version, versionName))
    }
    val intent = Intent(Intent.ACTION_SENDTO).apply {
        data = Uri.parse("mailto:")
        putExtra(Intent.EXTRA_EMAIL, arrayOf("2119280571@qq.com"))
        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.settings_feedback_subject))
        putExtra(Intent.EXTRA_TEXT, deviceInfo)
    }
    // 崩溃修复: 非 Activity context 需 NEW_TASK,统一走安全方法
    runCatching {
        io.zer0.muse.util.ShareIntentHelper.startChooserSafely(
            context,
            intent,
            context.getString(R.string.settings_feedback_chooser_title),
        )
    }.onFailure {
        // 无邮件应用:fallback 到剪贴板
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val feedbackText = buildString {
            appendLine(context.getString(R.string.settings_feedback_recipient))
            appendLine(context.getString(R.string.settings_feedback_subject_label))
            appendLine()
            appendLine(deviceInfo)
        }
        clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.settings_feedback_subject), feedbackText))
        MuseToast.show(context.getString(R.string.settings_feedback_no_email_app), 3500)
    }
}
