package io.zer0.muse.ui.assistant

import androidx.compose.ui.platform.LocalFocusManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.ai.core.ReasoningLevel
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.muse.R
import io.zer0.muse.ui.chat.canSubmitChat
import io.zer0.muse.ui.chat.supportsTextChat
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantCardExporter
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantExtensionKind
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.assistant.AssistantTextField
import io.zer0.muse.data.assistant.CharacterCardExporter
import io.zer0.muse.data.assistant.VoiceReplyFrequency
import io.zer0.muse.data.assistant.VoiceReplyPolicyStore
import io.zer0.muse.data.sharing.CharacterSharer
import io.zer0.muse.data.sharing.ShareableAssistant
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.form.MuseTwoPageTabs
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseErrorStateBox
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.settings.ChatBackgroundButtons
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.settings.rememberChatBackgroundEditor
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import io.zer0.muse.data.assistant.assistantVisibleOnHome
import io.zer0.muse.data.assistant.openingOwner
import io.zer0.muse.ui.common.surface.switchItem
import java.io.File
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.compose.koinInject

// ──────────────────────────────────────────────────────────────────────────────
// 即时保存 helper: 不用 ViewModel,直接读 AssistantRepository
// ──────────────────────────────────────────────────────────────────────────────

/**
 * 收集指定 [assistantId] 对应的 [AssistantEntity],自动跟随仓库变化。
 * 返回 null 表示尚未加载。
 */
@Composable
fun rememberAssistant(assistantId: String): AssistantEntity? =
    rememberUi106AssistantResult(assistantId)?.getOrNull()

@Composable
internal fun rememberUi106AssistantResult(assistantId: String): kotlin.Result<AssistantEntity?>? {
    val repository: AssistantRepository = koinInject()
    val source = remember(repository, assistantId) {
        repository.observeById(assistantId).map { kotlin.Result.success(it) }.catch { error ->
            Logger.w("AssistantDetails", "Could not observe assistant", error)
            emit(kotlin.Result.failure(error))
        }
    }
    return key(assistantId) {
        source.collectAsStateWithLifecycle(initialValue = null).value
    }
}

@Composable
internal fun Ui106AssistantUnavailable(result: kotlin.Result<AssistantEntity?>?) {
    if (result == null) {
        MuseLoadingState(message = stringResource(R.string.assistant_detail_loading))
    } else {
        MuseEmptyState(
            title = stringResource(if (result.isFailure) R.string.common_load_failed else R.string.assistant_tool_missing),
        )
    }
}

/**
 * 返回一个更新闭包:调用时读取 DB 最新实体,应用 [transform] 后写回。
 * 用于子页即时保存(每次字段变更都 upsert)。
 */
@Composable
fun rememberAssistantUpdater(assistantId: String): ((AssistantEntity) -> AssistantEntity) -> Unit {
    val repo: AssistantRepository = koinInject()
    val scope = rememberCoroutineScope()
    // 审计修复 (3.4): Mutex 串行化读-改-写。快速连续更新(如温度 slider 拖动)时
    // 各协程按顺序执行 getById → upsert,避免多协程乱序完成、旧结果覆盖新结果。
    val mutex = remember { Mutex() }
    val failure = stringResource(R.string.common_save_failed)
    return remember(assistantId, repo, failure) {
        { transform ->
            scope.launch {
                mutex.withLock {
                    resultOf { repo.update(assistantId, transform) }.onError { _, error ->
                        Logger.w("AssistantDetails", "Could not update assistant", error)
                        MuseToast.show(failure)
                    }
                }
            }
        }
    }
}

// ──────────────────────────────────────────────────────────────────────────────
// 详情聚合页: 头部 + 5 个设置入口
// ──────────────────────────────────────────────────────────────────────────────

