package io.zer0.muse.ui.speech

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.ai.core.ProviderConfig
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.data.media.GeneratedMediaKind
import io.zer0.muse.data.media.MediaArtifactDescriptor
import io.zer0.muse.data.media.MediaArtifactKind
import io.zer0.muse.data.media.MediaLibrarySwitchPlan
import io.zer0.muse.data.media.MediaStorageRoot
import io.zer0.muse.data.media.planMediaLibrarySwitch
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseDropdown
import io.zer0.muse.ui.common.form.MuseSecretTextField
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ConfirmDeleteDialog
import io.zer0.muse.ui.common.state.MuseEmptyState
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.settings.SettingsSubPageScaffold
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import org.koin.compose.koinInject

/**
 * 语音克隆页。
 *
 * 布局按系统设置卡片语法统一收拢：
 *  1. 服务商与 API Key 卡片；
 *  2. 克隆新语音表单卡片（名称 + 样本音频 + 提交动作）；
 *  3. 已克隆语音列表卡片（支持试听与二次确认删除）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
fun VoiceCloningPage(
    onBack: () -> Unit,
    voiceCloningService: VoiceCloningService = koinInject(),
    settings: SettingsRepository = koinInject(),
    ttsManager: TtsManager = koinInject(),
) {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    val uriHandler = LocalUriHandler.current
    val scope = rememberCoroutineScope()

    // 表单状态：apiKey 用 remember 避免进入 savedState Bundle 落盘
    var providerChoice by rememberSaveable { mutableStateOf<String?>(null) }
    val mediaConfig by settings.mediaConfigFlow.collectAsStateWithLifecycle(initialValue = MediaConfig())
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val selectedProvider = providerChoice ?: mediaConfig.ttsEngine.takeIf { it == "fish" } ?: "elevenlabs"
    val keyDrafts = remember { mutableStateMapOf<String, String>() }
    val keyInput = keyDrafts[selectedProvider] ?: mediaConfig.keyForVoiceCloning(selectedProvider, providers)
    val apiKey = keyInput.trim()
    var voiceName by rememberSaveable { mutableStateOf("") }
    var selectedAudioUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    var selectedAudioLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var sampleCandidate by rememberSaveable { mutableStateOf<Uri?>(null) }
    var sampleCandidateName by remember { mutableStateOf<String?>(null) }
    var cloneConfirmation by remember(selectedProvider, apiKey) { mutableStateOf<VoiceCloneConfirmation?>(null) }

    // 操作状态
    var isCloning by remember { mutableStateOf(false) }
    var isLoadingList by remember(selectedProvider, apiKey) { mutableStateOf(false) }
    var isDeleting by remember { mutableStateOf(false) }
    // H69：克隆音色按服务商/凭据分库保留，切库只影响之后新克隆的音色。
    val voiceLibraries = remember { mutableStateMapOf<String, List<ClonedVoice>>() }
    val libraryKey = voiceLibraryKey(selectedProvider, apiKey)
    val voices = voiceLibraries[libraryKey].orEmpty()
    var listFailureMessage by remember(selectedProvider, apiKey) { mutableStateOf<Int?>(null) }
    var refresh by remember(selectedProvider, apiKey) { mutableStateOf(0) }
    var hasLoadedList by remember(selectedProvider, apiKey) { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var previewingVoiceId by remember { mutableStateOf<String?>(null) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    val busy = isCloning || isDeleting || selecting || previewingVoiceId != null
    var voiceToDelete by remember(selectedProvider, apiKey) { mutableStateOf<ClonedVoice?>(null) }
    var deleteFailure by remember(selectedProvider, apiKey) { mutableStateOf<Int?>(null) }

    val pickAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            sampleCandidateName = null
            sampleCandidate = uri
        }
    }
    LaunchedEffect(selectedAudioUri) {
        val uri = selectedAudioUri ?: return@LaunchedEffect
        selectedAudioLabel = withContext(Dispatchers.IO) { context.contentResolver.voiceSampleFilename(uri) }
    }

    LaunchedEffect(sampleCandidate) {
        val uri = sampleCandidate ?: return@LaunchedEffect
        sampleCandidateName = withContext(Dispatchers.IO) { context.contentResolver.voiceSampleFilename(uri) }
    }

    val strSuccess = stringResource(R.string.voice_cloning_success)
    val strAudioRequired = stringResource(R.string.voice_cloning_audio_required)
    val strEmpty = stringResource(R.string.voice_cloning_list_empty)
    LaunchedEffect(selectedProvider, apiKey, refresh) {
        if (apiKey.isBlank() || refresh == 0) return@LaunchedEffect
        val requestKey = libraryKey
        listFailureMessage = null
        isLoadingList = true
        try {
            val result = voiceCloningService.listClonedVoices(selectedProvider, apiKey)
            result.onSuccess {
                voiceLibraries[requestKey] = it
                hasLoadedList = true
            }
                .onError { _, error ->
                    Logger.w("VoiceCloningPage", "读取克隆音色失败 (${error?.javaClass?.simpleName})")
                    listFailureMessage = voiceCloneFailureMessage(error, R.string.voice_clone_list_failed)
                }
        } finally {
            isLoadingList = false
        }
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.voice_cloning_title),
        onBack = onBack,
    ) {
        // 服务与音色操作分开，避免修改凭据时误用上一份列表。
        item(key = "voice_cloning_connection") {
            CardGroup(title = { Text(stringResource(R.string.common_provider)) }) {
                content(key = "vc_provider_selector") {
                    MuseDropdown(
                        value = selectedProvider,
                        onValueChange = { nextProvider ->
                            if (nextProvider != selectedProvider && !busy) {
                                val nextApiKey = keyDrafts[nextProvider]?.trim().orEmpty().ifEmpty {
                                    mediaConfig.keyForVoiceCloning(nextProvider, providers).trim()
                                }
                                val plan = planVoiceLibrarySwitch(
                                    newLibraryId = voiceLibraryKey(nextProvider, nextApiKey),
                                    existingVoices = voices,
                                    switchAtMs = System.currentTimeMillis(),
                                )
                                // 旧库只保留切换前已有的音色；切换后新克隆只写入新库。
                                voiceLibraries[libraryKey] = voices.filter { it.voiceId in plan.stayInPreviousLibrary }
                            }
                            providerChoice = nextProvider
                        },
                        label = stringResource(R.string.common_provider),
                        enabled = !busy,
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        options = voiceCloningService.availableProviders().map { id ->
                            id to voiceCloneProviderName(id)
                        },
                    )
                }
                content(key = "vc_api_key") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                    ) {
                        MuseSecretTextField(
                            value = keyInput,
                            onValueChange = { keyDrafts[selectedProvider] = it },
                            enabled = !busy,
                            label = stringResource(R.string.voice_cloning_api_key),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                actionItem(
                    key = "vc_provider_guide",
                    title = stringResource(R.string.voice_clone_provider_guide),
                    onClick = {
                        val url = if (selectedProvider == "fish") {
                            "https://docs.fish.audio/developer-guide/getting-started/api-key"
                        } else {
                            "https://elevenlabs.io/docs/eleven-api/guides/how-to/voices/instant-voice-cloning"
                        }
                        runCatching { uriHandler.openUri(url) }.onFailure {
                            MuseToast.show(context.getString(R.string.voice_clone_guide_open_failed), 2500)
                        }
                    },
                )
                if (apiKey.isBlank()) {
                    content(key = "vc_setup_hint") {
                        Text(
                            text = stringResource(R.string.voice_clone_setup_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(MusePaddings.cardInner),
                        )
                    }
                }
            }
        }

        // ── 克隆新语音表单 ──
        item(key = "voice_cloning_create") {
            CardGroup(title = { Text(stringResource(R.string.voice_cloning_new_voice)) }) {
                content(key = "vc_name_field") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                    ) {
                        MuseTextField(
                            value = voiceName,
                            onValueChange = { voiceName = it },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.voice_cloning_voice_name)) },
                            singleLine = true,
                            enabled = !isCloning,
                            leadingIcon = {
                                Icon(
                                    imageVector = MuseIcons.user,
                                    contentDescription = null,
                                    modifier = Modifier.size(MuseIconSizes.iconSmall),
                                )
                            },
                        )
                    }
                }
                navigationItem(
                    key = "vc_select_audio",
                    title = stringResource(R.string.voice_cloning_select_audio),
                    subtitle = selectedAudioUri?.let { selectedAudioLabel ?: stringResource(R.string.voice_clone_sample_selected) },
                    enabled = !isCloning,
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.waveSine,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    onClick = { pickAudioLauncher.launchSafely(arrayOf("audio/*"), context) },
                )
                selectedAudioUri?.let { sample ->
                    continuation(key = "vc_local_sample_preview") {
                        Ui106MediaVoiceSamplePreview(
                            uri = sample,
                            enabled = !busy && sampleCandidate == null && cloneConfirmation == null,
                            modifier = Modifier.padding(horizontal = MuseSpacing.md),
                        )
                    }
                    actionItem(
                        key = "vc_remove_sample",
                        title = stringResource(R.string.ui107_media_remove_sample),
                        enabled = !busy,
                        onClick = {
                            selectedAudioUri = null
                            selectedAudioLabel = null
                        },
                    )
                }
                content(key = "vc_sample_hint") {
                    Text(
                        text = stringResource(R.string.ui107_media_sample_permission),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(MusePaddings.cardInner),
                    )
                }
                actionItem(
                    key = "vc_submit",
                    title = stringResource(R.string.voice_cloning_submit),
                    loading = isCloning,
                    enabled = !busy && !isLoadingList,
                    onClick = {
                        if (apiKey.isBlank()) {
                            MuseToast.show(
                                context.getString(R.string.voice_cloning_api_key_required),
                                2500,
                            )
                            return@actionItem
                        }
                        if (voiceName.isBlank()) {
                            MuseToast.show(
                                context.getString(R.string.voice_clone_name_required),
                                2500,
                            )
                            return@actionItem
                        }
                        val uri = selectedAudioUri
                        if (uri == null) {
                            MuseToast.show(strAudioRequired, 2500)
                            return@actionItem
                        }
                        if (busy || isLoadingList) return@actionItem
                        cloneConfirmation = VoiceCloneConfirmation(voiceName.trim(), uri)
                    },
                )
            }
        }

        // ── 已克隆语音列表 ──
        item(key = "voice_cloning_list") {
            CardGroup(title = { Text(stringResource(R.string.voice_cloning_list_title)) }) {
                listFailureMessage?.let { message ->
                    content(key = "voice_clone_load_error") {
                        Text(
                            text = stringResource(message),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(MusePaddings.cardInner),
                        )
                    }
                }
                if (apiKey.isNotBlank()) {
                    actionItem(
                        key = "voice_clone_refresh",
                        title = stringResource(R.string.voice_clone_refresh),
                        enabled = !busy && !isLoadingList,
                        onClick = {
                            if (!busy && !isLoadingList) {
                                isLoadingList = true
                                refresh++
                            }
                        },
                    )
                }
                if (isLoadingList && voices.isEmpty()) {
                    content(key = "voice_clone_loading") {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = MusePaddings.sectionGap),
                            contentAlignment = Alignment.Center,
                        ) {
                            MuseSpinner(size = MuseIconSizes.iconMedium)
                        }
                    }
                } else if (voices.isEmpty() && listFailureMessage == null && (apiKey.isBlank() || hasLoadedList)) {
                    content(key = "voice_clone_empty") {
                        MuseEmptyState(
                            title = if (apiKey.isBlank()) stringResource(R.string.voice_cloning_api_key_required) else strEmpty,
                        )
                    }
                }
                voices.forEach { voice ->
                    val isCurrent = mediaConfig.ttsEngine == selectedProvider && mediaConfig.ttsVoice == voice.voiceId &&
                        mediaConfig.keyForVoiceCloning(selectedProvider, providers) == apiKey
                    val isPreviewing = previewingVoiceId == voice.voiceId
                    val canUse = !busy && !isLoadingList && listFailureMessage == null && voice.status == VoiceCloneStatus.READY
                    val status = voice.status.messageRes() ?: R.string.voice_clone_current.takeIf { isCurrent }
                    content(key = "voice_${voice.voiceId}") {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(MusePaddings.cardInner),
                            verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                        ) {
                            Text(voice.name, style = MaterialTheme.typography.titleSmall)
                            status?.let {
                                Text(
                                    stringResource(it),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
                                MuseTactileButton(
                                    icon = MuseIcons.check,
                                    size = MuseIconSizes.touchTarget,
                                    contentDescription = stringResource(R.string.voice_clone_use),
                                    enabled = canUse && !isCurrent,
                                    onClick = {
                                        if (busy) return@MuseTactileButton
                                        selecting = true
                                        scope.launch {
                                            try {
                                                settings.updateMediaConfig {
                                                    it.afterVoiceClone(selectedProvider, voice.voiceId, apiKey)
                                                }
                                                MuseToast.show(localizedResources.getString(R.string.voice_clone_selected), 2500)
                                            } catch (error: Exception) {
                                                if (error is kotlinx.coroutines.CancellationException) throw error
                                                io.zer0.common.Logger.w("VoiceCloningPage", "保存克隆音色失败", error)
                                                MuseToast.show(localizedResources.getString(R.string.output_setting_save_failed), 2500)
                                            } finally {
                                                selecting = false
                                            }
                                        }
                                    },
                                )
                                MuseTactileButton(
                                    size = MuseIconSizes.touchTarget,
                                    icon = if (isPreviewing) MuseIcons.stop else MuseIcons.volume,
                                    contentDescription = stringResource(
                                        if (isPreviewing) R.string.voice_clone_stop_preview else R.string.tts_preview_action,
                                    ),
                                    enabled = canUse || isPreviewing,
                                    onClick = {
                                        if (isPreviewing) {
                                            previewJob?.cancel()
                                            return@MuseTactileButton
                                        }
                                        if (busy) return@MuseTactileButton
                                        previewingVoiceId = voice.voiceId
                                        previewJob = scope.launch {
                                            try {
                                                val sample = localizedResources.getString(R.string.tts_preview_sample_text)
                                                val config = mediaConfig.afterVoiceClone(selectedProvider, voice.voiceId, apiKey)
                                                if (!ttsManager.previewClonedVoice(sample, config)) {
                                                    MuseToast.show(localizedResources.getString(R.string.voice_clone_error_preview), 4000)
                                                }
                                            } finally {
                                                previewingVoiceId = null
                                                previewJob = null
                                            }
                                        }
                                    },
                                )
                                MuseTactileButton(
                                    icon = MuseIcons.trash,
                                    size = MuseIconSizes.touchTarget,
                                    contentDescription = stringResource(R.string.common_delete),
                                    tint = MaterialTheme.colorScheme.error,
                                    enabled = !busy && !isLoadingList && listFailureMessage == null,
                                    onClick = {
                                        deleteFailure = null
                                        voiceToDelete = voice
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    sampleCandidate?.let { sample ->
        MuseDialog(
            title = stringResource(R.string.voice_cloning_select_audio),
            onDismissRequest = { sampleCandidate = null },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    sampleCandidateName?.let { Text(it) }
                    Ui106MediaVoiceSamplePreview(uri = sample, enabled = !busy)
                }
            },
            confirmText = stringResource(R.string.ui107_media_use_sample),
            onConfirm = {
                if (sampleCandidate == sample) {
                    selectedAudioUri = sample
                    selectedAudioLabel = sampleCandidateName
                    sampleCandidate = null
                }
            },
            onDismiss = { sampleCandidate = null },
        )
    }

    cloneConfirmation?.let { request ->
        MuseDialog(
            title = stringResource(R.string.ui107_media_clone_confirm_title),
            onDismissRequest = { cloneConfirmation = null },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(MuseSpacing.sm)) {
                    Text(request.name)
                    Text(stringResource(R.string.ui107_media_clone_upload, voiceCloneProviderName(selectedProvider)))
                }
            },
            confirmText = stringResource(R.string.voice_cloning_submit),
            confirmEnabled = !busy && !isLoadingList && selectedAudioUri == request.uri,
            onConfirm = {
                if (busy || isLoadingList || cloneConfirmation !== request || selectedAudioUri != request.uri) return@MuseDialog
                cloneConfirmation = null
                isCloning = true
                scope.launch {
                    try {
                        val cloneProvider = selectedProvider
                        val cloneKey = apiKey
                        val cloneLibraryKey = libraryKey
                        val sample = resultOf {
                            withContext(Dispatchers.IO) { context.contentResolver.readVoiceCloneSample(request.uri) }
                        }.onError { _, error ->
                            val message = voiceCloneFailureMessage(error, R.string.voice_clone_sample_unreadable)
                            MuseToast.show(localizedResources.getString(message), 3000)
                        }.getOrNull() ?: return@launch

                        voiceCloningService.cloneVoice(cloneProvider, cloneKey, request.name, sample).onSuccess { voice ->
                            val existing = voiceLibraries[cloneLibraryKey].orEmpty()
                            voiceLibraries[cloneLibraryKey] = listOf(voice) + existing.filterNot { it.voiceId == voice.voiceId }
                            listFailureMessage = null
                            val statusMessage = voice.status.messageRes()
                            MuseToast.show(statusMessage?.let { localizedResources.getString(it) } ?: strSuccess, 2800)
                            voiceName = ""
                            selectedAudioUri = null
                            selectedAudioLabel = null
                        }.onError { _, error ->
                            Logger.w("VoiceCloningPage", "克隆请求失败 (${error?.javaClass?.simpleName})")
                            MuseToast.show(
                                localizedResources.getString(voiceCloneFailureMessage(error, R.string.voice_clone_request_failed)),
                                4000,
                            )
                        }
                    } finally {
                        isCloning = false
                    }
                }
            },
            onDismiss = { cloneConfirmation = null },
        )
    }

    // 删除必须保留当前服务和凭据对应的音色。
    voiceToDelete?.let { target ->
        ConfirmDeleteDialog(
            title = stringResource(R.string.voice_clone_delete_title),
            itemName = target.name,
            consequence = stringResource(R.string.voice_clone_delete_consequence),
            deleting = isDeleting,
            errorMessage = deleteFailure?.let { stringResource(it) },
            onDismiss = { voiceToDelete = null },
            onConfirm = {
                if (isDeleting) return@ConfirmDeleteDialog
                isDeleting = true
                deleteFailure = null
                scope.launch {
                    try {
                        // Once deletion is confirmed, finish repairing the saved voice even if the page closes.
                        withContext(NonCancellable) {
                            val deleteProvider = selectedProvider
                            val deleteKey = apiKey
                            val deleteLibraryKey = libraryKey
                            voiceCloningService.deleteVoice(deleteProvider, deleteKey, target.voiceId).onSuccess {
                                val saved = resultOf {
                                    settings.updateMediaConfig { current ->
                                        current.afterClonedVoiceDeleted(deleteProvider, target.voiceId, deleteKey, providers)
                                    }
                                }.onError { _, error ->
                                    Logger.w("VoiceCloningPage", "删除后更新播报音色失败", error)
                                }.isSuccess
                                voiceLibraries[deleteLibraryKey] = voiceLibraries[deleteLibraryKey].orEmpty().filterNot { it.voiceId == target.voiceId }
                                voiceToDelete = null
                                val feedback = if (saved) R.string.voice_clone_deleted else R.string.voice_clone_deleted_save_failed
                                MuseToast.show(localizedResources.getString(feedback), 2800)
                            }.onError { _, error ->
                                deleteFailure = voiceCloneFailureMessage(error, R.string.voice_clone_delete_failed)
                            }
                        }
                    } finally {
                        isDeleting = false
                    }
                }
            },
        )
    }
}

private data class VoiceCloneConfirmation(val name: String, val uri: Uri)

private fun voiceLibraryKey(providerId: String, apiKey: String): String = "$providerId\u0000$apiKey"

/** H69：切换克隆音色库时，切换前已有的音色留在原库，只有切换后新克隆的音色进入新库。 */
internal fun planVoiceLibrarySwitch(
    newLibraryId: String,
    existingVoices: List<ClonedVoice>,
    switchAtMs: Long,
): MediaLibrarySwitchPlan = planMediaLibrarySwitch(
    newLibraryId = newLibraryId,
    artifacts = existingVoices.map { voice ->
        MediaArtifactDescriptor(
            artifactId = voice.voiceId,
            kind = MediaArtifactKind.ORIGINAL,
            mediaKind = GeneratedMediaKind.AUDIO,
            storageRoot = MediaStorageRoot.ORIGINALS,
            storagePath = null,
            sizeBytes = 0L,
            generatedAtMs = voice.createdAt,
        )
    },
    cutoverAtMs = switchAtMs,
)

