package io.zer0.muse.ui.assistant

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.zer0.ai.core.BuiltInTool
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ModelVerification
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.ui.chat.ChatScreen
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.MuseCardPress
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.settings.ProviderLogo
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyLargeEmphasis
import io.zer0.muse.ui.theme.bodyMediumEmphasis
import io.zer0.muse.ui.theme.labelSmallStrong
import io.zer0.muse.ui.theme.pill
import io.zer0.muse.ui.theme.titleSmallStrong

internal data class ChatModelPickerSelection(
    val globalDefault: ModelReference?,
    val current: ModelReference?,
    val hasSessionOverride: Boolean,
    val assistantDefault: ModelReference? = null,
    /** 最近一次真实回复所用模型；与 [current] 不同时，[current] 只是已保存、下一条消息才生效的待用模型。 */
    val actual: ModelReference? = null,
) {
    fun isCurrent(providerId: String, modelId: String): Boolean = current?.providerId == providerId && current.modelId == modelId

    fun labels(providerId: String, modelId: String): List<Int> = buildList {
        if (globalDefault?.providerId == providerId && globalDefault.modelId == modelId) {
            add(R.string.model_switch_global_default)
        }
        if (hasSessionOverride && isCurrent(providerId, modelId)) add(R.string.model_switch_chat_override)
        if (actual != null && actual.providerId == providerId && actual.modelId == modelId) {
            add(R.string.audit11_model_current_actual_label)
        }
        if (actual != null && current != null && actual != current && isCurrent(providerId, modelId)) {
            add(R.string.audit11_model_pending_label)
        }
    }
}