/**
 * 助手详情聚合页 — 头像 + 名称 + systemPrompt 摘要 + 5 个子页入口。
 *
 * P1-4 平板适配:[onBack] 改为可空(Expanded 双列模式下右栏无需返回按钮)。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantDetailPage(
    assistantId: String,
    onBack: (() -> Unit)? = null,
    onOpenBasic: () -> Unit,
    onOpenPrompt: () -> Unit,
    onOpenExtensions: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenAdvanced: () -> Unit,
    onOpenChannels: ((String) -> Unit)? = null,
    onOpenAssistantChannels: ((String, Long) -> Unit)? = null,
) {
    val assistantResult = rememberUi106AssistantResult(assistantId)
    val assistant = assistantResult?.getOrNull()
    val update = rememberAssistantUpdater(assistantId)
    val titleDefault = stringResource(R.string.assistant_detail_title_default)
    val title = assistant?.name?.ifBlank { titleDefault } ?: titleDefault

    // v1.0.28: 助手详情页直接展示模型选择入口,避免用户不知道基础页有模型选择
    val settings: SettingsRepository = koinInject()
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val globalModel = assistantGlobalModelName(settings, providers)
    var showModelPicker by rememberSaveable(assistantId) { mutableStateOf(false) }

    // ── SillyTavern 角色卡导出 (PNG/JSON) ──
    // SillyTavern 卡是业内通用格式: PNG tEXt chunk (key="chara") 存 base64 JSON, 或纯 JSON
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()

    // SAF 回调时取出待导出实体 (避免在 launch lambda 内读 assistant 状态导致重组错位)
    var exportPngTarget by remember { mutableStateOf<AssistantEntity?>(null) }
    var exportJsonTarget by remember { mutableStateOf<AssistantEntity?>(null) }

    val toastExported = stringResource(R.string.assistant_toast_sillytavern_exported)
    val toastExportFailed = stringResource(R.string.assistant_toast_sillytavern_export_failed)

    // 从 avatarImageUrl 加载头像 Bitmap; 失败或无头像返回 null (导出器用 1x1 透明 PNG 作载体)
    fun loadAvatarBitmap(a: AssistantEntity): Bitmap? {
        if (a.avatarImageUrl.isBlank()) return null
        return runCatching {
            val file = File(a.avatarImageUrl)
            if (!file.exists()) return null
            BitmapFactory.decodeFile(file.absolutePath)
        }.getOrNull()
    }

    val exportPngLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("image/png"),
    ) { uri ->
        val target = exportPngTarget
        exportPngTarget = null
        if (uri != null && target == null) MuseToast.show(localizedResources.getString(R.string.persona_export_interrupted))
        if (uri != null && target != null) {
            scope.launch {
                val avatar = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    loadAvatarBitmap(target)
                }
                CharacterCardExporter.exportToPng(context, target, avatar, uri)
                    .onSuccess { MuseToast.show(toastExported) }
                    .onFailure { MuseToast.show(toastExportFailed.format(it.message ?: ""), 3500) }
            }
        }
    }

    val exportJsonLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val target = exportJsonTarget
        exportJsonTarget = null
        if (uri != null && target == null) MuseToast.show(localizedResources.getString(R.string.persona_export_interrupted))
        if (uri != null && target != null) {
            scope.launch {
                CharacterCardExporter.exportToJson(context, target, uri)
                    .onSuccess { MuseToast.show(toastExported) }
                    .onFailure { MuseToast.show(toastExportFailed.format(it.message ?: ""), 3500) }
            }
        }
    }

    var toolsOpen by rememberSaveable(assistantId) { mutableStateOf(false) }
    var enabling by remember(assistantId) { mutableStateOf(false) }
    val repository: AssistantRepository = koinInject()

    val pages = key(assistantId) { androidx.compose.runtime.saveable.rememberSaveableStateHolder() }
    if (toolsOpen) {
        androidx.activity.compose.BackHandler { toolsOpen = false }
        AssistantToolsPage(assistantId, onBack = { toolsOpen = false })
        return
    }
    val profileItems: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = profile@{
        val a = assistant
        if (a == null) {
            item { Ui106AssistantUnavailable(assistantResult) }
            return@profile
        }
        item(key = "assistant_profile") {
            var avatarViewerOpen by rememberSaveable(assistantId) { mutableStateOf(false) }
            val image = a.avatarImageUrl.takeIf { it.isNotBlank() && a.hasImageAvatar() }
            Ui106AssistantProfile(
                assistant = a,
                title = title,
                status = if (!a.enabled) stringResource(R.string.settings_preference_disabled_tag) else null,
                onOpen = onOpenBasic,
                onModel = { showModelPicker = true },
                model = ui106AssistantModelLabel(a, providers, globalModel),
                avatarPreview = image?.let { { avatarViewerOpen = true } },
                largeAvatar = true,
            )
            if (avatarViewerOpen && image != null) {
                io.zer0.muse.ui.common.media.FullScreenMediaViewer(
                    images = listOf(image),
                    initialIndex = 0,
                    onDismiss = { avatarViewerOpen = false },
                )
            }
        }
        if (!a.enabled) {
            item(key = "assistant_enable") {
                val failure = stringResource(R.string.common_save_failed)
                CardGroup {
                    item(
                        onClick = if (enabling) null else {
                            {
                                enabling = true
                                scope.launch {
                                    try {
                                        resultOf { repository.setEnabled(a.id, true) }.onError { _, error ->
                                            Logger.w("AssistantDetails", "Could not enable assistant", error)
                                            MuseToast.show(failure)
                                        }
                                    } finally {
                                        enabling = false
                                    }
                                }
                            }
                        },
                        leadingContent = { Icon(MuseIcons.eye, null, Modifier.size(MuseIconSizes.iconMedium)) },
                        headlineContent = {
                            Text(stringResource(if (enabling) R.string.assistant_detail_loading else R.string.common_enable))
                        },
                    )
                }
            }
        }
        item(key = "assistant_role") {
            val owner = a.openingOwner
            val layout by settings.homeLayoutModeFlow.collectAsStateWithLifecycle(initialValue = null)
            val homeVisibility by remember(repository, owner) {
                repository.observeHomeVisibility(listOf(owner)).catch { error ->
                    if (error is kotlinx.coroutines.CancellationException) throw error
                    Logger.w("AssistantDetails", "无法读取助手首页设置", error)
                }
            }.collectAsStateWithLifecycle(initialValue = null)
            var saving by remember(owner) { mutableStateOf(false) }
            val saveFailed = stringResource(R.string.common_save_failed)
            CardGroup(title = { Text(stringResource(R.string.ui106_assistant_role)) }) {
                switchItem(
                    title = stringResource(R.string.assistant_show_on_home),
                    checked = layout?.let { assistantVisibleOnHome(it, a.enabled, homeVisibility?.get(owner)) } == true,
                    enabled = a.enabled && !saving && layout != null && homeVisibility != null,
                    onCheckedChange = { visible ->
                        if (!saving) {
                            saving = true
                            val generation = io.zer0.common.ProcessWriteGate.generation
                            scope.launch {
                                try {
                                    val saved = resultOf { repository.saveHomeVisibility(owner, visible, generation) }
                                        .onError { _, error -> Logger.w("AssistantDetails", "无法保存助手首页设置", error) }
                                        .getOrNull()
                                    if (saved != true) MuseToast.show(saveFailed)
                                } finally {
                                    saving = false
                                }
                            }
                        }
                    },
                )
                item(
                    onClick = onOpenBasic,
                    leadingContent = { Icon(MuseIcons.robot, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.ui106_assistant_identity)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = onOpenPrompt,
                    leadingContent = { Icon(MuseIcons.fileText, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_prompt)) },
                    trailingContent = { ChevronRight() },
                )
            }
        }
        item(key = "assistant_capabilities") {
            CardGroup(title = { Text(stringResource(R.string.ui106_assistant_capabilities)) }) {
                item(
                    onClick = onOpenExtensions,
                    leadingContent = { Icon(MuseIcons.puzzle, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_extensions)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = { toolsOpen = true },
                    leadingContent = { Icon(MuseIcons.shield, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.ui106_assistant_tools_permissions)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = onOpenMemory,
                    leadingContent = { Icon(MuseIcons.brain, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.ui106_assistant_memory_knowledge)) },
                    supportingContent = { Ui106AssistantKnowledgeScope(a, repository) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = onOpenAdvanced,
                    leadingContent = { Icon(MuseIcons.flask, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.ui106_assistant_model_advanced)) },
                    trailingContent = { ChevronRight() },
                )
                content(key = "default_workspace_directory") {
                    AssistantDefaultWorkspaceRow(a.openingOwner, a.enabled, repository)
                }
                if (onOpenAssistantChannels != null) {
                    assistantChannelsRow { onOpenAssistantChannels(a.id, a.createdAt) }
                } else if (onOpenChannels != null) {
                    assistantChannelsRow { onOpenChannels(a.id) }
                }
            }
        }
        item(key = "assistant_user_persona") {
            UserPersonaCard(assistantId, a.name, modifier = museAnimateItem())
        }
        // 角色卡文件导出（PNG / JSON），供支持同类角色卡格式的外部工具导入
        item {
            CardGroup(
                modifier = museAnimateItem(),
                title = { Text(stringResource(R.string.assistant_detail_export_section)) },
            ) {
                item(
                    onClick = assistant?.let { a ->
                        {
                            exportPngTarget = a
                            val safeName = a.name.ifBlank { "assistant" }
                                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                            exportPngLauncher.launchSafely("$safeName.png", context)
                        }
                    },
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.image) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_export_png)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = assistant?.let { a ->
                        {
                            exportJsonTarget = a
                            val safeName = a.name.ifBlank { "assistant" }
                                .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                            exportJsonLauncher.launchSafely("$safeName.json", context)
                        }
                    },
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.fileText) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_export_json)) },
                    trailingContent = { ChevronRight() },
                )
            }
        }
        // Muse 角色卡分享(系统分享 Intent)
        item {
            CardGroup(
                modifier = museAnimateItem(),
                title = { Text(stringResource(R.string.assistant_detail_share_section)) },
            ) {
                // v2.x: 发送完整角色包(含头像,对方可直接导入) — 最常用入口,排首位
                item(
                    onClick = assistant?.let { a ->
                        {
                            scope.launch {
                                val ok = AssistantCardExporter.share(context, a)
                                if (!ok) {
                                    MuseToast.show(
                                        localizedResources.getString(R.string.assistant_detail_share_muse_failed, "pack"),
                                        3000,
                                    )
                                }
                            }
                        }
                    },
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.share) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_share_pack)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = assistant?.let { a ->
                        {
                            val shareable = ShareableAssistant(
                                name = a.name.ifBlank { "Assistant" },
                                description = a.systemPrompt.take(200),
                                systemPrompt = a.systemPrompt,
                                temperature = a.temperature ?: 0.8f,
                                topP = a.topP ?: 0.95f,
                                maxTokens = a.maxTokens ?: 2048,
                                emoji = a.avatarEmoji,
                                avatarUrl = a.avatarImageUrl,
                            )
                            val uri = CharacterSharer.generateCardPng(context, shareable)
                            if (uri != null) {
                                CharacterSharer.shareCard(context, uri)
                            } else {
                                MuseToast.show(
                                    localizedResources.getString(
                                        R.string.assistant_detail_share_muse_failed,
                                        "card generation",
                                    ),
                                    3000,
                                )
                            }
                        }
                    },
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.share) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_share_muse_card)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = assistant?.let { a ->
                        {
                            shareAssistantJson(context, a)
                        }
                    },
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.fileText) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_share_muse_json)) },
                    trailingContent = { ChevronRight() },
                )
            }
        }
    }
    pages.SaveableStateProvider(assistantId) {
        SettingsSubPageScaffold(title = titleDefault, onBack = onBack, content = profileItems)
    }

    // v1.0.28: 模型选择对话框(与 AssistantBasicPage 共用同一 UI 模式)
    if (showModelPicker) {
        AssistantModelPickerDialog(
            assistant = assistant,
            providers = providers,
            globalModelName = globalModel,
            update = update,
            onDismiss = { showModelPicker = false },
        )
    }
}

/** 占位助手实体(加载中时用于渲染头像)。 */
/**
 * CONS-04: 模型选择对话框(助手详情页 / 基础页共用,收敛重复 UI)。
 *
 * 顶部突出"使用全局默认"卡片,下方按 Provider 分组列出模型。
 *
 * @param assistant 当前助手实体(null 表示加载中)
 * @param providers 可用 Provider 列表
 * @param globalModels 全局模型按供应商区分同名 ID
 * @param globalSelectedModelId 全局当前选中模型 id
 * @param update 写回助手的更新闭包(与 rememberAssistantUpdater 返回类型一致)
 * @param onUseGlobalDefault 点击"使用全局默认"时的更新逻辑(各调用方保留原行为)
 * @param onDismiss 关闭对话框回调
 */
