package io.zer0.muse.ui.assistant

import io.zer0.muse.ui.theme.bodySmallMedium
import io.zer0.muse.ui.theme.mediumEmphasis
import androidx.compose.material3.LocalTextStyle
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.pin.PinnedMemoryStore
import io.zer0.muse.R
import io.zer0.muse.data.ChatBackgroundTarget
import io.zer0.muse.data.ChatPreferences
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
import io.zer0.muse.ui.common.animation.museSharedElement
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSlider
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.museAnimateItem
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.CardGroupScope
import io.zer0.muse.ui.settings.ChatBackgroundButtons
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.settings.rememberChatBackgroundEditor
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.koin.compose.koinInject
import java.io.File

// ──────────────────────────────────────────────────────────────────────────────
// 即时保存 helper: 不用 ViewModel,直接读 AssistantRepository
// ──────────────────────────────────────────────────────────────────────────────

/**
 * 收集指定 [assistantId] 对应的 [AssistantEntity],自动跟随仓库变化。
 * 返回 null 表示尚未加载。
 */
@Composable
fun rememberAssistant(assistantId: String): AssistantEntity? {
    val repo: AssistantRepository = koinInject()
    return produceState<AssistantEntity?>(initialValue = null, assistantId) {
        repo.observeAll.map { list -> list.find { it.id == assistantId } }.collect { value = it }
    }.value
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
    return remember(assistantId) {
        { transform ->
            scope.launch {
                mutex.withLock {
                    repo.update(assistantId, transform)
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
) {
    val assistant = rememberAssistant(assistantId)
    val update = rememberAssistantUpdater(assistantId)
    val titleDefault = stringResource(R.string.assistant_detail_title_default)
    val title = assistant?.name?.ifBlank { titleDefault } ?: titleDefault

    // v1.0.28: 助手详情页直接展示模型选择入口,避免用户不知道基础页有模型选择
    val settings: SettingsRepository = koinInject()
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val allModels = remember(providers) { providers.flatMap { it.models } }
    val globalSelectedModelId by settings.selectedModelIdFlow.collectAsStateWithLifecycle(initialValue = null)
    var showModelPicker by remember { mutableStateOf(false) }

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
        if (uri != null && target != null) {
            scope.launch {
                CharacterCardExporter.exportToJson(context, target, uri)
                    .onSuccess { MuseToast.show(toastExported) }
                    .onFailure { MuseToast.show(toastExportFailed.format(it.message ?: ""), 3500) }
            }
        }
    }

    SettingsSubPageScaffold(title = title, onBack = onBack) {
        item {
            // 头部: 大头像 + 名称 + systemPrompt 摘要
            // v2.x: 动效补齐 — 头部入场(令牌 animateItem)
            Column(
                modifier = museAnimateItem()
                    .fillMaxWidth()
                    .padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 有图片头像才可点开看大图；emoji / 首字母头像没有"放大"这回事，
                // 不给它一个按下去没反应的形状（走查 三-A10）
                var avatarViewerOpen by remember { mutableStateOf(false) }
                val avatarModel = assistant?.avatarImageUrl?.takeIf { it.isNotBlank() && assistant.hasImageAvatar() }
                AssistantAvatar(
                    assistant = assistant ?: placeholderAssistant(),
                    avatarSize = 80.dp,
                    // F2 链路 A 终点：与助手列表行头像同源共享（key 用路由 id，加载前后一致）
                    modifier = Modifier
                        .museSharedElement(key = "assistant-avatar-$assistantId")
                        .then(
                            if (avatarModel == null) {
                                Modifier
                            } else {
                                Modifier
                                    .clip(CircleShape)
                                    .clickable(role = Role.Image) { avatarViewerOpen = true }
                            },
                        ),
                )
                if (avatarViewerOpen && avatarModel != null) {
                    io.zer0.muse.ui.common.media.FullScreenMediaViewer(
                        images = listOf(avatarModel),
                        initialIndex = 0,
                        onDismiss = { avatarViewerOpen = false },
                    )
                }
                Text(
                    text = assistant?.name?.ifBlank { stringResource(R.string.assistant_detail_unnamed) }
                        ?: stringResource(R.string.assistant_detail_loading),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (assistant != null) {
                    val desc = assistant.summary.ifBlank {
                        stringResource(R.string.assistant_summary_empty)
                    }
                    if (desc.isNotBlank()) {
                        Text(
                            text = desc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        // v1.0.28: 模型选择入口 — 在详情页直接展示当前使用的模型,点击可切换
        // v2.x: 动效补齐 — 卡片组入场(令牌 animateItem)
        item {
            CardGroup(modifier = museAnimateItem()) {
                item(
                    onClick = { showModelPicker = true },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.sparkle,
                            contentDescription = null,
                            tint = if (assistant?.modelId != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(24.dp),
                        )
                    },
                    headlineContent = {
                        val a = assistant
                        val globalModelName = allModels
                            .firstOrNull { it.id == globalSelectedModelId }?.name
                            ?.substringAfterLast('/')
                            ?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.assistant_detail_global_default)
                        val currentModelName = a?.modelId?.let { mid ->
                            allModels.firstOrNull { it.id == mid }?.name ?: mid
                        }
                        Column {
                            Text(
                                text = stringResource(R.string.assistant_detail_exclusive_model),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (currentModelName != null) {
                                Text(
                                    text = currentModelName,
                                    style = MaterialTheme.typography.bodySmallMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.assistant_detail_using_global_model, globalModelName),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    trailingContent = { ChevronRight() },
                )
            }
        }
        item {
            CardGroup(
                modifier = museAnimateItem().padding(horizontal = 0.dp), // inset-guard: allow（外层列表已提供 screen 边距）
            ) {
                item(
                    onClick = onOpenBasic,
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.robot) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_basic)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = onOpenPrompt,
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.fileText) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_prompt)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = onOpenExtensions,
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.puzzle) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_extensions)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = onOpenMemory,
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.brain) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_memory)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = onOpenAdvanced,
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.flask) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_advanced)) },
                    trailingContent = { ChevronRight() },
                )
            }
        }
        // 角色卡文件导出（PNG / JSON），供支持同类角色卡格式的外部工具导入
        item {
            UserPersonaCard(assistantId, modifier = museAnimateItem())
            CardGroup(
                modifier = museAnimateItem(),
                title = { Text(stringResource(R.string.assistant_detail_export_section)) },
            ) {
                item(
                    onClick = {
                        val a = assistant ?: return@item
                        exportPngTarget = a
                        val safeName = a.name.ifBlank { "assistant" }
                            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                        exportPngLauncher.launchSafely("$safeName.png", context)
                    },
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.image) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_export_png)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = {
                        val a = assistant ?: return@item
                        exportJsonTarget = a
                        val safeName = a.name.ifBlank { "assistant" }
                            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                        exportJsonLauncher.launchSafely("$safeName.json", context)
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
                    onClick = {
                        val a = assistant ?: return@item
                        scope.launch {
                            val ok = AssistantCardExporter.share(context, a)
                            if (!ok) {
                                MuseToast.show(
                                    localizedResources.getString(R.string.assistant_detail_share_muse_failed, "pack"),
                                    3000,
                                )
                            }
                        }
                    },
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.share) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_share_pack)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = {
                        val a = assistant ?: return@item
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
                    },
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.share) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_share_muse_card)) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    onClick = {
                        val a = assistant ?: return@item
                        shareAssistantJson(context, a)
                    },
                    leadingContent = { io.zer0.muse.ui.common.form.MuseSettingsIcon(MuseIcons.fileText) },
                    headlineContent = { Text(stringResource(R.string.assistant_detail_share_muse_json)) },
                    trailingContent = { ChevronRight() },
                )
            }
        }
    }

    // v1.0.28: 模型选择对话框(与 AssistantBasicPage 共用同一 UI 模式)
    if (showModelPicker) {
        AssistantModelPickerDialog(
            assistant = assistant,
            providers = providers,
            allModels = allModels,
            globalSelectedModelId = globalSelectedModelId,
            update = update,
            onDismiss = { showModelPicker = false },
        )
    }
}

