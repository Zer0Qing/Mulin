package io.zer0.muse.ui.media

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.image.ImageModelCatalog
import io.zer0.ai.image.ImageService
import io.zer0.ai.video.VideoProviderRegistry
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.ImageGenConfig
import io.zer0.muse.data.VideoGenConfig
import io.zer0.muse.data.media.MediaGenerationRouting
import io.zer0.muse.data.media.MediaReferenceUnavailableException
import org.koin.compose.koinInject
import io.zer0.muse.data.media.StudioImageRequest
import io.zer0.muse.data.media.StudioVideoRequest
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MediaStudioImageTab(
    providers: List<ProviderConfig>,
    defaults: ImageGenConfig,
    activeProviderId: String?,
    activeTasks: List<MediaGenTaskEntity>,
    prefillRequest: StudioImageRequest?,
    onConsumePrefill: () -> Unit,
    onOpenMediaSettings: () -> Unit,
    onSubmit: suspend (StudioImageRequest) -> String,
    onCancelTask: suspend (String) -> Boolean,
    scope: CoroutineScope,
) {
    val context = LocalContext.current
    val imageService: ImageService = koinInject()
    val enabledProviders = remember(providers) {
        providers.filter(MediaGenerationRouting::imageCandidate)
    }

    var prompt by rememberSaveable { mutableStateOf("") }
    var showParameters by rememberSaveable { mutableStateOf(false) }
    var selectedProviderId by rememberSaveable { mutableStateOf(defaults.providerId) }
    var selectedModelId by rememberSaveable { mutableStateOf(defaults.modelId) }
    var selectedSize by rememberSaveable { mutableStateOf(defaults.size) }
    var selectedQuality by rememberSaveable { mutableStateOf(defaults.quality) }
    var selectedStyle by rememberSaveable { mutableStateOf(defaults.style) }
    var responseFormat by rememberSaveable { mutableStateOf(defaults.responseFormat) }
    var selectedCount by rememberSaveable { mutableIntStateOf(defaults.n.coerceIn(1, 4)) }
    var referenceUri by rememberSaveable { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    val referencePicker = rememberStudioReferencePicker { referenceUri = it }

    LaunchedEffect(prefillRequest) {
        val req = prefillRequest ?: return@LaunchedEffect
        prompt = req.prompt
        if (req.providerId.isNotBlank()) selectedProviderId = req.providerId
        if (req.modelId.isNotBlank()) selectedModelId = req.modelId
        selectedSize = req.size
        selectedQuality = req.quality
        selectedStyle = req.style
        responseFormat = req.responseFormat
        selectedCount = req.n.coerceIn(1, 4)
        referenceUri = req.referenceImageUri.orEmpty()
        onConsumePrefill()
    }

    LaunchedEffect(enabledProviders, activeProviderId) {
        if (selectedProviderId.isBlank()) {
            selectedProviderId = enabledProviders.firstOrNull { it.id == activeProviderId }?.id ?: enabledProviders.firstOrNull { p ->
                p.models.any { it.supportsImageOutput() }
            }?.id ?: enabledProviders.firstOrNull()?.id.orEmpty()
        }
    }

    val selectedProvider = enabledProviders.firstOrNull { it.id == selectedProviderId }

    val modelIds = remember(selectedProvider, imageService) {
        val configured = selectedProvider?.models?.filter { it.supportsImageOutput() }?.map { it.id }.orEmpty()
        configured.ifEmpty { listOfNotNull(selectedProvider?.let(imageService::defaultModelFor)) }
    }

    val modelId = selectedModelId.takeIf { it in modelIds } ?: modelIds.firstOrNull().orEmpty()
    val modelMeta = remember(modelId) { ImageModelCatalog.resolveById(modelId) }
    val sizeOptions = modelMeta?.supportedSizes?.takeIf { it.isNotEmpty() }
        ?: listOf("1024x1024", "16:9", "9:16", "4:3")
    val qualityOptions = modelMeta?.supportedQualities.orEmpty()
    val styleOptions = modelMeta?.supportedStyles.orEmpty()
    val maxN = (modelMeta?.maxN ?: 4).coerceIn(1, 4)
    val supportsRef = modelMeta?.supportsReferenceImage ?: true
    val size = selectedSize.takeIf { it in sizeOptions } ?: modelMeta?.defaultSize ?: sizeOptions.first()
    val quality = selectedQuality.takeIf { it in qualityOptions } ?: modelMeta?.defaultQuality.orEmpty()
    val style = selectedStyle.takeIf { it in styleOptions } ?: modelMeta?.defaultStyle.orEmpty()
    val count = selectedCount.coerceIn(1, maxN)
    val referenceSupported = supportsRef || referenceUri.isBlank()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        StudioSectionLabel(stringResource(R.string.media_studio_prompt_label))
        MuseTextField(
            value = prompt,
            onValueChange = { prompt = it },
            placeholder = { Text(stringResource(R.string.media_studio_image_prompt_placeholder)) },
            minLines = 4,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )

        if (enabledProviders.isEmpty()) {
            MuseEmptyState(
                icon = MuseIcons.provider,
                title = stringResource(R.string.media_studio_provider_label),
                subtitle = stringResource(R.string.media_studio_no_provider_hint),
                actionText = stringResource(R.string.media_studio_go_configure),
                onAction = onOpenMediaSettings,
            )
            return@Column
        }

        StudioSectionLabel(stringResource(R.string.media_studio_provider_label))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            enabledProviders.forEach { provider ->
                MuseChip(
                    selected = provider.id == selectedProvider?.id,
                    onClick = { selectedProviderId = provider.id },
                    label = provider.displayName.ifBlank { provider.id },
                )
            }
        }

        StudioSectionLabel(stringResource(R.string.media_studio_model_label))
        if (selectedProvider == null && selectedProviderId.isNotBlank()) {
            Text(
                text = stringResource(R.string.media_creation_reselect_provider),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            modelIds.forEach { id ->
                MuseChip(
                    selected = id == modelId,
                    onClick = { selectedModelId = id },
                    label = id,
                )
            }
        }

        if (modelId.isNotBlank()) {
            MuseTextAction(
                text = stringResource(
                    if (showParameters) R.string.media_studio_hide_parameters else R.string.media_studio_show_parameters,
                ),
                onClick = { showParameters = !showParameters },
            )
        }
        AnimatedVisibility(
            visible = showParameters && modelId.isNotBlank(),
            enter = MuseMotion.fadeEnter(),
            exit = MuseMotion.fadeExit(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                StudioSectionLabel(stringResource(R.string.media_studio_size_label))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    sizeOptions.forEach { option ->
                        MuseChip(
                            selected = option == size,
                            onClick = { selectedSize = option },
                            label = option,
                        )
                    }
                }

                if (qualityOptions.isNotEmpty()) {
                    StudioSectionLabel(stringResource(R.string.media_studio_quality_label))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        qualityOptions.forEach { q ->
                            MuseChip(
                                selected = q == quality,
                                onClick = { selectedQuality = q },
                                label = q,
                            )
                        }
                    }
                }

                if (styleOptions.isNotEmpty()) {
                    StudioSectionLabel(stringResource(R.string.media_studio_style_label))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        styleOptions.forEach { st ->
                            MuseChip(
                                selected = st == style,
                                onClick = { selectedStyle = st },
                                label = st,
                            )
                        }
                    }
                }

                if (maxN > 1) {
                    StudioSectionLabel(stringResource(R.string.media_studio_count_label))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        (1..maxN).forEach { option ->
                            MuseChip(
                                selected = option == count,
                                onClick = { selectedCount = option },
                                label = stringResource(R.string.media_studio_count_chip, option),
                            )
                        }
                    }
                }
            }
        }

        if (supportsRef || referenceUri.isNotBlank()) {
            StudioReferenceImageBlock(
                referenceUri = referenceUri,
                onPick = referencePicker.pick,
                onClear = { referenceUri = "" },
                importing = referencePicker.importing,
                supported = supportsRef,
                enabled = !submitting,
            )
        }

        val submitEnabled = prompt.isNotBlank() && selectedProvider != null && modelId.isNotBlank() &&
            referenceSupported && !submitting && !referencePicker.importing
        MuseCapsuleButton(
            text = stringResource(R.string.media_studio_submit_image),
            enabled = submitEnabled,
            leadingIcon = MuseIcons.wand,
            onClick = {
                if (!submitEnabled || submitting) return@MuseCapsuleButton
                val request = StudioImageRequest(
                    prompt = prompt.trim(),
                    providerId = selectedProvider.id,
                    modelId = modelId,
                    size = size,
                    quality = quality,
                    style = style,
                    n = count,
                    referenceImageUri = referenceUri.takeIf(String::isNotBlank),
                    responseFormat = responseFormat,
                )
                submitting = true
                scope.launch {
                    try {
                        submitStudioTask(context) { onSubmit(request) }
                    } finally {
                        submitting = false
                    }
                }
            },
        )

        ActiveStudioTasksList(
            tasks = activeTasks,
            onCancel = onCancelTask,
            scope = scope,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MediaStudioVideoTab(
    providers: List<ProviderConfig>,
    defaults: VideoGenConfig,
    activeTasks: List<MediaGenTaskEntity>,
    prefillRefUri: String?,
    onConsumePrefillRef: () -> Unit,
    onOpenMediaSettings: () -> Unit,
    onSubmit: suspend (StudioVideoRequest) -> String,
    onCancelTask: suspend (String) -> Boolean,
    scope: CoroutineScope,
    prefillRequest: StudioVideoRequest? = null,
    onConsumePrefill: () -> Unit = {},
) {
    val context = LocalContext.current
    val videoRegistry: VideoProviderRegistry = koinInject()
    val videoProviders = remember(providers) {
        providers.filter(MediaGenerationRouting::videoCandidate)
    }

    var prompt by rememberSaveable { mutableStateOf("") }
    var showParameters by rememberSaveable { mutableStateOf(false) }
    var selectedProviderId by rememberSaveable { mutableStateOf(defaults.providerId) }
    var selectedModelId by rememberSaveable { mutableStateOf(defaults.modelId) }
    var duration by rememberSaveable { mutableIntStateOf(defaults.duration) }
    var resolution by rememberSaveable { mutableStateOf(defaults.resolution) }
    var aspectRatio by rememberSaveable { mutableStateOf("16:9") }
    var referenceUri by rememberSaveable { mutableStateOf("") }
    var submitting by remember { mutableStateOf(false) }
    val referencePicker = rememberStudioReferencePicker(prefillRefUri, onConsumePrefillRef) { referenceUri = it }

    LaunchedEffect(prefillRequest) {
        val request = prefillRequest ?: return@LaunchedEffect
        prompt = request.prompt
        selectedProviderId = request.providerId
        selectedModelId = request.modelId
        duration = request.duration
        resolution = request.resolution
        aspectRatio = request.aspectRatio
        referenceUri = ""
        onConsumePrefill()
    }

    LaunchedEffect(videoProviders) {
        if (selectedProviderId.isBlank()) {
            val preferred = videoProviders.firstOrNull { provider ->
                provider.models.any { it.id == selectedModelId && it.supportsVideoOutput() }
            }
            selectedProviderId = (preferred ?: videoProviders.firstOrNull())?.id.orEmpty()
        }
    }

    val selectedProvider = videoProviders.firstOrNull { it.id == selectedProviderId }
    val videoModels = remember(selectedProvider) {
        selectedProvider?.models?.filter { it.supportsVideoOutput() }.orEmpty()
    }
    val modelId = videoModels.firstOrNull { it.id == selectedModelId }?.id ?: videoModels.firstOrNull()?.id.orEmpty()
    val adapter = remember(videoRegistry, selectedProvider) { selectedProvider?.let(videoRegistry::selectFor) }
    val durationOptions = listOf(5, 10, defaults.duration, duration).distinct().sorted()
        .filter { it > 0 && adapter?.supportsDuration(it) != false }
    val effectiveDuration = duration.takeIf { it in durationOptions } ?: 5
    val canSetResolution = adapter?.supportsResolutionSelection != false
    val resolutionOptions = listOf("720p", "1080p", defaults.resolution.trim(), resolution.trim())
        .filter(String::isNotEmpty).distinctBy(String::lowercase)
    val effectiveResolution = resolutionOptions.firstOrNull { it.equals(resolution.trim(), ignoreCase = true) } ?: "720p"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
    ) {
        StudioSectionLabel(stringResource(R.string.media_studio_prompt_label))
        MuseTextField(
            value = prompt,
            onValueChange = { prompt = it },
            placeholder = { Text(stringResource(R.string.media_studio_video_prompt_placeholder)) },
            minLines = 4,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth(),
        )

        if (videoProviders.isEmpty()) {
            MuseEmptyState(
                icon = MuseIcons.video,
                title = stringResource(R.string.media_studio_no_video_provider),
                subtitle = stringResource(R.string.video_no_video_model_hint),
                actionText = stringResource(R.string.media_studio_go_configure),
                onAction = onOpenMediaSettings,
            )
            return@Column
        }

        StudioSectionLabel(stringResource(R.string.media_studio_provider_label))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            videoProviders.forEach { provider ->
                MuseChip(
                    selected = provider.id == selectedProvider?.id,
                    onClick = { selectedProviderId = provider.id },
                    label = provider.displayName.ifBlank { provider.id },
                )
            }
        }

        if (selectedProvider == null && selectedProviderId.isNotBlank()) {
            Text(
                text = stringResource(R.string.media_creation_reselect_provider),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        StudioSectionLabel(stringResource(R.string.media_studio_model_label))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            videoModels.forEach { model ->
                MuseChip(
                    selected = model.id == modelId,
                    onClick = { selectedModelId = model.id },
                    label = model.name.ifBlank { model.id },
                )
            }
        }

        if (modelId.isNotBlank()) {
            MuseTextAction(
                text = stringResource(
                    if (showParameters) R.string.media_studio_hide_parameters else R.string.media_studio_show_parameters,
                ),
                onClick = { showParameters = !showParameters },
            )
        }
        AnimatedVisibility(
            visible = showParameters && modelId.isNotBlank(),
            enter = MuseMotion.fadeEnter(),
            exit = MuseMotion.fadeExit(),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                StudioSectionLabel(stringResource(R.string.video_gen_duration))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    durationOptions.forEach { sec ->
                        MuseChip(
                            selected = effectiveDuration == sec,
                            onClick = { duration = sec },
                            label = stringResource(R.string.media_studio_video_seconds, sec),
                        )
                    }
                }

                if (canSetResolution) {
                    StudioSectionLabel(stringResource(R.string.video_gen_resolution))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        resolutionOptions.forEach { res ->
                            MuseChip(
                                selected = effectiveResolution == res,
                                onClick = { resolution = res },
                                label = res,
                            )
                        }
                    }
                }

                StudioSectionLabel(stringResource(R.string.media_studio_aspect_label))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    listOf("16:9", "9:16", "1:1").forEach { ratio ->
                        MuseChip(
                            selected = aspectRatio == ratio,
                            onClick = { aspectRatio = ratio },
                            label = ratio,
                        )
                    }
                }
            }
        }

        StudioReferenceImageBlock(
            referenceUri = referenceUri,
            onPick = referencePicker.pick,
            onClear = { referenceUri = "" },
            importing = referencePicker.importing,
            enabled = !submitting,
        )

        val submitEnabled = prompt.isNotBlank() && selectedProvider != null && modelId.isNotBlank() &&
            !submitting && !referencePicker.importing
        MuseCapsuleButton(
            text = stringResource(R.string.media_studio_submit_video),
            enabled = submitEnabled,
            leadingIcon = MuseIcons.video,
            onClick = {
                if (!submitEnabled || submitting) return@MuseCapsuleButton
                val request = StudioVideoRequest(
                    prompt = prompt.trim(),
                    providerId = selectedProvider.id,
                    modelId = modelId,
                    duration = effectiveDuration,
                    resolution = effectiveResolution.takeIf { canSetResolution }.orEmpty(),
                    aspectRatio = aspectRatio,
                    referenceImageUri = referenceUri.takeIf(String::isNotBlank),
                )
                submitting = true
                scope.launch {
                    try {
                        submitStudioTask(context) { onSubmit(request) }
                    } finally {
                        submitting = false
                    }
                }
            },
        )

        ActiveStudioTasksList(
            tasks = activeTasks,
            onCancel = onCancelTask,
            scope = scope,
        )
    }
}

