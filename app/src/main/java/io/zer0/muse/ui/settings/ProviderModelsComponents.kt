@file:Suppress(
    "FunctionNaming",
    "LongMethod",
    "LongParameterList",
    "CyclomaticComplexMethod",
    "TooManyFunctions",
    "ReturnCount",
    "MaxLineLength",
    "ComplexCondition",
)

package io.zer0.muse.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.provider.canCheckTextReply
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseSwitch
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseIndeterminateProgressBar
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseDivider
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseButtonSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.largeCard
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelsTab(
    listState: LazyListState,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    canTestModels: Boolean,
    config: ProviderConfig,
    modelsState: SnapshotStateList<Model>,
    isFetching: Boolean,
    onFetch: (Boolean) -> Unit,
    onAddModel: () -> Unit,
    onTestModel: (Model) -> Unit = {},
    modelTestStatuses: Map<String, ModelTestStatus> = emptyMap(),
    streamProbeContent: (@Composable (Model) -> Unit)? = null,
    canFetch: Boolean = !isFetching,
    fetchError: String? = null,
    onDismissFetchError: () -> Unit = {},
    onFetchRetry: (() -> Unit)? = null,
    onRemoveModels: (Set<String>) -> Unit = {},
) {
    var editingModel by remember { mutableStateOf<Model?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val allModels = modelsState.toList()
    val filteredModels = remember(allModels, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            allModels
        } else {
            allModels.filter { m ->
                m.id.contains(q, ignoreCase = true) || m.name.contains(q, ignoreCase = true)
            }
        }
    }

    if (showClearConfirm) {
        MuseDialog(
            onDismissRequest = { showClearConfirm = false },
            title = stringResource(R.string.settings_provider_clear_models),
            content = {
                Text(
                    text = stringResource(R.string.provider_edit_remove_model_effect),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmText = stringResource(R.string.common_delete),
            onConfirm = {
                onRemoveModels(modelsState.mapTo(mutableSetOf()) { it.id })
                modelsState.clear()
                onSearchQueryChange("")
                showClearConfirm = false
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { showClearConfirm = false },
            destructive = true,
        )
    }

    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MusePaddings.pageMargin,
            end = MusePaddings.pageMargin,
            top = MuseSpacing.sm,
            bottom = MuseSpacing.xxxl,
        ),
    ) {
        if (fetchError != null) {
            item(key = "provider-models-error") {
                io.zer0.muse.ui.common.state.MuseErrorStateBox(
                    message = fetchError,
                    onDismiss = onDismissFetchError,
                    onRetry = onFetchRetry,
                )
            }
        }
        if (allModels.isEmpty()) {
            item(key = "provider-models-empty") {
                EmptyModelsState(isFetching, onFetch, onAddModel, canFetch = canFetch)
            }
        } else {
            item(key = "models_search") {
                ModelsSearchField(query = searchQuery, onQueryChange = onSearchQueryChange)
            }
            item(key = "models_toolbar") {
                var menuOpen by remember { mutableStateOf(false) }
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = MuseSpacing.xs, bottom = MuseSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.settings_provider_add_new_model),
                        onClick = onAddModel,
                        leadingIcon = MuseIcons.plus,
                        variant = IosCapsuleButtonVariant.Secondary,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                        labelMaxLines = 3,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.settings_provider_refresh_models),
                        onClick = { onFetch(true) },
                        enabled = canFetch && !isFetching,
                        loading = isFetching,
                        variant = IosCapsuleButtonVariant.Text,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                        labelMaxLines = 3,
                    )
                    Box {
                        MuseTactileButton(
                            icon = MuseIcons.moreHorizontal,
                            contentDescription = stringResource(R.string.ui106_provider_model_actions),
                            onClick = { menuOpen = true },
                        )
                        MuseAnchoredMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }, alignEnd = true) {
                            MuseCapsuleButton(
                                text = stringResource(R.string.settings_provider_clear_models),
                                onClick = {
                                    menuOpen = false
                                    showClearConfirm = true
                                },
                                variant = IosCapsuleButtonVariant.Text,
                                destructive = true,
                                size = MuseButtonSize.Compact,
                                fillWidth = false,
                                labelMaxLines = 3,
                            )
                        }
                    }
                }
                if (isFetching) {
                    Column(
                        Modifier.padding(bottom = MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Ui106ProviderReadout(stringResource(R.string.provider_edit_refreshing_models), MuseIcons.refresh)
                        MuseIndeterminateProgressBar()
                    }
                }
            }

            if (filteredModels.isEmpty()) {
                item(key = "models_no_match") {
                    Ui106ProviderReadout(
                        message = stringResource(R.string.settings_preset_no_match),
                        icon = MuseIcons.search,
                        modifier = Modifier.padding(vertical = MuseSpacing.md),
                    )
                }
            }
            itemsIndexed(filteredModels, key = { index, model -> "${model.providerId}:${model.id}:$index" }) { index, model ->
                val first = index == 0
                val last = index == filteredModels.lastIndex
                val corners = MuseShapes.largeCard
                val shape = when {
                    first && last -> corners
                    first -> corners.copy(bottomStart = CornerSize(Dp.Hairline), bottomEnd = CornerSize(Dp.Hairline))
                    last -> corners.copy(topStart = CornerSize(Dp.Hairline), topEnd = CornerSize(Dp.Hairline))
                    else -> RectangleShape
                }
                Surface(shape = shape, color = MaterialTheme.colorScheme.surface) {
                    Column {
                        val status = modelTestStatuses[model.id] ?: ModelTestStatus.Idle
                        ProviderModelRow(
                            model = model,
                            isAdded = true,
                            onAction = { editingModel = model },
                            testStatus = status,
                        )
                        val showTest = canTestModels && model.canCheckTextReply()
                        if (showTest || streamProbeContent != null) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.md),
                            ) {
                                if (showTest) {
                                    MuseCapsuleButton(
                                        text = stringResource(R.string.settings_model_action_test_chat_short),
                                        onClick = { onTestModel(model) },
                                        enabled = status !is ModelTestStatus.InProgress,
                                        size = MuseButtonSize.Compact,
                                        fillWidth = false,
                                        labelMaxLines = 3,
                                        variant = IosCapsuleButtonVariant.Text,
                                    )
                                }
                                streamProbeContent?.invoke(model)
                            }
                        }
                        if (!last) {
                            MuseDivider(
                                startIndent = MuseSpacing.md,
                                thickness = MuseBorderWidth.hairline,
                                color = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.padding(top = MuseSpacing.xs),
                            )
                        }
                    }
                }
            }
        }
    }

    editingModel?.let { model ->
        ModelAbilityEditorDialog(
            model = model,
            onDismiss = { editingModel = null },
            onSave = { updated ->
                val idx = modelsState.indexOfFirst { it.id == updated.id }
                if (idx >= 0) modelsState[idx] = updated
                editingModel = null
            },
            onDelete = {
                onRemoveModels(setOf(model.id))
                modelsState.removeAll { it.id == model.id }
                editingModel = null
            },
        )
    }
}

