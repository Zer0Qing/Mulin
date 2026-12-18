package io.zer0.muse.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import io.zer0.ai.core.Model
import io.zer0.muse.R
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseBorderWidth
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProviderModelChoiceSheet(
    models: List<Model>,
    providerName: String,
    title: String,
    actionLabel: String,
    onConfirm: (Model) -> Unit,
    onDismiss: () -> Unit,
    onDismissed: () -> Unit = onDismiss,
    secondaryLabel: String,
    initialModelId: String? = null,
    saving: Boolean = false,
    closing: Boolean = false,
    error: String? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf(initialModelId) }
    val keyboard = LocalSoftwareKeyboardController.current
    val keyword = query.trim()
    val repeatedNames = remember(models) {
        models.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
    }
    val matches = models.filter { it.name.contains(keyword, ignoreCase = true) || it.id.contains(keyword, ignoreCase = true) }
    val ordered = if (keyword.isEmpty()) matches.sortedByDescending { it.id == initialModelId } else matches
    val selected = matches.firstOrNull { it.id == selectedId }
    MuseSelectionSheet(
        title = title,
        subtitle = providerName,
        onDismissRequest = { if (!saving || closing) onDismissed() },
        onCloseClick = { if (!saving && !closing) onDismiss() },
        maxHeightFraction = 1f,
        scrollContent = false,
        dismissRequested = closing,
        canDismiss = { !saving },
        returnToBottom = true,
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f, fill = false).fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            item(key = "model-choice-search", contentType = "search") {
                MuseSearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = stringResource(R.string.provider_edit_search_models),
                    onSearch = { keyboard?.hide() },
                )
            }
            if (matches.isEmpty()) {
                item(key = "model-choice-empty", contentType = "empty") {
                    Text(
                        text = stringResource(
                            if (models.isEmpty()) R.string.settings_provider_no_models else R.string.provider_edit_no_model_matches,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = MuseSpacing.lg),
                    )
                }
            }
            items(ordered, key = { "model:${it.id}" }, contentType = { "model" }) { model ->
                val showId = model.name.isBlank() || model.name in repeatedNames ||
                    (keyword.isNotEmpty() && !model.name.contains(keyword, ignoreCase = true))
                val name = if (showId) model.id else model.name
                val checked = model.id == selectedId
                val target = if (checked) 1f else 0f
                val selection = if (MuseMotion.isReducedMotion()) {
                    null
                } else {
                    animateFloatAsState(
                        targetValue = target,
                        animationSpec = MuseMotion.tween(MuseAnimation.FAST_NORMAL_MS),
                        label = "provider model selection",
                    )
                }
                val vision = model.supportsVisionInput()
                val ability = stringResource(
                    if (vision) R.string.ui106_models_image_input else R.string.settings_model_ability_no_image_input,
                )
                val colors = MaterialTheme.colorScheme
                val shape = MuseShapes.medium
                var focused by remember { mutableStateOf(false) }
                MuseListItem(
                    modifier = Modifier
                        .clip(shape)
                        .drawBehind {
                            val amount = selection?.value ?: target
                            if (amount > 0f) drawRect(colors.surfaceContainer.copy(alpha = amount))
                        }
                        .then(if (focused) Modifier.border(MuseBorderWidth.hairline, colors.onSurface, shape) else Modifier)
                        .onFocusChanged { focused = it.isFocused }
                        .semantics { stateDescription = ability }
                        .testTag("ui106_models_provider_choice_${model.id}")
                        .selectable(selected = checked, enabled = !saving && !closing, role = Role.RadioButton) {
                            selectedId = model.id
                            keyboard?.hide()
                        },
                    minHeight = MusePaddings.touchTarget,
                    settingsRow = true,
                    headlineContent = { Text(name) },
                    trailingContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                        ) {
                            if (vision) {
                                Icon(
                                    MuseIcons.image,
                                    contentDescription = null,
                                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                                    tint = colors.onSurfaceVariant,
                                )
                            }
                            Box(Modifier.size(MuseIconSizes.iconMedium)) {
                                if (checked) {
                                    Icon(MuseIcons.check, contentDescription = null, modifier = Modifier.matchParentSize())
                                }
                            }
                        }
                    },
                )
            }
        }
        if (error != null) {
            Text(error, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            MuseCapsuleButton(
                text = secondaryLabel,
                onClick = onDismiss,
                enabled = !saving && !closing,
                variant = IosCapsuleButtonVariant.Text,
                fillWidth = false,
                labelMaxLines = 2,
            )
            MuseCapsuleButton(
                text = actionLabel,
                onClick = {
                    keyboard?.hide()
                    selected?.let(onConfirm)
                },
                enabled = selected != null && !saving && !closing,
                loading = saving,
                fillWidth = false,
                labelMaxLines = 2,
            )
        }
    }
}