private fun voiceCloneProviderName(providerId: String): String = if (providerId == "fish") "Fish Audio" else "ElevenLabs"

private fun VoiceCloneStatus.messageRes(): Int? = when (this) {
    VoiceCloneStatus.READY -> null
    VoiceCloneStatus.PROCESSING -> R.string.voice_clone_error_processing
    VoiceCloneStatus.VERIFICATION -> R.string.voice_clone_verify_on_provider
    VoiceCloneStatus.UNAVAILABLE -> R.string.voice_clone_unavailable
}

private fun ContentResolver.voiceSampleFilename(uri: Uri): String? = resultOf {
    query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index)?.takeIf(String::isNotBlank) else null
    }
}.onError { _, error -> Logger.w("VoiceCloningPage", "无法读取样本文件名", error) }.getOrNull()

private const val MAX_VOICE_SAMPLE_MIB = 25

private fun ContentResolver.readVoiceCloneSample(uri: Uri): VoiceCloneSample {
    val name = voiceSampleFilename(uri)
    val mimeTypes = MimeTypeMap.getSingleton()
    val mime = getType(uri)?.takeUnless { it == "application/octet-stream" }
        ?: name?.substringAfterLast('.', "")?.lowercase()?.let(mimeTypes::getMimeTypeFromExtension)
        ?: "application/octet-stream"
    val filename = name ?: mimeTypes.getExtensionFromMimeType(mime)?.let { "sample.$it" } ?: "sample"
    val bytes = openInputStream(uri)?.source()?.buffer()?.use { source ->
        if (source.request(MAX_VOICE_SAMPLE_MIB * 1024L * 1024L + 1L)) {
            throw VoiceCloneFailure(VoiceCloneFailure.Kind.SAMPLE_TOO_LARGE)
        }
        source.readByteArray()
    } ?: throw java.io.IOException("Cannot open audio stream")
    if (bytes.isEmpty()) throw VoiceCloneFailure(VoiceCloneFailure.Kind.SAMPLE)
    return VoiceCloneSample(bytes, filename, mime)
}

