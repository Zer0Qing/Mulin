@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.image.ImageModelCatalog
import io.zer0.ai.image.ImageService
import io.zer0.muse.R
import io.zer0.muse.data.ImageGenConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.media.MediaGenerationRoute
import io.zer0.muse.data.media.MediaGenerationRouting
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.bodyLargeStrong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * v0.36: 图片生成默认参数设置。
 *
 * 用户可在此设置默认绘图供应商、模型、尺寸、质量、风格和生成数量。
 * 模型选择改为从已配置的 OPENAI / GEMINI 供应商中挑选。
 */
@Composable
fun ImageGenSection(
    settings: SettingsRepository = koinInject(),
    scope: CoroutineScope,
    onOpenProviders: (() -> Unit)? = null,
) {
    val config by settings.imageGenConfigFlow.collectAsStateWithLifecycle(initialValue = ImageGenConfig())
    val localConfig = config
    val resources = androidx.compose.ui.platform.LocalResources.current
    val imageService: ImageService = koinInject()
    var saving by remember { mutableStateOf(false) }
    var showModelSelector by remember { mutableStateOf(false) }
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = null)
    val activeProviderId by settings.activeProviderIdFlow.collectAsStateWithLifecycle(initialValue = null)

    val imageProviders = remember(providers) { providers.orEmpty().filter(MediaGenerationRouting::imageCandidate) }
    val route = remember(providers, activeProviderId, localConfig.providerId, localConfig.modelId) {
        MediaGenerationRouting.resolveImage(providers.orEmpty(), activeProviderId, localConfig.providerId, localConfig.modelId)
    }
    val ready = route as? MediaGenerationRoute.Ready
    val selectedProvider = ready?.provider ?: providers?.firstOrNull { it.id == localConfig.providerId }
    val effectiveModelId = ready?.let { current ->
        current.modelId.ifBlank { imageService.defaultModelFor(current.provider).orEmpty() }
            .takeUnless { it in current.provider.hiddenModelIds }.orEmpty()
    }.orEmpty()
    val selectedModelName = ready?.provider?.models?.firstOrNull { it.id == effectiveModelId }?.name ?: effectiveModelId
    val meta = remember(effectiveModelId) { ImageModelCatalog.resolveById(effectiveModelId) }

    fun update(change: (ImageGenConfig) -> ImageGenConfig) {
        if (saving) return
        saving = true
        val updated = change(localConfig)
        scope.launch {
            try {
                io.zer0.common.resultOf { settings.saveImageGenConfig(updated) }
                    .onSuccess { showModelSelector = false }
                    .onError { _, cause ->
                        io.zer0.common.Logger.w("MediaSettings", "Could not save default model", cause)
                        io.zer0.muse.ui.common.feedback.MuseToast.show(resources.getString(R.string.common_save_failed))
                    }
            } finally {
                saving = false
            }
        }
    }

    CardGroup(title = { Text(stringResource(R.string.settings_image_gen_section)) }) {
        if (providers == null) {
            content(key = "image_gen_loading") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MusePaddings.cardInner),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    MuseSpinner(size = MuseIconSizes.iconMedium)
                }
            }
        } else {
            item(
                key = "image_gen_model",
                onClick = { if (!saving) showModelSelector = true },
                leadingContent = {
                    ProviderLogo(selectedProvider, size = MuseIconSizes.iconMedium)
                },
                headlineContent = {
                    Text(
                        selectedModelName.takeIf { it.isNotBlank() }
                            ?: stringResource(if (ready != null) R.string.media_creation_service_default else R.string.settings_image_gen_select_model),
                    )
                },
                supportingContent = {
                    val status = when (route) {
                        is MediaGenerationRoute.Ready -> {
                            route.provider.displayName
                        }
                        is MediaGenerationRoute.Unavailable -> stringResource(route.issue.messageRes)
                    }
                    Text(status)
                },
                trailingContent = { ChevronRight() },
            )
            if (ready != null && effectiveModelId.isNotBlank()) {
                val sizes = meta?.supportedSizes?.takeIf { it.isNotEmpty() } ?: listOf("1024x1024", "16:9", "9:16", "4:3")
                val qualities = meta?.supportedQualities.orEmpty()
                val styles = meta?.supportedStyles.orEmpty()
                val counts = (1..(meta?.maxN ?: 4).coerceIn(1, 4)).map { it.toString() }
                content(key = "image_gen_size") {
                    ImageDefaultOption(
                        title = stringResource(R.string.media_studio_size_label),
                        options = sizes,
                        current = localConfig.size,
                        fallback = meta?.defaultSize.orEmpty(),
                        enabled = !saving,
                        onSelect = { size -> update { it.copy(size = size) } },
                    )
                }
                if (qualities.isNotEmpty()) {
                    content(key = "image_gen_quality") {
                        ImageDefaultOption(
                            title = stringResource(R.string.media_studio_quality_label),
                            options = qualities,
                            current = localConfig.quality,
                            fallback = meta?.defaultQuality.orEmpty(),
                            enabled = !saving,
                            onSelect = { quality -> update { it.copy(quality = quality) } },
                        )
                    }
                }
                if (styles.isNotEmpty()) {
                    content(key = "image_gen_style") {
                        ImageDefaultOption(
                            title = stringResource(R.string.media_studio_style_label),
                            options = styles,
                            current = localConfig.style,
                            fallback = meta?.defaultStyle.orEmpty(),
                            enabled = !saving,
                            onSelect = { style -> update { it.copy(style = style) } },
                        )
                    }
                }
                content(key = "image_gen_count") {
                    ImageDefaultOption(
                        title = stringResource(R.string.media_studio_count_label),
                        options = counts,
                        current = localConfig.n.coerceIn(1, counts.size).toString(),
                        fallback = counts.first(),
                        enabled = !saving,
                        onSelect = { count -> update { it.copy(n = count.toInt()) } },
                    )
                }
            }
        }
    }

    if (showModelSelector) {
        ImageModelSelectorDialog(
            providers = imageProviders,
            unavailableReason = (route as? MediaGenerationRoute.Unavailable)?.issue?.messageRes
                ?.takeIf { localConfig.providerId.isNotBlank() || localConfig.modelId.isNotBlank() },
            onOpenProviders = onOpenProviders,
            saving = saving,
            selectedProviderId = localConfig.providerId,
            selectedModelId = localConfig.modelId,
            onSelect = { providerId, modelId ->
                update { it.copy(providerId = providerId, modelId = modelId) }
            },
            onDismiss = { showModelSelector = false },
        )
    }
}

