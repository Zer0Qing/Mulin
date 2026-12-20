package io.zer0.muse.ui.assistant

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.zer0.ai.core.BuiltInTool
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelReference
import io.zer0.ai.core.ModelVerification
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.muse.R
import io.zer0.muse.data.provider.CapabilityAxisStatus
import io.zer0.muse.data.provider.ModelAvailabilitySnapshot
import io.zer0.muse.data.provider.modelProbeSnapshot
import io.zer0.muse.data.provider.selectionBlockingFailure
import io.zer0.muse.data.routing.ModelCallHealthStore
import io.zer0.muse.ui.chat.NextSendModelReceipt
import io.zer0.muse.ui.chat.resolveNextSendModelReceipt
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseCheckbox
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseLoadingState
import io.zer0.muse.ui.model.ChatModelScope
import io.zer0.muse.ui.model.isSelectableChatModel
import io.zer0.muse.ui.settings.ModelAbilityChips
import io.zer0.muse.ui.settings.ProviderLogo
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.accentColors
import java.text.DateFormat
import java.util.Date

internal data class Ui106ModelRefresh(
    val providerId: String?,
    val onBrowseProvider: (String) -> Unit,
    val onRefresh: (String) -> Unit,
    val fetching: Boolean,
    val error: String?,
)

private data class Ui106ModelChoice(val provider: ProviderConfig, val model: Model) {
    val reference = ModelReference(provider.id, model.id)
    val providerName get() = provider.displayName.ifBlank { provider.id }
    val modelName get() = model.name.ifBlank { model.id }
    val key get() = "model:${provider.id.length}:${provider.id}${model.id}"
}

private enum class Ui106ModelCapability(val title: Int) {
    VISION(R.string.ui106_models_image_input),
    REASONING(R.string.model_switch_ability_reasoning),
    TOOLS(R.string.model_switch_ability_tool),
    ;