@Composable
internal fun AssistantModelPickerDialog(
    assistant: AssistantEntity?,
    providers: List<ProviderConfig>,
    globalModelName: String?,
    update: ((AssistantEntity) -> AssistantEntity) -> Unit,
    onDismiss: () -> Unit,
    onOpenModelManagement: (() -> Unit)? = null,
) {
    val options = remember(providers) {
        providers.filter(ProviderConfig::canSubmitChat).mapNotNull { provider ->
            val models = provider.models.filter { it.supportsTextChat() && provider.hasProviderCredentials(it.id) }
            models.takeIf { it.isNotEmpty() }?.let { provider to it }
        }
    }
    val currentModelId = assistant?.modelId?.takeIf(String::isNotBlank)
    val currentProviderId = assistant?.providerId?.takeIf(String::isNotBlank) ?: assistant?.exclusiveProvider(providers)?.id
    MuseSelectionSheet(
        title = stringResource(R.string.assistant_detail_select_model),
        onDismissRequest = onDismiss,
        footerContent = onOpenModelManagement?.let { open ->
            {
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_paper_providers),
                    onClick = {
                        onDismiss()
                        open()
                    },
                    variant = IosCapsuleButtonVariant.Secondary,
                )
            }
        },
    ) {
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
            MuseChoiceRow(
                title = stringResource(R.string.assistant_detail_use_global_default_card),
                selected = currentModelId == null && currentProviderId == null,
                supportingText = globalModelName,
                enabled = assistant != null,
            ) {
                update { it.copy(modelId = null, providerId = null) }
                onDismiss()
            }
            if (options.isEmpty()) {
                Text(stringResource(R.string.ui107_assistant_no_chat_models), style = MaterialTheme.typography.bodyMedium)
            }
            options.forEach { (provider, models) ->
                Text(
                    provider.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                models.forEach { model ->
                    MuseChoiceRow(
                        title = model.name,
                        selected = provider.id == currentProviderId && model.id == currentModelId,
                        enabled = assistant != null,
                    ) {
                        update { it.copy(modelId = model.id, providerId = provider.id) }
                        onDismiss()
                    }
                }
            }
        }
    }
}

