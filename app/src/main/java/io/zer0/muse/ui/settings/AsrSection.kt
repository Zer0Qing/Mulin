package io.zer0.muse.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.asr.FileTranscription
import io.zer0.muse.asr.canSubmitFile
import io.zer0.muse.asr.local.LocalModelStore
import io.zer0.muse.asr.local.LocalModelStoreBridge
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SpeechModelPurpose
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.data.withResolvedEndpoint
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSecretTextField
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.speech.SpeechInput
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 语音识别（ASR）设置区块。
 *
 * 结构：
 *  1. 引擎与离线模型卡片 — 一眼看到当前引擎、点击底部面板切换，并附离线模型管理入口；
 *  2. 连接 — 跟随供应商、API Key / Base URL、统一保存动作、模型选择；
 *  3. 识别 — 采样率、语言/热词、VAD、标点/逆文本规范化；
 *  4. 文件转录 — 仅 DashScope 文件模式显示。
 */
@Composable
@Suppress("LongMethod", "CyclomaticComplexMethod") // 单设置分区：字段按顺序组织更易读
internal fun AsrSection(
    asrConfig: AsrConfig,
    settings: SettingsRepository,
    onOpenProviderSettings: () -> Unit = {},
    onOpenLocalModel: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val localizedResources by rememberUpdatedState(LocalResources.current)
    var enginePickerOpen by rememberSaveable { mutableStateOf(false) }
    var providerPickerOpen by rememberSaveable { mutableStateOf(false) }
    val providers by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())

    suspend fun saveChange(transform: (AsrConfig) -> AsrConfig): Boolean = try {
        settings.updateAsrConfig { current ->
            check(current.provider == asrConfig.provider)
            transform(current)
        }
        true
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        io.zer0.common.Logger.w("ASR", "Settings write failed (${failure.javaClass.simpleName})")
        MuseToast.show(context.getString(R.string.output_setting_save_failed))
        false
    }

    fun switchProvider(provider: AsrProviderType) {
        scope.launch { saveChange { it.switchEngine(provider) } }
    }

    CardGroup {
        navigationItem(
            key = "asr_engine",
            title = stringResource(R.string.settings_asr_engine_title),
            subtitle = asrProviderName(asrConfig.provider),
            icon = asrProviderIcon(asrConfig.provider),
            onClick = { enginePickerOpen = true },
        )
    }
    val localFiles by LocalModelStoreBridge.files.collectAsStateWithLifecycle()
    val localStatus = localFiles?.status
    val localReady = localStatus == LocalModelStore.ModelStatus.READY
    if (asrConfig.provider == AsrProviderType.LOCAL_SENSEVOICE) {
        if (localReady) Ui106SearchModelFootnote(stringResource(R.string.asr_local_download_ready_desc))
    } else if (asrConfig.provider != AsrProviderType.SYSTEM) {
        Ui106SearchModelFootnote(stringResource(R.string.ui106_searchmodel_speech_cloud_notice))
    }
    LocalModelEntryRow(onClick = onOpenLocalModel)
    var systemRecognizerAvailable by remember(context) { mutableStateOf(SpeechInput.isAvailable(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        systemRecognizerAvailable = SpeechInput.isAvailable(context)
    }
    val systemUnavailableMessage = systemAsrUnavailableMessage(localStatus)
    if (asrConfig.provider == AsrProviderType.SYSTEM && !systemRecognizerAvailable) {
        Ui106SearchModelNote(
            text = stringResource(systemUnavailableMessage),
            modifier = Modifier.padding(top = MusePaddings.itemGap),
            isError = true,
            announce = true,
        )
    }

    val sampleConfig = remember(asrConfig, providers) {
        asrConfig.withResolvedEndpoint(SpeechProviderResolver.resolveAsr(asrConfig, providers))
    }
    val sampleHost = android.net.Uri.parse(
        if (sampleConfig.provider == AsrProviderType.DASHSCOPE) sampleConfig.asrEndpoint
        else sampleConfig.baseUrl.ifBlank { sampleConfig.defaultBaseUrl() },
    ).host
    SettingsAsrSampleCard(
        config = sampleConfig,
        localReady = asrConfig.provider == AsrProviderType.LOCAL_SENSEVOICE && localReady,
        providerName = sampleHost ?: asrProviderName(asrConfig.provider),
        systemRecognizerAvailable = systemRecognizerAvailable,
        systemUnavailableMessage = systemUnavailableMessage,
        currentConfig = {
            val current = settings.asrConfigFlow.first()
            current.withResolvedEndpoint(SpeechProviderResolver.resolveAsr(current, settings.getAllProviders()))
        },
    )

    if (asrConfig.provider != AsrProviderType.SYSTEM && asrConfig.provider != AsrProviderType.LOCAL_SENSEVOICE) {
        // ---- 连接 ----
        var asrApiKey by remember(asrConfig.provider) { mutableStateOf(asrConfig.apiKey) }
        var asrBaseUrl by remember(asrConfig.provider) { mutableStateOf(asrConfig.baseUrl) }
        val unsetLabel = stringResource(R.string.settings_speech_follow_unset)
        val followProvider = providers.firstOrNull { it.id == asrConfig.providerId }
        val needsBaseUrl = asrConfig.provider == AsrProviderType.OPENAI_WHISPER ||
            asrConfig.provider == AsrProviderType.OPENAI_REALTIME ||
            asrConfig.provider == AsrProviderType.AGNES || asrConfig.provider == AsrProviderType.STEP ||
            asrConfig.provider == AsrProviderType.DASHSCOPE_FILE
        // DashScope 实时识别走内置 wss 端点，供应商地址不参与：该引擎下不提供跟随开关
        val followAvailable = SpeechProviderResolver.canFollowAsr(asrConfig.provider)
        val followActive = followAvailable && asrConfig.followProvider
        val resolvedFollow = remember(asrConfig, providers) {
            SpeechProviderResolver.resolveAsr(asrConfig, providers)
        }
        val usesManualConnection = !followActive || resolvedFollow.isProviderFallback
        val modelProvider = remember(providers, asrConfig.providerId, followActive) {
            if (followActive) {
                providers.firstOrNull { it.id == asrConfig.providerId }
            } else {
                SpeechModelPicker.candidateProvider(providers, asrConfig.providerId)
            }
        }
        val currentModelId = if (SpeechModelPicker.asrFollowActive(asrConfig)) {
            asrConfig.modelId
        } else {
            asrConfig.model
        }

        CardGroup(
            title = { Text(stringResource(R.string.settings_asr_group_connection)) },
            modifier = Modifier.padding(top = MusePaddings.cardGap),
        ) {
            if (followAvailable) {
                switchItem(
                    key = "asr_follow_provider",
                    title = stringResource(R.string.settings_asr_follow_provider),
                    checked = asrConfig.followProvider,
                    onCheckedChange = { follow ->
                        scope.launch { saveChange { it.copy(followProvider = follow) } }
                    },
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.cloud,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                )
            }

            if (followActive) {
                navigationItem(
                    key = "asr_follow_provider_picker",
                    title = stringResource(R.string.common_provider),
                    subtitle = followProvider?.displayName ?: unsetLabel,
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.server,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    onClick = { providerPickerOpen = true },
                )
                if (resolvedFollow.isProviderFallback) {
                    content(key = "asr_follow_fallback") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MusePaddings.cardInner),
                        ) {
                            InlineError(
                                stringResource(
                                    if (resolvedFollow.requiresReplacement) R.string.provider_edit_speech_unavailable else R.string.settings_speech_follow_fallback_notice,
                                    stringResource(speechFollowFallbackReasonRes(resolvedFollow.fallbackReason)),
                                ),
                            )
                        }
                    }
                }
            }

            content(key = "asr_model") {
                SpeechModelSection(
                    title = stringResource(R.string.settings_asr_model),
                    currentModelId = currentModelId,
                    provider = modelProvider,
                    purpose = SpeechModelPurpose.RECOGNITION,
                    emptyLabel = asrConfig.defaultModel(),
                    onPick = { modelId ->
                        scope.launch {
                            saveChange {
                                check(it.providerId == asrConfig.providerId && it.followProvider == asrConfig.followProvider)
                                SpeechModelPicker.applyToAsr(it, modelId)
                            }
                        }
                    },
                    onOpenProviders = onOpenProviderSettings,
                )
            }

            if (usesManualConnection) {
                content(key = "asr_credentials") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                    ) {
                        if (asrApiKey.isBlank()) {
                            InlineError(stringResource(R.string.asr_missing_api_key_error))
                        }
                        MuseSecretTextField(
                            value = asrApiKey,
                            onValueChange = { asrApiKey = it },
                            label = stringResource(R.string.settings_asr_api_key),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (needsBaseUrl) {
                            MuseTextField(
                                value = asrBaseUrl,
                                onValueChange = { asrBaseUrl = it },
                                label = { Text(stringResource(R.string.settings_asr_base_url)) },
                                placeholder = { Text(asrConfig.defaultBaseUrl()) },
                                modifier = Modifier.fillMaxWidth(),
                                singleLine = true,
                            )
                        }
                    }
                }

                actionItem(
                    key = "asr_save_connection",
                    title = stringResource(R.string.settings_asr_save_connection),
                    onClick = {
                        scope.launch {
                            val saved = saveChange {
                                it.copy(apiKey = asrApiKey.trim(), baseUrl = asrBaseUrl.trim())
                            }
                            if (!saved) return@launch
                            MuseToast.show(context.getString(R.string.settings_asr_saved))
                        }
                    },
                )
            }
        }

        // ---- 识别 ----
        var asrLang by remember(asrConfig.provider) { mutableStateOf(asrConfig.language ?: "zh") }
        var asrHotwords by remember(asrConfig.provider) {
            mutableStateOf(asrConfig.hotwords.joinToString(", "))
        }
        var vadThreshold by remember(asrConfig.provider, asrConfig.vadEnabled) {
            mutableStateOf(asrConfig.vadThreshold.toString())
        }
        var vadSilence by remember(asrConfig.provider, asrConfig.vadEnabled) {
            mutableStateOf(asrConfig.vadSilenceDurationMs.toString())
        }

        val localVad = asrConfig.supportsLocalVad()
        var advancedOpen by rememberSaveable(asrConfig.provider) { mutableStateOf(false) }
        fun validatedConfig(): AsrConfig? {
            if (!localVad || !asrConfig.vadEnabled) return asrConfig
            val validated = asrConfig.withVadInput(vadThreshold, vadSilence)
            if (validated == null) {
                advancedOpen = true
                MuseToast.show(context.getString(R.string.audio_invalid_silence))
            }
            return validated
        }
        CardGroup(
            title = { Text(stringResource(R.string.settings_asr_group_recognition)) },
            modifier = Modifier.padding(top = MusePaddings.cardGap),
        ) {
            content(key = "asr_recognition_fields") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                ) {
                    MuseTextField(
                        value = asrLang,
                        onValueChange = { asrLang = it },
                        label = { Text(stringResource(R.string.settings_asr_language_code)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                    if (asrConfig.supportsHotwords()) {
                        MuseTextField(
                            value = asrHotwords,
                            onValueChange = { asrHotwords = it },
                            label = { Text(stringResource(R.string.settings_asr_hotwords)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = false,
                            minLines = 1,
                            maxLines = 3,
                        )
                    }
                }
            }

            actionItem(
                key = "asr_save_recognition",
                title = stringResource(R.string.settings_asr_save_recognition),
                onClick = {
                    scope.launch {
                        val list = asrHotwords.split(",")
                            .map { it.trim() }
                            .filter { it.isNotBlank() }
                        val validated = validatedConfig() ?: return@launch
                        val saved = saveChange {
                            it.copy(
                                language = asrLang.trim().ifBlank { null },
                                hotwords = if (it.supportsHotwords()) list else it.hotwords,
                                vadThreshold = validated.vadThreshold,
                                vadSilenceDurationMs = validated.vadSilenceDurationMs,
                            )
                        }
                        if (!saved) return@launch
                        MuseToast.show(context.getString(R.string.settings_asr_saved))
                    }
                },
            )

            if (asrConfig.provider == AsrProviderType.DASHSCOPE) {
                switchItem(
                    key = "asr_punctuation",
                    title = stringResource(R.string.settings_asr_punctuation),
                    checked = asrConfig.enablePunctuation,
                    onCheckedChange = { v ->
                        scope.launch { saveChange { it.copy(enablePunctuation = v) } }
                    },
                )
                switchItem(
                    key = "asr_itn",
                    title = stringResource(R.string.settings_asr_itn),
                    checked = asrConfig.enableInverseTextNormalization,
                    onCheckedChange = { v ->
                        scope.launch {
                            saveChange { it.copy(enableInverseTextNormalization = v) }
                        }
                    },
                )
            }
        }

        CardGroup(modifier = Modifier.padding(top = MusePaddings.cardGap)) {
            navigationItem(
                key = "asr_advanced",
                title = stringResource(R.string.settings_common_advanced),
                expanded = advancedOpen,
                onClick = { advancedOpen = !advancedOpen },
            )
            if (advancedOpen) {
                item(
                    key = "asr_sample_rate",
                    leadingContent = {
                        Icon(
                            imageVector = MuseIcons.waveSine,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    headlineContent = { Text(stringResource(R.string.settings_asr_sample_rate)) },
                    supportingContent = {
                        Text(stringResource(R.string.settings_asr_sample_rate_subtitle, asrConfig.sampleRate))
                    },
                )

                if (localVad) {
                    switchItem(
                        key = "asr_vad_toggle",
                        title = stringResource(R.string.settings_asr_vad),
                        checked = asrConfig.vadEnabled,
                        onCheckedChange = { v ->
                            scope.launch { saveChange { it.copy(vadEnabled = v) } }
                        },
                    )
                    if (asrConfig.vadEnabled) {
                        content(key = "asr_vad_fields") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(MusePaddings.cardInner),
                                verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                            ) {
                                MuseTextField(
                                    value = vadThreshold,
                                    onValueChange = { vadThreshold = it },
                                    label = { Text(stringResource(R.string.settings_asr_vad_threshold)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                )
                                MuseTextField(
                                    value = vadSilence,
                                    onValueChange = { vadSilence = it },
                                    label = { Text(stringResource(R.string.settings_asr_vad_silence)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    singleLine = true,
                                )
                            }
                        }
                        actionItem(
                            key = "asr_save_vad",
                            title = stringResource(R.string.settings_asr_save_vad),
                            onClick = {
                                scope.launch {
                                    val validated = validatedConfig() ?: return@launch
                                    val saved = saveChange {
                                        it.copy(vadThreshold = validated.vadThreshold, vadSilenceDurationMs = validated.vadSilenceDurationMs)
                                    }
                                    if (!saved) return@launch
                                    MuseToast.show(localizedResources.getString(R.string.settings_asr_saved_vad))
                                }
                            },
                        )
                    }
                } else if (asrConfig.provider == AsrProviderType.OPENAI_REALTIME) {
                    content(key = "asr_vad_realtime_note") {
                        Text(
                            text = stringResource(R.string.settings_asr_vad_realtime_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(MusePaddings.cardInner),
                        )
                    }
                }
            }
        }

        // ---- 文件转录（仅 DASHSCOPE_FILE）----
        if (asrConfig.provider == AsrProviderType.DASHSCOPE_FILE) {
            var fileUrl by remember(asrConfig.provider) { mutableStateOf(asrConfig.fileAudioUrl) }
            var pollInterval by remember(asrConfig.provider) {
                mutableStateOf(asrConfig.pollIntervalMs.toString())
            }
            var pollTimeout by remember(asrConfig.provider) {
                mutableStateOf(asrConfig.pollTimeoutMs.toString())
            }
            var running by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            var outcome by remember { mutableStateOf<FileTranscription?>(null) }
            val request = asrConfig.withResolvedEndpoint(resolvedFollow).copy(
                fileAudioUrl = fileUrl.trim(),
                pollIntervalMs = pollInterval.toLongOrNull() ?: 0L,
                pollTimeoutMs = pollTimeout.toLongOrNull() ?: 0L,
            )
            val valid = request.canSubmitFile() && (
                !usesManualConnection ||
                    asrApiKey.trim() == asrConfig.apiKey && asrBaseUrl.trim() == asrConfig.baseUrl
                )
            androidx.compose.runtime.DisposableEffect(request) {
                onDispose {
                    running?.cancel()
                    running = null
                    outcome = null
                }
            }
            CardGroup(
                title = { Text(stringResource(R.string.settings_asr_group_transcription)) },
                modifier = Modifier.padding(top = MusePaddings.cardGap),
            ) {
                content(key = "asr_transcription_fields") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MusePaddings.itemGap),
                    ) {
                        MuseTextField(
                            value = fileUrl,
                            enabled = running == null,
                            onValueChange = {
                                fileUrl = it
                                outcome = null
                            },
                            label = { Text(stringResource(R.string.settings_asr_audio_url)) },
                            placeholder = { Text("https://example.com/audio.mp3") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        MuseTextField(
                            value = pollInterval,
                            enabled = running == null,
                            onValueChange = { v -> pollInterval = v.filter { c -> c.isDigit() } },
                            label = { Text(stringResource(R.string.settings_asr_poll_interval)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        MuseTextField(
                            value = pollTimeout,
                            enabled = running == null,
                            onValueChange = { v -> pollTimeout = v.filter { c -> c.isDigit() } },
                            label = { Text(stringResource(R.string.settings_asr_poll_timeout)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                    }
                }
                actionItem(
                    key = "asr_save_transcription",
                    title = stringResource(R.string.settings_asr_save_transcription),
                    onClick = {
                        scope.launch {
                            if (request.pollIntervalMs !in 500L..60_000L || request.pollTimeoutMs !in 10_000L..900_000L ||
                                request.pollIntervalMs > request.pollTimeoutMs
                            ) {
                                MuseToast.show(localizedResources.getString(R.string.audio_poll_invalid))
                                return@launch
                            }
                            val saved = saveChange {
                                it.copy(
                                    fileAudioUrl = request.fileAudioUrl,
                                    pollIntervalMs = request.pollIntervalMs,
                                    pollTimeoutMs = request.pollTimeoutMs,
                                )
                            }
                            if (!saved) return@launch
                            MuseToast.show(localizedResources.getString(R.string.settings_asr_saved))
                        }
                    },
                )
                content(key = "file_status") {
                    val status = outcome
                    val message = when {
                        running != null -> stringResource(R.string.audio_file_pending)
                        status is FileTranscription.Done -> status.text
                        status == FileTranscription.Timeout -> stringResource(R.string.audio_file_timeout)
                        status == FileTranscription.Failed -> stringResource(R.string.audio_file_failed)
                        !valid -> stringResource(R.string.audio_file_invalid)
                        else -> stringResource(R.string.audio_file_notice)
                    }
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(message, modifier = Modifier.padding(MusePaddings.cardInner))
                    }
                }
                actionItem(
                    key = "file_submit",
                    title = stringResource(if (running == null) R.string.audio_file_submit else R.string.audio_file_cancel),
                    enabled = valid || running != null,
                    onClick = {
                        val job = running
                        if (job != null) {
                            job.cancel()
                            running = null
                        } else {
                            outcome = null
                            val task = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                                try {
                                    outcome = io.zer0.muse.asr.transcribeLink(request)
                                } finally {
                                    if (running == coroutineContext[kotlinx.coroutines.Job]) running = null
                                }
                            }
                            running = task
                            task.start()
                        }
                    },
                )
            }
        }
    }

    // ---- 跟随供应商选择面板 ----
    if (providerPickerOpen) {
        MuseSelectionSheet(
            title = stringResource(R.string.common_provider),
            onDismissRequest = { providerPickerOpen = false },
        ) {
            providers.forEach { provider ->
                MuseListItem(
                    onClick = {
                        // 换供应商时清空模型选择，避免带着上一个供应商的模型发请求
                        scope.launch {
                            saveChange { it.selectProvider(provider.id) }
                        }
                        providerPickerOpen = false
                    },
                    headlineContent = { Text(provider.displayName) },
                    trailingContent = if (provider.id == asrConfig.providerId) {
                        {
                            Icon(
                                imageVector = MuseIcons.check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        }
                    } else {
                        null
                    },
                )
            }
        }
    }

    // ---- 引擎选择面板 ----
    if (enginePickerOpen) {
        MuseSelectionSheet(
            title = stringResource(R.string.settings_asr_pick_title),
            onDismissRequest = { enginePickerOpen = false },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
            ) {
                val local = listOf(AsrProviderType.LOCAL_SENSEVOICE, AsrProviderType.SYSTEM)
                val groups = listOf(local, AsrProviderType.entries.filterNot { it in local })
                groups.forEachIndexed { index, engines ->
                    Text(
                        text = stringResource(
                            if (index == 0) R.string.ui106_searchmodel_speech_device
                            else R.string.ui106_searchmodel_speech_cloud,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(vertical = MuseSpacing.xs),
                    )
                    engines.forEach { provider ->
                        MuseChoiceRow(
                            title = asrProviderName(provider),
                            supportingText = asrProviderDesc(provider),
                            modifier = Modifier.fillMaxWidth(),
                            selected = asrConfig.provider == provider,
                            onClick = {
                                enginePickerOpen = false
                                if (asrConfig.provider != provider) switchProvider(provider)
                            },
                        )
                    }
                }
            }
        }
    }
}

@StringRes
internal fun systemAsrUnavailableMessage(localStatus: LocalModelStore.ModelStatus?): Int = when (localStatus) {
    LocalModelStore.ModelStatus.READY -> R.string.settings_asr_system_unavailable_local_ready
    LocalModelStore.ModelStatus.INCOMPLETE,
    LocalModelStore.ModelStatus.NOT_DOWNLOADED,
    -> R.string.settings_asr_system_unavailable_local_missing
    null -> R.string.settings_asr_system_unavailable_local_checking
}

@Composable
private fun asrProviderName(provider: AsrProviderType): String = when (provider) {
    AsrProviderType.SYSTEM -> stringResource(R.string.settings_asr_provider_system)
    AsrProviderType.DASHSCOPE -> "DashScope"
    AsrProviderType.STEP -> "Step"
    AsrProviderType.DASHSCOPE_FILE -> stringResource(R.string.settings_asr_provider_file)
    AsrProviderType.OPENAI_WHISPER -> stringResource(R.string.settings_asr_provider_openai_whisper)
    AsrProviderType.OPENAI_REALTIME -> stringResource(R.string.settings_asr_provider_openai_realtime)
    AsrProviderType.AGNES -> stringResource(R.string.settings_asr_provider_agnes)
    AsrProviderType.LOCAL_SENSEVOICE -> stringResource(R.string.settings_asr_provider_local_sensevoice)
}

@Composable
private fun asrProviderDesc(provider: AsrProviderType): String = when (provider) {
    AsrProviderType.SYSTEM -> stringResource(R.string.settings_asr_desc_system)
    AsrProviderType.DASHSCOPE -> stringResource(R.string.settings_asr_desc_dashscope)
    AsrProviderType.STEP -> stringResource(R.string.settings_asr_desc_step)
    AsrProviderType.DASHSCOPE_FILE -> stringResource(R.string.settings_asr_desc_file)
    AsrProviderType.OPENAI_WHISPER -> stringResource(R.string.settings_asr_desc_whisper)
    AsrProviderType.OPENAI_REALTIME -> stringResource(R.string.settings_asr_desc_realtime)
    AsrProviderType.AGNES -> stringResource(R.string.settings_asr_desc_agnes)
    AsrProviderType.LOCAL_SENSEVOICE -> stringResource(R.string.settings_asr_desc_local_sensevoice)
}

private fun asrProviderIcon(provider: AsrProviderType): ImageVector = when (provider) {
    AsrProviderType.SYSTEM -> MuseIcons.deviceMobile
    AsrProviderType.DASHSCOPE -> MuseIcons.cloud
    AsrProviderType.STEP -> MuseIcons.bolt
    AsrProviderType.DASHSCOPE_FILE -> MuseIcons.file
    AsrProviderType.OPENAI_WHISPER -> MuseIcons.microphone
    AsrProviderType.OPENAI_REALTIME -> MuseIcons.waveSine
    AsrProviderType.AGNES -> MuseIcons.wind
    AsrProviderType.LOCAL_SENSEVOICE -> MuseIcons.deviceMobile
}

/** 表单内联错误提示条。 */
@Composable
private fun InlineError(message: String) {
    Text(
        text = message,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
}

internal fun AsrConfig.supportsLocalVad() = provider == AsrProviderType.DASHSCOPE ||
    provider == AsrProviderType.OPENAI_WHISPER || provider == AsrProviderType.AGNES

internal fun AsrConfig.supportsHotwords() = supportsLocalVad() || provider == AsrProviderType.OPENAI_REALTIME

internal fun AsrConfig.withVadInput(threshold: String, duration: String): AsrConfig? {
    val level = threshold.trim().toFloatOrNull()?.takeIf { it in 0f..1f } ?: return null
    val millis = duration.trim().toLongOrNull()?.takeIf { it > 0L } ?: return null
    return copy(vadThreshold = level, vadSilenceDurationMs = millis)
}
