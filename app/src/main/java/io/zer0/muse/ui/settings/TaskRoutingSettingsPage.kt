package io.zer0.muse.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.provider.canCheckTextReply
import io.zer0.muse.data.routing.UtilityModelBinding
import io.zer0.muse.data.routing.UtilityModelHealth
import io.zer0.muse.data.routing.UtilityTier
import io.zer0.muse.ui.assistant.ChatModelPickerSelection
import io.zer0.muse.ui.assistant.Ui106ModelPicker
import io.zer0.muse.ui.chat.ListActionFeedback
import io.zer0.muse.ui.chat.rememberListAction
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * v2.x: 辅助模型设置页(原"任务路由"页重构)。
 *
 * 三档模型统一收敛后台辅助任务的模型选择:
 *  - 小工具模型: 标题生成、轻量分类、对话工具轮、封面 prompt、渠道摘要等短任务;
 *  - 大工具模型: 上下文压缩、记忆提取、活动摘要、任务拆解(子代理)等需要理解力的场景;
 *  - 视觉辅助模型: 图片理解 / PDF OCR,点击进入独立页配置(模型选择 + 探针测试)。
 *
 * 级联规则: 大工具留空 → 复用小工具;小工具留空 → 回退主对话模型。
 * 绑定均带 Provider,精确命中所选渠道(修复跨渠道同 id 串台的历史缺陷)。
 *
 * 说明: 原"按对话内容自动分流主模型"的任务分流功能已按用户要求整体移除
 * (安卓端场景过重、使用门槛高);TaskRoutingConfig 存储结构保留以兼容历史数据。
 */
