@file:Suppress("FunctionNaming")

package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.video.VideoProviderRegistry
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.VideoGenConfig
import io.zer0.muse.data.media.MediaGenerationRoute
import io.zer0.muse.data.media.MediaGenerationRouting
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

/**
 * 视频生成默认参数设置。
 *
 * 用户可在此设置默认视频供应商、模型、时长和分辨率。
 * ChatViewModel.execGenerateVideo 在 LLM 未显式指定时优先使用此配置。
 */
@Composable
fun VideoGenSection(
    settings: SettingsRepository = koinInject(),
    scope: CoroutineScope,
    onOpenProviders: (() -> Unit)? = null,
) {
    val config by settings.videoGenConfigFlow.collectAsStateWithLifecycle(initialValue = VideoGenConfig())
    val localConfig = config
    val registry: VideoProviderRegistry = koinInject()
    val resources = androidx.compose.ui.platform.LocalResources.current
    var saving by remember { mutableStateOf(false) }
    var showModelSelector by remember { mutableStateOf(false) }
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = null)

    // 只显示有视频输出模型的供应商
    val videoProviders = remember(providers) { providers.orEmpty().filter(MediaGenerationRouting::videoCandidate) }
    val route = remember(providers, localConfig.providerId, localConfig.modelId) {
        MediaGenerationRouting.resolveVideo(providers.orEmpty(), localConfig.providerId, localConfig.modelId)
    }
    val ready = route as? MediaGenerationRoute.Ready
    val selectedProvider = ready?.provider ?: providers?.firstOrNull { it.id == localConfig.providerId }
    val adapter = remember(registry, ready) { ready?.provider?.let(registry::selectFor) }
    val durations = listOf(5, 10, localConfig.duration).distinct().sorted()
        .filter { it > 0 && adapter?.supportsDuration(it) != false }
    val resolutions = listOf("720p", "1080p", localConfig.resolution.trim())
        .filter(String::isNotBlank).distinctBy(String::lowercase)
    val selectedModelName = ready?.let { current ->
        current.provider.models.firstOrNull { it.id == current.modelId }?.name ?: current.modelId
    }

    fun update(change: (VideoGenConfig) -> VideoGenConfig) {
        if (saving) return
        saving = true
        val updated = change(localConfig)
        scope.launch {
            try {
                io.zer0.common.resultOf { settings.saveVideoGenConfig(updated) }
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

    CardGroup(title = { Text(stringResource(R.string.settings_video_gen_section)) }) {
        if (providers == null) {
            content(key = "video_gen_loading") {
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
                key = "video_gen_model",
                onClick = { if (!saving) showModelSelector = true },
                leadingContent = {
                    ProviderLogo(selectedProvider, size = MuseIconSizes.iconMedium)
                },
                headlineContent = {
                    Text(
                        selectedModelName?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.settings_video_gen_select_model),
                    )
                },
                supportingContent = {
                    val status = when (route) {
                        is MediaGenerationRoute.Ready -> {
                            if (localConfig.modelId.isNotBlank() && localConfig.modelId != route.modelId) {
                                stringResource(R.string.media_creation_video_fallback, route.provider.displayName)
                            } else {
                                route.provider.displayName
                            }
                        }
                        is MediaGenerationRoute.Unavailable -> stringResource(route.issue.messageRes)
                    }
                    Text(status)
                },
                trailingContent = { ChevronRight() },
            )
            if (ready != null && durations.isNotEmpty()) {
                content(key = "video_gen_duration") {
                    val selectedDuration = localConfig.duration.takeIf { it in durations } ?: 5.takeIf { it in durations } ?: durations.first()
                    MuseDropdown(
                        label = stringResource(R.string.video_gen_duration),
                        value = selectedDuration.toString(),
                        options = durations.map { it.toString() to stringResource(R.string.media_studio_video_seconds, it) },
                        onValueChange = { duration -> update { it.copy(duration = duration.toInt()) } },
                        enabled = !saving,
                        modifier = Modifier.padding(MusePaddings.cardInner),
                    )
                }
            }
            if (ready != null && adapter?.supportsResolutionSelection == true) {
                content(key = "video_gen_resolution") {
                    val selectedResolution = resolutions.firstOrNull { it.equals(localConfig.resolution.trim(), ignoreCase = true) }
                        ?: resolutions.first()
                    MuseDropdown(
                        label = stringResource(R.string.video_gen_resolution),
                        value = selectedResolution,
                        options = resolutions.map { it to it },
                        onValueChange = { resolution -> update { it.copy(resolution = resolution) } },
                        enabled = !saving,
                        modifier = Modifier.padding(MusePaddings.cardInner),
                    )
                }
            }
        }
    }

    if (showModelSelector) {
        VideoModelSelectorDialog(
            providers = videoProviders,
            unavailableReason = (route as? MediaGenerationRoute.Unavailable)?.issue?.messageRes
                ?.takeIf { localConfig.providerId.isNotBlank() || localConfig.modelId.isNotBlank() },
            onOpenProviders = onOpenProviders,
            selectedProviderId = localConfig.providerId,
            selectedModelId = localConfig.modelId,
            saving = saving,
            onSelect = { providerId, modelId ->
                update { it.copy(providerId = providerId, modelId = modelId) }
            },
            onDismiss = { showModelSelector = false },
        )
    }
}

@Composable
private fun VideoModelSelectorDialog(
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
        title = stringResource(R.string.settings_video_gen_select_model),
        onDismissRequest = onDismiss,
    ) {
        MuseChoiceRow(
            title = stringResource(R.string.media_creation_auto_video),
            modifier = Modifier.fillMaxWidth(),
            selected = selectedProviderId.isBlank() && selectedModelId.isBlank(),
            enabled = !saving,
            onClick = { onSelect("", "") },
        )
        val provider = currentProvider
        if (provider == null) {
            MediaModelPickerEmptyState(
                message = unavailableReason ?: R.string.settings_video_gen_no_provider,
                onConfigureProviders = onOpenProviders,
                onDismiss = onDismiss,
                enabled = !saving,
            )
        } else {
            MuseDropdown(
                label = stringResource(R.string.common_provider),
                options = providers.map { it.id to it.displayName.ifBlank { it.id } },
                value = provider.id,
                onValueChange = { currentProviderId = it },
                enabled = !saving,
            )
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                val models = provider.models.filter { it.supportsVideoOutput() }
                if (models.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_video_gen_no_model),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                models.forEach { model ->
                    MuseChoiceRow(
                        title = model.name.ifBlank { model.id },
                        modifier = Modifier.fillMaxWidth(),
                        selected = model.id == selectedModelId && provider.id == selectedProviderId,
                        enabled = !saving,
                        onClick = { onSelect(provider.id, model.id) },
                    )
                }
            }
        }
    }
}