@Composable
private fun ModelsSearchField(query: String, onQueryChange: (String) -> Unit) {
    Ui106ProviderSearchField(query, onQueryChange, stringResource(R.string.provider_edit_search_models))
}

@Composable
internal fun ModelAbilityEditorDialog(model: Model, onDismiss: () -> Unit, onSave: (Model) -> Unit, onDelete: () -> Unit) {
    var supportsTools by remember { mutableStateOf(model.supportsToolCalling()) }
    var supportsReasoning by remember { mutableStateOf(model.supportsReasoning()) }
    var supportsStreaming by remember { mutableStateOf(model.supportsStreaming) }
    var supportsImageOutput by remember { mutableStateOf(model.supportsImageOutput()) }
    var supportsVision by remember { mutableStateOf(model.supportsVisionInput()) }
    var supportsVideo by remember { mutableStateOf(model.supportsVideo) }
    var contextWindow by remember { mutableStateOf(model.contextWindow?.toString() ?: "") }
    var maxOutputTokens by remember { mutableStateOf(model.maxOutputTokens?.toString() ?: "") }

    var confirmRemoval by rememberSaveable { mutableStateOf(false) }
    if (confirmRemoval) {
        MuseDialog(
            title = stringResource(R.string.settings_provider_remove_model),
            onDismissRequest = { confirmRemoval = false },
            content = { Text(stringResource(R.string.provider_edit_remove_model_effect)) },
            confirmText = stringResource(R.string.common_delete),
            onConfirm = {
                confirmRemoval = false
                onDelete()
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = { confirmRemoval = false },
            destructive = true,
        )
        return
    }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_provider_edit_model_abilities),
        content = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                Ui106ProviderSectionTitle(model.id)

                MuseTextField(
                    value = contextWindow,
                    onValueChange = { contextWindow = it.filter { c -> c.isDigit() } },
                    label = { Text(stringResource(R.string.settings_provider_context_window)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                MuseTextField(
                    value = maxOutputTokens,
                    onValueChange = { maxOutputTokens = it.filter { c -> c.isDigit() } },
                    label = { Text(stringResource(R.string.settings_provider_max_output_tokens)) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                AbilitySwitchRow(stringResource(R.string.settings_provider_ability_tools), supportsTools) { supportsTools = it }
                AbilitySwitchRow(stringResource(R.string.settings_provider_ability_reasoning), supportsReasoning) { supportsReasoning = it }
                AbilitySwitchRow(stringResource(R.string.settings_provider_ability_streaming), supportsStreaming) { supportsStreaming = it }
                AbilitySwitchRow(stringResource(R.string.settings_provider_ability_vision), supportsVision) { supportsVision = it }
                AbilitySwitchRow(
                    stringResource(R.string.settings_provider_ability_image_output),
                    supportsImageOutput,
                ) { supportsImageOutput = it }
                AbilitySwitchRow(stringResource(R.string.settings_provider_ability_video), supportsVideo) { supportsVideo = it }

                MuseCapsuleButton(
                    text = stringResource(R.string.settings_provider_remove_model),
                    onClick = { confirmRemoval = true },
                    destructive = true,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                    modifier = Modifier.align(Alignment.End),
                )
            }
        },
        confirmText = stringResource(R.string.common_save),
        onConfirm = {
            val newAbilities = buildSet {
                addAll(model.abilities - setOf(ModelAbility.TOOL, ModelAbility.REASONING))
                if (supportsTools) add(ModelAbility.TOOL)
                if (supportsReasoning) add(ModelAbility.REASONING)
            }
            val newOutput = buildSet {
                addAll(model.outputModalities - setOf("image", "video"))
                if (supportsImageOutput) add("image")
                if (supportsVideo) add("video")
            }
            val newInput = buildSet {
                addAll(model.inputModalities - "image")
                if (supportsVision) add("image")
            }
            val edited = (model.editedFields ?: if (model.userEdited) ModelEditField.entries.toSet() else emptySet()) +
                buildSet {
                    if (supportsTools != model.supportsToolCalling()) add(ModelEditField.TOOLS)
                    if (supportsReasoning != model.supportsReasoning()) add(ModelEditField.REASONING)
                    if (supportsStreaming != model.supportsStreaming) add(ModelEditField.STREAMING)
                    if (supportsVision != model.supportsVisionInput()) add(ModelEditField.VISION)
                    if (supportsImageOutput != model.supportsImageOutput()) add(ModelEditField.IMAGE_OUTPUT)
                    if (supportsVideo != model.supportsVideoOutput()) add(ModelEditField.VIDEO_OUTPUT)
                    if (contextWindow.toIntOrNull() != model.contextWindow) add(ModelEditField.CONTEXT)
                    if (maxOutputTokens.toIntOrNull() != model.maxOutputTokens) add(ModelEditField.MAX_OUTPUT)
                }
            onSave(
                model.copy(
                    abilities = newAbilities,
                    supportsStreaming = supportsStreaming,
                    supportsVision = supportsVision,
                    supportsVideo = supportsVideo,
                    outputModalities = newOutput,
                    inputModalities = newInput,
                    contextWindow = contextWindow.toIntOrNull(),
                    maxOutputTokens = maxOutputTokens.toIntOrNull(),
                    userEdited = edited.isNotEmpty(),
                    editedFields = edited,
                ),
            )
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

@Composable
internal fun AbilitySwitchRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MusePaddings.touchTarget)
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        MuseSwitch(checked = checked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics {})
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EmptyModelsState(
    isFetching: Boolean,
    onFetch: (Boolean) -> Unit,
    onAddModel: () -> Unit,
    modifier: Modifier = Modifier,
    canFetch: Boolean = !isFetching,
) {
    CardGroup(modifier = modifier) {
        content {
            Column(
                modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
            ) {
                Ui106ProviderSectionTitle(stringResource(R.string.settings_provider_no_models))
                Ui106ProviderReadout(
                    stringResource(
                        if (isFetching) R.string.provider_edit_discovering_models else R.string.ui106_provider_first_model_hint,
                    ),
                    MuseIcons.atom,
                )
                if (isFetching) MuseIndeterminateProgressBar()
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    MuseCapsuleButton(
                        text = stringResource(R.string.settings_provider_refresh_models),
                        onClick = { onFetch(true) },
                        enabled = canFetch && !isFetching,
                        leadingIcon = MuseIcons.refresh,
                        variant = IosCapsuleButtonVariant.Secondary,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                        labelMaxLines = 3,
                    )
                    MuseCapsuleButton(
                        text = stringResource(R.string.settings_provider_add_new_model),
                        onClick = onAddModel,
                        variant = IosCapsuleButtonVariant.Text,
                        size = MuseButtonSize.Compact,
                        fillWidth = false,
                        labelMaxLines = 3,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FetchedModelsPickerSheet(
    models: List<Model>,
    existingIds: Set<String>,
    appliesAddress: Boolean = false,
    provider: ProviderConfig,
    onDismiss: () -> Unit,
    onConfirm: (List<Model>) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val selected = remember { mutableStateMapOf<String, Boolean>() }
    var groupExpanded by rememberSaveable { mutableStateOf(true) }
    val keyboard = LocalSoftwareKeyboardController.current
    val providerName = provider.displayName.ifBlank { provider.id }
    val entries = remember(models) { models.distinctBy { it.id } }
    val filtered = remember(query, entries) {
        val keyword = query.trim()
        entries.filter { it.id.contains(keyword, ignoreCase = true) || it.name.contains(keyword, ignoreCase = true) }
    }
    val selectedCount = entries.count { selected[it.id] == true && it.id !in existingIds }
    val selectable = filtered.filterNot { it.id in existingIds }

    MuseDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_provider_select_models),
        scrollContent = false,
        content = {
            LazyColumn(modifier = Modifier.fillMaxWidth()) {
                item(key = "discovered-model-search") {
                    ModelsSearchField(query, onQueryChange = { query = it })
                    if (appliesAddress) {
                        Ui106ProviderReadout(
                            message = stringResource(R.string.provider_edit_detected_address),
                            icon = MuseIcons.server,
                            modifier = Modifier.padding(top = MuseSpacing.sm),
                        )
                    }
                }
                item(key = "discovered-model-actions") {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        MuseCapsuleButton(
                            text = stringResource(R.string.settings_provider_select_all),
                            onClick = { selectable.forEach { selected[it.id] = true } },
                            enabled = selectable.any { selected[it.id] != true },
                            variant = IosCapsuleButtonVariant.Text,
                            size = MuseButtonSize.Compact,
                            fillWidth = false,
                            labelMaxLines = 3,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.common_clear),
                            onClick = { selectable.forEach { selected.remove(it.id) } },
                            enabled = selectable.any { selected[it.id] == true },
                            variant = IosCapsuleButtonVariant.Text,
                            size = MuseButtonSize.Compact,
                            fillWidth = false,
                            labelMaxLines = 3,
                        )
                    }
                }
                item(key = "discovered-model-group") {
                    val state = stringResource(if (groupExpanded) R.string.settings_common_collapse else R.string.common_expand)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MusePaddings.touchTarget)
                            .clickable(role = Role.Button) { groupExpanded = !groupExpanded }
                            .semantics { stateDescription = state }
                            .padding(vertical = MuseSpacing.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    ) {
                        ProviderLogo(provider, size = MuseIconSizes.iconMedium)
                        Text(
                            text = providerName.ifBlank { stringResource(R.string.settings_provider_model_list) },
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f),
                        )
                        Icon(
                            if (groupExpanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                            contentDescription = null,
                            modifier = Modifier.size(MuseIconSizes.iconSmall),
                        )
                    }
                }
                if (groupExpanded && filtered.isEmpty()) {
                    item(key = "discovered-model-empty") {
                        Ui106ProviderReadout(
                            message = stringResource(R.string.provider_edit_no_model_matches),
                            icon = MuseIcons.search,
                            modifier = Modifier.padding(vertical = MuseSpacing.sm),
                        )
                    }
                }
                if (groupExpanded) {
                    items(filtered, key = { "discovered:" + it.id }) { model ->
                        val existing = model.id in existingIds
                        val checked = selected[model.id] == true || existing
                        MuseDivider(
                            startIndent = Dp.Hairline,
                            thickness = MuseBorderWidth.hairline,
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = MusePaddings.touchTarget)
                                .toggleable(checked, enabled = !existing, role = Role.Checkbox, onValueChange = {
                                    selected[model.id] = it
                                })
                                .padding(vertical = MuseSpacing.sm),
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MuseCheckbox(checked = checked, onCheckedChange = null, enabled = !existing)
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
                            ) {
                                Text(model.name.ifBlank { model.id }, style = MaterialTheme.typography.bodyMedium)
                                if (model.name.isNotBlank() && model.name != model.id) {
                                    Text(model.id, style = MaterialTheme.typography.bodySmall)
                                }
                                if (existing) {
                                    Text(
                                        stringResource(R.string.settings_provider_already_exists),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                ModelAbilityChips(model = model)
                            }
                        }
                    }
                }
            }
        },
        confirmText = stringResource(R.string.settings_provider_add_with_count, selectedCount),
        confirmEnabled = selectedCount > 0,
        onConfirm = {
            keyboard?.hide()
            onConfirm(entries.filter { selected[it.id] == true && it.id !in existingIds })
        },
        dismissText = stringResource(R.string.common_cancel),
        onDismiss = onDismiss,
    )
}

/** 将 token 数格式化为 K/M 显示(如 128000 -> "128K", 1000000 -> "1M")。null 返回 [unknownLabel]。 */
internal fun formatContextWindow(tokens: Int?, unknownLabel: String): String {
    if (tokens == null) return unknownLabel
    return when {
        tokens >= 1_000_000 -> "${tokens / 1_000_000}M"
        tokens >= 1000 -> "${tokens / 1000}K"
        else -> tokens.toString()
    }
}

/**
 * 解析 Google Service Account JSON 文件内容。
 *
 * 提取 `client_email` / `private_key` / `project_id`；任一关键字段缺失返回 null。
 */
internal fun parseServiceAccountJson(jsonText: String): Triple<String, String, String>? {
    return runCatching {
        val obj = AppJson.decodeFromString(JsonObject.serializer(), jsonText)
        val email = obj["client_email"]?.jsonPrimitive?.contentOrNull ?: return null
        val key = obj["private_key"]?.jsonPrimitive?.contentOrNull ?: return null
        val projectId = obj["project_id"]?.jsonPrimitive?.contentOrNull ?: ""
        Triple(email, key, projectId)
    }.getOrNull()
}

/**
 * 按简单点分 JSON Path 从 JSON 字符串中提取值，解析失败或路径不存在返回 null。
 */
internal fun extractJsonPath(json: String, path: String): String? {
    if (path.isBlank()) return null
    val keys = if (path.trim() == "$") {
        emptyList()
    } else {
        path.trim()
            .removePrefix("$")
            .removePrefix(".")
            .split(".")
    }
    if (keys.any { it.isBlank() }) return null
    val root = runCatching {
        Json.parseToJsonElement(json)
    }.getOrNull() ?: return null
    var current: JsonElement = root
    for (key in keys) {
        current = when (current) {
            is JsonObject -> current[key] ?: return null
            is JsonArray -> {
                val index = key.toIntOrNull() ?: return null
                current.getOrNull(index) ?: return null
            }
            else -> return null
        }
    }
    return when (current) {
        is JsonPrimitive -> current.contentOrNull
        else -> current.toString()
    }
}

/** 把 Map 格式化为每行 "Key: Value" 的多行文本。 */
internal fun formatCustomHeaders(map: Map<String, String>): String {
    return map.entries.joinToString("\n") { "${it.key}: ${it.value}" }
}

/** 把 Map 格式化为 JSON 字符串,失败返回空字符串。 */
internal fun formatCustomBody(map: Map<String, JsonElement>): String {
    if (map.isEmpty()) return ""
    return runCatching {
        AppJson.encodeToString(JsonObject.serializer(), JsonObject(map))
    }.getOrDefault("")
}
