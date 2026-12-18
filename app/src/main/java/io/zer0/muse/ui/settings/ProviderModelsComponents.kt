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

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.Surface
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelCapabilityOverride
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.registry.CapabilitySupport
import io.zer0.common.AppJson
import io.zer0.muse.R
import io.zer0.muse.data.provider.canCheckTextReply
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseAnchoredMenu
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseSelectionSheet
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
import io.zer0.muse.ui.theme.MuseSettingsSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import io.zer0.muse.ui.theme.largeCard
import io.zer0.muse.ui.theme.semiLarge
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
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
    hiddenModelIds: Set<String> = emptySet(),
    onRestoreModels: (Set<String>) -> Unit = {},
) {
    var editingModelId by remember(config.id) { mutableStateOf<String?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }

    val allModels = modelsState.toList()
    val visibleModels = visibleProviderModels(allModels, hiddenModelIds)
    val hiddenModels = remember(allModels, hiddenModelIds, config.id) {
        hiddenProviderModels(allModels, hiddenModelIds, config.id)
    }
    val filteredModels = remember(visibleModels, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            visibleModels
        } else {
            visibleModels.filter { m ->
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
                onRemoveModels(visibleModels.mapTo(mutableSetOf()) { it.id })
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
                Box(modifier = Modifier.padding(bottom = MuseSpacing.sm)) {
                    io.zer0.muse.ui.common.state.MuseErrorStateBox(
                        message = fetchError,
                        onDismiss = onDismissFetchError,
                        onRetry = onFetchRetry,
                    )
                }
            }
        }
        if (visibleModels.isEmpty()) {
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
                val outlineColor = MaterialTheme.colorScheme.outlineVariant
                val shape = when {
                    first && last -> corners
                    first -> corners.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp))
                    last -> corners.copy(topStart = CornerSize(0.dp), topEnd = CornerSize(0.dp))
                    else -> RectangleShape
                }
                Surface(
                    shape = shape,
                    color = MaterialTheme.colorScheme.surface,
                    border = if (first && last) BorderStroke(MuseBorderWidth.hairline, outlineColor) else null,
                    modifier = Modifier.then(
                        if (first && last) {
                            Modifier
                        } else {
                            Modifier.drawBehind {
                                val strokePx = MuseBorderWidth.hairline.toPx()
                                val half = strokePx / 2f
                                drawLine(outlineColor, Offset(half, 0f), Offset(half, size.height), strokePx)
                                drawLine(outlineColor, Offset(size.width - half, 0f), Offset(size.width - half, size.height), strokePx)
                                if (first) drawLine(outlineColor, Offset(0f, half), Offset(size.width, half), strokePx)
                                if (last) drawLine(outlineColor, Offset(0f, size.height - half), Offset(size.width, size.height - half), strokePx)
                            }
                        },
                    ),
                ) {
                    Column {
                        val status = modelTestStatuses[model.id] ?: ModelTestStatus.Idle
                        ProviderModelRow(
                            model = model,
                            isAdded = true,
                            onAction = { editingModelId = model.id },
                            testStatus = status,
                        )
                        val showTest = canTestModels && model.canCheckTextReply()
                        if (showTest || streamProbeContent != null) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = MuseSpacing.smTight),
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
                                startIndent = MuseSettingsSizes.dividerIndentNoIcon,
                                thickness = MuseBorderWidth.hairline,
                                color = outlineColor,
                                modifier = Modifier.padding(top = MuseSpacing.xs),
                            )
                        }
                    }
                }
            }
        }
        if (hiddenModels.isNotEmpty()) {
            item(key = "provider-hidden-models") {
                HiddenModelsSection(
                    models = hiddenModels,
                    onRestoreModels = onRestoreModels,
                    modifier = Modifier.padding(top = MusePaddings.cardGap),
                )
            }
        }
    }

    val editingModel = editingModelId?.let { id -> modelsState.firstOrNull { it.id == id } }
    editingModel?.let { model ->
        val modelKey = "${model.providerId}\u0000${model.id}"
        key(modelKey) {
            ModelAbilityEditorDialog(
                model = model,
                onDismiss = { editingModelId = null },
                onSave = { updated ->
                    val idx = modelsState.indexOfFirst { it.id == updated.id }
                    if (idx >= 0) modelsState[idx] = updated
                    editingModelId = null
                },
                onDelete = {
                    onRemoveModels(setOf(model.id))
                    editingModelId = null
                },
            )
        }
    }
}

