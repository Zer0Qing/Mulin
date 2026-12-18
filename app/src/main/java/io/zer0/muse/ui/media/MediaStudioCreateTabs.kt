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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.MutableState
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.image.ImageModelCatalog
import io.zer0.ai.image.ImageService
import io.zer0.ai.video.VideoProviderRegistry
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.data.ImageGenConfig
import io.zer0.muse.data.VideoGenConfig
import io.zer0.muse.data.media.MediaGenTaskEntity
import io.zer0.muse.data.media.MediaGenerationRouting
import io.zer0.muse.data.media.MediaReferenceUnavailableException
import io.zer0.muse.data.media.StudioImageRequest
import io.zer0.muse.data.media.StudioVideoRequest
import io.zer0.muse.ui.chat.SmartImage
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextAction
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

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
    onReferenceChanged: (String) -> Unit = {},
    submissionState: MutableState<Boolean>? = null,
    onTaskQueued: () -> Unit = {},
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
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
    var reusedModel by rememberSaveable { mutableStateOf<String?>(null) }
    var referenceUri by rememberSaveable { mutableStateOf("") }
    fun replaceReference(next: String) {
        val previous = referenceUri
        referenceUri = next
        onReferenceChanged(next)
        if (previous.isNotBlank() && previous != next) {
            scope.launch(Dispatchers.IO) { cleanReferenceDrafts(context, previous) }
        }
    }
    val activeSubmissionState: MutableState<Boolean> = submissionState ?: remember { mutableStateOf(false) }
    var submitting by activeSubmissionState
    var pendingRequest by remember { mutableStateOf<StudioImageRequest?>(null) }
    val referencePicker = rememberStudioReferencePicker(onPicked = ::replaceReference)

    LaunchedEffect(prefillRequest) {
        val req = prefillRequest ?: return@LaunchedEffect
        prompt = req.prompt
        selectedProviderId = req.providerId
        selectedModelId = req.modelId
        selectedSize = req.size
        selectedQuality = req.quality
        selectedStyle = req.style
        responseFormat = req.responseFormat
        selectedCount = req.n
        reusedModel = req.modelId
        showParameters = true
        replaceReference(req.referenceImageUri.orEmpty())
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
        val provider = selectedProvider ?: return@remember emptyList()
        val configured = provider.models.filter { it.supportsImageOutput() }.map { it.id }
        configured.ifEmpty { listOfNotNull(imageService.defaultModelFor(provider)) }
            .filterNot { it in provider.hiddenModelIds }
    }

    val modelId = if (reusedModel != null && selectedModelId.isNotBlank()) {
        selectedModelId.takeIf { it in modelIds }.orEmpty()
    } else {
        selectedModelId.takeIf { it in modelIds } ?: modelIds.firstOrNull().orEmpty()
    }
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
    val adjusted = reusedModel != null && (
        reusedModel != modelId || size != selectedSize ||
            quality != selectedQuality || style != selectedStyle || count != selectedCount
        )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = MuseSpacing.lg),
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

        if (supportsRef || referenceUri.isNotBlank()) {
            StudioReferenceImageBlock(
                referenceUri = referenceUri,
                onPick = referencePicker.pick,
                onClear = { replaceReference("") },
                importing = referencePicker.importing,
                supported = supportsRef,
                enabled = !submitting,
            )
        }

        StudioSectionLabel(stringResource(R.string.media_studio_provider_label))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            enabledProviders.forEach { provider ->
                Ui106MediaOption(
                    selected = provider.id == selectedProvider?.id,
                    onClick = { selectedProviderId = provider.id },
                    title = provider.displayName.ifBlank { provider.id },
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
                Ui106MediaOption(
                    selected = id == modelId,
                    onClick = { selectedModelId = id },
                    title = id,
                )
            }
        }

        if (modelId.isNotBlank()) {
            Ui106MediaParametersRow(
                expanded = showParameters,
                summary = listOf(size, stringResource(R.string.media_studio_count_chip, count)),
                onToggle = { showParameters = !showParameters },
            )
        }
        Ui106StudioParameters(expanded = showParameters && modelId.isNotBlank()) { parametersEnabled ->
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                StudioSectionLabel(stringResource(R.string.media_studio_size_label))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    sizeOptions.forEach { option ->
                        Ui106MediaOption(
                            enabled = parametersEnabled,
                            selected = option == size,
                            onClick = { selectedSize = option },
                            title = option,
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
                            Ui106MediaOption(
                                enabled = parametersEnabled,
                                selected = q == quality,
                                onClick = { selectedQuality = q },
                                title = q,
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
                            Ui106MediaOption(
                                enabled = parametersEnabled,
                                selected = st == style,
                                onClick = { selectedStyle = st },
                                title = st,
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
                            Ui106MediaOption(
                                enabled = parametersEnabled,
                                selected = option == count,
                                onClick = { selectedCount = option },
                                title = stringResource(R.string.media_studio_count_chip, option),
                            )
                        }
                    }
                }
                MuseTextAction(
                    text = stringResource(R.string.ui106_media_reset_parameters),
                    enabled = parametersEnabled,
                    onClick = {
                        selectedSize = defaults.size
                        selectedQuality = defaults.quality
                        selectedStyle = defaults.style
                        selectedCount = defaults.n
                        responseFormat = defaults.responseFormat
                        reusedModel = null
                    },
                )
            }
        }

        if (adjusted) {
            Text(stringResource(R.string.media_reuse_review), style = MaterialTheme.typography.bodySmall)
        }

        StudioPromptTemplates(
            prompt = prompt,
            enabled = !submitting,
            onPromptChanged = { prompt = it },
        )

        val submitEnabled = prompt.isNotBlank() && selectedProvider != null && modelId.isNotBlank() &&
            referenceSupported && !submitting && !referencePicker.importing
        MuseCapsuleButton(
            text = stringResource(R.string.media_studio_submit_image),
            enabled = submitEnabled,
            loading = submitting,
            fillWidth = false,
            labelMaxLines = 2,
            leadingIcon = MuseIcons.wand,
            onClick = {
                if (!submitEnabled || submitting) return@MuseCapsuleButton
                focus.clearFocus()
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
                    requireAvailableModel = true,
                )
                pendingRequest = request
            },
        )

        pendingRequest?.let { request ->
            StudioGenerationConfirmation(
                provider = selectedProvider?.displayName.orEmpty(),
                modelId = request.modelId,
                parameters = listOf(request.size, stringResource(R.string.media_studio_count_chip, request.n)),
                hasReference = request.referenceImageUri != null,
                valid = submitEnabled && selectedProvider?.id == request.providerId && modelId == request.modelId,
                onDismiss = { pendingRequest = null },
                onConfirm = {
                    if (pendingRequest === request && !submitting) {
                        pendingRequest = null
                        submitting = true
                        scope.launch {
                            try {
                                if (submitStudioTask(context) { onSubmit(request) }) onTaskQueued()
                            } finally {
                                submitting = false
                            }
                        }
                    }
                },
            )
        }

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
    onReferenceChanged: (String) -> Unit = {},
    submissionState: MutableState<Boolean>? = null,
    onTaskQueued: () -> Unit = {},
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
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
    var reusedVideo by rememberSaveable { mutableStateOf(false) }
    var referenceUri by rememberSaveable { mutableStateOf("") }
    fun replaceReference(next: String) {
        val previous = referenceUri
        referenceUri = next
        onReferenceChanged(next)
        if (previous.isNotBlank() && previous != next) {
            scope.launch(Dispatchers.IO) { cleanReferenceDrafts(context, previous) }
        }
    }
    val activeSubmissionState: MutableState<Boolean> = submissionState ?: remember { mutableStateOf(false) }
    var submitting by activeSubmissionState
    var pendingRequest by remember { mutableStateOf<StudioVideoRequest?>(null) }
    val referencePicker = rememberStudioReferencePicker(prefillRefUri, onConsumePrefillRef, ::replaceReference)

    LaunchedEffect(prefillRequest) {
        val request = prefillRequest ?: return@LaunchedEffect
        prompt = request.prompt
        selectedProviderId = request.providerId
        selectedModelId = request.modelId
        duration = request.duration
        resolution = request.resolution
        aspectRatio = request.aspectRatio
        reusedVideo = true
        showParameters = true
        replaceReference(request.referenceImageUri.orEmpty())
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
        val provider = selectedProvider ?: return@remember emptyList()
        provider.models.filter { it.supportsVideoOutput() && it.id !in provider.hiddenModelIds }
    }
    val modelId = videoModels.firstOrNull { it.id == selectedModelId }?.id
        ?: videoModels.firstOrNull()?.id.orEmpty().takeUnless { reusedVideo && selectedModelId.isNotBlank() }.orEmpty()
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
            .verticalScroll(rememberScrollState())
            .padding(bottom = MuseSpacing.lg),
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

        StudioReferenceImageBlock(
            referenceUri = referenceUri,
            onPick = referencePicker.pick,
            onClear = { replaceReference("") },
            importing = referencePicker.importing,
            enabled = !submitting,
        )

        StudioSectionLabel(stringResource(R.string.media_studio_provider_label))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
        ) {
            videoProviders.forEach { provider ->
                Ui106MediaOption(
                    selected = provider.id == selectedProvider?.id,
                    onClick = { selectedProviderId = provider.id },
                    title = provider.displayName.ifBlank { provider.id },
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
                Ui106MediaOption(
                    selected = model.id == modelId,
                    onClick = { selectedModelId = model.id },
                    title = model.name.ifBlank { model.id },
                )
            }
        }

        if (modelId.isNotBlank()) {
            Ui106MediaParametersRow(
                expanded = showParameters,
                summary = listOf(
                    aspectRatio,
                    stringResource(R.string.media_studio_video_seconds, effectiveDuration),
                    effectiveResolution.takeIf { canSetResolution }.orEmpty(),
                ),
                onToggle = { showParameters = !showParameters },
            )
        }
        Ui106StudioParameters(expanded = showParameters && modelId.isNotBlank()) { parametersEnabled ->
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                StudioSectionLabel(stringResource(R.string.video_gen_duration))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                ) {
                    durationOptions.forEach { sec ->
                        Ui106MediaOption(
                            enabled = parametersEnabled,
                            selected = effectiveDuration == sec,
                            onClick = { duration = sec },
                            title = stringResource(R.string.media_studio_video_seconds, sec),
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
                            Ui106MediaOption(
                                enabled = parametersEnabled,
                                selected = effectiveResolution == res,
                                onClick = { resolution = res },
                                title = res,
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
                        Ui106MediaOption(
                            enabled = parametersEnabled,
                            selected = aspectRatio == ratio,
                            onClick = { aspectRatio = ratio },
                            title = ratio,
                        )
                    }
                }
                MuseTextAction(
                    text = stringResource(R.string.ui106_media_reset_parameters),
                    enabled = parametersEnabled,
                    onClick = {
                        duration = defaults.duration
                        resolution = defaults.resolution
                        aspectRatio = "16:9"
                    },
                )
            }
        }

        if (reusedVideo && (selectedModelId != modelId || effectiveDuration != duration ||
                (canSetResolution && effectiveResolution != resolution) || (!canSetResolution && resolution.isNotBlank()))
        ) {
            Text(stringResource(R.string.media_reuse_review), style = MaterialTheme.typography.bodySmall)
        }

        StudioPromptTemplates(
            prompt = prompt,
            enabled = !submitting,
            onPromptChanged = { prompt = it },
        )

        val submitEnabled = prompt.isNotBlank() && selectedProvider != null && modelId.isNotBlank() &&
            !submitting && !referencePicker.importing
        MuseCapsuleButton(
            text = stringResource(R.string.media_studio_submit_video),
            enabled = submitEnabled,
            loading = submitting,
            fillWidth = false,
            labelMaxLines = 2,
            leadingIcon = MuseIcons.video,
            onClick = {
                if (!submitEnabled || submitting) return@MuseCapsuleButton
                focus.clearFocus()
                val request = StudioVideoRequest(
                    prompt = prompt.trim(),
                    providerId = selectedProvider.id,
                    modelId = modelId,
                    duration = effectiveDuration,
                    resolution = effectiveResolution.takeIf { canSetResolution }.orEmpty(),
                    aspectRatio = aspectRatio,
                    referenceImageUri = referenceUri.takeIf(String::isNotBlank),
                    requireAvailableModel = true,
                )
                pendingRequest = request
            },
        )

        pendingRequest?.let { request ->
            StudioGenerationConfirmation(
                provider = selectedProvider?.displayName.orEmpty(),
                modelId = request.modelId,
                parameters = listOf(request.resolution, request.aspectRatio, stringResource(R.string.media_studio_video_seconds, request.duration)),
                hasReference = request.referenceImageUri != null,
                valid = submitEnabled && selectedProvider?.id == request.providerId && modelId == request.modelId,
                onDismiss = { pendingRequest = null },
                onConfirm = {
                    if (pendingRequest === request && !submitting) {
                        pendingRequest = null
                        submitting = true
                        scope.launch {
                            try {
                                if (submitStudioTask(context) { onSubmit(request) }) onTaskQueued()
                            } finally {
                                submitting = false
                            }
                        }
                    }
                },
            )
        }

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

@Composable
private fun StudioGenerationConfirmation(
    provider: String,
    modelId: String,
    parameters: List<String>,
    hasReference: Boolean,
    valid: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    MuseDialog(
        title = stringResource(R.string.ui107_media_confirm_generation),
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                Text(stringResource(R.string.ui107_media_generation_destination, provider, modelId))
                Text(parameters.filter(String::isNotBlank).joinToString(" · "))
                Text(stringResource(if (hasReference) {
                    R.string.ui107_media_generation_upload_reference
                } else {
                    R.string.ui107_media_generation_upload_prompt
                }))
            }
        },
        confirmText = stringResource(R.string.ui107_media_submit_generation),
        onConfirm = onConfirm,
        confirmEnabled = valid,
        onDismissRequest = onDismiss,
        onDismiss = onDismiss,
    )
}

private suspend fun submitStudioTask(context: Context, submit: suspend () -> String): Boolean {
    try {
        submit()
        MuseToast.show(context.getString(R.string.media_studio_task_queued_hint))
        return true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("MediaStudio", "生成任务未能加入队列", error)
        val message = if (error is MediaReferenceUnavailableException) {
            R.string.media_studio_reference_unavailable
        } else {
            R.string.media_studio_submit_failed
        }
        MuseToast.show(context.getString(message))
        return false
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
    if (importing) {
        StudioSectionLabel(stringResource(R.string.media_studio_reference_label))
        MuseSpinner(size = MuseIconSizes.iconMedium)
    } else if (referenceUri.isBlank()) {
        MuseChoiceRow(
            title = stringResource(R.string.media_studio_reference_pick),
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = MuseIcons.image,
            onClick = onPick,
            enabled = enabled && supported,
        )
    } else {
        StudioSectionLabel(stringResource(R.string.media_studio_reference_label))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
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
                        color = MaterialTheme.colorScheme.surface,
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
