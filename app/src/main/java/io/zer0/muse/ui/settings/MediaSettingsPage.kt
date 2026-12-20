package io.zer0.muse.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.material3.MuseDropdownAnchor
import io.zer0.material3.MuseDropdownMenu
import io.zer0.material3.MuseDropdownOption
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SpeechModelPurpose
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.data.assistant.VoiceReplyFrequency
import io.zer0.muse.data.assistant.VoiceReplyPolicyStore
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseChip
import io.zer0.muse.ui.common.form.MuseChipRole
import io.zer0.muse.ui.common.form.MuseChoiceRow
import io.zer0.muse.ui.common.form.MuseSecretTextField
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.settings.ChevronRight
import io.zer0.muse.ui.common.settings.SettingsSliderRow
import io.zer0.muse.ui.common.settings.SettingsSwitchRow
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.MuseListItem
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.common.surface.navigationItem
import io.zer0.muse.ui.common.surface.switchItem
import io.zer0.muse.ui.speech.PlaybackStatus
import io.zer0.muse.ui.speech.TtsEngineSwitch
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.ui.speech.VoiceInfo
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import java.util.UUID
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import io.zer0.muse.data.primaryLocale

/**
 * v0.32: 媒体设置页。
 *
 * 控制语音录制和 TTS 语音播报的参数:
 *  - 录制采样率/比特率
 *  - TTS 开关/语速/音高/语言
 *  - 系统默认音频路由
 */