@Composable
private fun StudioSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private class StudioReferencePicker(val importing: Boolean, val pick: () -> Unit)

@Composable
private fun rememberStudioReferencePicker(
    incoming: String? = null,
    onConsumeIncoming: () -> Unit = {},
    onPicked: (String) -> Unit,
): StudioReferencePicker {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    suspend fun importReference(picked: Uri) {
        if (importing) return
        importing = true
        try {
            val reference = withContext(Dispatchers.IO) { stageMediaReferenceImage(picked, context) }
            onPicked(reference)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("MediaStudio", "参考图导入失败", error)
            MuseToast.show(localizedResources.getString(R.string.media_studio_reference_unavailable))
        } finally {
            importing = false
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { picked ->
        if (picked != null) scope.launch { importReference(picked) }
    }
    LaunchedEffect(incoming) {
        if (incoming == null) return@LaunchedEffect
        importReference(Uri.parse(incoming))
        onConsumeIncoming()
    }
    return StudioReferencePicker(importing || incoming != null) { launcher.launchSafely("image/*", context) }
}

private suspend fun submitStudioTask(context: Context, submit: suspend () -> String) {
    try {
        submit()
        MuseToast.show(context.getString(R.string.media_studio_task_queued_hint))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("MediaStudio", "生成任务未能加入队列", error)
        val message = if (error is MediaReferenceUnavailableException) R.string.media_studio_reference_unavailable
        else R.string.media_studio_submit_failed
        MuseToast.show(context.getString(message))
    }
}

@Composable
private fun StudioReferenceImageBlock(
    referenceUri: String,
    onPick: () -> Unit,
    onClear: () -> Unit,
    importing: Boolean,
    enabled: Boolean,
    supported: Boolean = true,
) {
    StudioSectionLabel(stringResource(R.string.media_studio_reference_label))
    if (importing) {
        MuseSpinner()
    } else if (referenceUri.isBlank()) {
        MuseCapsuleButton(
            text = stringResource(R.string.media_studio_reference_pick),
            onClick = onPick,
            variant = IosCapsuleButtonVariant.Secondary,
            leadingIcon = MuseIcons.image,
            enabled = enabled && supported,
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 180.dp)
                .clip(MuseShapes.semiLarge),
        ) {
            SmartImage(
                model = referenceUri,
                contentDescription = stringResource(R.string.media_studio_reference_label),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxWidth(),
            )
            MuseTactileButton(
                icon = MuseIcons.x,
                onClick = onClear,
                contentDescription = stringResource(R.string.media_studio_reference_clear),
                size = MuseIconSizes.touchTarget,
                iconSize = MuseIconSizes.iconSmall,
                enabled = enabled,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(MuseSpacing.xs)
                    .background(
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        shape = CircleShape,
                    ),
            )
        }
        if (!supported) {
            Text(
                text = stringResource(R.string.media_studio_reference_choose_supported_model),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun ActiveStudioTasksList(tasks: List<MediaGenTaskEntity>, onCancel: suspend (String) -> Boolean, scope: CoroutineScope) {
    if (tasks.isEmpty()) return
    StudioSectionLabel(stringResource(R.string.media_studio_active_tasks_title))
    StudioActiveTaskRows(tasks, onCancel, scope)
}