@Composable
private fun HiddenModelsSection(
    models: List<Model>,
    onRestoreModels: (Set<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val stateLabel = stringResource(if (expanded) R.string.settings_common_collapse else R.string.common_expand)
    CardGroup(modifier = modifier) {
        content {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = MusePaddings.touchTarget)
                        .clickable(role = Role.Button) { expanded = !expanded }
                        .semantics { stateDescription = stateLabel }
                        .padding(horizontal = MuseSettingsSizes.dividerIndentNoIcon, vertical = MuseSpacing.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    Text(
                        text = stringResource(R.string.provider_hidden_models_title, models.size),
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(MuseIconSizes.iconSmall),
                    )
                }
                if (expanded) {
                    models.forEach { model ->
                        MuseDivider(
                            startIndent = MuseSettingsSizes.dividerIndentNoIcon,
                            thickness = MuseBorderWidth.hairline,
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MuseSettingsSizes.dividerIndentNoIcon, vertical = MuseSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = model.name.ifBlank { model.id },
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (model.name.isNotBlank() && model.name != model.id) {
                                    Text(
                                        text = model.id,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            MuseCapsuleButton(
                                text = stringResource(R.string.provider_hidden_models_restore),
                                onClick = { onRestoreModels(setOf(model.id)) },
                                variant = IosCapsuleButtonVariant.Text,
                                size = MuseButtonSize.Compact,
                                fillWidth = false,
                                labelMaxLines = 2,
                            )
                        }
                    }
                    if (models.size > 1) {
                        MuseDivider(
                            startIndent = MuseSettingsSizes.dividerIndentNoIcon,
                            thickness = MuseBorderWidth.hairline,
                            color = MaterialTheme.colorScheme.outlineVariant,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.provider_hidden_models_restore_all),
                            onClick = { onRestoreModels(models.mapTo(mutableSetOf()) { it.id }) },
                            variant = IosCapsuleButtonVariant.Secondary,
                            size = MuseButtonSize.Compact,
                            fillWidth = false,
                            labelMaxLines = 2,
                            modifier = Modifier.padding(
                                start = MuseSettingsSizes.dividerIndentNoIcon,
                                top = MuseSpacing.sm,
                                bottom = MuseSpacing.sm,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelsSearchField(query: String, onQueryChange: (String) -> Unit) {
    Ui106ProviderSearchField(query, onQueryChange, stringResource(R.string.provider_edit_search_models))
}

@Composable
internal fun ModelAbilityEditorDialog(model: Model, onDismiss: () -> Unit, onSave: (Model) -> Unit, onDelete: () -> Unit) {
    val modelKey = "${model.providerId}\u0000${model.id}"
    val initialEdited = remember(modelKey, model.editedFields, model.userEdited) { model.resolvedEditedFields() }
    var toolsOverride by remember(modelKey) { mutableStateOf(model.editorCapabilityOverride(ModelEditField.TOOLS)) }
    var reasoningOverride by remember(modelKey) { mutableStateOf(model.editorCapabilityOverride(ModelEditField.REASONING)) }
    var visionOverride by remember(modelKey) { mutableStateOf(model.editorCapabilityOverride(ModelEditField.VISION)) }
    var imageOutputOverride by remember(modelKey) { mutableStateOf(model.editorCapabilityOverride(ModelEditField.IMAGE_OUTPUT)) }
    var videoOutputOverride by remember(modelKey) { mutableStateOf(model.editorCapabilityOverride(ModelEditField.VIDEO_OUTPUT)) }
    var supportsStreaming by remember(modelKey) { mutableStateOf(model.supportsStreaming) }
    var streamingEdited by remember(modelKey) { mutableStateOf(ModelEditField.STREAMING in initialEdited) }
    var contextWindow by remember(modelKey) { mutableStateOf(model.contextWindow?.toString() ?: "") }
    var contextEdited by remember(modelKey) { mutableStateOf(ModelEditField.CONTEXT in initialEdited) }
    var maxOutputTokens by remember(modelKey) { mutableStateOf(model.maxOutputTokens?.toString() ?: "") }
    var maxOutputEdited by remember(modelKey) { mutableStateOf(ModelEditField.MAX_OUTPUT in initialEdited) }

    var confirmRemoval by rememberSaveable(modelKey) { mutableStateOf(false) }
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

    val catalogContext = model.catalogEntry?.context?.toInt()
    val catalogMaxOutput = model.catalogEntry?.maxOutput?.toInt()
    val unknownLabel = stringResource(R.string.settings_provider_ability_catalog_undeclared)

    MuseSelectionSheet(
        title = stringResource(R.string.settings_provider_edit_model_abilities),
        subtitle = model.id, // essential: 模型唯一标识
        onDismissRequest = onDismiss,
        maxHeightFraction = 0.86f,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                MuseCapsuleButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = onDismiss,
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Medium,
                    modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget),
                    labelMaxLines = 1,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.common_save),
                    onClick = {
                        onSave(
                            model.withCapabilityEdits(
                                tools = toolsOverride,
                                reasoning = reasoningOverride,
                                vision = visionOverride,
                                imageOutput = imageOutputOverride,
                                videoOutput = videoOutputOverride,
                                supportsStreaming = supportsStreaming,
                                streamingEdited = streamingEdited,
                                contextWindow = contextWindow.toIntOrNull(),
                                contextEdited = contextEdited,
                                maxOutputTokens = maxOutputTokens.toIntOrNull(),
                                maxOutputEdited = maxOutputEdited,
                            ),
                        )
                    },
                    variant = IosCapsuleButtonVariant.Primary,
                    size = MuseButtonSize.Medium,
                    modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget),
                    labelMaxLines = 1,
                )
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
        ) {
            Text(
                text = stringResource(R.string.settings_provider_ability_overrides_section),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AbilityOverrideRow(
                label = stringResource(R.string.settings_provider_ability_tools),
                catalogState = model.catalogCapability(ModelEditField.TOOLS),
                selected = toolsOverride,
                onSelect = { toolsOverride = it },
            )
            AbilityOverrideRow(
                label = stringResource(R.string.settings_provider_ability_reasoning),
                catalogState = model.catalogCapability(ModelEditField.REASONING),
                selected = reasoningOverride,
                onSelect = { reasoningOverride = it },
            )
            AbilityOverrideRow(
                label = stringResource(R.string.settings_provider_ability_vision),
                catalogState = model.catalogCapability(ModelEditField.VISION),
                selected = visionOverride,
                onSelect = { visionOverride = it },
            )
            AbilityOverrideRow(
                label = stringResource(R.string.settings_provider_ability_image_output),
                catalogState = model.catalogCapability(ModelEditField.IMAGE_OUTPUT),
                selected = imageOutputOverride,
                onSelect = { imageOutputOverride = it },
            )
            AbilityOverrideRow(
                label = stringResource(R.string.settings_provider_ability_video),
                catalogState = model.catalogCapability(ModelEditField.VIDEO_OUTPUT),
                selected = videoOutputOverride,
                onSelect = { videoOutputOverride = it },
            )

            MuseDivider(startIndent = 0.dp)
            Text(
                text = stringResource(R.string.settings_provider_ability_local_transport),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            AbilitySwitchRow(stringResource(R.string.settings_provider_ability_streaming), supportsStreaming) {
                supportsStreaming = it
                streamingEdited = it != true
            }

            MuseDivider(startIndent = 0.dp)
            Text(
                text = stringResource(R.string.settings_provider_ability_local_limits),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            MuseTextField(
                value = contextWindow,
                onValueChange = {
                    val filtered = it.filter { c -> c.isDigit() }
                    contextWindow = filtered
                    contextEdited = filtered.toIntOrNull() != catalogContext
                },
                label = { Text(stringResource(R.string.settings_provider_context_window)) },
                supportingText = catalogContext?.let { ref ->
                    {
                        Text(
                            stringResource(
                                R.string.settings_provider_catalog_ref_value,
                                formatContextWindow(ref, unknownLabel),
                            ),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            if (contextEdited && catalogContext != null) {
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_provider_ability_reset_catalog),
                    onClick = {
                        contextWindow = catalogContext.toString()
                        contextEdited = false
                    },
                    variant = IosCapsuleButtonVariant.Text,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                )
            }
            MuseTextField(
                value = maxOutputTokens,
                onValueChange = {
                    val filtered = it.filter { c -> c.isDigit() }
                    maxOutputTokens = filtered
                    maxOutputEdited = filtered.toIntOrNull() != catalogMaxOutput
                },
                label = { Text(stringResource(R.string.settings_provider_max_output_tokens)) },
                supportingText = catalogMaxOutput?.let { ref ->
                    {
                        Text(
                            stringResource(
                                R.string.settings_provider_catalog_ref_value,
                                formatContextWindow(ref, unknownLabel),
                            ),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            if (maxOutputEdited && catalogMaxOutput != null) {
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_provider_ability_reset_catalog),
                    onClick = {
                        maxOutputTokens = catalogMaxOutput.toString()
                        maxOutputEdited = false
                    },
                    variant = IosCapsuleButtonVariant.Text,
                    size = MuseButtonSize.Compact,
                    fillWidth = false,
                )
            }

            MuseDivider(startIndent = 0.dp)
            MuseCapsuleButton(
                text = stringResource(R.string.settings_provider_remove_model),
                onClick = { confirmRemoval = true },
                variant = IosCapsuleButtonVariant.Text,
                destructive = true,
                size = MuseButtonSize.Medium,
                modifier = Modifier.fillMaxWidth().heightIn(min = MuseIconSizes.touchTarget),
            )
        }
    }
}

@Composable
private fun AbilityOverrideRow(
    label: String,
    catalogState: CapabilitySupport,
    selected: ModelCapabilityOverride,
    onSelect: (ModelCapabilityOverride) -> Unit,
) {
    val catalogLabel = when (catalogState) {
        CapabilitySupport.SUPPORTED -> stringResource(R.string.settings_provider_ability_catalog_supported)
        CapabilitySupport.UNSUPPORTED -> stringResource(R.string.settings_provider_ability_catalog_unsupported)
        CapabilitySupport.UNKNOWN -> stringResource(R.string.settings_provider_ability_catalog_undeclared)
    }
    val colors = MaterialTheme.colorScheme
    val accent = MaterialTheme.accentColors.accent
    val options = listOf(
        ModelCapabilityOverride.FOLLOW_CATALOG to stringResource(R.string.settings_provider_ability_follow_catalog),
        ModelCapabilityOverride.ENABLED to stringResource(R.string.settings_provider_ability_override_on),
        ModelCapabilityOverride.DISABLED to stringResource(R.string.settings_provider_ability_override_off),
    )
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                modifier = Modifier.weight(1f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = catalogLabel,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MuseShapes.semiLarge)
                .background(colors.surfaceContainerLow)
                .border(MuseBorderWidth.hairline, colors.outlineVariant, MuseShapes.semiLarge)
                .padding(MuseSpacing.xxs)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        ) {
            options.forEach { (option, text) ->
                val isSelected = selected == option
                val bgColor by androidx.compose.animation.animateColorAsState(
                    targetValue = if (isSelected) colors.surfaceContainerHigh else androidx.compose.ui.graphics.Color.Transparent,
                    animationSpec = io.zer0.muse.ui.theme.MuseMotion.tween(io.zer0.muse.ui.theme.MuseAnimation.FAST_MS),
                    label = "ability_override_bg",
                )
                val borderColor by androidx.compose.animation.animateColorAsState(
                    targetValue = if (isSelected) accent else androidx.compose.ui.graphics.Color.Transparent,
                    animationSpec = io.zer0.muse.ui.theme.MuseMotion.tween(io.zer0.muse.ui.theme.MuseAnimation.FAST_MS),
                    label = "ability_override_border",
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = MusePaddings.touchTarget)
                        .clip(MuseShapes.medium)
                        .background(bgColor)
                        .border(MuseBorderWidth.hairline, borderColor, MuseShapes.medium)
                        .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(option) })
                        .padding(horizontal = MuseSpacing.xs, vertical = MuseSpacing.xs),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = MuseIcons.check,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.size(MuseIconSizes.iconTiny),
                        )
                    }
                    Text(
                        text = text,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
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
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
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

    MuseSelectionSheet(
        title = stringResource(R.string.settings_provider_select_models),
        onDismissRequest = onDismiss,
        maxHeightFraction = 0.86f,
        scrollContent = false,
        footerContent = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            ) {
                MuseCapsuleButton(
                    text = stringResource(R.string.common_cancel),
                    onClick = onDismiss,
                    variant = IosCapsuleButtonVariant.Secondary,
                    size = MuseButtonSize.Medium,
                    modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget),
                    labelMaxLines = 1,
                )
                MuseCapsuleButton(
                    text = stringResource(R.string.settings_provider_add_with_count, selectedCount),
                    onClick = {
                        keyboard?.hide()
                        onConfirm(entries.filter { selected[it.id] == true && it.id !in existingIds })
                    },
                    enabled = selectedCount > 0,
                    variant = IosCapsuleButtonVariant.Primary,
                    size = MuseButtonSize.Medium,
                    modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget),
                    labelMaxLines = 2,
                )
            }
        },
    ) {
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)) {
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
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
                        startIndent = 0.dp,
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
                            Text(
                                text = model.name.ifBlank { model.id },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (model.name.isNotBlank() && model.name != model.id) {
                                Text(
                                    text = model.id,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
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
    }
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
 * 按 JSON 路径提取并格式化余额值，兼容点路径、数字下标与算术表达式。
 * 路径不存在或表达式异常返回 null。
 */
internal fun extractJsonPath(json: String, path: String): String? = extractBalancePath(json, path)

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