/** 占位助手实体(加载中时用于渲染头像)。 */
private fun placeholderAssistant() = AssistantEntity(id = "", name = "")

/**
 * CONS-04: 模型选择对话框(助手详情页 / 基础页共用,收敛重复 UI)。
 *
 * 顶部突出"使用全局默认"卡片,下方按 Provider 分组列出模型。
 *
 * @param assistant 当前助手实体(null 表示加载中)
 * @param providers 可用 Provider 列表
 * @param allModels 所有 Provider 的模型扁平列表(用于显示全局默认模型名称)
 * @param globalSelectedModelId 全局当前选中模型 id
 * @param update 写回助手的更新闭包(与 rememberAssistantUpdater 返回类型一致)
 * @param onUseGlobalDefault 点击"使用全局默认"时的更新逻辑(各调用方保留原行为)
 * @param onDismiss 关闭对话框回调
 */
@Composable
private fun AssistantModelPickerDialog(
    assistant: AssistantEntity?,
    providers: List<ProviderConfig>,
    allModels: List<Model>,
    globalSelectedModelId: String?,
    update: ((AssistantEntity) -> AssistantEntity) -> Unit,
    onDismiss: () -> Unit,
) {
    // P3-5: 「使用全局默认」语义收敛到组件内部 — 两处调用点此前分别传
    // copy(modelId=null) 与 copy(modelId=null, providerId=null),漂移导致
    // 一处仍残留旧 providerId;统一清空 modelId+providerId,完全跟随全局默认。
    val useGlobalDefault: () -> Unit = { update { it.copy(modelId = null, providerId = null) } }
    val globalDefaultSelected = stringResource(R.string.assistant_detail_global_default_selected)
    val globalDefaultCard = stringResource(R.string.assistant_detail_use_global_default_card)
    val globalModelName = allModels
        .firstOrNull { it.id == globalSelectedModelId }?.name
        ?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.assistant_detail_global_default)
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.assistant_detail_select_model),
        confirmText = stringResource(R.string.common_close),
        onConfirm = onDismiss,
        content = {
            Column(modifier = Modifier.fillMaxWidth()) {
                val currentModelId = assistant?.modelId
                Surface(
                    color = if (currentModelId == null) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    shape = MuseShapes.medium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            useGlobalDefault()
                            onDismiss()
                        }
                        .padding(vertical = 4.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                    ) {
                        Text(
                            text = if (currentModelId == null) globalDefaultSelected else globalDefaultCard,
                            style = LocalTextStyle.current.mediumEmphasis,
                            color = if (currentModelId == null) {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        Text(
                            text = globalModelName,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (currentModelId == null) {
                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                providers.forEach { provider ->
                    if (provider.models.isNotEmpty()) {
                        Text(
                            text = provider.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                        )
                        provider.models.forEach { model ->
                            MuseCapsuleButton(
                                text = if (model.id == currentModelId) {
                                    stringResource(R.string.assistant_detail_model_selected, model.name)
                                } else {
                                    model.name
                                },
                                onClick = {
                                    update { it.copy(modelId = model.id, providerId = provider.id) }
                                    onDismiss()
                                },
                                variant = IosCapsuleButtonVariant.Text,
                            )
                        }
                    }
                }
            }
        },
    )
}

// ──────────────────────────────────────────────────────────────────────────────
// 子页 1: 基础(基础信息 + 模型 + 头像)
// ──────────────────────────────────────────────────────────────────────────────

/**
 * 基础子页 — 名称 / 头像 Emoji / 头像图片 / 模型 / 采样参数 / 推理等级 / 流式输出。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantBasicPage(assistantId: String, onBack: () -> Unit) {
    val assistant = rememberAssistant(assistantId)
    val update = rememberAssistantUpdater(assistantId)
    val context = LocalContext.current
    // v1.52: 注入 SettingsRepository 获取 providers 列表,用于模型选择器
    val settings: SettingsRepository = koinInject()
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    // 缓存所有 Provider 的模型扁平列表,避免在列表项内每次重组都 flatMap 创建新 List
    val allModels = remember(providers) { providers.flatMap { it.models } }
    // Phase 6: 全局当前选中模型 id,用于显示全局默认模型名称
    val globalSelectedModelId by settings.selectedModelIdFlow.collectAsStateWithLifecycle(initialValue = null)
    // 助手没单独设温度时，界面要说清「默认」实际是多少，滑块也得落在同一个值上
    val chatPrefs by settings.chatPreferencesFlow.collectAsStateWithLifecycle(initialValue = ChatPreferences())
    // 模型选择对话框
    var showModelPicker by remember { mutableStateOf(false) }

    val avatarEditor = viewModel<AssistantAvatarEditorState>(key = "assistant-avatar:$assistantId")
    val pickAvatarLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        avatarEditor.picked(context, uri)
    }

    val backgroundEditor = rememberChatBackgroundEditor(settings, key = "assistant:$assistantId")
    val assistantBackgrounds by settings.assistantChatBackgroundFlow.collectAsStateWithLifecycle(initialValue = emptyMap())

    AssistantTextEditorScaffold(
        assistant = assistant,
        section = AssistantTextSection.BASIC,
        title = stringResource(R.string.assistant_detail_basic),
        onBack = onBack,
    ) { editor ->
        val a = assistant
        if (a == null || editor == null) {
            item { Text(stringResource(R.string.assistant_detail_loading), color = MaterialTheme.colorScheme.onSurfaceVariant) }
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
        // 卡片组 2: 名称与 Emoji
        // v2.x: 动效补齐 — 卡片组入场(令牌 animateItem)
        item {
            CardGroup(modifier = museAnimateItem()) {
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.NAME,
                            label = R.string.common_name,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                )
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.AVATAR,
                            label = R.string.assistant_detail_avatar_emoji_label,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                )
            }
        }
        // 卡片组 3: 模型与采样参数
        // v2.x: 动效补齐 — 卡片组入场(令牌 animateItem)
        item {
            CardGroup(modifier = museAnimateItem()) {
                // Phase 6: 模型选择器 UX 改进 — 更大点击区域、前置图标、显示全局模型名称
                item(
                    onClick = { showModelPicker = true },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.sparkle,
                            contentDescription = null,
                            tint = if (a.modelId != null) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(24.dp),
                        )
                    },
                    headlineContent = {
                        val globalModelName = allModels
                            .firstOrNull { it.id == globalSelectedModelId }?.name
                            ?.substringAfterLast('/')
                            ?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.assistant_detail_global_default)
                        val currentModelName = a.modelId?.let { mid ->
                            allModels.firstOrNull { it.id == mid }?.name ?: mid
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                        ) {
                            Text(stringResource(R.string.assistant_detail_exclusive_model), style = MaterialTheme.typography.bodyMedium)
                            if (currentModelName != null) {
                                Text(
                                    text = currentModelName,
                                    style = MaterialTheme.typography.bodySmallMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.assistant_detail_using_global_model, globalModelName),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    trailingContent = { ChevronRight() },
                )
                item(
                    headlineContent = {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(
                                    R.string.assistant_detail_temperature,
                                    a.temperature?.let { "%.2f".format(it) }
                                        ?: stringResource(
                                            R.string.assistant_detail_default_value,
                                            "%.2f".format(chatPrefs.globalTemperature),
                                        ),
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            MuseSlider(
                                value = a.temperature ?: chatPrefs.globalTemperature,
                                onValueChange = { v -> update { it.copy(temperature = v) } },
                                valueRange = 0f..2f,
                                steps = 39,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                MuseCapsuleButton(
                                    text = stringResource(R.string.assistant_detail_use_default),
                                    onClick = { update { it.copy(temperature = null) } },
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                )
                                MuseCapsuleButton(
                                    text = "0.7",
                                    onClick = { update { it.copy(temperature = 0.7f) } },
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                )
                                MuseCapsuleButton(
                                    text = "1.0",
                                    onClick = { update { it.copy(temperature = 1.0f) } },
                                    variant = IosCapsuleButtonVariant.Text,
                                    fillWidth = false,
                                )
                            }
                        }
                    },
                )
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.TOP_P,
                            label = R.string.assistant_detail_top_p_label,
                            singleLine = true,
                        )
                    },
                )
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.MAX_TOKENS,
                            label = R.string.assistant_detail_max_tokens_label,
                            singleLine = true,
                        )
                    },
                )
                item(
                    headlineContent = {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = stringResource(R.string.assistant_detail_context_message_count, a.contextMessageSize),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            MuseSlider(
                                value = a.contextMessageSize.toFloat(),
                                onValueChange = { v ->
                                    update { it.copy(contextMessageSize = v.toInt()) }
                                },
                                valueRange = 1f..50f,
                                valueFormatter = { "${it.toInt()}" },
                            )
                        }
                    },
                )
                item(
                    headlineContent = {
                        // 推理等级下拉
                        // v2.0.1: 显示名本地化（value 保持枚举 name 存储键）。
                        val levelOptions = mutableListOf<Pair<String, String>>()
                        for (level in ReasoningLevel.entries) {
                            levelOptions += level.name to stringResource(reasoningLevelLabelRes(level))
                        }
                        MuseDropdown(
                            value = a.reasoningLevel,
                            onValueChange = { selected -> update { it.copy(reasoningLevel = selected) } },
                            label = stringResource(R.string.assistant_detail_reasoning_level),
                            options = levelOptions,
                        )
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_stream_output)) },
                    trailingContent = {
                        MuseSwitch(
                            checked = a.streamOutput,
                            onCheckedChange = { v -> update { it.copy(streamOutput = v) } },
                        )
                    },
                )
            }
        }
        // 卡片组 4: 简介 + 显示名 + 群聊(v1.0.19 Assistant 字段补齐)
        // v2.x: 动效补齐 — 卡片组入场(令牌 animateItem)
        item {
            CardGroup(modifier = museAnimateItem()) {
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.SUMMARY,
                            label = R.string.assistant_detail_summary,
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_use_assistant_name)) },
                    trailingContent = {
                        MuseSwitch(
                            checked = a.useAssistantName,
                            onCheckedChange = { v -> update { it.copy(useAssistantName = v) } },
                        )
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_allow_group_chat)) },
                    trailingContent = {
                        MuseSwitch(
                            checked = a.allowGroupChat,
                            onCheckedChange = { v -> update { it.copy(allowGroupChat = v) } },
                        )
                    },
                )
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
    }

    AssistantAvatarDialogs(avatarEditor)

    // Phase 6: 模型选择对话框 UX 改进 — 顶部突出“使用全局默认”卡片,显示全局模型名称
    if (showModelPicker) {
        AssistantModelPickerDialog(
            assistant = assistant,
            providers = providers,
            allModels = allModels,
            globalSelectedModelId = globalSelectedModelId,
            update = update,
            onDismiss = { showModelPicker = false },
        )
    }
}

// ──────────────────────────────────────────────────────────────────────────────
// 子页 2: 提示词
// ──────────────────────────────────────────────────────────────────────────────

/**
 * 提示词子页 — systemPrompt / messageTemplate / presetMessagesJson。
 */
@Composable
fun AssistantPromptPage(assistantId: String, onBack: () -> Unit) {
    val assistant = rememberAssistant(assistantId)
    val update = rememberAssistantUpdater(assistantId)

    AssistantTextEditorScaffold(
        assistant = assistant,
        section = AssistantTextSection.PROMPT,
        title = stringResource(R.string.assistant_detail_prompt),
        onBack = onBack,
    ) { editor ->
        val a = assistant
        if (a == null || editor == null) {
            item { Text(stringResource(R.string.assistant_detail_loading), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@AssistantTextEditorScaffold
        }
        item {
            CardGroup(modifier = museAnimateItem()) {
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.PERSONA,
                            label = R.string.assistant_detail_persona_definition_label,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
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
                            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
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
                            AssistantTextField.SYSTEM_PROMPT,
                            label = R.string.assistant_detail_system_prompt_label,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 140.dp),
                        )
                    },
                    supportingContent = { AssistantBuiltinPromptAction(editor) },
                )
                item(
                    headlineContent = {
                        AssistantDraftTextField(
                            editor,
                            AssistantTextField.MESSAGE_TEMPLATE,
                            label = R.string.assistant_detail_message_template_label,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 100.dp),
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
                            modifier = Modifier.fillMaxWidth().heightIn(min = 80.dp),
                        )
                    },
                )
            }
        }
        item(key = "assistant_role_history") {
            AssistantRoleHistoryCard(a, canRestore = !editor.dirty && !editor.saving)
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = MuseSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    MuseChip(
                        label = stringResource(R.string.voice_reply_follow_global),
                        selected = overrideFreq == null,
                        onClick = {
                            if (overrideFreq != null) scope.launch { voiceStore.clearOverride(assistantId) }
                        },
                    )
                    VoiceReplyFrequency.entries.forEach { level ->
                        MuseChip(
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
    val assistant = rememberAssistant(assistantId)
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
            item { Text(stringResource(R.string.assistant_detail_loading), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@SettingsSubPageScaffold
        }
        item {
            CardGroup(modifier = museAnimateItem()) {
                AssistantExtensionKind.entries.forEach { kind ->
                    if (kind == AssistantExtensionKind.KNOWLEDGE_BASE) {
                        item(
                            onClick = onOpenTools,
                            headlineContent = { Text(stringResource(R.string.assistant_detail_ext_tool)) },
                            supportingContent = {
                                val count = repo.parseToolIds(current).distinct().size
                                Text(extensionCountLabel(count, R.string.assistant_tool_defaults))
                            },
                            trailingContent = { ChevronRight() },
                        )
                    }
                    item(
                        onClick = { activeType = kind },
                        headlineContent = { Text(stringResource(kind.titleRes)) },
                        supportingContent = {
                            Text(extensionCountLabel(repo.extensionIds(current, kind).size, kind.defaultRes))
                        },
                        trailingContent = { ChevronRight() },
                    )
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
    val assistant = rememberAssistant(assistantId)
    val update = rememberAssistantUpdater(assistantId)
    // v2.6.2: 预解析提示文案 —— 回调 lambda 中直接用 context.getString 会触发
    // lint LocalContextGetResourceValueCall（应使用 stringResource 在组合期取值）。
    val missingValueText = androidx.compose.ui.res.stringResource(R.string.assistant_detail_memory_edit_missing)

    // P2-9: 手动记忆读写生产侧同源 store — 默认助手(空/"default")→ 全局 facts.db、
    // scope "main";子助手 → FactDbProvider 分库 facts_<id>.db、scope = assistantId。
    // 与 SystemPromptAssembler / ChatViewModel 的读取口径一致,修复此前读写全局池对 AI 无效。
    val factDbProvider: FactDbProvider = koinInject()
    val settings: SettingsRepository = koinInject()
    val scope = rememberCoroutineScope()
    var showAddFactDialog by remember { mutableStateOf(false) }
    var editingFactId by remember { mutableStateOf<Long?>(null) }
    var factInput by remember { mutableStateOf("") }
    val expandedFactIds = remember { androidx.compose.runtime.mutableStateMapOf<Long, Boolean>() }
    val localizedResources = LocalResources.current
    var refreshKey by remember { mutableStateOf(0) }
    val memoryScope: String =
        if (assistant == null || assistant.id.isBlank() || assistant.id == "default") "main" else assistant.id
    val memoryStore: FactStore =
        // P3-4（审计报告）: 去掉 !! —— memoryScope != "main" 蕴含 assistant 非空，
        // 但显式兜底比依赖这个隐含推理更安全（后续重构很容易破坏）。
        if (memoryScope == "main") {
            koinInject<FactStore>()
        } else {
            factDbProvider.getFactStore(assistant?.id ?: memoryScope)
        }
    // Pinned memories use the same assistant scope as the prompt injector.
    val pinnedMemoryStore: PinnedMemoryStore = koinInject()
    val includeGlobalPinned = assistant?.useGlobalMemory == true || assistantId == "default"
    val pinnedMemories by produceState(
        initialValue = emptyList<PinnedMemoryStore.PinnedEntry>(),
        refreshKey,
        assistantId,
        includeGlobalPinned,
    ) {
        value =
            resultOf { pinnedMemoryStore.getForAssistant(assistantId, includeGlobal = includeGlobalPinned) }
                .onError { message, error -> Logger.w("AssistantMemoryPage", "读取置顶记忆失败: $message", error) }
                .getOrNull()
                .orEmpty()
    }
    // spaceId 取当前 Space,与生产读取(按 currentSpaceId 过滤)保持同一维度。
    val spaceId by produceState(initialValue = "default", refreshKey) {
        value = settings.currentSpaceIdFlow.first().ifBlank { "default" }
    }
    // 注:此处按 scope+space 读取该 store 下 AI 实际使用的事实;增删后递增 refreshKey 触发重新拉取。
    val facts by produceState<List<FactStore.Fact>>(initialValue = emptyList(), refreshKey, memoryScope, spaceId) {
        value =
            resultOf { memoryStore.getByScopeAndSpace(memoryScope, spaceId) }
                .onError { message, error -> Logger.w("AssistantMemoryPage", "读取助手记忆失败: $message", error) }
                .getOrNull()
                .orEmpty()
    }

    SettingsSubPageScaffold(title = stringResource(R.string.assistant_detail_memory), onBack = onBack) {
        val a = assistant
        if (a == null) {
            item { Text(stringResource(R.string.assistant_detail_loading), color = MaterialTheme.colorScheme.onSurfaceVariant) }
            return@SettingsSubPageScaffold
        }
        item {
            CardGroup(modifier = museAnimateItem()) {
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_enable_memory)) },
                    trailingContent = {
                        MuseSwitch(
                            checked = a.memoryEnabled,
                            onCheckedChange = { v -> update { it.copy(memoryEnabled = v) } },
                        )
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_use_global_memory)) },
                    trailingContent = {
                        MuseSwitch(
                            checked = a.useGlobalMemory,
                            onCheckedChange = { v -> update { it.copy(useGlobalMemory = v) } },
                        )
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_recent_chats_reference)) },
                    trailingContent = {
                        MuseSwitch(
                            checked = a.enableRecentChatsReference,
                            onCheckedChange = { v -> update { it.copy(enableRecentChatsReference = v) } },
                        )
                    },
                )
                item(
                    headlineContent = { Text(stringResource(R.string.assistant_detail_time_reminder)) },
                    trailingContent = {
                        MuseSwitch(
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
        if (pinnedMemories.isNotEmpty()) {
            item {
                CardGroup(
                    modifier = museAnimateItem(),
                    title = {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(stringResource(R.string.assistant_detail_global_pinned_count, pinnedMemories.size))
                            Text(
                                text = stringResource(
                                    if (a.useGlobalMemory) {
                                        R.string.assistant_detail_global_pinned_enabled
                                    } else {
                                        R.string.assistant_detail_global_pinned_disabled
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                ) {
                    pinnedMemories.forEach { entry ->
                        item(
                            key = entry.id,
                            headlineContent = {
                                Text(entry.content, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            },
                            supportingContent = { Text(entry.createdAt) },
                            // 置顶记忆可单条取消：此前这里只能看，没有任何操作入口。
                            trailingContent = {
                                MuseTactileButton(
                                    icon = MuseIcons.trash,
                                    onClick = {
                                        scope.launch {
                                            resultOf {
                                                pinnedMemoryStore.removeByIdForAssistant(
                                                    id = entry.id,
                                                    assistantId = assistantId,
                                                    includeGlobal = includeGlobalPinned,
                                                )
                                            }.onError { message, error ->
                                                Logger.w("AssistantMemoryPage", "取消置顶失败: $message", error)
                                            }
                                            refreshKey++
                                        }
                                    },
                                    contentDescription = stringResource(R.string.assistant_detail_pinned_remove_cd),
                                    tint = MaterialTheme.colorScheme.error,
                                )
                            },
                        )
                    }
                }
            }
        }
        // 已存记忆列表(支持展开、长按编辑和删除)
        item {
            CardGroup(
                modifier = museAnimateItem(),
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.assistant_detail_saved_memory_count, facts.size))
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
                if (facts.isEmpty()) {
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
                                                        memoryStore.delete(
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
                                                if (deleted) expandedFactIds.remove(fact.id)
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
                    value = factInput,
                    onValueChange = { factInput = it },
                    label = { Text(stringResource(R.string.assistant_detail_input_fact)) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                )
            },
            confirmText = stringResource(R.string.common_save),
            // MEM-07: 空内容禁用保存按钮
            confirmEnabled = factInput.isNotBlank(),
            onConfirm = {
                val content = factInput.trim()
                scope.launch {
                    // Keep the same assistant/scope store that prompt assembly reads from.
                    val result =
                        resultOf {
                            if (targetFactId == null) {
                                memoryStore.add(FactStore.Fact(fact = content), scope = memoryScope, spaceId = spaceId)
                                true
                            } else {
                                memoryStore.update(id = targetFactId, content = content, scope = memoryScope)
                            }
                        }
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
            dismissText = stringResource(R.string.common_cancel),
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