@Composable
private fun ImageDefaultOption(
    title: String,
    options: List<String>,
    current: String,
    fallback: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    MuseDropdown(
        label = title,
        value = current.takeIf { it in options } ?: fallback.takeIf { it in options } ?: options.first(),
        options = options.map { it to it },
        onValueChange = onSelect,
        enabled = enabled,
        modifier = Modifier.padding(MusePaddings.cardInner),
    )
}

@Composable
private fun ImageModelSelectorDialog(
    providers: List<ProviderConfig>,
    @StringRes unavailableReason: Int?,
    onOpenProviders: (() -> Unit)?,
    selectedProviderId: String,
    selectedModelId: String,
    saving: Boolean,
    onSelect: (String, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var currentProviderId by remember(selectedProviderId) { mutableStateOf(selectedProviderId) }

    LaunchedEffect(providers) {
        if (providers.isNotEmpty() && providers.none { it.id == currentProviderId }) {
            currentProviderId = providers.first().id
        }
    }

    val currentProvider = remember(currentProviderId, providers) {
        providers.firstOrNull { it.id == currentProviderId } ?: providers.firstOrNull()
    }

    MuseSelectionSheet(
        title = stringResource(R.string.settings_image_gen_select_model),
        onDismissRequest = onDismiss,
    ) {
        MuseChoiceRow(
            title = stringResource(R.string.media_creation_follow_active),
            modifier = Modifier.fillMaxWidth(),
            selected = selectedProviderId.isBlank() && selectedModelId.isBlank(),
            enabled = !saving,
            onClick = { onSelect("", "") },
        )
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val provider = currentProvider
            if (provider == null) {
                MediaModelPickerEmptyState(
                    message = unavailableReason ?: R.string.settings_image_gen_no_provider,
                    onConfigureProviders = onOpenProviders,
                    onDismiss = onDismiss,
                    enabled = !saving,
                )
            } else {
                Text(
                    text = stringResource(R.string.common_provider),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyRow(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 2.dp),
                ) {
                    items(providers, key = { it.id }) { p ->
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            selected = p.id == currentProviderId,
                            onClick = { currentProviderId = p.id },
                            label = p.displayName,
                        )
                    }
                }

                val models = provider.models.filter { it.supportsImageOutput() }
                Text(
                    text = stringResource(R.string.settings_image_gen_model_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (models.isEmpty()) {
                    MuseChoiceRow(
                        title = stringResource(R.string.media_creation_service_default),
                        modifier = Modifier.fillMaxWidth(),
                        selected = provider.id == selectedProviderId && selectedModelId.isBlank(),
                        enabled = !saving,
                        onClick = { onSelect(provider.id, "") },
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup()
                            .heightIn(max = 360.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(models, key = { "${it.providerId}:${it.id}" }) { model ->
                            val selected = model.id == selectedModelId && provider.id == selectedProviderId
                            ModelGridCard(
                                model = model,
                                selected = selected,
                                enabled = !saving,
                                onClick = { onSelect(provider.id, model.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelGridCard(model: Model, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MuseShapes.medium)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        shape = MuseShapes.medium,
        tonalElevation = if (selected) 2.dp else 1.dp,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = model.name,
                style = MaterialTheme.typography.bodyLargeStrong,
                modifier = Modifier.weight(1f),
                // LAYOUT-01: Row 内文本取宽 + 限行，防放大字号下被右侧选中图标挤成一列
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected) {
                Icon(
                    imageVector = MuseIcons.check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