@Composable
fun TaskRoutingSettingsPage(
    onBack: () -> Unit,
    /** v2.x: 打开视觉辅助独立页(辅助模型区块的视觉入口)。 */
    onOpenVision: () -> Unit = {},
) {
    val settings: SettingsRepository = koinInject()
    val load = rememberSettingsLoad()
    val providerSnapshot = load.observe(settings.providersFlow)
    val providers = providerSnapshot.orEmpty()
    // A null binding means inheritance only after all three saved selections have emitted.
    val selection = load.observe(remember(settings) {
        combine(settings.activeProviderIdFlow, settings.selectedModelIdFlow, settings.defaultChatBindingFlow) { provider, model, binding ->
            Triple(provider, model, binding)
        }
    })
    val activeProviderId = selection?.first
    val selectedModelId = selection?.second
    val defaultBinding = selection?.third
    val choices = remember(providers) { routingChoices(providers) }
    val currentProvider = if (defaultBinding != null) {
        choices.firstOrNull { it.id == defaultBinding.providerId }
    } else {
        val provider = providers.firstOrNull { it.enabled && it.id == activeProviderId }
            ?: providers.firstOrNull { it.enabled && it.allowImplicitChatSelection }
        choices.firstOrNull { it.id == provider?.id }
    }
    val currentModel = if (defaultBinding != null) {
        currentProvider?.takeIf { it.enabled }?.models?.firstOrNull { it.id == defaultBinding.modelId }
    } else {
        currentProvider?.models?.firstOrNull { it.id == selectedModelId } ?: currentProvider?.models?.firstOrNull()
    }
    var showMainModelPicker by remember { mutableStateOf(false) }
    // v2.x: 辅助模型(小工具/大工具)绑定状态 + 视觉模型展示
    val utilityBinding by settings.utilityModelBindingFlow.collectAsStateWithLifecycle(initialValue = null)
    val utilityLargeBinding by settings.utilityLargeModelBindingFlow.collectAsStateWithLifecycle(initialValue = null)
    val visionSelection by settings.visionSelectionFlow.collectAsStateWithLifecycle(initialValue = null to null)
    val (visionProviderId, visionModelId) = visionSelection
    val scope = rememberCoroutineScope()
    // v2.x: 辅助模型编辑态(null=无;否则正在编辑的档位)
    var editingUtilityTier by remember { mutableStateOf<UtilityTier?>(null) }
    // v2.x: 辅助模型显示名(绑定带 provider 时优先精确命中)
    val unavailable = stringResource(R.string.provider_reselect_model)
    val utilitySmallLabel = utilityBinding?.let { routingLabel(choices, it) ?: unavailable }
    val utilityLargeLabel = utilityLargeBinding?.let { routingLabel(choices, it) ?: unavailable }
    val visionLabel = visionModelId?.takeIf { it.isNotBlank() }?.let { modelId ->
        val binding = UtilityModelBinding(visionProviderId.orEmpty(), modelId)
        routingLabel(providers, binding) ?: unavailable
    }
    val customCompressPrompt = load.observe(remember(settings) { settings.customCompressPromptFlow.map { it.orEmpty() } })
    // 默认深度思考：主对话是否默认开推理
    val chatSnapshot = load.observe(settings.chatPreferencesFlow)
    var showCompressPromptDialog by rememberSaveable { mutableStateOf(false) }
    var compressPromptDraft by rememberSaveable { mutableStateOf(customCompressPrompt.orEmpty()) }
    val utilitySmallInheritText = stringResource(R.string.settings_agent_tool_model_not_set_inherit)
    val utilityLargeInheritText = stringResource(R.string.settings_agent_utility_large_not_set_inherit)
    // 辅助模型挂了聊天照常，不在这里摆出来，用户只能翻日志才发现——
    // 这正是「换遍模型都没用」的来源。只提示，不自动换模型。
    val utilityFailures by UtilityModelHealth.failures.collectAsStateWithLifecycle()
    val utilityFailure = remember(utilityFailures, utilityLargeBinding, utilityBinding) {
        listOfNotNull(utilityLargeBinding, utilityBinding)
            .mapNotNull { binding -> UtilityModelHealth.lastFor(binding.providerId, binding.modelId) }
            .maxByOrNull { it.at }
    }

    SettingsSubPageScaffold(
        title = stringResource(SettingsDirectory.title(SettingsEntryId.TASK_ROUTING)),
        onBack = onBack,
    ) {
        if (load.failed || providerSnapshot == null || selection == null || chatSnapshot == null || customCompressPrompt == null) {
            item(key = "loading_models") { load.Pending() }
            return@SettingsSubPageScaffold
        }
        item(key = "main_models_group") {
            val mainSubtitle = when {
                currentModel != null -> listOfNotNull(
                    currentModel.name.ifBlank { currentModel.id },
                    currentProvider?.displayName,
                ).joinToString(" · ")
                defaultBinding != null -> stringResource(R.string.provider_edit_model_unavailable)
                // The shared-model summary supplies the punctuation before its scope note.
                else -> stringResource(R.string.settings_agent_no_models_hint).trimEnd('.', '。')
            }
            key(currentProvider?.id, currentModel?.id) {
                MainModelSettingsGroup(
                    providerId = currentProvider?.id,
                    modelId = currentModel?.id,
                ) { hasFailure ->
                    navigationItem(
                        key = "main_model",
                        modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.ShareDefault),
                        title = stringResource(R.string.settings_shared_default_model),
                        subtitle = stringResource(R.string.settings141_scope_shared_model, mainSubtitle),
                        value = if (hasFailure || (currentModel == null && defaultBinding != null)) {
                            stringResource(R.string.settings_main_model_switch)
                        } else {
                            null
                        },
                        leadingContent = {
                            Icon(
                                imageVector = MuseIcons.chat,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                        onClick = { showMainModelPicker = true },
                    )
                }
            }
        }
        utilityFailure?.let { failure ->
            item(key = "aux_utility_failure") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MuseSpacing.xs),
                ) {
                    Text(
                        text = stringResource(R.string.settings_task_routing_utility_failed_title),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Text(
                        text = stringResource(
                            R.string.provider_utility_failure,
                            failure.modelId,
                            stringResource(modelCallFailureResource(failure.message)),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        item(key = "aux_models_group") {
            val visionSubtitle = visionLabel ?: stringResource(R.string.settings_task_routing_vision_unset)
            CardGroup(title = { Text(stringResource(R.string.settings_task_routing_aux_models_label)) }) {
                item(
                    key = "aux_small",
                    onClick = {
                        editingUtilityTier = UtilityTier.SMALL
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.wrench,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.settings_agent_tool_model_title)) },
                    supportingContent = { Text(utilitySmallLabel ?: utilitySmallInheritText) },
                    trailingContent = { ChevronRight() },
                )
                item(
                    key = "aux_large",
                    onClick = {
                        editingUtilityTier = UtilityTier.LARGE
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.bolt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.settings_agent_subagent_model_title)) },
                    supportingContent = { Text(utilityLargeLabel ?: utilityLargeInheritText) },
                    trailingContent = { ChevronRight() },
                )
                navigationItem(
                    key = "aux_vision",
                    title = stringResource(SettingsDirectory.title(SettingsEntryId.VISION)),
                    subtitle = visionSubtitle,
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.eye,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    onClick = onOpenVision,
                )
            }
        }
        item(key = "model_behavior_group") {
            val compressSubtitle = customCompressPrompt.takeIf { it.isNotBlank() }
                ?: stringResource(R.string.settings_memory_custom_compress_prompt_default)
            CardGroup(title = { Text(stringResource(R.string.ui106_models_behavior)) }) {
                switchItem(
                    key = "default_deep_thinking",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.DefaultThinking),
                    title = stringResource(R.string.settings_chat_default_deep_thinking),
                    checked = chatSnapshot.defaultDeepThinking,
                    onCheckedChange = { v ->
                        scope.launch { settings.updateChatPreferences { it.copy(defaultDeepThinking = v) } }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.atom,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
                navigationItem(
                    key = "aux_compress_prompt",
                    modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.CompressPrompt),
                    title = stringResource(R.string.settings_memory_custom_compress_prompt),
                    subtitle = compressSubtitle,
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.edit,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    onClick = {
                        compressPromptDraft = customCompressPrompt.orEmpty()
                        showCompressPromptDialog = true
                    },
                )
            }
        }
    }

    if (showMainModelPicker) {
        val save = rememberListAction()
        val current = currentProvider?.takeIf { it.id.isNotBlank() }?.let { provider ->
            currentModel?.let { ModelReference(provider.id, it.id) }
        }
        Ui106ModelPicker(
            providers = choices,
            title = stringResource(R.string.settings_shared_default_model),
            selection = ChatModelPickerSelection(globalDefault = current, current = current, hasSessionOverride = false),
            enabled = !save.pending,
            onPick = { providerId, modelId ->
                save.submit(onSuccess = { showMainModelPicker = false }) {
                    resultOf { settings.saveDefaultChatModel(providerId, modelId) }.isSuccess
                }
            },
            onDismiss = { if (!save.pending) showMainModelPicker = false },
            header = { ListActionFeedback(save, R.string.common_save_failed) },
        )
    }

    if (showCompressPromptDialog) {
        val save = rememberListAction()
        MuseDialog(
            onDismissRequest = { if (!save.pending) showCompressPromptDialog = false },
            title = stringResource(R.string.settings_memory_custom_compress_prompt),
            content = {
                Column {
                    MuseTextField(
                        value = compressPromptDraft,
                        onValueChange = { compressPromptDraft = it },
                        enabled = !save.pending,
                        label = { Text(stringResource(R.string.settings_memory_custom_compress_prompt_hint)) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    ListActionFeedback(save, R.string.provider_edit_save_failed)
                }
            },
            confirmText = stringResource(R.string.common_save),
            confirmEnabled = !save.pending,
            onConfirm = {
                val prompt = compressPromptDraft.trim().takeIf { it.isNotBlank() }
                save.submit(onSuccess = { showCompressPromptDialog = false }) {
                    resultOf { settings.saveCustomCompressPrompt(prompt) }.isSuccess
                }
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { if (!save.pending) showCompressPromptDialog = false },
        )
    }

    editingUtilityTier?.let { tier ->
        val save = rememberListAction()
        val large = tier == UtilityTier.LARGE
        val binding = if (large) utilityLargeBinding else utilityBinding
        val current = binding?.takeIf { it.providerId.isNotBlank() && it.modelId.isNotBlank() }
            ?.let { ModelReference(it.providerId, it.modelId) }
        fun select(selection: UtilityModelBinding?) {
            save.submit(onSuccess = { editingUtilityTier = null }) {
                resultOf { settings.saveSelectedUtilityModel(selection, large) }.isSuccess
            }
        }
        Ui106ModelPicker(
            providers = choices,
            title = stringResource(
                if (large) R.string.settings_agent_subagent_model_title else R.string.settings_agent_tool_model_title,
            ),
            selection = ChatModelPickerSelection(globalDefault = null, current = current, hasSessionOverride = false),
            enabled = !save.pending,
            onPick = { providerId, modelId -> select(UtilityModelBinding(providerId, modelId)) },
            onDismiss = { if (!save.pending) editingUtilityTier = null },
            header = {
                MuseCapsuleButton(
                    text = if (large) utilityLargeInheritText else utilitySmallInheritText,
                    onClick = { select(null) },
                    enabled = !save.pending && binding != null,
                    variant = IosCapsuleButtonVariant.Text,
                    fillWidth = false,
                    labelMaxLines = 2,
                )
                ListActionFeedback(save, R.string.common_save_failed)
            },
        )
    }
}

internal fun routingChoices(providers: List<ProviderConfig>): List<ProviderConfig> =
    providers.filter { it.enabled }.mapNotNull { provider ->
        val models = provider.models.filter {
            it.id !in provider.hiddenModelIds && !it.catalogUnavailable && it.canCheckTextReply() && provider.hasProviderCredentials(it.id)
        }
        provider.copy(models = models).takeIf { models.isNotEmpty() }
    }

internal fun routingLabel(providers: List<ProviderConfig>, binding: UtilityModelBinding): String? {
    val provider = providers.firstOrNull { it.enabled && it.id == binding.providerId } ?: return null
    if (!provider.hasProviderCredentials(binding.modelId)) return null
    return provider.models.firstOrNull { it.id == binding.modelId }?.name
}