// ──────────────────────────────────────────────────────────────────────────────
// 子页 1: 角色资料
// ──────────────────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantBasicPage(assistantId: String, onBack: () -> Unit) {
    val assistantResult = rememberUi106AssistantResult(assistantId)
    val assistant = assistantResult?.getOrNull()
    val update = rememberAssistantUpdater(assistantId)
    val context = LocalContext.current
    val settings: SettingsRepository = koinInject()

    val avatarEditor = viewModel<AssistantAvatarEditorState>(key = "assistant-avatar:$assistantId")
    val pickAvatarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        avatarEditor.picked(context, uri)
    }

    val backgroundEditor = rememberChatBackgroundEditor(settings, key = "assistant:$assistantId")
    val assistantBackgrounds by settings.assistantChatBackgroundFlow.collectAsStateWithLifecycle(initialValue = emptyMap())

    AssistantTextEditorScaffold(
        assistant = assistant,
        section = AssistantTextSection.BASIC,
        title = stringResource(R.string.ui106_assistant_identity),
        onBack = onBack,
    ) { editor ->
        val a = assistant
        if (a == null || editor == null) {
            item { Ui106AssistantUnavailable(assistantResult) }
            return@AssistantTextEditorScaffold
        }
        item {
            val avatarDisplay = a.copy(
                name = editor.text(AssistantTextField.NAME),
                avatarEmoji = editor.text(AssistantTextField.AVATAR).trim(),
            )
            AssistantAvatarCard(
                avatarDisplay,
                avatarEditor,
                onPick = {
                    if (avatarEditor.beginPicker(a)) {
                        runCatching { pickAvatarLauncher.launch("image/*") }.onFailure { error ->
                            Logger.w("AssistantAvatar", "Could not open the image picker", error)
                            avatarEditor.pickFailed()
                        }
                    }
                },
                modifier = museAnimateItem(),
            )
        }
        item(key = "assistant_identity_fields") {
            CardGroup {
                content {
                    Column(Modifier.padding(MuseSpacing.lg), verticalArrangement = Arrangement.spacedBy(MuseSpacing.md)) {
                        AssistantDraftTextField(editor, AssistantTextField.NAME, R.string.common_name, singleLine = true)
                        AssistantDraftTextField(editor, AssistantTextField.SUMMARY, R.string.assistant_detail_summary)
                        AssistantDraftTextField(editor, AssistantTextField.AVATAR, R.string.assistant_detail_avatar_emoji_label, singleLine = true)
                    }
                }
            }
        }
        item(key = "assistant_opening") { AssistantOpeningRow(a) }
        item(key = "assistant_identity_dialogue") {
            CardGroup {
                content {
                    SettingsSwitchRow(
                        title = stringResource(R.string.assistant_detail_use_assistant_name),
                        checked = a.useAssistantName,
                        onCheckedChange = { value -> update { it.copy(useAssistantName = value) } },
                        titleMaxLines = 2,
                    )
                }
                content {
                    SettingsSwitchRow(
                        title = stringResource(R.string.assistant_detail_allow_group_chat),
                        checked = a.allowGroupChat,
                        onCheckedChange = { value -> update { it.copy(allowGroupChat = value) } },
                        titleMaxLines = 2,
                    )
                }
            }
        }
        item {
            CardGroup(modifier = museAnimateItem()) {
                item(
                    headlineContent = { Text(stringResource(R.string.settings_chat_background_assistant_title)) },
                )
                item(headlineContent = {
                    ChatBackgroundButtons(backgroundEditor, ChatBackgroundTarget.Assistant(assistantId), assistantBackgrounds[assistantId])
                })
            }
        }
        item(key = "assistant_role_voices") {
            AssistantRoleVoiceCard(a, update)
        }
        item(key = "assistant_voice_reply") {
            AssistantVoiceReplyCard(
                assistantId = a.id,
                modifier = museAnimateItem(),
            )
        }
    }

    AssistantAvatarDialogs(avatarEditor)
}

// ──────────────────────────────────────────────────────────────────────────────
// 子页 2: 提示词
// ──────────────────────────────────────────────────────────────────────────────