/**
 * 阶段 5: 模型切换底部面板。
 *
 * 设计:
 *  - 上半:Provider 横向 chip 行(单选,切换激活 Provider)
 *  - 下半:当前激活 Provider 的模型列表,按 [groupFor] 分组折叠展示
 *  - 选中态用 primary 月桂绿 Check 图标点缀(符合"深夜台灯"<5% 品牌色铁律)
 *  - 几乎不用 elevation,靠 surfaceVariant 色块和 divider 分组
 *
 * v1.x: 模型列表改造为分组折叠结构,
 *  - 每组头部用 [MuseCardPress] 风格的卡片,点击切换展开/折叠
 *  - 折叠状态用 [rememberSaveable] + 自定义 Saver 持久化(默认折叠)
 *  - 顶部加搜索框过滤模型 id / name
 *  - 多组时显示"全部展开 / 全部折叠"批量操作按钮
 *
 * 调用方:[ChatScreen] TopAppBar 的"模型切换"按钮触发展开。
 *
 * @param providers 全部已配置 Provider
 * @param activeProviderId 当前激活 Provider id
 * @param selectedModelId 当前选中模型 id(null 表示回退到 Provider 首个模型)
 * @param onPickProvider 切换激活 Provider(内部会清空 selectedModelId)
 * @param onPickModel 首项与搜索结果都传实际模型标识
 * @param onPickDefaultModel 兼容需要单独处理首项的调用方
 * @param onRefreshModels 手动刷新当前 Provider 的模型列表(传 provider id)
 * @param isFetchingModels 是否正在拉取模型(显示加载态)
 * @param fetchModelsError 拉取模型错误信息
 * @param onDismiss 关闭面板
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModelSwitchSheet(
    providers: List<ProviderConfig>,
    activeProviderId: String?,
    selectedModelId: String?,
    onPickProvider: (String) -> Unit,
    onPickModel: (String?) -> Unit,
    onPickDefaultModel: (() -> Unit)? = null,
    onRefreshModels: ((String) -> Unit)?,
    isFetchingModels: Boolean,
    fetchModelsError: String?,
    onDismiss: () -> Unit,
    contentHeader: @Composable () -> Unit = {},
    markDefaultWhenUnspecified: Boolean = true,
    dismissOnSelection: Boolean = true,
    chatSelection: ChatModelPickerSelection? = null,
    onInheritAssistantModel: (() -> Unit)? = null,
    onPickExactModel: ((providerId: String, modelId: String) -> Unit)? = null,
    hasDraftImages: Boolean = false,
    scopedActions: ChatModelScopeActions? = null,
) {
    if (chatSelection != null && onPickExactModel != null) {
        Ui106ModelPicker(
            providers = providers,
            title = stringResource(R.string.ui106_models_switch),
            selection = chatSelection,
            onPick = { providerId, modelId ->
                onPickExactModel(providerId, modelId)
                if (dismissOnSelection) onDismiss()
            },
            onDismiss = onDismiss,
            sessionScope = true,
            hasDraftImages = hasDraftImages,
            scopedActions = scopedActions,
            refresh = onRefreshModels?.let {
                Ui106ModelRefresh(activeProviderId, onPickProvider, it, isFetchingModels, fetchModelsError)
            },
            header = {
                contentHeader()
                if (onInheritAssistantModel != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.home_inherit_assistant_model),
                        onClick = {
                            onInheritAssistantModel()
                            if (dismissOnSelection) onDismiss()
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                        labelMaxLines = 2,
                    )
                }
            },
        )
        return
    }

    val screenResources = LocalResources.current
    // 激活 id 可能指向已被删掉的供应商（例如刚删完卡就点进来，或设置里换了 id）。
    // 此时不能既列出一张带「免费」徽章的卡、又在下面写「未选择模型供应商」——
    // 两句话互相矛盾。列表非空时一律拿第一个可用供应商作为实际生效项。
    val enabledProviders = providers.filter { it.enabled }
    val activeProvider = enabledProviders.firstOrNull { it.id == activeProviderId } ?: enabledProviders.firstOrNull()
    val resolvedActiveProviderId = activeProvider?.id
    var refreshingProvider by rememberSaveable { mutableStateOf(resolvedActiveProviderId) }
    val refreshError = fetchModelsError?.takeIf { refreshingProvider == resolvedActiveProviderId }
    fun refresh(id: String) {
        if (isFetchingModels || onRefreshModels == null) return
        refreshingProvider = id
        onRefreshModels(id)
    }
    // 当前生效模型:显式选中优先,否则回退到 Provider 首个模型
    val effectiveModelId = selectedModelId?.takeIf { activeProviderId == resolvedActiveProviderId }
        ?: activeProvider?.models?.firstOrNull()?.id?.takeIf {
            markDefaultWhenUnspecified && (activeProviderId == null || activeProviderId == resolvedActiveProviderId)
        }

    // 搜索框状态(rememberSaveable 持久化,避免旋转屏清空)
    var searchQuery by rememberSaveable { mutableStateOf("") }

    // 各组折叠状态:组名 → 是否折叠(true=折叠,false=展开);未在 Map 中的组默认折叠(true)
    // 选用父级 SnapshotStateMap 而非子级 rememberSaveable(组名),是因为"全部展开/折叠"按钮
    // 需一次性修改所有组状态,父级管理更直接;通过自定义 Saver 持久化到 Bundle,配置变更后状态保留。
    val browseCollapsed = rememberSaveable(saver = CollapsedMapSaver) {
        mutableStateMapOf<String, Boolean>()
    }
    val searching = searchQuery.isNotBlank()
    val searchCollapsed = rememberSaveable(searchQuery, resolvedActiveProviderId, saver = CollapsedMapSaver) {
        mutableStateMapOf<String, Boolean>()
    }
    val collapsedMap = if (searching) searchCollapsed else browseCollapsed
    val isGroupCollapsed: (String) -> Boolean = { name -> modelGroupCollapsed(searching, collapsedMap[name]) }

    // MuseDialog 替代原 ModalBottomSheet,避免真机 scrim 卡死
    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.model_switch_title),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                contentHeader()
                if (onInheritAssistantModel != null) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.home_inherit_assistant_model),
                        onClick = {
                            onInheritAssistantModel()
                            if (dismissOnSelection) onDismiss()
                        },
                        variant = IosCapsuleButtonVariant.Text,
                        fillWidth = false,
                    )
                }
                if (providers.isEmpty()) {
                    // 空状态:无任何 Provider 配置
                    Text(
                        text = stringResource(R.string.model_switch_no_provider),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = MusePaddings.largeGap),
                    )
                    return@Column
                }

                // v1.0.28: Provider 改为纵向列排列,避免长名称(如 OpenCode Go)在横向 Row 中
                // 空间不足导致文字竖排崩坏,也便于展示更多 Provider。
                Text(
                    text = stringResource(R.string.common_provider),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = MusePaddings.tightGap),
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = MusePaddings.tightGap),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    enabledProviders.forEach { provider ->
                        val isSelected = provider.id == resolvedActiveProviderId
                        val containerColor = if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        }
                        Surface(
                            color = containerColor,
                            shape = MuseShapes.large,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MuseShapes.large)
                                .clickable { onPickProvider(provider.id) },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(MusePaddings.bubbleInner),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                ProviderLogo(
                                    provider = provider,
                                    size = MuseIconSizes.iconMedium,
                                    containerColor = containerColor,
                                )
                                Text(
                                    text = provider.displayName.ifBlank { provider.id },
                                    style = if (isSelected) MaterialTheme.typography.bodyMediumEmphasis else MaterialTheme.typography.bodyMedium,
                                    color = if (isSelected) {
                                        MaterialTheme.colorScheme.onPrimaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }

                MuseDivider(
                    startIndent = 0.dp,
                    modifier = Modifier.padding(vertical = MusePaddings.itemGap),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )

                // 下半:当前 Provider 的模型列表
                // 这个分支现在不会命中：providers 为空已在上方返回，非空时 activeProvider 已回退到第一个。
                // 保留它只是为了让 activeProvider 在下方得到非空窄化；不要因为“看不到效果”就删掉。
                if (activeProvider == null) {
                    Text(
                        text = stringResource(R.string.model_switch_no_provider_selected),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = MusePaddings.screen),
                    )
                    return@Column
                }

                // 标题行:模型数量 + 刷新按钮
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = MusePaddings.tightGap),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(modifier = Modifier.weight(1f).padding(end = MuseSpacing.sm)) {
                        Text(
                            text = stringResource(R.string.model_switch_models_label, activeProvider.displayName),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (onRefreshModels != null) {
                        Surface(
                            onClick = {
                                refresh(activeProvider.id)
                            },
                            enabled = !isFetchingModels,
                            shape = MuseShapes.pill,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (isFetchingModels) {
                                    MuseSpinner(
                                        size = 14.dp,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Text(
                                    text = if (isFetchingModels) {
                                        stringResource(
                                            R.string.model_switch_fetching,
                                        )
                                    } else {
                                        stringResource(R.string.model_switch_refresh)
                                    },
                                    maxLines = 1,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isFetchingModels) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                )
                            }
                        }
                    }
                }

                if (activeProvider.models.isNotEmpty() && !isFetchingModels && refreshError != null) {
                    io.zer0.muse.ui.common.state.MuseErrorStateBox(
                        message = refreshError,
                        onRetry = onRefreshModels?.let { { refresh(activeProvider.id) } },
                    )
                }
                if (activeProvider.models.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = MusePaddings.largeGap),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = if (isFetchingModels) {
                                stringResource(R.string.model_switch_fetching_upstream)
                            } else {
                                refreshError ?: stringResource(R.string.model_switch_no_models)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (refreshError != null) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.outline
                            },
                        )
                        // v1.0.4 (P2): 拉取失败时就近显示"重试"按钮,避免用户还得去找顶部刷新按钮
                        if (refreshError != null && !isFetchingModels && onRefreshModels != null) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.common_retry),
                                onClick = { refresh(activeProvider.id) },
                                variant = IosCapsuleButtonVariant.Text,
                                fillWidth = false,
                            )
                        }
                    }
                    return@Column
                }

                // === 新增:搜索框(按 id / name 过滤模型) ===
                MuseTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = {
                        Text(
                            text = stringResource(R.string.model_switch_search_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = MuseIcons.search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            Icon(
                                imageVector = MuseIcons.x,
                                contentDescription = stringResource(R.string.common_cancel),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(MuseIconSizes.iconMedium)
                                    .clickable { searchQuery = "" },
                            )
                        }
                    },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = MusePaddings.contentGap),
                )

                val promotedModels = when {
                    searchQuery.isNotBlank() -> emptyList()
                    chatSelection == null -> activeProvider.models.take(1)
                    else -> activeProvider.models.filter { model ->
                        chatSelection.labels(activeProvider.id, model.id).isNotEmpty() ||
                            chatSelection.isCurrent(activeProvider.id, model.id)
                    }
                }
                val displayModels = activeProvider.models - promotedModels.toSet()

                val query = searchQuery.lowercase()
                val filteredModels = if (query.isBlank()) {
                    displayModels
                } else {
                    displayModels.filter {
                        it.id.lowercase().contains(query) ||
                            it.name.lowercase().contains(query)
                    }
                }

                val groups = groupModels(filteredModels.map { it.id })
                val modelById = filteredModels.associateBy { it.id }

                // === 新增:全部展开 / 全部折叠(仅多组时显示) ===
                if (groups.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = MusePaddings.tightGap),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.model_switch_expand_all),
                            onClick = {
                                groups.forEach { (name, _) -> collapsedMap[name] = false }
                            },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                        Spacer(Modifier.width(MusePaddings.contentGap))
                        MuseCapsuleButton(
                            text = stringResource(R.string.model_switch_collapse_all),
                            onClick = {
                                groups.forEach { (name, _) -> collapsedMap[name] = true }
                            },
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                        )
                    }
                }

                fun pickModel(model: Model, legacyFallback: Boolean = false) {
                    when {
                        onPickExactModel != null -> onPickExactModel(activeProvider.id, model.id)
                        legacyFallback && onPickDefaultModel != null -> onPickDefaultModel()
                        else -> onPickModel(model.id)
                    }
                    if (dismissOnSelection) onDismiss()
                }
                fun isSelected(model: Model): Boolean =
                    chatSelection?.isCurrent(activeProvider.id, model.id) ?: (model.id == effectiveModelId)

                for (model in promotedModels) {
                    ModelRow(
                        model = model,
                        isSelected = isSelected(model),
                        onClick = { pickModel(model, legacyFallback = chatSelection == null) },
                        isDefaultFallback = chatSelection == null && markDefaultWhenUnspecified,
                        labels = chatSelection?.labels(activeProvider.id, model.id).orEmpty()
                            .map { screenResources.getString(it) },
                        hasNativeWebSearch = providerSupportsNativeWebSearch(activeProvider.type),
                    )
                }

                // === 分组折叠列表 ===
                // 注:MuseDialog 内容区为 Box + verticalScroll,内部不能用 LazyColumn
                // (会触发"Vertically scrollable component was measured with an infinity maximum
                //  height constraints"错误),故用 Column + forEach 等效实现,功能与 LazyColumn 等价。
                if (filteredModels.isEmpty() && promotedModels.isEmpty()) {
                    Text(
                        text = stringResource(R.string.model_switch_no_models),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = MusePaddings.largeGap),
                    )
                } else {
                    groups.forEach { (groupName, ids) ->
                        GroupHeader(
                            groupName = groupName,
                            modelCount = ids.size,
                            isCollapsed = isGroupCollapsed(groupName),
                            onToggle = {
                                collapsedMap[groupName] = !isGroupCollapsed(groupName)
                            },
                        )
                        if (!isGroupCollapsed(groupName)) {
                            ids.forEach { modelId ->
                                val model = modelById[modelId] ?: return@forEach
                                ModelRow(
                                    model = model,
                                    isSelected = isSelected(model),
                                    onClick = { pickModel(model) },
                                    labels = chatSelection?.labels(activeProvider.id, model.id).orEmpty()
                                        .map { screenResources.getString(it) },
                                    hasNativeWebSearch = providerSupportsNativeWebSearch(activeProvider.type),
                                )
                            }
                        }
                    }
                }
            }
        },
        onConfirm = null,
        dismissText = stringResource(R.string.common_close),
        onDismiss = onDismiss,
    )
}

/**
 * 分组头部 — 可点击卡片,显示组名 + 模型数量 + 展开/折叠箭头。
 *
 * 用 [MuseCardPress] 替代裸 clickable,获得 200ms easeOutCubic 颜色渐变按压效果
 * 和触觉反馈。
 *
 * @param groupName 组名(如 "GPT" / "Claude")
 * @param modelCount 该组模型数量
 * @param isCollapsed 当前是否折叠(true=折叠,显示向下箭头;false=展开,显示向上箭头)
 * @param onToggle 点击切换折叠状态
 */