internal fun MediaConfig.afterClonedVoiceDeleted(
    engine: String,
    voiceId: String,
    apiKey: String,
    providers: List<ProviderConfig>,
): MediaConfig = if (ttsEngine == engine && ttsVoice == voiceId && apiKey.isNotBlank() && keyForVoiceCloning(engine, providers) == apiKey.trim()) {
    copy(ttsVoice = "")
} else {
    this
}

/** 选中的音色始终使用创建它的服务商凭据。 */
internal fun MediaConfig.afterVoiceClone(engine: String, voiceId: String, apiKey: String): MediaConfig =
    TtsEngineSwitch.apply(this, engine).config.copy(
        ttsProviderId = "",
        ttsModelId = "",
        ttsVoice = voiceId,
        ttsApiKey = apiKey.trim(),
        ttsEndpoint = "",
        ttsModel = if (engine == ttsEngine && !ttsFollowProvider && ttsEndpoint.isBlank()) ttsModel else "",
        ttsFollowProvider = false,
    )

internal fun MediaConfig.keyForVoiceCloning(engine: String, providers: List<ProviderConfig>): String {
    if (ttsEngine != engine) return ""
    val host = when (engine) {
        "elevenlabs" -> "api.elevenlabs.io"
        "fish" -> "api.fish.audio"
        else -> return ""
    }
    val connection = SpeechProviderResolver.resolveMedia(this, providers)
    if (connection.baseUrl.isBlank()) return connection.apiKey
    val url = runCatching { java.net.URI(connection.baseUrl) }.getOrNull()
    return connection.apiKey.takeIf {
        url?.scheme == "https" && url.host.equals(host, ignoreCase = true) &&
            url.userInfo == null && (url.port == -1 || url.port == 443)
    }.orEmpty()
}