@Composable
fun MediaSettingsPage(
    onBack: () -> Unit,
    /** P2-9: 打开语音克隆页(从「语音播报(TTS)」分组入口进入)。 */
    onOpenVoiceCloning: () -> Unit = {},
    /** 模型候选为空时的出口：供应商统一管模型，得回到那页去加。 */
    onOpenProviderSettings: () -> Unit = {},
) {
    val settings: SettingsRepository = koinInject()
    val load = rememberSettingsLoad()
    val config = load.observe(settings.mediaConfigFlow)
    // Once loaded, a refresh error must not unmount the editor or discard unsaved changes.
    if (config == null) {
        SettingsSubPageScaffold(title = stringResource(R.string.settings_media_page_title), onBack = onBack) {
            item(key = "media_loading") { load.Pending() }
        }
        return
    }
    val ttsManager: TtsManager = koinInject()
    val scope = rememberCoroutineScope()

    // 草稿随页面存活，滚出可视区不会丢失，也不把凭据放进 saved state。
    val connection = remember(config.ttsEngine) { SpeechConnectionDraft(config) }
    val advanced = remember(config.ttsEngine) { AdvancedSpeechDraft(config) }
    LaunchedEffect(config) {
        connection.refresh(config)
        advanced.refresh(config)
    }
    val unsaved = connection.dirty(config) || advanced.dirty(config)
    var pendingNavigation by remember { mutableStateOf<(() -> Unit)?>(null) }
    var pendingEngine by remember(config.ttsEngine) { mutableStateOf<String?>(null) }
    val resetLabel = stringResource(R.string.settings_media_tts_voice_reset)
    val failureLabel = stringResource(R.string.output_setting_save_failed)
    val previewId = remember { "media-system-preview-${UUID.randomUUID()}" }
    val playback by ttsManager.playbackState.collectAsStateWithLifecycle()
    val systemPreviewActive = playback.utteranceId == previewId && playback.isActive
    val previewSample = stringResource(R.string.tts_preview_sample_text)
    val previewFailure = stringResource(R.string.voice_clone_error_preview)
    DisposableEffect(ttsManager, previewId) {
        onDispose { ttsManager.stopUtterance(previewId) }
    }
    LaunchedEffect(playback.utteranceId, playback.status) {
        if (playback.utteranceId == previewId && playback.status == PlaybackStatus.Failed) {
            MuseToast.show(previewFailure)
        }
    }
    fun switchTo(target: String) {
        ttsManager.stopUtterance(previewId)
        val source = config.ttsEngine
        scope.launch {
            var reset = false
            resultOf {
                settings.updateMediaConfig { current ->
                    check(current.ttsEngine == source)
                    TtsEngineSwitch.apply(current, target).also { reset = it.voiceReset }.config
                }
            }.onSuccess {
                if (reset) MuseToast.show(resetLabel, 2500)
            }.onError { _, _ -> MuseToast.show(failureLabel) }
        }
    }
    fun requestNavigation(destination: () -> Unit) {
        if (unsaved) pendingNavigation = destination else destination()
    }
    val requestBack = { requestNavigation(onBack) }
    BackHandler(enabled = unsaved, onBack = requestBack)
    if (pendingNavigation != null || pendingEngine != null) {
        val dismiss = {
            pendingNavigation = null
            pendingEngine = null
        }
        MuseDialog(
            onDismissRequest = dismiss,
            title = stringResource(R.string.settings_unsaved_changes_title),
            content = { Text(stringResource(R.string.settings_unsaved_changes_content)) },
            confirmText = stringResource(R.string.settings_unsaved_discard),
            onConfirm = {
                val target = pendingEngine
                val destination = pendingNavigation
                dismiss()
                if (target == null) destination?.invoke() else switchTo(target)
            },
            dismissText = stringResource(R.string.common_cancel),
            onDismiss = dismiss,
            destructive = true,
        )
    }

    SettingsSubPageScaffold(title = stringResource(R.string.settings_media_page_title), onBack = requestBack) {
        item(key = "media_cloud_tts") {
            CloudTtsConfigSection(
                config = config,
                settings = settings,
                ttsManager = ttsManager,
                onOpenProviderSettings = { requestNavigation(onOpenProviderSettings) },
                draft = connection,
                onSwitch = { target ->
                    if (target != config.ttsEngine) {
                        if (!unsaved) switchTo(target) else pendingEngine = target
                    }
                },
            )
        }

        item(key = "media_tts_core") {
            val systemReady by ttsManager.isReady.collectAsStateWithLifecycle()
            val systemInitFailed by ttsManager.initFailedState.collectAsStateWithLifecycle()
            val voices = rememberSystemVoices(ttsManager)
            val canPickVoice = voices.isNotEmpty()
            var voiceExpanded by rememberSaveable(canPickVoice) { mutableStateOf(false) }
            val defaultVoiceLabel = stringResource(R.string.settings_media_tts_voice_default)
            val voiceDisplay = when {
                systemInitFailed -> stringResource(R.string.settings_media_tts_system_failed)
                !systemReady -> stringResource(R.string.tts_not_ready)
                !canPickVoice -> stringResource(R.string.settings_media_tts_voice_empty)
                else -> voices.firstOrNull { it.name == config.ttsVoiceName }?.name ?: defaultVoiceLabel
            }
            val voiceTitle = stringResource(R.string.settings_media_tts_voice_selector)

            CardGroup(title = { Text(stringResource(R.string.settings_media_tts_section)) }) {
                item(
                    key = "tts_system_voice",
                    modifier = Modifier.settingsSearchTarget(
                        SettingsSearchFocus.Voice,
                        requestKeyboardFocus = canPickVoice,
                    ).then(if (canPickVoice) Modifier else Modifier.semantics(mergeDescendants = true) { disabled() }),
                    headlineContent = {
                        val colors = MaterialTheme.colorScheme
                        Text(voiceTitle, color = if (canPickVoice) colors.onSurface else colors.onSurfaceVariant)
                    },
                    supportingContent = { Text(voiceDisplay) },
                    leadingContent = {
                        Icon(
                            MuseIcons.microphone,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    trailingContent = if (canPickVoice) ({ ChevronRight() }) else null,
                    onClick = if (canPickVoice) ({ voiceExpanded = true }) else null,
                )
                if (config.ttsEngine == "system") {
                    actionItem(
                        key = "tts_system_preview",
                        title = stringResource(if (systemPreviewActive) R.string.voice_clone_stop_preview else R.string.tts_preview_action),
                        enabled = systemReady || systemPreviewActive,
                        onClick = {
                            if (systemPreviewActive) {
                                ttsManager.stopUtterance(previewId)
                            } else if (!ttsManager.speak(previewSample, previewId)) {
                                MuseToast.show(previewFailure)
                            }
                        },
                    )
                }
                speechControlRows(config, settings)

            }
            if (voiceExpanded && canPickVoice) {
                MuseSelectionSheet(
                    title = voiceTitle,
                    onDismissRequest = { voiceExpanded = false },
                ) {
                    MuseListItem(
                        headlineContent = { Text(defaultVoiceLabel) },
                        onClick = {
                            scope.launch { settings.updateMediaConfig { it.copy(ttsVoiceName = "") } }
                            voiceExpanded = false
                        },
                    )
                    voices.forEach { voice ->
                        MuseListItem(
                            headlineContent = { Text(voice.name) },
                            onClick = {
                                scope.launch { settings.updateMediaConfig { it.copy(ttsVoiceName = voice.name) } }
                                voiceExpanded = false
                            },
                        )
                    }
                }
            }
        }

        globalVoiceFrequencySection()

        // ── 语音克隆入口 ──
        item(key = "media_voice_cloning") {
            CardGroup {
                navigationItem(
                    key = "voice_cloning_entry",
                    title = stringResource(SettingsDirectory.title(SettingsEntryId.VOICE_CLONING)),
                    leadingContent = {
                        Icon(
                            MuseIcons.microphone,
                            null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(MuseIconSizes.iconMedium),
                        )
                    },
                    onClick = { requestNavigation(onOpenVoiceCloning) },
                )
            }
        }
        // ── 云端 TTS 高级参数（仅云端引擎显示）──
        if (config.ttsEngine != "system" && hasAdvancedParams(config.ttsEngine)) {
            item(key = "media_cloud_tts_advanced") {
                var expanded by rememberSaveable { mutableStateOf(false) }
                val label = stringResource(R.string.settings_media_tts_advanced_section)
                CardGroup {
                    item(
                        key = "advanced_tts_options",
                        onClick = { expanded = !expanded },
                        headlineContent = { Text(label) },
                        trailingContent = {
                            Icon(
                                if (expanded) MuseIcons.chevronUp else MuseIcons.chevronDown,
                                contentDescription = null,
                                modifier = Modifier.size(MuseIconSizes.iconMedium),
                            )
                        },
                    )
                }
                if (expanded) {
                    AdvancedTtsParamsSection(config = config, settings = settings, draft = advanced)
                }
            }
        }

    }
}

/**
 * v1.97: 云端 TTS 引擎配置区。
 *
 * 引擎选择(system + 11 家云端 Provider)→ API Key / Voice / Model / Endpoint 表单。
 * system 模式仅显示引擎选择,隐藏表单。
 * 表单交互按 [AsrSection] 的分组提交:一组字段一个"保存",保存后 Toast 反馈。
 *
 * v1.99(4.4): 在音色输入下方增加「拉取音色列表」按钮,调用 [TtsManager.listCloudVoices]
 * 动态拉取并展示可选音色,选中后写回 [MediaConfig.ttsVoice]。
 */
@Composable
@Suppress("LongMethod") // 引擎/跟进/凭据/音色/模型/接口地址同属一块，拆开反而要反复跳转
private fun CloudTtsConfigSection(
    config: MediaConfig,
    settings: SettingsRepository,
    ttsManager: TtsManager,
    onOpenProviderSettings: () -> Unit,
    onSwitch: (String) -> Unit,
    draft: SpeechConnectionDraft,
) {
    val scope = rememberCoroutineScope()
    val systemLabel = stringResource(R.string.settings_media_tts_engine_system)
    val savedToast = stringResource(R.string.settings_media_tts_saved)

    var engineExpanded by remember { mutableStateOf(false) }
    val matchedResId = TtsManager.CLOUD_TTS_ENGINES.firstOrNull { it.first == config.ttsEngine }?.second
    val currentLabel = if (config.ttsEngine == "system" || matchedResId == null) {
        systemLabel
    } else {
        stringResource(matchedResId)
    }
    val ttsProviders by settings.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val unsetLabel = stringResource(R.string.settings_speech_follow_unset)
    val canPickProvider = ttsProviders.isNotEmpty()
    var providerExpanded by remember(canPickProvider, config.ttsFollowProvider, config.ttsEngine) { mutableStateOf(false) }

    var apiKey by draft.apiKey
    var voice by draft.voice
    var endpoint by draft.endpoint
    val resolved = remember(config, ttsProviders) { SpeechProviderResolver.resolveMedia(config, ttsProviders) }
    val usesManualConnection = !config.ttsFollowProvider || resolved.isProviderFallback
    val probeConfig = config.copy(
        ttsApiKey = if (usesManualConnection) apiKey.trim() else config.ttsApiKey,
        ttsEndpoint = if (usesManualConnection) endpoint.trim() else config.ttsEndpoint,
        ttsVoice = voice.trim(),
    )
    val voiceConnection = remember(probeConfig, ttsProviders) { SpeechProviderResolver.resolveMedia(probeConfig, ttsProviders) }
    val probeScope = key(probeConfig, ttsProviders) { rememberCoroutineScope() }
    var checkingSpeech by remember(probeConfig, ttsProviders) { mutableStateOf(false) }
    var speechCheckPassed by remember(probeConfig, ttsProviders) { mutableStateOf<Boolean?>(null) }
    val sample = stringResource(R.string.tts_preview_sample_text)
    val saveFailed = stringResource(R.string.output_setting_save_failed)
    fun saveVoiceConnection(voiceId: String) {
        scope.launch {
            resultOf {
                settings.updateMediaConfig { current ->
                    check(
                        current.ttsEngine == config.ttsEngine && current.ttsFollowProvider == config.ttsFollowProvider &&
                            current.ttsProviderId == config.ttsProviderId && current.ttsApiKey == config.ttsApiKey &&
                            current.ttsEndpoint == config.ttsEndpoint,
                    )
                    current.copy(ttsApiKey = probeConfig.ttsApiKey, ttsEndpoint = probeConfig.ttsEndpoint, ttsVoice = voiceId)
                }
            }.onSuccess { MuseToast.show(savedToast) }.onError { _, _ -> MuseToast.show(saveFailed) }
        }
    }

    if (engineExpanded) {
        MuseSelectionSheet(
            title = stringResource(R.string.ui106_media_speech_source),
            onDismissRequest = { engineExpanded = false },
        ) {
            val engines = listOf("system" to R.string.settings_media_tts_engine_system) + TtsManager.CLOUD_TTS_ENGINES
            engines.forEach { (engineId, labelRes) ->
                MuseChoiceRow(
                    title = stringResource(labelRes),
                    modifier = Modifier.fillMaxWidth(),
                    selected = config.ttsEngine == engineId,
                    onClick = {
                        engineExpanded = false
                        onSwitch(engineId)
                    },
                )
            }
        }
    }

    CardGroup {
        item(
            key = "cloud_tts_engine",
            onClick = { engineExpanded = true },
            leadingContent = {
                Icon(MuseIcons.volume, contentDescription = null, modifier = Modifier.size(MuseIconSizes.iconMedium))
            },
            headlineContent = { Text(stringResource(R.string.ui106_media_speech_source)) },
            supportingContent = { Text(currentLabel) },
            trailingContent = { io.zer0.muse.ui.common.settings.ChevronRight() },
        )

        if (config.ttsEngine != "system") {
            switchItem(
                key = "tts_follow_provider",
                title = stringResource(R.string.settings_media_tts_follow_provider),
                checked = config.ttsFollowProvider,
                onCheckedChange = { follow ->
                    scope.launch {
                        settings.updateMediaConfig {
                            if (it.ttsEngine == config.ttsEngine) it.copy(ttsFollowProvider = follow) else it
                        }
                    }
                },
                leadingContent = {
                    Icon(
                        MuseIcons.cloud,
                        null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(MuseIconSizes.iconMedium),
                    )
                },
            )
            if (config.ttsFollowProvider) {
                val selectedProvider = ttsProviders.firstOrNull { it.id == config.ttsProviderId }
                content(key = "tts_follow_provider_picker") {
                    MuseDropdownAnchor(onOpen = { providerExpanded = true }) { open ->
                        MuseListItem(
                            onClick = if (canPickProvider) open else null,
                            leadingContent = {
                                Icon(
                                    MuseIcons.server,
                                    null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                                )
                            },
                            headlineContent = { Text(stringResource(R.string.common_provider)) },
                            supportingContent = { Text(selectedProvider?.displayName ?: unsetLabel) },
                            trailingContent = if (canPickProvider) ({ Icon(MuseIcons.chevronDown, null) }) else null,
                        )
                        MuseDropdownMenu(
                            expanded = providerExpanded,
                            onDismissRequest = { providerExpanded = false },
                        ) {
                            ttsProviders.forEach { provider ->
                                MuseDropdownOption(
                                    text = { Text(provider.displayName) },
                                    selected = provider.id == config.ttsProviderId,
                                    onClick = {
                                        scope.launch {
                                            settings.updateMediaConfig {
                                                if (it.ttsEngine == config.ttsEngine) it.selectSpeechProvider(provider.id) else it
                                            }
                                        }
                                        providerExpanded = false
                                    },
                                )
                            }
                        }
                    }
                }
                content(key = "tts_follow_hints") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(MusePaddings.cardInner),
                        verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_media_tts_follow_voice_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (resolved.isProviderFallback) {
                            Text(
                                text = stringResource(
                                    if (resolved.requiresReplacement) R.string.provider_edit_speech_unavailable else R.string.settings_speech_follow_fallback_notice,
                                    stringResource(speechFollowFallbackReasonRes(resolved.fallbackReason)),
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }

            content(key = "cloud_tts_form") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MusePaddings.cardInner),
                    verticalArrangement = Arrangement.spacedBy(MuseSpacing.md),
                ) {
                    MuseSecretTextField(
                        value = apiKey,
                        onValueChange = { apiKey = it },
                        label = stringResource(R.string.settings_media_tts_api_key),
                        enabled = usesManualConnection,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    MuseTextField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        label = { Text(stringResource(R.string.settings_media_tts_endpoint)) },
                        placeholder = { Text(stringResource(R.string.settings_media_tts_endpoint_placeholder)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = usesManualConnection,
                    )
                    CloudTtsVoiceField(
                        engine = config.ttsEngine,
                        connection = voiceConnection,
                        voice = voice,
                        onVoiceChange = { voice = it },
                        loadVoices = { ttsManager.listCloudVoices(config.ttsEngine, voiceConnection) },
                        onPickVoice = { voiceId ->
                            voice = voiceId
                            saveVoiceConnection(voiceId)
                        },
                    )
                }
            }

            content(key = "cloud_tts_model") {
                val modelProvider = remember(ttsProviders, config.ttsProviderId, config.ttsFollowProvider) {
                    if (config.ttsFollowProvider) {
                        ttsProviders.firstOrNull { it.id == config.ttsProviderId }
                    } else {
                        SpeechModelPicker.candidateProvider(ttsProviders, config.ttsProviderId)
                    }
                }
                val currentModelId = if (config.ttsFollowProvider) config.ttsModelId else config.ttsModel
                SpeechModelSection(
                    title = stringResource(R.string.settings_media_tts_model),
                    currentModelId = currentModelId,
                    provider = modelProvider,
                    purpose = SpeechModelPurpose.PLAYBACK,
                    emptyLabel = unsetLabel,
                    onPick = { modelId ->
                        scope.launch {
                            settings.updateMediaConfig {
                                if (it.ttsEngine == config.ttsEngine && it.ttsProviderId == config.ttsProviderId &&
                                    it.ttsFollowProvider == config.ttsFollowProvider
                                ) {
                                    SpeechModelPicker.applyToTts(it, modelId)
                                } else {
                                    it
                                }
                            }
                        }
                    },
                    onOpenProviders = onOpenProviderSettings,
                )
            }

            actionItem(
                key = "cloud_tts_check",
                title = stringResource(R.string.media_speech_check_playback),
                loading = checkingSpeech,
                enabled = !checkingSpeech,
                onClick = {
                    if (!checkingSpeech) {
                        checkingSpeech = true
                        speechCheckPassed = null
                        probeScope.launch {
                            try {
                                speechCheckPassed = resultOf {
                                    ttsManager.checkCloudConnection(probeConfig, ttsProviders, sample)
                                }.getOrNull() == true
                            } finally {
                                checkingSpeech = false
                            }
                        }
                    }
                },
            )
            speechCheckPassed?.let { passed ->
                content(key = "cloud_tts_check_result") {
                    Text(
                        text = stringResource(if (passed) R.string.media_speech_check_passed else R.string.media_speech_check_failed),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(MusePaddings.cardInner),
                        color = if (passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
            }
            actionItem(
                key = "cloud_tts_save_all",
                title = stringResource(R.string.settings_media_tts_save_connection),
                onClick = { saveVoiceConnection(voice.trim()) },
            )
        }
    }
}

@Composable
internal fun CloudVoiceSelectionSheet(
    title: String,
    voices: List<VoiceInfo>,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    MuseSelectionSheet(title = title, onDismissRequest = onDismiss) {
        val locale = LocalConfiguration.current.primaryLocale()
        voices.forEach { voice ->
            val nameRes = voice.localizedName?.takeIf { locale.language == "zh" || voice.id.isEmpty() }
            val voiceName = nameRes?.let { stringResource(it) } ?: voice.name
            MuseListItem(
                headlineContent = { Text(voiceName) },
                supportingContent = voice.description?.takeIf { it.isNotBlank() }?.let { description ->
                    {
                        Text(
                            description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                onClick = { onPick(voice.id) },
            )
        }
    }
}

@Composable
private fun ResponseFormatRow(current: String, onPicked: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    MuseDropdownAnchor(onOpen = { expanded = true }) { open ->
        MuseListItem(
            onClick = open,
            leadingContent = {
                Icon(
                    MuseIcons.template,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(MuseIconSizes.iconMedium),
                )
            },
            headlineContent = { Text(stringResource(R.string.settings_media_tts_response_format)) },
            supportingContent = { Text(current) },
            trailingContent = { Icon(MuseIcons.chevronDown, null) },
        )
        MuseDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            listOf("mp3", "opus", "aac", "flac", "wav").forEach { fmt ->
                MuseDropdownOption(
                    text = { Text(fmt) },
                    selected = fmt == current,
                    onClick = {
                        expanded = false
                        onPicked(fmt)
                    },
                )
            }
        }
    }
}

/** 高级参数草稿是否偏离已保存值:构造"草稿态 config"再整体比对,与供应商编辑页同一口径。 */
internal fun advancedTtsDraftDirty(
    config: MediaConfig,
    stability: Float,
    similarity: Float,
    emotion: String,
    speed: Float,
    responseFormat: String,
): Boolean = config.copy(
    ttsStability = stability,
    ttsSimilarityBoost = similarity,
    ttsEmotion = emotion.trim(),
    ttsCloudSpeed = speed,
    ttsResponseFormat = responseFormat,
) != config

/** 回退原因的文案资源(未知原因按「供应商未找到」处理,不在 UI 上暴露内部字符串)。 */
internal fun speechFollowFallbackReasonRes(reason: String?): Int = when (reason) {
    SpeechProviderResolver.REASON_PROVIDER_DISABLED -> R.string.settings_speech_follow_reason_provider_disabled
    SpeechProviderResolver.REASON_MODEL_MISSING -> R.string.settings_speech_follow_reason_model_missing
    SpeechProviderResolver.REASON_MODEL_CAPABILITY -> R.string.media_speech_model_capability_missing
    SpeechProviderResolver.REASON_CREDENTIALS_MISSING -> R.string.agent_route_credentials_missing
    else -> R.string.settings_speech_follow_reason_provider_missing
}

@Composable
private fun AdvancedTtsParamsSection(config: MediaConfig, settings: SettingsRepository, draft: AdvancedSpeechDraft) {
    val scope = rememberCoroutineScope()
    val savedToast = stringResource(R.string.settings_media_tts_saved)
    val saveFailed = stringResource(R.string.output_setting_save_failed)
    val engine = config.ttsEngine

    var stability by draft.stability
    var similarity by draft.similarity
    var emotion by draft.emotion
    var speed by draft.speed
    var responseFormat by draft.responseFormat

    CardGroup {
        if (engine == "elevenlabs") {
            content(key = "tts_stability") {
                SettingsSliderRow(
                    icon = MuseIcons.shield,
                    title = stringResource(R.string.settings_media_tts_stability),
                    value = stability,
                    valueRange = 0f..1f,
                    steps = 9,
                    valueText = "%.2f".format(stability),
                    onValueChange = { stability = it },
                )
            }
            content(key = "tts_similarity") {
                SettingsSliderRow(
                    icon = MuseIcons.waveSine,
                    title = stringResource(R.string.settings_media_tts_similarity),
                    value = similarity,
                    valueRange = 0f..1f,
                    steps = 9,
                    valueText = "%.2f".format(similarity),
                    onValueChange = { similarity = it },
                )
            }
        }

        if (engine == "minimax") {
            content(key = "tts_emotion") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MusePaddings.cardInner),
                ) {
                    MuseTextField(
                        value = emotion,
                        onValueChange = { emotion = it },
                        label = { Text(stringResource(R.string.settings_media_tts_emotion)) },
                        placeholder = { Text(stringResource(R.string.settings_media_tts_emotion_placeholder)) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                    )
                }
            }
        }

        if (supportsSpeed(engine)) {
            content(key = "tts_cloud_speed") {
                SettingsSliderRow(
                    icon = MuseIcons.play,
                    title = stringResource(R.string.settings_media_tts_cloud_speed),
                    value = speed,
                    valueRange = 0.25f..4.0f,
                    steps = 14,
                    valueText = "%.2fx".format(speed),
                    onValueChange = { speed = it },
                )
            }
        }

        if (supportsResponseFormat(engine)) {
            content(key = "tts_response_format") {
                ResponseFormatRow(current = responseFormat, onPicked = { responseFormat = it })
            }
        }

        actionItem(
            key = "tts_save_advanced",
            title = stringResource(R.string.settings_media_tts_save_advanced),
            onClick = {
                scope.launch {
                    resultOf {
                        settings.updateMediaConfig { current ->
                            check(current.ttsEngine == engine)
                            current.copy(
                                ttsStability = stability,
                                ttsSimilarityBoost = similarity,
                                ttsEmotion = emotion.trim(),
                                ttsCloudSpeed = speed,
                                ttsResponseFormat = responseFormat,
                            )
                        }
                    }.onSuccess { MuseToast.show(savedToast) }.onError { _, _ -> MuseToast.show(saveFailed) }
                }
            },
        )
    }
}

private fun supportsSpeed(engine: String): Boolean = engine in listOf("openai", "minimax", "dashscope", "groq", "step", "edge")

private fun supportsResponseFormat(engine: String): Boolean = engine in listOf("openai", "dashscope", "groq", "step", "edge")

private fun hasAdvancedParams(engine: String): Boolean = engine == "elevenlabs" || engine == "minimax" ||
    supportsSpeed(engine) || supportsResponseFormat(engine)

private fun LazyListScope.globalVoiceFrequencySection() {
    item(key = "media_voice_frequency") {
        val context = LocalContext.current
        val voiceStore = remember { VoiceReplyPolicyStore.of(context) }
        val snapshot by voiceStore.snapshot.collectAsStateWithLifecycle(initialValue = emptyMap())
        val autoBarSnapshot by voiceStore.autoVoiceBarSnapshot.collectAsStateWithLifecycle(initialValue = emptyMap())
        val scope = rememberCoroutineScope()
        GlobalVoiceFrequencySection(
            current = VoiceReplyFrequency.fromName(snapshot[VoiceReplyPolicyStore.GLOBAL_KEY]),
            autoVoiceBar = autoBarSnapshot[VoiceReplyPolicyStore.GLOBAL_KEY] == true,
            onSelect = { level -> scope.launch { voiceStore.setGlobal(level) } },
            onToggleAutoVoiceBar = { enabled -> scope.launch { voiceStore.setGlobalAutoVoiceBar(enabled) } },
        )
    }
}

@Composable
private fun GlobalVoiceFrequencySection(
    current: VoiceReplyFrequency,
    autoVoiceBar: Boolean,
    onSelect: (VoiceReplyFrequency) -> Unit,
    onToggleAutoVoiceBar: (Boolean) -> Unit,
) {
    val labels = mapOf(
        VoiceReplyFrequency.NEVER to stringResource(R.string.voice_reply_never),
        VoiceReplyFrequency.RARELY to stringResource(R.string.voice_reply_rarely),
        VoiceReplyFrequency.OFTEN to stringResource(R.string.voice_reply_often),
        VoiceReplyFrequency.ALWAYS to stringResource(R.string.voice_reply_always),
    )
    CardGroup(title = { Text(stringResource(R.string.voice_reply_global_section)) }) {
        content(key = "voice_freq_body") {
            Column(Modifier.padding(MusePaddings.cardInner)) {
                Text(
                    text = stringResource(R.string.voice_reply_global_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.selectableGroup()
                        .fillMaxWidth()
                        .padding(top = MuseSpacing.sm),
                    horizontalArrangement = Arrangement.spacedBy(MuseSpacing.sm),
                ) {
                    VoiceReplyFrequency.entries.forEach { level ->
                        MuseChip(
                            chipRole = MuseChipRole.RadioButton,
                            label = labels.getValue(level),
                            selected = level == current,
                            onClick = { if (level != current) onSelect(level) },
                        )
                    }
                }
            }
        }
        content(key = "voice_auto_bar_toggle") {
            SettingsSwitchRow(
                icon = MuseIcons.microphone,
                title = stringResource(R.string.voice_reply_auto_bar_title),
                checked = autoVoiceBar,
                onCheckedChange = onToggleAutoVoiceBar,
            )
        }
    }
}

internal class SpeechConnectionDraft(config: MediaConfig) {
    val apiKey = mutableStateOf(config.ttsApiKey)
    val voice = mutableStateOf(config.ttsVoice)
    val endpoint = mutableStateOf(config.ttsEndpoint)

    private var previous = config

    // Refresh untouched fields, but keep the user's input during an independent preference update.
    fun refresh(current: MediaConfig) {
        if (apiKey.value == previous.ttsApiKey) apiKey.value = current.ttsApiKey
        if (voice.value == previous.ttsVoice) voice.value = current.ttsVoice
        if (endpoint.value == previous.ttsEndpoint) endpoint.value = current.ttsEndpoint
        previous = current
    }

    fun dirty(current: MediaConfig) = current.ttsEngine != "system" &&
        (
            apiKey.value.trim() != current.ttsApiKey || voice.value.trim() != current.ttsVoice ||
                endpoint.value.trim() != current.ttsEndpoint
            )
}

internal class AdvancedSpeechDraft(config: MediaConfig) {
    val stability = mutableStateOf(config.ttsStability)
    val similarity = mutableStateOf(config.ttsSimilarityBoost)
    val emotion = mutableStateOf(config.ttsEmotion)
    val speed = mutableStateOf(config.ttsCloudSpeed)
    val responseFormat = mutableStateOf(config.ttsResponseFormat.ifBlank { "mp3" })

    private var previous = config

    fun refresh(current: MediaConfig) {
        if (stability.value == previous.ttsStability) stability.value = current.ttsStability
        if (similarity.value == previous.ttsSimilarityBoost) similarity.value = current.ttsSimilarityBoost
        if (emotion.value == previous.ttsEmotion) emotion.value = current.ttsEmotion
        if (speed.value == previous.ttsCloudSpeed) speed.value = current.ttsCloudSpeed
        if (responseFormat.value == previous.ttsResponseFormat.ifBlank { "mp3" }) {
            responseFormat.value = current.ttsResponseFormat.ifBlank { "mp3" }
        }
        previous = current
    }

    fun dirty(current: MediaConfig) = hasAdvancedParams(current.ttsEngine) &&
        advancedTtsDraftDirty(current, stability.value, similarity.value, emotion.value, speed.value, responseFormat.value)
}

@Composable
internal fun rememberSystemVoices(manager: TtsManager): List<android.speech.tts.Voice> {
    val ready by manager.isReady.collectAsStateWithLifecycle()
    var voices by remember(manager, ready) {
        mutableStateOf(if (ready) manager.getAvailableVoices() else emptyList())
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (ready) voices = manager.getAvailableVoices()
    }
    return voices
}

internal fun io.zer0.muse.ui.common.surface.CardGroupScope.speechControlRows(
    config: MediaConfig,
    settings: SettingsRepository,
) {
    content(key = "tts_rate") {
        SettingsSliderRow(
            icon = MuseIcons.microphone,
            title = stringResource(R.string.settings_media_speech_rate),
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.SpeechRate),
            value = config.ttsSpeechRate,
            valueRange = 0.5f..2.0f,
            steps = 14,
            valueText = "%.1fx".format(config.ttsSpeechRate),
            onValueChange = { settings.saveSpeechControls(rate = it) },
        )
    }
    content(key = "tts_pitch") {
        SettingsSliderRow(
            icon = MuseIcons.microphone,
            title = stringResource(R.string.settings_media_pitch),
            modifier = Modifier.settingsSearchTarget(SettingsSearchFocus.Pitch),
            value = config.ttsPitch,
            valueRange = 0.5f..2.0f,
            steps = 14,
            valueText = "%.1fx".format(config.ttsPitch),
            onValueChange = { settings.saveSpeechControls(pitch = it) },
        )
    }
}