@Composable
private fun GroupHeader(groupName: String, modelCount: Int, isCollapsed: Boolean, onToggle: () -> Unit) {
    MuseCardPress(
        onClick = onToggle,
        shape = MuseShapes.medium,
        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = MusePaddings.tightGap),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            // LAYOUT-01: 分组名取剩余宽度（右侧仅一个固定宽折叠箭头），长组名不再逐字换行
            Text(
                text = stringResource(R.string.model_switch_group_count, groupName, modelCount),
                style = MaterialTheme.typography.titleSmallStrong,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = if (isCollapsed) {
                    MuseIcons.chevronDown
                } else {
                    MuseIcons.chevronUp
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MuseIconSizes.iconMedium),
            )
        }
    }
}

/**
 * Provider 是否具备原生搜索能力(与主聊天路径 ChatViewModel.nativeWebSearchEnabled
 * 的判断保持一致:仅 GEMINI / OPENAI_RESPONSES 支持 Provider 原生搜索协议)。
 */
private fun providerSupportsNativeWebSearch(providerType: ProviderType): Boolean =
    providerType == ProviderType.GEMINI || providerType == ProviderType.OPENAI_RESPONSES

/**
 * 单个模型行 — 左侧模型名 + 能力标签,右侧 Check(选中态)。
 *
 * @param hasNativeWebSearch 当前 Provider 是否支持原生搜索;true 时即使模型未内置
 *   SEARCH 工具也展示"联网"标签。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelRow(
    model: Model?,
    isSelected: Boolean,
    onClick: () -> Unit,
    isDefaultFallback: Boolean = false,
    hasNativeWebSearch: Boolean = false,
    labels: List<String> = emptyList(),
) {
    if (model == null) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = if (isDefaultFallback) stringResource(R.string.model_switch_default, model.name) else model.name,
                        style = if (isSelected) MaterialTheme.typography.bodyLargeEmphasis else MaterialTheme.typography.bodyLarge,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                    )
                }
            }
            // 能力标签行:视觉 / 推理 / 工具调用 / 绘图 / 联网
            // stringResource 需在 @Composable 直接调用位置提取,buildList 非 @Composable,故预提取到局部变量。
            val visionLabel = stringResource(R.string.model_switch_ability_vision)
            val noImageInputLabel = stringResource(R.string.settings_model_ability_no_image_input)
            val reasoningLabel = stringResource(R.string.model_switch_ability_reasoning)
            val toolLabel = stringResource(R.string.model_switch_ability_tool)
            val imageLabel = stringResource(R.string.model_switch_ability_image)
            val searchLabel = stringResource(R.string.model_switch_ability_search)
            val abilities = buildList {
                if (model.supportsVisionInput()) {
                    add(visionLabel to MuseIcons.eye)
                } else {
                    add(noImageInputLabel to MuseIcons.eyeOff)
                }
                if (model.supportsReasoning()) add(reasoningLabel to MuseIcons.brain)
                if (model.supportsToolCalling()) add(toolLabel to MuseIcons.wrench)
                // v0.47: 补充绘图能力(模型支持图片输出)
                if (model.supportsImageOutput()) add(imageLabel to MuseIcons.image)
                // v0.47: 补充联网搜索能力(model.tools 含 SEARCH 或 Provider 支持原生搜索)
                // v2.x: 图标从 languages(翻译语义)修正为 globe
                if (model.tools.contains(BuiltInTool.SEARCH) || hasNativeWebSearch) add(searchLabel to MuseIcons.globe)
            }
            FlowRow(
                modifier = Modifier.padding(top = MuseSpacing.xs),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
            ) {
                labels.forEach { label ->
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmallStrong,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                abilities.forEach { (label, icon) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                        Spacer(Modifier.width(MuseSpacing.xs))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            // v0.47/v1.0.87: 显示模型能力目录中的上下文窗口与输出上限。
            // 这些是模型元数据上限，不代表每次请求一定会分配同样预算。
            val ctxWindow = model.contextWindow
            val outputLimit = model.maxOutputTokens
            val hasContextLimit = ctxWindow?.let { it > 0 } == true
            val hasOutputLimit = outputLimit?.let { it > 0 } == true
            if (hasContextLimit || hasOutputLimit) {
                Row(
                    modifier = Modifier.padding(top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (ctxWindow != null && ctxWindow > 0) {
                        Text(
                            text = stringResource(R.string.model_switch_context_limit, formatTokenCount(ctxWindow)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (outputLimit != null && outputLimit > 0) {
                        Text(
                            text = stringResource(R.string.model_switch_output_limit, formatTokenCount(outputLimit)),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            when (model.verification) {
                ModelVerification.UNVERIFIED -> Text(
                    text = stringResource(R.string.model_switch_metadata_unverified),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 2.dp),
                )
                ModelVerification.SUSPICIOUS -> Text(
                    text = stringResource(R.string.model_switch_metadata_suspicious),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 2.dp),
                )
                ModelVerification.VERIFIED -> Unit
            }
        }
        // 选中态:primary 月桂绿 Check
        if (isSelected) {
            Icon(
                imageVector = MuseIcons.check,
                contentDescription = stringResource(R.string.model_switch_selected_cd),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** 将 token 数压缩成设置页可读的 K/M 文本。 */