/**
 * 提示词子页 — systemPrompt / messageTemplate / presetMessagesJson。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AssistantPromptPage(assistantId: String, onBack: () -> Unit) {
    AssistantPromptPage(assistantId, onOpenTemplates = null, onBack = onBack)
}

@Composable
fun AssistantPromptPage(
    assistantId: String,
    onOpenTemplates: (() -> Unit)?,
    selectedTemplateId: String? = null,
    onTemplateSelectionConsumed: () -> Unit = {},
    onBack: () -> Unit,
) {
    val assistantResult = rememberUi106AssistantResult(assistantId)
    val assistant = assistantResult?.getOrNull()
    var preview by rememberSaveable(assistantId) { mutableStateOf(false) }
    val focus = LocalFocusManager.current

    AssistantTextEditorScaffold(
        assistant = assistant,
        section = AssistantTextSection.PROMPT,
        title = stringResource(R.string.assistant_detail_prompt),
        onBack = onBack,
        draftEffect = { draft ->
            AssistantPromptTemplateResult(draft, selectedTemplateId) { applied ->
                if (applied) preview = false
                onTemplateSelectionConsumed()
            }
        },
    ) { editor ->
        val a = assistant
        if (a == null || editor == null) {
            item { Ui106AssistantUnavailable(assistantResult) }
            return@AssistantTextEditorScaffold
        }
        item(key = "assistant_prompt_tabs") {
            MuseTwoPageTabs(
                first = stringResource(R.string.ui106_assistant_edit_prompt),
                second = stringResource(R.string.ui106_assistant_preview_prompt),
                selectedIndex = if (preview) 1 else 0,
                onSelect = {
                    focus.clearFocus()
                    preview = it == 1
                },
            )
        }
        if (preview) {
            item(key = "assistant_prompt_preview") { Ui106AssistantPromptPreview(editor, a) }
            return@AssistantTextEditorScaffold
        }
        item {
            CardGroup(modifier = museAnimateItem()) {
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.SYSTEM_PROMPT,
                            label = R.string.assistant_detail_system_prompt_label,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MuseSpacing.xxxl * 3),
                            maxLines = 6,
                        )
                    },
                    supportingContent = {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Ui106AssistantPromptTemplates(editor, onOpenTemplates)
                            AssistantBuiltinPromptAction(editor)
                        }
                    },
                )
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.PERSONA,
                            label = R.string.assistant_detail_persona_definition_label,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MuseSpacing.xxxl * 2),
                        )
                    },
                    supportingContent = {
                        Text(stringResource(R.string.assistant_detail_persona_definition_hint))
                    },
                )
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.THINKING,
                            label = R.string.assistant_detail_thinking_chain_label,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MuseSpacing.xxxl * 2),
                        )
                    },
                    supportingContent = {
                        Text(stringResource(R.string.assistant_detail_thinking_chain_hint))
                    },
                )
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.MESSAGE_TEMPLATE,
                            label = R.string.assistant_detail_message_template_label,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MuseSpacing.xxxl * 2),
                        )
                    },
                )
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.PRESET_MESSAGES,
                            label = R.string.assistant_detail_preset_messages_label,
                            help = R.string.assistant_edit_preset_hint,
                            modifier = Modifier.fillMaxWidth().heightIn(min = MuseSpacing.xxxl * 2),
                        )
                    },
                )
            }
        }
        item(key = "assistant_role_history") {
            AssistantRoleHistoryCard(a, canRestore = !editor.dirty && !editor.saving)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistantVoiceReplyCard(assistantId: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val voiceStore = remember { VoiceReplyPolicyStore.of(context) }
    val snapshot by voiceStore.snapshot.collectAsStateWithLifecycle(initialValue = emptyMap())
    val autoBarSnapshot by voiceStore.autoVoiceBarSnapshot.collectAsStateWithLifecycle(initialValue = emptyMap())
    val scope = rememberCoroutineScope()

    val overrideFreq = snapshot[assistantId]?.let { VoiceReplyFrequency.fromName(it) }
    val autoVoiceBar = autoBarSnapshot[assistantId] ?: (autoBarSnapshot[VoiceReplyPolicyStore.GLOBAL_KEY] == true)
    val freqLabels = mapOf(
        VoiceReplyFrequency.NEVER to stringResource(R.string.voice_reply_never),
        VoiceReplyFrequency.RARELY to stringResource(R.string.voice_reply_rarely),
        VoiceReplyFrequency.OFTEN to stringResource(R.string.voice_reply_often),
        VoiceReplyFrequency.ALWAYS to stringResource(R.string.voice_reply_always),
    )

    CardGroup(
        title = { Text(stringResource(R.string.voice_reply_assistant_section)) },
        modifier = modifier,
    ) {
        content(key = "assistant_voice_freq") {
            Column(Modifier.padding(MusePaddings.cardInner)) {
                Text(
                    text = stringResource(R.string.voice_reply_assistant_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.selectableGroup()
                        .fillMaxWidth()
                        .padding(top = MuseSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    MuseChip(
                        chipRole = MuseChipRole.RadioButton,
                        label = stringResource(R.string.voice_reply_follow_global),
                        selected = overrideFreq == null,
                        onClick = {
                            if (overrideFreq != null) scope.launch { voiceStore.clearOverride(assistantId) }
                        },
                    )
                    VoiceReplyFrequency.entries.forEach { level ->
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            label = freqLabels.getValue(level),
                            selected = overrideFreq == level,
                            onClick = {
                                if (overrideFreq != level) scope.launch { voiceStore.set(assistantId, level) }
                            },
                        )
                    }
                }
            }
        }
        content(key = "assistant_voice_auto_bar") {
            SettingsSwitchRow(
                icon = MuseIcons.microphone,
                title = stringResource(R.string.voice_reply_auto_bar_title),
                checked = autoVoiceBar,
                onCheckedChange = { enabled -> scope.launch { voiceStore.setAutoVoiceBar(assistantId, enabled) } },
            )
        }
    }
}

// ──────────────────────────────────────────────────────────────────────────────
// 子页 3: 扩展(关联资源)
// ──────────────────────────────────────────────────────────────────────────────

@Composable
fun AssistantExtensionsPage(assistantId: String, onBack: () -> Unit, onOpenTools: () -> Unit) {
    val assistantResult = rememberUi106AssistantResult(assistantId)
    val assistant = assistantResult?.getOrNull()
    val repo: AssistantRepository = koinInject()
    var activeType by rememberSaveable(assistantId) { mutableStateOf<AssistantExtensionKind?>(null) }

    val selectedType = activeType
    if (assistant != null && selectedType != null) {
        key(assistantId, selectedType) {
            AssistantExtensionPicker(assistant, selectedType, repo, onClose = { activeType = null })
        }
        return
    }

    SettingsSubPageScaffold(title = stringResource(R.string.assistant_detail_extensions), onBack = onBack) {
        val current = assistant
        if (current == null) {
            item { Ui106AssistantUnavailable(assistantResult) }
            return@SettingsSubPageScaffold
        }
        item(key = "assistant_extensions_dialogue") {
            CardGroup(title = { Text(stringResource(R.string.ui106_assistant_dialogue_extensions)) }) {
                AssistantExtensionKind.entries.filterNot {
                    it == AssistantExtensionKind.MCP_SERVER || it == AssistantExtensionKind.KNOWLEDGE_BASE
                }.forEach { kind ->
                    Ui106AssistantExtensionRow(current, kind, repo) { activeType = kind }
                }
            }
        }
        item(key = "assistant_extensions_connections") {
            CardGroup(title = { Text(stringResource(R.string.ui106_assistant_capabilities)) }) {
                item(
                    onClick = onOpenTools,
                    leadingContent = { Icon(MuseIcons.shield, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_ext_tool)) },
                    supportingContent = {
                        val ids = repo.parseToolIds(current)
                        val label = if (io.zer0.muse.tools.ToolConfigStore.UNREADABLE in ids) {
                            stringResource(R.string.common_load_failed)
                        } else {
                            extensionCountLabel(ids.distinct().size, R.string.assistant_tool_defaults)
                        }
                        Text(label)
                    },
                    trailingContent = { ChevronRight() },
                )
                listOf(AssistantExtensionKind.MCP_SERVER, AssistantExtensionKind.KNOWLEDGE_BASE).forEach { kind ->
                    Ui106AssistantExtensionRow(current, kind, repo) { activeType = kind }
                }
            }
        }
    }
}

// ──────────────────────────────────────────────────────────────────────────────
// 子页 4: 记忆
// ──────────────────────────────────────────────────────────────────────────────

/**
 * 记忆子页 — memoryEnabled / useGlobalMemory / enableRecentChatsReference / enableTimeReminder。
 */
