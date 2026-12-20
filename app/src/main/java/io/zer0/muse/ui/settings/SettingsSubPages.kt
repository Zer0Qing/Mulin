package io.zer0.muse.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.common.resultOf
import io.zer0.muse.BuildConfig
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.provider.ProviderConnectionProbe
import io.zer0.muse.data.provider.ProviderProbeResult
import io.zer0.muse.data.provider.canCheckTextReply
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.data.routing.ModelCallRole
import io.zer0.muse.ui.chat.usableProviderPresent
import io.zer0.muse.ui.common.feedback.MuseAlertDialog
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.navigation.MuseCompactTitleHeader
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.museSafeTopInsetPadding
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.update.UpdateCheckResult
import io.zer0.muse.update.UpdateChecker
import io.zer0.muse.update.UpdateNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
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
    titleMaxLines: Int = SETTINGS_DIRECTORY_TITLE_LINES,
    titleModifier: Modifier = Modifier,
    initialItemIndex: Int = 0,
    bodyInteractions: InteractionSource? = null,
    content: LazyListScope.() -> Unit = {},
) {
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = focusItemIndex ?: initialItemIndex,
    )

    var lastFocusIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(focusItemIndex) {
        // A target may appear after loading or expanding. Returning from a child keeps the saved scroll.
        if (focusItemIndex != null && lastFocusIndex != focusItemIndex) {
            listState.scrollToItem(focusItemIndex)
            lastFocusIndex = focusItemIndex
        }
    }
    io.zer0.muse.ui.common.surface.MusePageScaffold(
        modifier = modifier,
        topBar = {
            MuseCompactTitleHeader(
                title = title,
                onBack = onBack,
                modifier = Modifier.museSafeTopInsetPadding(),
                horizontalPadding = MuseSettingsSizes.horizontalPadding,
                titleMaxLines = titleMaxLines,
                titleModifier = titleModifier,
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
                    val viewport = constraints
                    Box(Modifier.fillMaxWidth().heightIn(max = boundedHeight)) {
                        if (bodyInteractions == null) {
                            body()
                        } else {
                            SettingsSearchViewport(bodyInteractions, viewport.maxWidth, viewport.maxHeight, content = body)
                        }
                    }
                    return@BoxWithConstraints
                }
                SettingsSearchViewport(
                    listState.interactionSource,
                    constraints.maxWidth,
                    constraints.maxHeight,
                    focusItemIndex ?: lastFocusIndex,
                ) {
                    val searchContent = rememberSearchListContent(listState, content)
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
                        searchContent()
                    }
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
    onOpenLocalModels: (() -> Unit)? = null,
) {
    val findingKey = LocalSettingsSearchFocus.current == SettingsSearchFocus.ApiKey
    val settings: SettingsRepository = koinInject()
    val toolPkgProviders: io.zer0.muse.data.plugin.ToolPkgProviderService = koinInject()
    // v1.48: h13 initialValue 用 null,首次进入显示加载态而非闪空状态
    val snapshot by settings.providerManagementFlow.collectAsStateWithLifecycle(initialValue = null)
    val providers = snapshot?.first
    val unreadable = snapshot?.second == true
    val visibleProviders = providers?.filterNot { it.hiddenFromSettings }
    val activeProviderId by settings.activeProviderIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    val sheet: ProviderEditorSelectionState = viewModel(key = "settings-provider-selection")
    var editingConfig by sheet::config
    var isNewProvider by sheet::isNew
    var isFromPreset by sheet::fromPreset
    var beginDefaultSelection by remember { mutableStateOf(false) }
    var showToolPkgPicker by remember { mutableStateOf(false) }
    // v1.97: 扫描二维码导入 Provider
    var showQrScanDialog by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current

    // v1.133: 供应商批量健康检测状态(列表头部"全部检测"按钮触发)
    //  - testStatuses: 按 provider.id 索引的单测状态(Testing / Success(latency) / Failed(error))
    //  - isTestingAllProviders: 全局检测进行中(用于禁用按钮 + 显示头部转圈)
    // 用 mutableStateMapOf 而非 mutableStateOf<Map> 是为了让并发 async 各自更新自己的 key,
    // 避免读-改-写竞态丢失(每条 async 完成后独立 set 自己的 key,SnapshotStateMap 保证原子)。
    val healthEntries by ModelCallHealthStore.entries.collectAsStateWithLifecycle()
    val savedStatuses = remember(healthEntries, visibleProviders) {
        mutableStateMapOf<String, ProviderTestStatus>().apply {
            healthEntries.values
                .filter { record ->
                    record.role == ModelCallRole.PROVIDER_TEST.name &&
                        visibleProviders?.any { it.id == record.providerId && it.enabled && it.hasProviderCredentials() } == true
                }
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
    val deletions = remember { mutableStateMapOf<String, Int>() }
    val deletionNotices = remember { mutableStateMapOf<String, Pair<String, Int>>() }
    deletionNotices.entries.firstOrNull()?.let { (id, notice) ->
        val closeNotice: () -> Unit = { deletionNotices.remove(id) }
        MuseDialog(
            title = notice.first,
            content = { Text(stringResource(notice.second), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }) },
            onDismissRequest = closeNotice,
            confirmText = stringResource(R.string.common_close),
            onConfirm = closeNotice,
            dismissText = null,
        )
    }
    val providerTestStatuses = remember(visibleProviders) { mutableStateMapOf<String, ProviderTestStatus>() }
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
                isTestingAllProviders = true
                scope.launch {
                    try {
                        providerTestStatuses.clear()
                        val revisions = list.associate { it.id to ModelCallHealthStore.revision(it.id) }
                        list.forEach { providerTestStatuses[it.id] = ProviderTestStatus.Testing }
                        val results = coroutineScope {
                            list.map { config ->
                                async {
                                    val status = runProviderListCheck(config, revisions.getValue(config.id)) { reason ->
                                        context.getString(reason.messageRes())
                                    }
                                    providerTestStatuses[config.id] = status
                                    status
                                }
                            }.awaitAll()
                        }
                        MuseToast.show(
                            context.getString(
                                R.string.provider_bulk_results,
                                results.count { it is ProviderTestStatus.Success },
                                results.count { it is ProviderTestStatus.Failed },
                                results.count { it is ProviderTestStatus.Skipped },
                            ),
                        )
                    } finally {
                        isTestingAllProviders = false
                    }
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
                    val imported = provider.asQrImport()
                    scope.launch {
                        resultOf { settings.addProvider(imported) }
                            .onSuccess { MuseToast.show(context.getString(R.string.qr_import_success, imported.displayName)) }
                            .onError { _, cause ->
                                MuseToast.show(context.getString(providerWriteError(cause, R.string.common_save_failed)))
                            }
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
    if (showToolPkgPicker) {
        ToolPkgProviderPicker(onBack = { showToolPkgPicker = false }) { registration ->
            val existing = providers?.firstOrNull { it.id == registration.routeId }
            editingConfig = existing ?: registration.draft()
            isNewProvider = existing == null
            isFromPreset = false
            beginDefaultSelection = false
            showToolPkgPicker = false
        }
        return
    }
    ProviderEditorMotionHost(
        provider = editingConfig,
        editor = { config ->
            key(config.id) {
                if (config.toolPkg != null) {
                    ToolPkgProviderEditor(config, isNewProvider, beginDefaultSelection, settings) { editingConfig = null }
                } else {
                    ProviderEditPage(
                        config = config,
                        isNew = isNewProvider,
                        isFromPreset = isFromPreset,
                        isActive = !isNewProvider && config.id == activeProviderId,
                        beginDefaultSelection = beginDefaultSelection,
                        settings = settings,
                        onDismiss = { editingConfig = null },
                        onDelete = { editingConfig = null },
                    )
                }
            }
        },
    ) {
        SettingsSubPageScaffold(
            title = stringResource(R.string.settings_paper_providers),
            onBack = onBack,
            headerActions = {
                io.zer0.muse.ui.common.navigation.MuseTopBarIconButton(
                    icon = MuseIcons.qrcode,
                    contentDescription = stringResource(R.string.qr_image_scan_action),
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
            if (unreadable) {
                item(key = "providers_unreadable") {
                    io.zer0.muse.ui.common.state.MuseErrorStateBox(
                        message = stringResource(R.string.provider_storage_unreadable),
                    )
                }
            } else if (providersList == null) {
                item(key = "providers_loading") { MuseLoadingState() }
            } else {
                if (findingKey) {
                    item(key = "provider_search_guide") {
                        Text(
                            stringResource(R.string.settings141_search_provider_hint),
                            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ApiKey).padding(MusePaddings.cardInner),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
                providerListSection(
                    providers = providersList,
                    hasUsableProvider = usableProviderPresent(providers.orEmpty()),
                    activeProviderId = activeProviderId,
                    onActivate = { id ->
                        editingConfig = providersList.firstOrNull { it.id == id }
                        isNewProvider = false
                        isFromPreset = false
                        val selected = editingConfig
                        beginDefaultSelection = selected?.enabled == true && selected.models.any {
                            it.canCheckTextReply() && selected.hasProviderCredentials(it.id)
                        }
                        if (!beginDefaultSelection) {
                            MuseToast.show(
                                context.getString(
                                    if (selected?.enabled == false) {
                                        R.string.settings_speech_follow_reason_provider_disabled
                                    } else {
                                        R.string.settings_agent_no_models_hint
                                    },
                                ),
                            )
                        }
                    },
                    onEdit = { config ->
                        editingConfig = config
                        isNewProvider = false
                        isFromPreset = false
                        beginDefaultSelection = false
                    },
                    deletions = deletions,
                    onDelete = delete@{ id ->
                        if (deletions[id] == R.string.account_loading) return@delete
                        val target = providersList.firstOrNull { it.id == id } ?: return@delete
                        deletionNotices.remove(id)
                        deletions[id] = R.string.account_loading
                        scope.launch {
                            val error = removeProviderOnce(
                                presence = {
                                    val (current, failed) = settings.providerManagementFlow.first()
                                    when {
                                        failed -> ProviderPresence.UNKNOWN
                                        target in current -> ProviderPresence.SAME
                                        current.none { it.id == id } -> ProviderPresence.ABSENT
                                        else -> ProviderPresence.UNKNOWN
                                    }
                                },
                                revoke = if (target.toolPkg != null) ({ toolPkgProviders.revoke(target) }) else null,
                                remove = { settings.deleteProvider(id) },
                            )
                            deletions.remove(id)
                            if (error != null) {
                                if (error == R.string.motion_provider_cleanup || error == R.string.motion_provider_unknown) {
                                    deletionNotices[id] = target.displayName.ifBlank { target.id } to error
                                } else {
                                    deletions[id] = error
                                }
                            }
                        }
                    },
                    onAddProvider = onOpenProviderPicker,
                    onScanQr = { showQrScanDialog = true },
                    testStatuses = if (isTestingAllProviders) providerTestStatuses else savedStatuses,
                    isTestingAll = isTestingAllProviders,
                    onTestAll = onTestAllProviders,
                )
                item(key = "toolpkg-providers") {
                    CardGroup {
                        navigationItem(
                            key = "toolpkg_provider_settings",
                            title = stringResource(R.string.toolpkg_provider_settings),
                            icon = MuseIcons.puzzle,
                            titleMaxLines = Int.MAX_VALUE,
                            onClick = { showToolPkgPicker = true },
                        )
                    }
                }
            }
            onOpenLocalModels?.let { open ->
                item(key = "local_models") {
                    CardGroup {
                        navigationItem(
                            key = "local_models",
                            title = stringResource(R.string.settings_asr_local_model_entry_title),
                            icon = MuseIcons.download,
                            titleMaxLines = Int.MAX_VALUE,
                            onClick = open,
                        )
                    }
                }
            }
        }
    }
}

/** 二级页：生图与生视频模型供应商配置（与创作台分离）。 */
@Composable
fun SettingsMediaGenPage(onBack: () -> Unit, onOpenProviders: (() -> Unit)? = null) {
    val settings: SettingsRepository = koinInject()
    val scope = rememberCoroutineScope()
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_media_gen_models_title),
        onBack = onBack,
    ) {
        item(key = "media_gen_image") {
            ImageGenSection(settings = settings, scope = scope, onOpenProviders = onOpenProviders)
        }
        item(key = "media_gen_video") {
            VideoGenSection(settings = settings, scope = scope, onOpenProviders = onOpenProviders)
        }
        onOpenProviders?.let { open ->
            item(key = "media_gen_providers") {
                CardGroup {
                    navigationItem(
                        key = "media_gen_providers",
                        title = stringResource(R.string.settings_paper_providers),
                        icon = MuseIcons.server,
                        titleMaxLines = Int.MAX_VALUE,
                        onClick = open,
                    )
                }
            }
        }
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
        initialValue = null,
    )
    SettingsSubPageScaffold(title = stringResource(R.string.settings_screen_web_search), onBack = onBack) {
        item(key = "web_search") {
            val loaded = webSearchConfig
            if (loaded == null) {
                MuseLoadingState()
                return@item
            }
            Text(
                text = stringResource(R.string.settings_nav_web_scope),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(MusePaddings.cardInner),
            )
            WebSearchSection(
                webSearchConfig = loaded,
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
    val asrConfig by settings.asrConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    SettingsSubPageScaffold(title = stringResource(R.string.settings_screen_asr), onBack = onBack) {
        item(key = "asr_settings") {
            val config = asrConfig
            if (config == null) {
                MuseLoadingState()
                return@item
            }
            AsrSection(
                asrConfig = config,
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
        item(key = "mcp_section") {
            McpSection(openAddTrigger, focusServerId, onOpenRuntime, onOpenChatDraft)
        }
        item(key = "mcp_market") {
            CardGroup {
                navigationItem(
                    key = "browse_mcp_market",
                    title = stringResource(R.string.mcp_market_title),
                    icon = MuseIcons.globe,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = onOpenMarket,
                )
            }
        }
    }
}

/**
 * 二级页：数据与备份。
 *
 * 云备份配置通过独立的 CloudBackupPage 管理；本页保留状态、上传/恢复和自动同步快捷入口。
 */
@Composable
fun SettingsDataPage(onBack: () -> Unit, onOpenCloudBackup: (Boolean) -> Unit = {}) {
    val settings: SettingsRepository = koinInject()
    val sessionRepository: io.zer0.muse.data.session.SessionRepository = koinInject()
    val backupService: io.zer0.muse.backup.BackupService = koinInject()
    val sessionCount by sessionRepository.observeSessionCount().collectAsStateWithLifecycle(initialValue = null)
    val messageCount by sessionRepository.observeMessageCount().collectAsStateWithLifecycle(initialValue = null)

    SettingsSubPageScaffold(title = stringResource(R.string.settings_nav_backup), onBack = onBack) {
        item(key = "backup_scope") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Icon(
                    imageVector = MuseIcons.archive,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
                Text(
                    text = stringResource(R.string.backup_portable_scope),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        item(key = "data_backup") {
            val sessions = sessionCount
            val messages = messageCount
            if (sessions == null || messages == null) {
                MuseLoadingState()
                return@item
            }
            BackupSection(
                sessionCount = sessions,
                messageCount = messages,
                backupService = backupService,
                settings = settings,
                sessionRepository = sessionRepository,
                autoBackupLogDao = koinInject(),
                onOpenCloudBackup = onOpenCloudBackup,
            )
        }
    }
}

@Composable
fun SettingsAboutPage(
    onBack: () -> Unit,
    onOpenLicenses: () -> Unit = {},
    onOpenAuthorSupport: () -> Unit = {},
    onOpenCrashReport: () -> Unit = {},
    onOpenTutorial: (() -> Unit)? = null,
    onOpenExperience: () -> Unit,
    onOpenFeedbackIssue: () -> Unit,
) {
    val context = LocalContext.current
    val settings: SettingsRepository = koinInject()
    val updateNotifier: UpdateNotifier = koinInject()
    val scope = rememberCoroutineScope()
    val persist = rememberSettingWrite()
    val updateCheckEnabled by settings.updateCheckEnabledFlow.collectAsStateWithLifecycle(initialValue = null)
    val packageInfo = remember(context) {
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
        }.onFailure { cause -> io.zer0.common.Logger.w("SettingsAbout", "Could not read package version", cause) }
            .getOrNull()
    }
    val versionName = packageInfo?.versionName ?: BuildConfig.VERSION_NAME
    val versionCode = packageInfo?.let(PackageInfoCompat::getLongVersionCode) ?: BuildConfig.VERSION_CODE.toLong()

    var checking by remember { mutableStateOf(false) }
    var newVersion by remember { mutableStateOf<UpdateChecker.ReleaseInfo?>(null) }
    val cachedRelease by settings.latestReleaseInfoFlow.collectAsStateWithLifecycle(initialValue = null)
    val available = remember(cachedRelease, versionName) {
        cachedRelease?.let { json ->
            runCatching {
                io.zer0.common.AppJson.decodeFromString(UpdateChecker.ReleaseInfo.serializer(), json)
            }.getOrNull()?.takeIf { UpdateChecker.compareVersions(versionName, it.tagName) < 0 }
        }
    }
    var upToDate by rememberSaveable { mutableStateOf(false) }
    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_paper_about),
        onBack = onBack,
    ) {
        item(key = "about_app_info") {
            Ui106AboutIdentity(versionName, versionCode)
        }
        item(key = "about_feedback") {
            CardGroup(title = { Text(stringResource(R.string.ui106_about_help)) }) {
                onOpenTutorial?.let { open ->
                    navigationItem(
                        key = "about_tutorial",
                        title = stringResource(R.string.settings_screen_tutorial),
                        icon = MuseIcons.bookOpen,
                        titleMaxLines = Int.MAX_VALUE,
                        onClick = open,
                    )
                }
                navigationItem(
                    key = "feedback_experience",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Experience),
                    title = stringResource(R.string.feedback_type_experience),
                    icon = MuseIcons.chat,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = onOpenExperience,
                )
                navigationItem(
                    key = "feedback_issue",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Feedback),
                    title = stringResource(R.string.settings_about_feedback),
                    icon = MuseIcons.edit,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = onOpenFeedbackIssue,
                )
                navigationItem(
                    key = "crash_report",
                    title = stringResource(R.string.settings_crash_page_title),
                    icon = MuseIcons.bug,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = onOpenCrashReport,
                )
                navigationItem(
                    key = "author_support",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Support),
                    title = stringResource(R.string.author_support_title),
                    icon = MuseIcons.heart,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = onOpenAuthorSupport,
                )
                navigationItem(
                    key = "feedback_qq",
                    title = stringResource(R.string.settings_about_join_qq_group),
                    icon = MuseIcons.messages,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = { openQQGroup(context) },
                )
                navigationItem(
                    key = "oss_licenses",
                    title = stringResource(R.string.about_oss_licenses),
                    icon = MuseIcons.fileText,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = onOpenLicenses,
                )
            }
        }
        item(key = "about_update") {
            val appUpdateManager: io.zer0.muse.update.AppUpdateManager = koinInject()
            val updateDownloadState by appUpdateManager.state.collectAsStateWithLifecycle()
            val permissionGuide = io.zer0.muse.ui.update.rememberInstallPermissionGuide(appUpdateManager)
            if (updateDownloadState !is io.zer0.muse.update.AppUpdateDownloadState.Idle) {
                io.zer0.muse.ui.update.HomeAppUpdateCard(
                    release = available,
                    downloadState = updateDownloadState,
                    onOpenDialog = { newVersion = it },
                    onIgnoreRelease = {},
                    onCancelDownload = { appUpdateManager.cancelDownload(context) },
                    onRetryDownload = { target -> appUpdateManager.startDownload(context, target) },
                    onInstallReady = { permissionGuide.launchInstall() },
                    onDismissFailed = { appUpdateManager.dismissFailed() },
                    onOpenOfficialPage = {
                        val browserIntent = UpdateNotifier.buildOfficialDownloadIntent()
                        if (!openDownloadPage(context, browserIntent)) {
                            MuseToast.show(context.getString(R.string.settings_fix_browser_failed))
                        }
                    },
                )
            }
            CardGroup(title = { Text(stringResource(R.string.settings_about_update_section)) }) {
                available?.let { release ->
                    navigationItem(
                        key = "available_update",
                        title = stringResource(R.string.ui106_about_update_available, release.tagName),
                        icon = MuseIcons.externalLink,
                        titleMaxLines = Int.MAX_VALUE,
                        onClick = { newVersion = release },
                    )
                }
                actionItem(
                    key = "check_update",
                    title = stringResource(
                        if (checking) R.string.runtime_checking_update else R.string.settings_about_check_update,
                    ),
                    icon = MuseIcons.refresh,
                    loading = checking,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = {
                        if (!checking) {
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
                    },
                )
                switchItem(
                    key = "auto_update",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.AutoUpdate, ready = updateCheckEnabled != null),
                    title = stringResource(R.string.settings_about_auto_update),
                    checked = updateCheckEnabled == true,
                    enabled = updateCheckEnabled != null,
                    onCheckedChange = { persist { settings.saveUpdateCheckEnabled(it) } },
                )
            }
        }
        item(key = "about_repo") {
            CardGroup(title = { Text(stringResource(R.string.settings_about_repo_section)) }) {
                navigationItem(
                    key = "release_history",
                    title = stringResource(R.string.settings_about_release_history),
                    icon = MuseIcons.externalLink,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = { openUrl(context, "https://github.com/Zer0Qing/Mulin/releases") },
                )
                navigationItem(
                    key = "repo_home",
                    title = stringResource(R.string.settings_about_repo_home),
                    icon = MuseIcons.brandGithub,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = { openUrl(context, "https://github.com/Zer0Qing/Mulin") },
                )
                navigationItem(
                    key = "repo_issues",
                    title = stringResource(R.string.settings_about_issues),
                    icon = MuseIcons.externalLink,
                    titleMaxLines = Int.MAX_VALUE,
                    onClick = { openUrl(context, "https://github.com/Zer0Qing/Mulin/issues") },
                )
            }
        }
        item(key = "about_details") { Ui106AboutDetails() }
    }

    newVersion?.let { version ->
        UpdateDownloadDialog(version) { newVersion = null }
    }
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
        context.startActivity(intent)
    }.onFailure {
        val copied = runCatching {
            val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(
                ClipData.newPlainText(context.getString(R.string.settings_about_repo_home), url),
            )
        }.isSuccess
        MuseToast.show(context.getString(if (copied) R.string.settings_about_url_copied else R.string.chat_copy_failed))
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
        context.startActivity(intent)
    }.onFailure {
        val copied = runCatching {
            val clipboard = checkNotNull(context.getSystemService(ClipboardManager::class.java))
            clipboard.setPrimaryClip(
                ClipData.newPlainText(
                    context.getString(R.string.settings_about_join_qq_group),
                    "905451314",
                ),
            )
        }.isSuccess
        MuseToast.show(context.getString(if (copied) R.string.settings_about_qq_not_installed else R.string.chat_copy_failed))
    }
}

internal fun openDownloadPage(context: Context, intent: Intent): Boolean = runCatching {
    if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}.isSuccess

@Composable
internal fun UpdateDownloadDialog(version: UpdateChecker.ReleaseInfo, dismiss: () -> Unit) {
    val matched = remember(version) {
        io.zer0.muse.update.AppUpdateSelector.selectApkAssetForDevice(version.apkAssets)
    }
    if (matched != null) {
        io.zer0.muse.ui.update.InAppUpdateSheetDialog(
            release = version,
            matchedAsset = matched.first,
            matchedArch = matched.second,
            onDismiss = dismiss,
        )
        return
    }
    val context = LocalContext.current
    val downloadPage = UpdateNotifier.OFFICIAL_DOWNLOAD_PAGE
    val downloadHost = remember(downloadPage) { Uri.parse(downloadPage).host ?: downloadPage }
    MuseDialog(
        onDismissRequest = { dismiss() },
        title = stringResource(R.string.settings_about_new_version_title),
        content = {
            Text(
                text = stringResource(R.string.ux91_identity_update_download_source, version.tagName, downloadHost),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        },
        confirmText = stringResource(R.string.ux91_identity_open_download_page),
        onConfirm = {
            val browserIntent = UpdateNotifier.buildOfficialDownloadIntent()
            if (openDownloadPage(context, browserIntent)) {
                dismiss()
            } else {
                MuseToast.show(context.getString(R.string.settings_fix_browser_failed))
            }
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = { dismiss() },
    )
}

internal fun providerWriteError(cause: Throwable?, fallback: Int): Int =
    if (cause is SettingsRepository.UnreadableProvidersException) R.string.provider_storage_unreadable else fallback

internal fun ProviderConfig.asQrImport(): ProviderConfig {
    val newId = "provider-" + java.util.UUID.randomUUID()
    val source = if (oauthBinding != null || oauthConfig != null) forConfigurationShare() else this
    return source.copy(
        id = newId,
        builtIn = false,
        hiddenFromSettings = false,
        allowImplicitChatSelection = false,
        oauthBinding = null,
        oauthConfig = null,
        models = source.models.map { it.copy(providerId = newId) },
    )
}

internal suspend fun runProviderListCheck(
    config: ProviderConfig,
    revision: Long,
    probe: ProviderConnectionProbe = ProviderConnectionProbe(),
    failureMessage: (io.zer0.muse.data.provider.ProviderProbeFailure) -> String,
): ProviderTestStatus {
    if (!config.enabled || !config.hasProviderCredentials() ||
        revision != ModelCallHealthStore.revision(config.id)
    ) {
        return ProviderTestStatus.Skipped
    }
    val started = System.currentTimeMillis()
    val result = kotlinx.coroutines.withContext(Dispatchers.IO) { probe.checkLight(config) }
    val latency = System.currentTimeMillis() - started
    val modelId = config.models.firstOrNull()?.id ?: "*"
    var status: ProviderTestStatus = ProviderTestStatus.Skipped
    ModelCallHealthStore.recordIfCurrent(config.id, revision) {
        status = when (result) {
            is ProviderProbeResult.Listed -> {
                ModelCallHealthStore.recordSuccess(
                    config.id, modelId, ModelCallRole.PROVIDER_TEST,
                    latencyMs = latency, modelCount = result.count, checkKind = "LIST",
                )
                ProviderTestStatus.Success(latency, result.count)
            }
            is ProviderProbeResult.Failed -> {
                val message = failureMessage(result.reason)
                ModelCallHealthStore.recordFailure(
                    config.id, modelId, ModelCallRole.PROVIDER_TEST,
                    errorKind = result.reason.name, errorText = message, latencyMs = latency, checkKind = "LIST",
                )
                ProviderTestStatus.Failed(message)
            }
            is ProviderProbeResult.Replied, is ProviderProbeResult.Alternative -> ProviderTestStatus.Skipped
        }
    }
    return status
}