private fun formatTokenCount(tokens: Int): String = when {
    tokens >= 1_000_000 -> "${tokens / 1_000_000}M"
    tokens >= 1_000 -> "${tokens / 1_000}K"
    else -> tokens.toString()
}

/**
 * 折叠状态 Map 的 [listSaver] — 将 [SnapshotStateMap] 序列化为扁平 List,
 * 以满足 Bundle 可序列化要求(直接保存 Map<String, Boolean> 不被 Bundle 支持)。
 *
 * 序列化格式:[key1, value1, key2, value2, ...](基础类型 String + Boolean 均可被 Bundle 序列化)。
 */
internal fun modelGroupCollapsed(searching: Boolean, selection: Boolean?): Boolean = selection ?: !searching

private val CollapsedMapSaver = listSaver<SnapshotStateMap<String, Boolean>, Any>(
    save = { stateMap ->
        // 扁平化为 [k1, v1, k2, v2, ...] 列表,元素均为 Bundle 可序列化基础类型。
        buildList {
            stateMap.forEach { (k, v) ->
                add(k)
                add(v)
            }
        }
    },
    restore = { list ->
        mutableStateMapOf<String, Boolean>().apply {
            var i = 0
            while (i + 1 < list.size) {
                @Suppress("UNCHECKED_CAST")
                put(list[i] as String, list[i + 1] as Boolean)
                i += 2
            }
        }
    },
)