@Composable
fun AssistantMemoryPage(assistantId: String, onBack: () -> Unit) {
    val settings: SettingsRepository = koinInject()
    val selectedMemorySpace by settings.currentSpaceIdFlow.collectAsStateWithLifecycle(initialValue = null)
    val spaceId = selectedMemorySpace?.ifBlank { "default" }
    if (spaceId == null) {
        SettingsSubPageScaffold(title = stringResource(R.string.ui106_assistant_memory_knowledge), onBack = onBack) {
            item { MuseLoadingState() }
        }
    } else {
        key(assistantId, spaceId) {
            AssistantMemoryContent(assistantId, spaceId, onBack)
        }
    }
}

@Composable
private fun AssistantMemoryContent(assistantId: String, spaceId: String, onBack: () -> Unit) {
    val assistantResult = rememberUi106AssistantResult(assistantId)
    val assistant = assistantResult?.getOrNull()
    val update = rememberAssistantUpdater(assistantId)
    // v2.6.2: 预解析提示文案 —— 回调 lambda 中直接用 context.getString 会触发
    // lint LocalContextGetResourceValueCall（应使用 stringResource 在组合期取值）。
    val missingValueText = androidx.compose.ui.res.stringResource(R.string.assistant_detail_memory_edit_missing)

    // P2-9: 手动记忆读写生产侧同源 store — 默认助手(空/"default")→ 全局 facts.db、
    // scope "main";子助手 → FactDbProvider 分库 facts_<id>.db、scope = assistantId。
    // 与 SystemPromptAssembler / ChatViewModel 的读取口径一致,修复此前读写全局池对 AI 无效。
    val factDbProvider: FactDbProvider = koinInject()
    val scope = rememberCoroutineScope()
    var showAddFactDialog by remember { mutableStateOf(false) }
    var editingFactId by remember { mutableStateOf<Long?>(null) }
    var factInput by remember { mutableStateOf("") }
    var savingFact by remember { mutableStateOf(false) }
    val expandedFactIds = remember { androidx.compose.runtime.mutableStateMapOf<Long, Boolean>() }
    val localizedResources = LocalResources.current
    var refreshKey by remember { mutableStateOf(0) }
    var retryPinned by remember { mutableStateOf(0) }
    var retrySaved by remember { mutableStateOf(0) }
    val memoryScope = if (assistantId.isBlank() || assistantId == "default") "main" else assistantId
    val globalMemoryStore = if (memoryScope == "main") koinInject<FactStore>() else null
    fun memoryStore(): FactStore = globalMemoryStore ?: factDbProvider.getFactStore(memoryScope)

    // Pinned memories use the same assistant scope as the prompt injector.
    val pinnedMemoryStore: PinnedMemoryStore = koinInject()
    val includeGlobalPinned = assistant?.useGlobalMemory == true || assistantId == "default"
    val pinOwner = MemoryScopeKey(assistantId, memoryScope, spaceId)
    val pinnedRead = if (assistant == null) null else key(refreshKey, retryPinned, includeGlobalPinned) {
        produceState<Result<List<PinnedMemoryStore.PinnedEntry>>?>(initialValue = null) {
            value = resultOf { pinnedMemoryStore.getForScope(pinOwner, includeGlobalPinned, requireCompleteRead = true) }
                .onError { message, error -> Logger.w("AssistantMemoryPage", "读取置顶记忆失败: $message", error) }
        }.value
    }
    val savedRead = if (assistant == null) null else key(refreshKey, retrySaved) {
        produceState<Result<List<FactStore.Fact>>?>(initialValue = null) {
            value = resultOf { memoryStore().getByScopeAndSpace(memoryScope, spaceId) }
                .onError { message, error -> Logger.w("AssistantMemoryPage", "读取助手记忆失败: $message", error) }
        }.value
    }
    val pinnedMemories = pinnedRead?.getOrNull().orEmpty()
    val facts = savedRead?.getOrNull().orEmpty()

    val repository: AssistantRepository = koinInject()
    var showKnowledge by rememberSaveable(assistantId) { mutableStateOf(false) }
    val currentAssistant = assistant
    if (showKnowledge && currentAssistant != null) {
        AssistantExtensionPicker(currentAssistant, AssistantExtensionKind.KNOWLEDGE_BASE, repository) {
            showKnowledge = false
        }
        return
    }

    SettingsSubPageScaffold(title = stringResource(R.string.ui106_assistant_memory_knowledge), onBack = onBack) {
        val a = assistant
        if (a == null) {
            item { Ui106AssistantUnavailable(assistantResult) }
            return@SettingsSubPageScaffold
        }
        item(key = "assistant_knowledge_scope") {
            CardGroup {
                item(
                    onClick = { showKnowledge = true },
                    leadingContent = { Icon(MuseIcons.bookOpen, null, Modifier.size(MuseIconSizes.iconMedium)) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_ext_knowledge_base)) },
                    supportingContent = { Ui106AssistantKnowledgeScope(a, repository) },
                    trailingContent = { ChevronRight() },
                )
            }
        }
        item {
            CardGroup(modifier = museAnimateItem()) {
                item(
                    headlineContent = { Text(stringResource(R.string.settings141_scope_assistant_memory)) },
                    trailingContent = {
                        MuseSwitch(
                            contentDescription = stringResource(R.string.settings141_scope_assistant_memory),
                            checked = a.memoryEnabled,
                            onCheckedChange = { v -> update { it.copy(memoryEnabled = v) } },
                        )
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_use_global_memory)) },
                    trailingContent = {
                        MuseSwitch(
                            contentDescription = stringResource(R.string.assistant_detail_use_global_memory),
                            checked = a.useGlobalMemory,
                            onCheckedChange = { v -> update { it.copy(useGlobalMemory = v) } },
                        )
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_recent_chats_reference)) },
                    trailingContent = {
                        MuseSwitch(
                            contentDescription = stringResource(R.string.assistant_detail_recent_chats_reference),
                            checked = a.enableRecentChatsReference,
                            onCheckedChange = { v -> update { it.copy(enableRecentChatsReference = v) } },
                        )
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_time_reminder)) },
                    trailingContent = {
                        MuseSwitch(
                            contentDescription = stringResource(R.string.assistant_detail_time_reminder),
                            checked = a.enableTimeReminder,
                            onCheckedChange = { v -> update { it.copy(enableTimeReminder = v) } },
                        )
                    },
                )
                // 置顶注入独立开关：与「使用全局记忆」解耦。
                // 置顶内容比普通记忆稳定，用户可能想留着但不希望每轮付上下文成本。
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_pinned_injection)) },
                    trailingContent = {
                        MuseSwitch(
                            contentDescription = stringResource(R.string.assistant_detail_pinned_injection),
                            checked = a.enablePinnedInjection,
                            onCheckedChange = { v -> update { it.copy(enablePinnedInjection = v) } },
                        )
                    },
                )
            }
        }
        // 手动记忆入口
        item {
            CardGroup(modifier = museAnimateItem(), title = { Text(stringResource(R.string.assistant_detail_manual_memory)) }) {
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_add_memory)) },
                    trailingContent = { ChevronRight() },
                    onClick = { showAddFactDialog = true },
                )
            }
        }
        if (pinnedRead == null || pinnedRead.isError) {
            item(key = "assistant_pinned_memories") {
                CardGroup(
                    title = { Text(stringResource(R.string.assistant_detail_pinned_memory_heading)) },
                ) {
                    content { AssistantMemoryReadStatus(loading = pinnedRead == null, onRetry = { retryPinned++ }) }
                }
            }
        } else if (pinnedMemories.isNotEmpty()) {
            item(key = "assistant_pinned_memories") {
                CardGroup(
                    modifier = museAnimateItem(),
                    title = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.settings141_scope_pin_count, pinnedMemories.size))
                            if (pinnedMemories.any { it.assistantId == null }) {
                                Text(
                                    text = stringResource(R.string.settings141_scope_pin_impact),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                ) {
                    pinnedMemories.forEach { entry ->
                        item(
                            key = entry.id,
                            headlineContent = {
                                Text(entry.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = {
                                val date = if (entry.isLegacy) {
                                    stringResource(R.string.memory_unbound_pin, entry.createdAt)
                                } else entry.createdAt
                                Text(
                                    stringResource(
                                        if (entry.assistantId == null) R.string.settings141_scope_global_pin
                                        else R.string.settings141_scope_personal_pin,
                                        date,
                                    ),
                                )
                            },
                            // 置顶记忆可单条取消：此前这里只能看，没有任何操作入口。
                            trailingContent = {
                                MuseTactileButton(
                                    icon = MuseIcons.trash,
                                    onClick = {
                                        scope.launch {
                                            resultOf {
                                                check(pinnedMemoryStore.removeVisible(entry.id, pinOwner, includeGlobalPinned))
                                            }.onError { _, error ->
                                                Logger.w("AssistantMemoryPage", "取消置顶失败", error)
                                                MuseToast.show(localizedResources.getString(R.string.memory_unpin_failed))
                                            }
                                            refreshKey++
                                        }
                                    },
                                    contentDescription = stringResource(
                                        if (entry.assistantId == null) R.string.settings141_scope_global_unpin
                                        else R.string.assistant_detail_pinned_remove_cd,
                                    ),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                        )
                    }
                }
            }
        }
        // 已存记忆列表(支持展开、长按编辑和删除)
        item(key = "assistant_saved_memories") {
            CardGroup(
                modifier = museAnimateItem(),
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            if (savedRead is Result.Success) {
                                stringResource(R.string.assistant_detail_saved_memory_count, facts.size)
                            } else {
                                stringResource(R.string.assistant_detail_saved_memory_heading)
                            },
                        )
                        if (facts.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.assistant_detail_saved_memory_interaction_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
            ) {
                if (savedRead == null || savedRead.isError) {
                    content { AssistantMemoryReadStatus(loading = savedRead == null, onRetry = { retrySaved++ }) }
                } else if (facts.isEmpty()) {
                    item(headlineContent = { Text(stringResource(R.string.assistant_detail_no_memory)) })
                } else {
                    facts.forEach { fact ->
                        item(
                            key = fact.id,
                            onClick = {
                                if (expandedFactIds[fact.id] == true) {
                                    expandedFactIds.remove(fact.id)
                                } else {
                                    expandedFactIds[fact.id] = true
                                }
                            },
                            onLongClick = {
                                factInput = fact.fact
                                editingFactId = fact.id
                            },
                            headlineContent = {
                                val expanded = expandedFactIds[fact.id] == true
                                Text(
                                    text = fact.fact,
                                    maxLines = if (expanded) Int.MAX_VALUE else 2,
                                    overflow = if (expanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = { Text(fact.createdAt) },
                            trailingContent = {
                                var showDeleteConfirm by remember { mutableStateOf(false) }
                                MuseTactileButton(
                                    icon = MuseIcons.trash,
                                    onClick = { showDeleteConfirm = true },
                                    contentDescription = stringResource(R.string.common_delete),
                                )
                                if (showDeleteConfirm) {
                                    ConfirmDeleteDialog(
                                        title = stringResource(R.string.assistant_detail_delete_memory),
                                        itemName = fact.fact,
                                        // MEM-04: 统一句式 + 后果说明(该助手不再引用这条记忆)
                                        consequence = stringResource(R.string.assistant_memory_delete_consequence),
                                        onConfirm = {
                                            showDeleteConfirm = false
                                            scope.launch {
                                                val deleted =
                                                    resultOf {
                                                        memoryStore().delete(
                                                            id = fact.id,
                                                            assistantId = if (memoryScope == "main") "default" else memoryScope,
                                                            scope = memoryScope,
                                                            spaceId = spaceId,
                                                        )
                                                    }
                                                        .onError { message, error ->
                                                            Logger.w("AssistantMemoryPage", "删除助手记忆失败: $message", error)
                                                        }
                                                        .getOrNull() == true
                                                if (deleted) {
                                                    expandedFactIds.remove(fact.id)
                                                } else {
                                                    MuseToast.show(localizedResources.getString(R.string.persona_memory_delete_failed))
                                                }
                                                refreshKey++
                                            }
                                        },
                                        onDismiss = { showDeleteConfirm = false },
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    // 手动新增/长按编辑共用对话框。
    if (showAddFactDialog || editingFactId != null) {
        val targetFactId = editingFactId
        val isEditing = targetFactId != null
        fun dismissFactEditor() {
            if (savingFact) return
            showAddFactDialog = false
            editingFactId = null
            factInput = ""
        }
        MuseDialog(
            onDismissRequest = ::dismissFactEditor,
            title = stringResource(
                if (isEditing) {
                    R.string.assistant_detail_edit_memory_dialog_title
                } else {
                    R.string.assistant_detail_add_memory_dialog_title
                },
            ),
            content = {
                MuseTextField(
                    enabled = !savingFact,
                    value = factInput,
                    onValueChange = { factInput = it },
                    label = { Text(stringResource(R.string.assistant_detail_input_fact)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                )
            },
            confirmText = stringResource(R.string.common_save),
            // MEM-07: 空内容禁用保存按钮
            confirmEnabled = !savingFact && factInput.isNotBlank(),
            onConfirm = {
                if (savingFact) return@MuseDialog
                savingFact = true
                val content = factInput.trim()
                scope.launch {
                    // Keep the same assistant/scope store that prompt assembly reads from.
                    val result =
                        resultOf {
                            if (targetFactId == null) {
                                memoryStore().add(FactStore.Fact(fact = content), scope = memoryScope, spaceId = spaceId) > 0L
                            } else {
                                memoryStore().update(id = targetFactId, content = content, scope = memoryScope, spaceId = spaceId)
                            }
                        }
                    savingFact = false
                    val saved = result.getOrNull() ?: false
                    if (saved) {
                        targetFactId?.let { expandedFactIds[it] = true }
                        refreshKey++
                        dismissFactEditor()
                    } else if (result.isError) {
                        val message = (result as? Result.Error)?.let { it.throwable?.message ?: it.message }.orEmpty()
                        MuseToast.show(
                            localizedResources.getString(
                                if (targetFactId == null) R.string.memory_add_failed else R.string.memory_edit_failed,
                                message.ifBlank { missingValueText },
                            ),
                        )
                    } else {
                        MuseToast.show(missingValueText)
                    }
                }
            },
            dismissText = if (savingFact) null else stringResource(R.string.common_cancel),
            onDismiss = ::dismissFactEditor,
        )
    }
}

/** v2.0.1: 推理等级本地化显示名（value 匹配仍用枚举 name）。 */
@androidx.annotation.StringRes
internal fun reasoningLevelLabelRes(level: ReasoningLevel): Int = when (level) {
    ReasoningLevel.OFF -> R.string.reasoning_level_off
    ReasoningLevel.AUTO -> R.string.reasoning_level_auto
    ReasoningLevel.LOW -> R.string.reasoning_level_low
    ReasoningLevel.MEDIUM -> R.string.reasoning_level_medium
    ReasoningLevel.HIGH -> R.string.reasoning_level_high
    ReasoningLevel.XHIGH -> R.string.reasoning_level_xhigh
}

internal fun shareAssistantJson(context: android.content.Context, a: AssistantEntity) {
    val shareable = ShareableAssistant(
        name = a.name.ifBlank { "Assistant" },
        description = a.systemPrompt.take(200),
        systemPrompt = a.systemPrompt,
        temperature = a.temperature ?: 0.8f,
        topP = a.topP ?: 0.95f,
        maxTokens = a.maxTokens ?: 2048,
        emoji = a.avatarEmoji,
    )
    val json = CharacterSharer.exportToJson(shareable)
    val safeName = a.name.ifBlank { "assistant" }
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
    CharacterSharer.shareJson(context, json, "${safeName}_muse.json")
}

internal fun AssistantEntity.exclusiveProvider(providers: List<ProviderConfig>): ProviderConfig? = providers.firstOrNull { provider ->
    (providerId.isNullOrBlank() || provider.id == providerId) && provider.models.any { it.id == modelId }
}

internal fun AssistantEntity.exclusiveModelName(providers: List<ProviderConfig>): String? =
    exclusiveProvider(providers)?.let { provider ->
        provider.models.firstOrNull { it.id == modelId && it.supportsTextChat() && provider.hasProviderCredentials(it.id) }
    }?.name

@Composable
private fun AssistantMemoryReadStatus(loading: Boolean, onRetry: () -> Unit) {
    if (loading) {
        MuseLoadingState(message = stringResource(R.string.assistant_detail_loading))
    } else {
        MuseErrorStateBox(
            message = stringResource(R.string.assistant_detail_memory_load_failed),
            onRetry = onRetry,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}