    fun matches(model: Model): Boolean = when (this) {
        VISION -> model.supportsVisionInput()
        REASONING -> model.supportsReasoning()
        TOOLS -> model.supportsToolCalling()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Ui106ModelPicker(
    providers: List<ProviderConfig>,
    title: String,
    selection: ChatModelPickerSelection,
    onPick: ((providerId: String, modelId: String) -> Unit)? = null,
    onDismiss: () -> Unit,
    enabled: Boolean = true,
    sessionScope: Boolean = false,
    refresh: Ui106ModelRefresh? = null,
    hasDraftImages: Boolean = false,
    header: @Composable () -> Unit = {},
    scopedActions: ChatModelScopeActions? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var providerFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var filtersOpen by rememberSaveable { mutableStateOf(false) }
    var capabilityNames by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var infoKey by rememberSaveable { mutableStateOf<String?>(null) }
    var refreshTarget by rememberSaveable { mutableStateOf(refresh?.providerId) }
    var requestedScope by rememberSaveable { mutableStateOf(scopedActions?.scopes?.first() ?: ChatModelScope.SESSION) }
    var collection by rememberSaveable { mutableStateOf(ModelPickerCollection.FREQUENT) }
    var confirmationKey by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmationScope by rememberSaveable { mutableStateOf<ChatModelScope?>(null) }
    var visionRequired by rememberSaveable { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun filterForVision() {
        focus.clearFocus()
        query = ""
        providerFilter = null
        capabilityNames = arrayListOf(Ui106ModelCapability.VISION.name)
        collection = ModelPickerCollection.ALL
        filtersOpen = true
    }

    val scoped = if (scopedActions != null) {
        rememberScopedModelPicker(scopedActions, onDismiss) {
            visionRequired = true
            filterForVision()
        }
    } else {
        null
    }
    val busy = scoped?.busy == true
    val scopes = scopedActions?.scopes ?: listOf(ChatModelScope.SESSION)
    val scope = requestedScope.takeIf { it in scopes } ?: scopes.first()
    val scopeLabel = chatModelScopeLabel(scope, scopedActions?.assistantName)
    val targetSelection = when (scope) {
        ChatModelScope.SESSION, ChatModelScope.AGENT_FOREGROUND -> selection
        ChatModelScope.ASSISTANT -> selection.copy(current = selection.assistantDefault, hasSessionOverride = false)
        ChatModelScope.GLOBAL -> selection.copy(current = selection.globalDefault, hasSessionOverride = false)
    }
    val health by ModelCallHealthStore.entries.collectAsStateWithLifecycle()
    val nextSendReceipt = remember(selection.current, health) {
        resolveNextSendModelReceipt(selection.current, health.values)
    }
    val enabledProviders = remember(providers) { providers.filter { it.enabled && it.id.isNotBlank() }.distinctBy { it.id } }
    val choices = remember(enabledProviders, sessionScope) {
        enabledProviders.flatMap { provider ->
            provider.models.asSequence()
                .filter { it.id.isNotBlank() && !it.catalogUnavailable && it.id !in provider.hiddenModelIds }
                .filter { !sessionScope || provider.isSelectableChatModel(it) }
                .distinctBy { it.id }
                .map { Ui106ModelChoice(provider, it) }
                .toList()
        }
    }
    val selected = choices.firstOrNull { it.reference == selection.current }
    val filteredProvider = enabledProviders.firstOrNull { it.id == providerFilter }
    val refreshProvider = filteredProvider ?: enabledProviders.firstOrNull { it.id == refresh?.providerId }
        ?: enabledProviders.firstOrNull()
    val capabilities = Ui106ModelCapability.entries.filter { it.name in capabilityNames }
    val terms = remember(query) { query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() } }
    val matching = remember(choices, filteredProvider, capabilities, terms) {
        choices.filter { choice ->
            (filteredProvider == null || choice.provider.id == filteredProvider.id) &&
                capabilities.all { it.matches(choice.model) } &&
                terms.all { term ->
                    choice.modelName.contains(term, ignoreCase = true) ||
                        choice.model.id.contains(term, ignoreCase = true) ||
                        choice.providerName.contains(term, ignoreCase = true) ||
                        choice.provider.id.contains(term, ignoreCase = true)
                }
        }
    }
    val browsingAll = terms.isEmpty() && capabilities.isEmpty() && filteredProvider == null
    val promoted = if (browsingAll) {
        listOfNotNull(selection.current, selection.globalDefault).distinct().mapNotNull { reference ->
            matching.firstOrNull { it.reference == reference }
        }.ifEmpty {
            if (sessionScope) {
                listOfNotNull(matching.firstOrNull { it.provider.id == refreshProvider?.id })
            } else {
                emptyList()
            }
        }
    } else {
        emptyList()
    }
    val remaining = matching - promoted.toSet()
    val favorites = scoped?.history?.favorites.orEmpty().mapTo(mutableSetOf()) { it.reference() }
    val recent = scoped?.history?.recent.orEmpty().map { it.reference() }
    val byReference = matching.associateBy { it.reference }
    val ordered = when {
        scoped == null -> promoted + remaining
        collection == ModelPickerCollection.FAVORITES -> matching.filter { it.reference in favorites }
        collection == ModelPickerCollection.RECENT -> recent.mapNotNull(byReference::get)
        collection == ModelPickerCollection.FREQUENT && browsingAll -> {
            (listOfNotNull(targetSelection.current, selection.current, selection.assistantDefault, selection.globalDefault) +
                recent.take(4)).distinct().mapNotNull(byReference::get).ifEmpty { matching }
        }
        else -> matching
    }
    val confirmation = choices.firstOrNull { it.key == confirmationKey }
    val confirmedScope = confirmationScope?.takeIf { it in scopes }
    fun nextTurnReceipt(targetScope: ChatModelScope, choice: Ui106ModelChoice): String? =
        scopedActions?.nextTurnReceipt?.invoke(targetScope, choice.provider, choice.model)
    val footer: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? =
        scopedActions?.takeIf { it.onOpenLocalModels != null || it.onOpenProviders != null }?.let { actions ->
            { ScopedModelPickerFooter(actions, busy, onDismiss) }
        }

    MuseSelectionSheet(
        title = title,
        subtitle = if (sessionScope && scopes.singleOrNull() == ChatModelScope.SESSION) {
            stringResource(R.string.ui106_models_session_scope)
        } else {
            null
        },
        onDismissRequest = onDismiss,
        canDismiss = { enabled && !busy },
        footerContent = footer,
        maxHeightFraction = 1f,
        scrollContent = false,
        returnToBottom = true,
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f, fill = false).fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            item(key = "controls") {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    header()
                    NextSendModelReceiptLines(nextSendReceipt, enabledProviders)
                    scoped?.inherit?.let { inherit ->
                        MuseCapsuleButton(
                            text = stringResource(R.string.home_inherit_assistant_model),
                            onClick = {
                                focus.clearFocus()
                                inherit()
                            },
                            enabled = enabled && !busy,
                            variant = IosCapsuleButtonVariant.Text,
                            fillWidth = false,
                            labelMaxLines = 2,
                        )
                    }
                    if (scoped != null && scopedActions != null) {
                        ScopedModelPickerControls(
                            scopes = scopes,
                            scope = scope,
                            actions = scopedActions,
                            tab = collection,
                            error = scoped.error,
                            busy = busy,
                            onScope = { requestedScope = it },
                            onTab = { collection = it },
                        )
                    }
                    MuseSearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = stringResource(R.string.ui106_models_search),
                        onSearch = { focus.clearFocus() },
                        modifier = Modifier.testTag("ui106_models_search"),
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Ui106ProviderFilter(enabledProviders, filteredProvider?.id) { provider ->
                            focus.clearFocus()
                            providerFilter = provider?.id
                            provider?.let { refresh?.onBrowseProvider?.invoke(it.id) }
                        }
                        TextButton(
                            onClick = { filtersOpen = !filtersOpen },
                            modifier = Modifier.testTag("ui106_models_filters"),
                        ) {
                            Icon(MuseIcons.filter, null, Modifier.size(MuseIconSizes.iconSmall))
                            Text(
                                text = if (capabilities.isEmpty()) stringResource(R.string.ui106_models_filters)
                                else stringResource(R.string.ui106_models_filter_count, capabilities.size),
                                modifier = Modifier.padding(start = MuseSpacing.xs),
                            )
                        }
                    }
                    if (filtersOpen) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Ui106ModelCapability.entries.forEach { capability ->
                                Ui106CapabilityChoice(capability, capability in capabilities) { checked ->
                                    capabilityNames = ArrayList(
                                        if (checked) capabilityNames + capability.name else capabilityNames - capability.name,
                                    )
                                }
                            }
                        }
                    }
                    val incompatibleImageDraft = sessionScope && hasDraftImages &&
                        selected?.model?.supportsVisionInput() == false && Ui106ModelCapability.VISION !in capabilities
                    if (visionRequired || incompatibleImageDraft) {
                        val reason = if (visionRequired) {
                            R.string.settings_session_vision_draft_preserved
                        } else {
                            R.string.ui106_handoff_draft_image_incompatible
                        }
                        ReadImageModelsAction(reason, enabled && !busy, ::filterForVision)
                    }
                    if (refresh != null && refreshProvider != null) {
                        Column {
                            if (refresh.error != null && refreshTarget == refreshProvider.id && !refresh.fetching) {
                                Text(refresh.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(
                                modifier = Modifier.heightIn(min = MusePaddings.touchTarget),
                                enabled = enabled && !busy && !refresh.fetching,
                                onClick = {
                                    refreshTarget = refreshProvider.id
                                    refresh.onRefresh(refreshProvider.id)
                                },
                            ) {
                                Text(
                                    if (refresh.fetching) stringResource(R.string.model_switch_fetching_upstream)
                                    else stringResource(
                                        R.string.ui106_models_refresh_provider,
                                        refreshProvider.displayName.ifBlank { refreshProvider.id },
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            if (scoped == null && promoted.isNotEmpty()) {
                item(key = "frequent") { Ui106ModelPickerHeading(stringResource(R.string.ui106_models_frequent)) }
            }
            items(ordered, key = { it.key }) { choice ->
                if (scoped == null && promoted.isNotEmpty() && choice == remaining.firstOrNull()) {
                    Ui106ModelPickerHeading(stringResource(R.string.common_all))
                }
                val availability = if (scoped != null) modelProbeSnapshot(choice.provider, choice.model, health.values) else null
                Ui106ModelPickerRow(
                    choice = choice,
                    selection = targetSelection,
                    availability = availability,
                    enabled = enabled && !busy,
                    expanded = infoKey == choice.key,
                    onPick = {
                        focus.clearFocus()
                        when {
                            scoped == null -> onPick?.invoke(choice.provider.id, choice.model.id)
                            availability?.selectionBlockingFailure() != null -> infoKey = choice.key
                            scope == ChatModelScope.SESSION ->
                                scoped.applyModel(scope, choice.reference, scopeLabel, nextTurnReceipt(scope, choice))
                            else -> {
                                confirmationScope = scope
                                confirmationKey = choice.key
                            }
                        }
                    },
                    onDetails = { infoKey = if (infoKey == choice.key) null else choice.key },
                    favorite = choice.reference in favorites,
                    onSetFavorite = scoped?.setFavorite?.let { set -> { checked -> set(choice.reference, checked) } },
                )
            }
            if (ordered.isEmpty()) {
                item(key = "empty") {
                    val loadingHistory = scoped != null && scoped.history == null && scoped.error == null &&
                        (collection == ModelPickerCollection.FAVORITES || collection == ModelPickerCollection.RECENT)
                    if (loadingHistory) {
                        MuseLoadingState()
                        return@item
                    }
                    Column {
                        Text(
                            text = stringResource(
                                when {
                                    enabledProviders.isEmpty() -> R.string.model_switch_no_provider
                                    choices.isEmpty() -> R.string.settings_agent_no_models_hint
                                    scoped?.history != null && browsingAll && collection == ModelPickerCollection.FAVORITES ->
                                        R.string.ui107_models_empty_favorites
                                    scoped?.history != null && browsingAll && collection == ModelPickerCollection.RECENT ->
                                        R.string.ui107_models_empty_recent
                                    else -> R.string.provider_edit_no_model_matches
                                },
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = MuseSpacing.lg),
                        )
                        if (!browsingAll) {
                            TextButton(onClick = {
                                query = ""
                                capabilityNames = arrayListOf()
                                providerFilter = null
                            }) {
                                Text(stringResource(R.string.ui106_models_reset_search))
                            }
                        }
                    }
                }
            }
        }
    }
    if (scoped != null && confirmation != null && confirmedScope != null) {
        val confirmedLabel = chatModelScopeLabel(confirmedScope, scopedActions?.assistantName)
        ConfirmScopedModel(
            scope = confirmedScope,
            scopeLabel = confirmedLabel,
            modelName = confirmation.modelName,
            providerName = confirmation.providerName,
            onDismiss = { confirmationKey = null },
            onConfirm = {
                confirmationKey = null
                val stillAvailable = modelProbeSnapshot(
                    confirmation.provider, confirmation.model, ModelCallHealthStore.entries.value.values,
                ).selectionBlockingFailure() == null
                if (stillAvailable) {
                    scoped.applyModel(
                        confirmedScope, confirmation.reference, confirmedLabel, nextTurnReceipt(confirmedScope, confirmation),
                    )
                } else {
                    infoKey = confirmation.key
                }
            },
        )
    }
}

@Composable
private fun ReadImageModelsAction(@StringRes reason: Int, enabled: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.settings_session_vision_show_models)
    Surface(
        shape = MuseShapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth().clip(MuseShapes.medium).clickable(
            enabled = enabled,
            onClickLabel = label,
            role = Role.Button,
            onClick = onClick,
        ),
    ) {
        Row(
            modifier = Modifier.heightIn(min = MusePaddings.touchTarget).padding(MusePaddings.cardInner),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(MuseIcons.eyeOff, null, Modifier.size(MuseIconSizes.iconMedium))
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(reason), style = MaterialTheme.typography.bodySmall)
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
            Icon(MuseIcons.chevronRight, null, Modifier.size(MuseIconSizes.iconSmall))
        }
    }
}

@Composable
private fun Ui106ProviderFilter(
    providers: List<ProviderConfig>,
    selectedId: String?,
    onSelect: (ProviderConfig?) -> Unit,
) {
    val allLabel = stringResource(R.string.ui106_models_all_providers)
    MuseDropdown(
        value = selectedId.orEmpty(),
        onValueChange = { id -> onSelect(providers.firstOrNull { it.id == id }) },
        label = allLabel,
        options = listOf("" to allLabel) + providers.map { it.id to it.displayName.ifBlank { it.id } },
        enabled = providers.isNotEmpty(),
        compact = true,
        showLabel = false,
        useSelectionSemantics = true,
    )
}

@Composable
private fun Ui106CapabilityChoice(capability: Ui106ModelCapability, checked: Boolean, onToggle: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = MuseShapes.small
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.heightIn(min = MusePaddings.touchTarget)
            .clip(shape)
            .background(if (checked) colors.surfaceContainer else Color.Transparent)
            .then(if (focused) Modifier.border(MuseBorderWidth.hairline, colors.onSurface, shape) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .toggleable(checked, role = Role.Checkbox, onValueChange = onToggle)
            .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MuseCheckbox(checked = checked, onCheckedChange = null)
        Text(stringResource(capability.title), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun NextSendModelReceiptLines(receipt: NextSendModelReceipt, providers: List<ProviderConfig>) {
    val next = receipt.nextTurn ?: return
    val nextLabel = modelPickerLabel(next, providers)
    val last = receipt.lastActual
    Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
        Text(
            text = stringResource(R.string.audit11_model_next_send, nextLabel.first, nextLabel.second),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        if (last == null) {
            Text(
                text = stringResource(R.string.audit11_model_no_actual),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            val lastLabel = modelPickerLabel(last, providers)
            val time = receipt.lastActualAt?.let {
                DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(it))
            }.orEmpty()
            Text(
                text = stringResource(
                    if (receipt.lastActualFailed) R.string.audit11_model_last_actual_failed else R.string.audit11_model_last_actual,
                    lastLabel.first,
                    lastLabel.second,
                    time,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = if (receipt.lastActualFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun modelPickerLabel(reference: ModelReference, providers: List<ProviderConfig>): Pair<String, String> {
    val provider = providers.firstOrNull { it.id == reference.providerId }
    val model = provider?.models?.firstOrNull { it.id == reference.modelId }
    val modelName = model?.name?.ifBlank { model.id } ?: reference.modelId
    val providerName = provider?.displayName?.ifBlank { provider.id } ?: reference.providerId
    return modelName to providerName
}

@Composable
private fun Ui106ModelPickerHeading(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(top = MuseSpacing.md, bottom = MuseSpacing.xs).semantics { heading() },
        style = MaterialTheme.typography.titleSmall,
    )
}

@Composable
private fun Ui106ModelPickerRow(
    choice: Ui106ModelChoice,
    selection: ChatModelPickerSelection,
    availability: ModelAvailabilitySnapshot?,
    enabled: Boolean,
    expanded: Boolean,
    onPick: () -> Unit,
    onDetails: () -> Unit,
    favorite: Boolean,
    onSetFavorite: ((Boolean) -> Unit)?,
) {
    val active = selection.isCurrent(choice.provider.id, choice.model.id)
    val palette = MaterialTheme.colorScheme
    val rowColor = if (active) palette.surfaceContainer else palette.surface
    val labels = selection.labels(choice.provider.id, choice.model.id).map { stringResource(it) }
    var focused by remember { mutableStateOf(false) }
    Surface(
        color = rowColor,
        shape = MuseShapes.medium,
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier.weight(1f).heightIn(min = MusePaddings.touchTarget)
                        .clip(MuseShapes.medium)
                        .then(if (focused) Modifier.border(MuseBorderWidth.hairline, palette.onSurface, MuseShapes.medium) else Modifier)
                        .onFocusChanged { focused = it.isFocused }
                        .selectable(selected = active, enabled = enabled, role = Role.RadioButton, onClick = onPick)
                        .padding(horizontal = MuseSpacing.md, vertical = MuseSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProviderLogo(choice.provider, size = MuseIconSizes.iconMedium, containerColor = rowColor)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xxs)) {
                        Text(choice.modelName, style = MaterialTheme.typography.titleSmall)
                        Text(
                            (listOf(choice.providerName) + labels).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.onSurfaceVariant,
                        )
                        val failure = availability?.textReply as? CapabilityAxisStatus.ProbeFailed
                        Text(
                            stringResource(
                                failure?.let { modelProbeFailureMessageRes(it.reason) } ?: if (choice.model.supportsVisionInput()) R.string.ui106_models_image_input
                                else R.string.settings_model_ability_no_image_input,
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (failure != null) palette.error else palette.onSurfaceVariant,
                        )
                    }
                    if (active) {
                        Icon(MuseIcons.check, null, Modifier.size(MuseIconSizes.iconSmall), tint = MaterialTheme.accentColors.accent)
                    }
                }
                IconButton(onClick = onDetails, modifier = Modifier.size(MusePaddings.touchTarget)) {
                    Icon(
                        imageVector = if (expanded) MuseIcons.chevronUp else MuseIcons.info,
                        contentDescription = if (expanded) stringResource(R.string.common_collapse)
                        else stringResource(R.string.ui106_models_details, choice.modelName),
                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                        tint = palette.onSurfaceVariant,
                    )
                }
            }
            if (expanded) {
                Ui106ModelDetails(
                    choice, availability, enabled,
                    Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                )
                if (onSetFavorite != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = MusePaddings.touchTarget)
                            .toggleable(favorite, enabled = enabled, role = Role.Checkbox, onValueChange = onSetFavorite)
                            .padding(MusePaddings.cardInner),
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            if (favorite) MuseIcons.check else MuseIcons.star,
                            contentDescription = null,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                            tint = if (favorite) MaterialTheme.accentColors.accent else palette.onSurfaceVariant,
                        )
                        Text(stringResource(R.string.ui107_models_favorite), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun Ui106ModelDetails(
    choice: Ui106ModelChoice,
    availability: ModelAvailabilitySnapshot?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val model = choice.model
    Column(modifier, verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        Text(model.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        ModelAbilityChips(model)
        if (availability != null) ModelAvailabilityDetails(choice.provider, model, availability, enabled)
        model.contextWindow?.takeIf { it > 0 }?.let {
            Text(stringResource(R.string.model_switch_context_limit, it.toString()), style = MaterialTheme.typography.labelMedium)
        }
        model.maxOutputTokens?.takeIf { it > 0 }?.let {
            Text(stringResource(R.string.model_switch_output_limit, it.toString()), style = MaterialTheme.typography.labelMedium)
        }
        if (BuiltInTool.SEARCH in model.tools || choice.provider.type == ProviderType.GEMINI ||
            choice.provider.type == ProviderType.OPENAI_RESPONSES
        ) {
            Text(stringResource(R.string.model_switch_ability_search), style = MaterialTheme.typography.labelMedium)
        }
        when (model.verification) {
            ModelVerification.VERIFIED -> Unit
            ModelVerification.UNVERIFIED -> Text(
                stringResource(R.string.model_switch_metadata_unverified),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ModelVerification.SUSPICIOUS -> Text(
                stringResource(R.string.model_switch_metadata_suspicious),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}
