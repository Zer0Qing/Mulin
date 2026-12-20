@file:Suppress("FunctionNaming", "LongMethod", "LongParameterList", "TooManyFunctions")

package io.zer0.muse.ui.speech

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.speech.tts.Voice
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.asr.ASRState
import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.asr.StreamingAsrCoordinator
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SpeechProviderResolver
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.withResolvedEndpoint
import io.zer0.muse.ui.chat.ChatUiState
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.chat.effectiveChatSessionId
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.form.MuseSelectionSheet
import io.zer0.muse.ui.common.form.MuseTactileButton
import io.zer0.muse.ui.common.form.MuseTextField
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.common.media.AssistantAvatar
import io.zer0.muse.ui.common.safeFraction
import io.zer0.muse.ui.common.state.MuseSpinner
import io.zer0.muse.ui.theme.MuseAlpha
import io.zer0.muse.ui.theme.MuseAnimation
import io.zer0.muse.ui.theme.MuseAvatarSize
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseMotion
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseShapes
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.bodyLargeStrong
import io.zer0.muse.ui.theme.semiLarge
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private class ChatViewModelVoiceConversationBridge(
    private val viewModel: ChatViewModel,
    private val origin: VoiceConversationOrigin,
    stateScope: CoroutineScope,
) : VoiceConversationBridge {
    val assistant = viewModel.state.map { it.currentAssistant }
        .stateIn(stateScope, SharingStarted.Eagerly, viewModel.state.value.currentAssistant)

    override val assistantName: StateFlow<String> = viewModel.state
        .map { it.currentAssistant?.name.orEmpty() }
        .stateIn(stateScope, SharingStarted.Eagerly, viewModel.state.value.currentAssistant?.name.orEmpty())

    override val isCurrent: StateFlow<Boolean> = viewModel.state
        .map { !it.isSwitchingSession && voiceConversationMatches(it, origin) }
        .stateIn(stateScope, SharingStarted.Eagerly, isCurrentSession())

    override val isGenerating: StateFlow<Boolean> = viewModel.state
        .map { it.isStreaming }
        .stateIn(stateScope, SharingStarted.Eagerly, viewModel.state.value.isStreaming)

    override val messages = viewModel.messages

    override fun isCurrentSession(): Boolean = viewModel.state.value.let { !it.isSwitchingSession && voiceConversationMatches(it, origin) }
    override fun isGeneratingReply(): Boolean = viewModel.state.value.isStreaming

    override fun handleInquiry(text: String): Boolean = viewModel.handleVoiceInquiry(origin, text)

    override fun sendVoiceUtterance(text: String): String? = viewModel.sendVoiceTurn(origin, text)

    override fun stopGeneration(replyId: String) {
        if (isCurrentSession()) viewModel.stopVoiceTurn(origin, replyId)
    }
}

internal fun voiceConversationMatches(state: ChatUiState, origin: VoiceConversationOrigin): Boolean =
    !ProcessWriteGate.restoring && ProcessWriteGate.generation == origin.restoreGeneration &&
        effectiveChatSessionId(state) == origin.sessionId && (state.currentAssistant?.id ?: "default") == origin.assistantId

/** 真实录音链路到语音 ASR 端口的适配器。 */
private class AndroidVoiceConversationAsr(
    context: Context,
    scope: CoroutineScope,
    configProvider: () -> AsrConfig,
) : VoiceConversationAsr {
    private val coordinator = StreamingAsrCoordinator(
        context = context,
        coroutineScope = scope,
        configProvider = configProvider,
        inputProvider = { "" },
        updateInput = { _ -> },
    )

    override val state: StateFlow<ASRState> = coordinator.state

    override fun shouldUseApiRecording(): Boolean = coordinator.shouldUseApiRecording()

    override fun startListening(onTranscript: (String) -> Unit): Boolean = coordinator.startVoiceConversationListening(onTranscript)

    override fun stopListening() {
        coordinator.stopVoiceConversationListening()
    }

    override fun cancelListening() {
        coordinator.cancelVoiceConversationListening()
    }
}

/** 真实 TTS 管理器到语音 TTS 端口的适配器。 */
private class TtsVoiceConversationTts(
    private val manager: TtsManager,
) : VoiceConversationTts {
    override val playbackState: StateFlow<PlaybackState> = manager.playbackState

    override fun speak(text: String, utteranceId: String): Boolean = manager.speak(text, utteranceId)

    override fun stop(utteranceId: String) = manager.stopUtterance(utteranceId)
}

/**
 * 兼容旧调用的完整语音对话模式。内部转换为通用桥接，页面逻辑只保留一份。
 */
@Composable
internal fun VoiceConversationMode(onClose: () -> Unit, viewModel: ChatViewModel, origin: VoiceConversationOrigin) {
    val scope = rememberCoroutineScope()
    val bridge = remember(viewModel, origin, scope) { ChatViewModelVoiceConversationBridge(viewModel, origin, scope) }
    val assistant by bridge.assistant.collectAsStateWithLifecycle()
    VoiceConversationMode(onClose = onClose, bridge = bridge, assistant = assistant)
}

/**
 * 完整语音对话模式(全屏覆盖式)。
 *
 * @param onClose 用户点击关闭按钮(X)时回调
 * @param bridge 会话桥接:负责接收识别文本、暴露生成状态与最新回复
 */
@Composable
private fun VoiceConversationMode(onClose: () -> Unit, bridge: VoiceConversationBridge, assistant: AssistantEntity?) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val settingsRepository: SettingsRepository = koinInject()
    val ttsManager: TtsManager = koinInject()

    val savedAsrConfig by settingsRepository.asrConfigFlow.collectAsStateWithLifecycle(initialValue = null)
    val asrConfig = savedAsrConfig ?: AsrConfig()
    val providers by settingsRepository.providersFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val mediaConfig by settingsRepository.mediaConfigFlow.collectAsStateWithLifecycle(initialValue = MediaConfig())
    val resolvedAsrConfig = remember(asrConfig, providers) {
        asrConfig.withResolvedEndpoint(SpeechProviderResolver.resolveAsr(asrConfig, providers))
    }
    val configState = rememberUpdatedState(resolvedAsrConfig)
    val system = resolvedAsrConfig.provider == AsrProviderType.SYSTEM
    val notice = rememberSystemSpeechNotice()
    val inline = rememberInlineSpeech { system && bridge.isCurrentSession() }
    val external = rememberSpeechActivity(stringResource(R.string.speech_speak_prompt)) {
        view.hasWindowFocus() && bridge.isCurrentSession()
    }
    val recognitionMode = stringResource(
        when (resolvedAsrConfig.provider) {
            AsrProviderType.SYSTEM -> R.string.agent_steer_voice_system
            AsrProviderType.DASHSCOPE_FILE -> R.string.voice_conversation_recognition_setup
            AsrProviderType.LOCAL_SENSEVOICE -> R.string.voice_conversation_recognition_local
            AsrProviderType.DASHSCOPE, AsrProviderType.STEP, AsrProviderType.OPENAI_WHISPER,
            AsrProviderType.OPENAI_REALTIME, AsrProviderType.AGNES,
            -> R.string.voice_conversation_recognition_cloud
        },
    )
    val asr: VoiceConversationAsr = remember(context, scope, system, inline, external) {
        when {
            !system -> AndroidVoiceConversationAsr(context, scope) { configState.value }
            hasRecognitionService(context) -> inline
            else -> external
        }
    }
    val tts = remember(ttsManager) { TtsVoiceConversationTts(ttsManager) }
    val unavailableMessage = stringResource(if (system) R.string.asr_system_unavailable else R.string.err_chat_voice_no_asr)
    val retryHint = stringResource(R.string.voice_conversation_retry_hint)
    val sendFailed = stringResource(R.string.voice_conversation_send_failed)
    val replyFailed = stringResource(R.string.voice_conversation_reply_failed)
    val playbackFailed = stringResource(R.string.voice_conversation_playback_failed)
    val controller = remember(bridge, asr, tts, unavailableMessage, retryHint, sendFailed, replyFailed, playbackFailed) {
        VoiceConversationController(
            bridge = bridge,
            asr = asr,
            tts = tts,
            unavailableMessage = unavailableMessage,
            retryHint = retryHint,
            sendFailedHint = sendFailed,
            replyFailedHint = replyFailed,
            playbackFailedHint = playbackFailed,
            scope = scope,
        )
    }

    val conversationState by controller.state.collectAsStateWithLifecycle()
    val transcript by controller.transcript.collectAsStateWithLifecycle()
    val aiReply by controller.aiReply.collectAsStateWithLifecycle()
    val hint by controller.hint.collectAsStateWithLifecycle()
    val finishing by controller.finishing.collectAsStateWithLifecycle()
    val polished by controller.polished.collectAsStateWithLifecycle()
    val spokenCut by controller.spokenCut.collectAsStateWithLifecycle()
    val isCurrent by bridge.isCurrent.collectAsStateWithLifecycle()
    val asrState by controller.asrState.collectAsStateWithLifecycle()
    val playbackState by controller.playbackState.collectAsStateWithLifecycle()
    val assistantName by bridge.assistantName.collectAsStateWithLifecycle()
    val fallbackAssistantName = stringResource(R.string.assistant_default_title)

    val isRecording = conversationState == VoiceConversationState.LISTENING && asrState.isRecording

    var showVoicePicker by remember { mutableStateOf(false) }
    var permissionOwner by remember { mutableStateOf<VoiceConversationController?>(null) }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        val requestedBy = permissionOwner
        permissionOwner = null
        if (requestedBy === controller && bridge.isCurrentSession()) {
            if (granted && !system) {
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) controller.startConversation()
            } else {
                MuseToast.show(context.getString(if (granted) R.string.chat_mic_permission_granted else R.string.chat_err_mic_permission))
            }
        }
    }

    fun foreground() = lifecycle.currentState == Lifecycle.State.RESUMED && view.hasWindowFocus() && bridge.isCurrentSession()

    val handleMainButton: () -> Unit = handle@{
        if (!foreground()) return@handle
        val starting = conversationState == VoiceConversationState.IDLE || conversationState == VoiceConversationState.REVIEW
        if (starting && savedAsrConfig == null) {
            MuseToast.show(context.getString(R.string.chat_voice_not_ready))
            return@handle
        }
        if (starting && system && asr.shouldUseApiRecording() && !notice()) return@handle
        if (starting && asr !== external && asr.shouldUseApiRecording() && ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            permissionOwner = controller
            if (!micPermissionLauncher.launchSafely(Manifest.permission.RECORD_AUDIO, context)) permissionOwner = null
        } else {
            controller.toggleConversation()
        }
    }

    val handleClose: () -> Unit = {
        controller.stopConversation()
        onClose()
    }

    BackHandler(onBack = handleClose)
    LaunchedEffect(isCurrent) {
        if (!isCurrent) handleClose()
    }
    SpeechFocusEffect {
        if (asr === inline && controller.state.value == VoiceConversationState.LISTENING) controller.pauseConversation()
    }
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && !external.outstanding) controller.pauseConversation()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            controller.stopConversation()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent()
                }
            }
            .background(MaterialTheme.colorScheme.surface),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.contentGap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.voice_conversation_open),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f).semantics { heading() },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                MuseTactileButton(
                    icon = MuseIcons.volume,
                    onClick = { showVoicePicker = true },
                    contentDescription = stringResource(R.string.voice_conversation_change_voice),
                    enabled = conversationState != VoiceConversationState.LISTENING,
                )
                MuseTactileButton(
                    icon = MuseIcons.x,
                    onClick = handleClose,
                    contentDescription = stringResource(R.string.voice_conversation_close_cd),
                    tint = MaterialTheme.colorScheme.onSurface,
                    size = MuseIconSizes.touchTarget,
                    iconSize = MuseIconSizes.icon,
                )
            }

            val scroll = rememberScrollState()
            LaunchedEffect(conversationState) { scroll.scrollTo(0) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(scroll)
                    .padding(horizontal = MusePaddings.screen, vertical = MusePaddings.sectionGap),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap, Alignment.CenterVertically),
            ) {
                VoicePortrait(assistant, compact = conversationState == VoiceConversationState.REVIEW)
                Text(
                    text = assistantName.ifBlank { fallbackAssistantName },
                    style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                VoiceConversationStatusPanel(
                    state = conversationState,
                    transcript = transcript,
                    aiReply = aiReply,
                    hint = hint,
                    recognitionMode = recognitionMode,
                    finishing = finishing,
                    onTranscriptChange = controller::updateTranscript,
                    onPolish = controller::polishTranscript,
                    onRestoreRaw = controller::restoreRawTranscript,
                    polished = polished,
                    spokenCut = spokenCut,
                    onRecordMore = handleMainButton,
                    onSend = { if (foreground()) controller.sendDraft() },
                    amplitudes = asrState.amplitudes,
                    playback = playbackState,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (conversationState != VoiceConversationState.REVIEW) {
                VoiceConversationMainButton(
                    state = conversationState,
                    isRecording = isRecording,
                    finishing = finishing,
                    onClick = handleMainButton,
                    modifier = Modifier.padding(vertical = MusePaddings.sectionGap),
                )
            }
        }
    }

    if (showVoicePicker) {
        MuseSelectionSheet(
            title = stringResource(R.string.voice_conversation_pick_voice_title),
            onDismissRequest = { showVoicePicker = false },
        ) {
            VoicePickerContent(
                voices = ttsManager.getAvailableVoices(),
                currentVoiceName = mediaConfig.ttsVoiceName,
                onSelect = { name ->
                    val newConfig = mediaConfig.copy(ttsVoiceName = name)
                    ttsManager.applyConfig(newConfig)
                    scope.launch {
                        runCatching { settingsRepository.updateMediaConfig { it.copy(ttsVoiceName = name) } }
                            .onFailure { Logger.w("VoiceConversation", "保存语音选择失败: ${it.javaClass.simpleName}") }
                    }
                    showVoicePicker = false
                },
            )
        }
    }
}

@Composable
private fun VoicePortrait(assistant: AssistantEntity?, compact: Boolean) {
    val size = if (compact) MuseAvatarSize.detail else MuseAvatarSize.preview
    if (assistant == null || assistant.avatarImageUrl.isBlank()) {
        Image(
            painter = painterResource(R.drawable.mulin_icon_xiaomu_silhouette_monochrome),
            contentDescription = null,
            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface),
            modifier = Modifier.size(size).clip(CircleShape),
        )
    } else {
        AssistantAvatar(assistant, Modifier.clearAndSetSemantics {}, avatarSize = size, fallbackToAssistantPortrait = true)
    }
}

@Composable
private fun VoiceConversationMainButton(
    state: VoiceConversationState,
    isRecording: Boolean,
    finishing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    val mainButtonSize = MuseSpacing.xxxl * 2f + MuseSpacing.md
    val mainIconSize = MuseIconSizes.icon

    val pulseScale = if (state == VoiceConversationState.LISTENING && isRecording && !MuseMotion.isReducedMotion()) {
        val transition = rememberInfiniteTransition(label = "voiceMainPulse")
        val animatedScale by transition.animateFloat(
            initialValue = 1f,
            targetValue = 1.1f,
            animationSpec = infiniteRepeatable(
                animation = MuseMotion.tween(MuseAnimation.LOOP_SLOW_MS, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "voiceMainPulseScale",
        )
        animatedScale
    } else {
        1f
    }

    val mainButtonInteraction = remember { MutableInteractionSource() }
    val isMainPressed by mainButtonInteraction.collectIsPressedAsState()
    val pressScale by animateFloatAsState(
        targetValue = if (isMainPressed) 0.96f else 1f,
        animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
        label = "voiceMainPress",
    )

    val stateCd = if (finishing) stringResource(R.string.voice_conversation_finishing) else stateAccessibilityLabel(state, isRecording)
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(mainButtonSize)
                .scale(pulseScale * pressScale)
                .clip(CircleShape)
                .background(primary)
                .clickable(
                    role = Role.Button,
                    enabled = !finishing,
                    interactionSource = mainButtonInteraction,
                    indication = null,
                    onClick = onClick,
                )
                .semantics { contentDescription = stateCd },
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                VoiceConversationState.IDLE, VoiceConversationState.REVIEW -> Icon(
                    imageVector = MuseIcons.microphone,
                    contentDescription = null,
                    tint = onPrimary,
                    modifier = Modifier.size(mainIconSize),
                )
                VoiceConversationState.LISTENING -> Icon(
                    imageVector = if (isRecording) MuseIcons.stop else MuseIcons.microphone,
                    contentDescription = null,
                    tint = onPrimary,
                    modifier = Modifier.size(mainIconSize),
                )
                VoiceConversationState.THINKING -> MuseSpinner(
                    size = mainIconSize,
                    strokeWidth = MuseSpacing.xs,
                    color = onPrimary,
                )
                VoiceConversationState.SPEAKING -> Icon(
                    imageVector = MuseIcons.volume,
                    contentDescription = null,
                    tint = onPrimary,
                    modifier = Modifier.size(mainIconSize),
                )
            }
        }
        Spacer(Modifier.height(MusePaddings.contentGap))
        Text(
            text = if (finishing) stringResource(R.string.voice_conversation_finishing) else stateStatusLabel(state, isRecording),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * 状态面板:IDLE 显示提示、LISTENING 显示转写、THINKING 显示加载、SPEAKING 显示 AI 回复与进度。
 */
@Composable
private fun VoiceConversationStatusPanel(
    state: VoiceConversationState,
    transcript: String,
    aiReply: String,
    hint: String?,
    recognitionMode: String,
    finishing: Boolean,
    onTranscriptChange: (String) -> Unit,
    onPolish: () -> Unit,
    onRestoreRaw: () -> Unit,
    polished: Boolean,
    spokenCut: SpokenCut?,
    onRecordMore: () -> Unit,
    onSend: () -> Unit,
    amplitudes: List<Float>,
    playback: PlaybackState,
    modifier: Modifier = Modifier,
) {
    val content = MaterialTheme.colorScheme.onSurface
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        when (state) {
            VoiceConversationState.IDLE -> {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    spokenCut?.let { cut ->
                        Text(
                            text = stringResource(
                                R.string.voice_conversation_spoken_until,
                                (cut.spokenMs / 1000).coerceAtLeast(0L).toInt(),
                                (cut.totalMs / 1000).coerceAtLeast(0L).toInt(),
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = secondary,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(MusePaddings.contentGap))
                    }
                    if (!hint.isNullOrBlank()) {
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodySmall,
                            color = content,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(MusePaddings.contentGap))
                    }
                    Text(
                        text = recognitionMode,
                        style = MaterialTheme.typography.bodySmall,
                        color = secondary,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(MusePaddings.contentGap))
                    Text(
                        text = stringResource(R.string.voice_conversation_idle_tap_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = content,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            VoiceConversationState.LISTENING -> {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (!hint.isNullOrBlank()) {
                        Text(
                            text = hint,
                            style = MaterialTheme.typography.bodyLarge,
                            color = content,
                            textAlign = TextAlign.Center,
                        )
                        Spacer(Modifier.height(MusePaddings.contentGap))
                    }
                    if (!finishing) {
                        Text(
                            text = stringResource(R.string.voice_conversation_listening_finish_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = secondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                    Spacer(Modifier.height(MusePaddings.contentGap))
                    if (amplitudes.isNotEmpty()) {
                        ListeningWaveform(amplitudes = amplitudes)
                        Spacer(Modifier.height(MusePaddings.contentGap))
                    }
                    if (transcript.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            shape = MuseShapes.semiLarge,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = transcript,
                                style = MaterialTheme.typography.bodyLarge,
                                color = content,
                                modifier = Modifier.padding(MusePaddings.cardInner),
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                }
            }
            VoiceConversationState.REVIEW -> {
                Column(verticalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                    MuseTextField(
                        value = transcript,
                        onValueChange = onTranscriptChange,
                        label = { Text(stringResource(R.string.voice_conversation_transcript)) },
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (hint != null) {
                        Text(hint, style = MaterialTheme.typography.bodySmall, color = content)
                    }
                    Text(recognitionMode, style = MaterialTheme.typography.bodySmall, color = secondary)
                    if (polished) {
                        Text(
                            text = stringResource(R.string.voice_conversation_polished_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = secondary,
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MusePaddings.contentGap)) {
                        MuseCapsuleButton(
                            text = stringResource(
                                if (polished) R.string.voice_conversation_restore_raw else R.string.voice_conversation_polish,
                            ),
                            onClick = if (polished) onRestoreRaw else onPolish,
                            enabled = transcript.isNotBlank(),
                            modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget),
                            variant = IosCapsuleButtonVariant.Text,
                            labelMaxLines = 3,
                        )
                        MuseCapsuleButton(
                            text = stringResource(R.string.voice_conversation_record_more),
                            onClick = onRecordMore,
                            modifier = Modifier.weight(1f).heightIn(min = MuseIconSizes.touchTarget),
                            variant = IosCapsuleButtonVariant.Text,
                            labelMaxLines = 3,
                        )
                    }
                    MuseCapsuleButton(
                        text = stringResource(R.string.action_send),
                        onClick = onSend,
                        enabled = transcript.isNotBlank(),
                        modifier = Modifier.heightIn(min = MuseIconSizes.touchTarget),
                    )
                }
            }
            VoiceConversationState.THINKING -> Unit
            VoiceConversationState.SPEAKING -> {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    if (aiReply.isNotBlank()) {
                        Surface(
                            color = MaterialTheme.colorScheme.background,
                            shape = MuseShapes.semiLarge,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = aiReply,
                                style = MaterialTheme.typography.bodyMedium,
                                color = content,
                                modifier = Modifier.padding(MusePaddings.cardInner),
                                textAlign = TextAlign.Start,
                            )
                        }
                    }
                    if (playback.totalChunks > 0) {
                        Spacer(Modifier.height(MusePaddings.contentGap))
                        val progress = if (playback.durationMs > 0) {
                            (playback.positionMs.toFloat() / playback.durationMs).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                        val progressLabel = if (playback.totalChunks > 1) {
                            "${playback.currentChunkIndex + 1}/${playback.totalChunks}"
                        } else {
                            "${(progress * 100).toInt()}%"
                        }
                        Text(
                            text = progressLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = secondary,
                        )
                    }
                }
            }
        }
    }
}

/** LISTENING 状态下的波形动画(把最近振幅历史渲染成竖条)。 */
@Composable
private fun ListeningWaveform(amplitudes: List<Float>) {
    val content = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier.height(MuseSpacing.xxl + MuseSpacing.xs),
        horizontalArrangement = Arrangement.spacedBy(MuseSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        amplitudes.forEach { amp ->
            val fraction = amp.safeFraction(min = 0.05f, fallback = 0.05f)
            val animatedHeight by animateFloatAsState(
                targetValue = fraction,
                animationSpec = MuseMotion.tween(MuseAnimation.FAST_MS),
                label = "voiceWave",
            )
            Box(
                modifier = Modifier
                    .width(MuseIconSizes.waveformBarWidth)
                    .fillMaxHeight(animatedHeight)
                    .clip(CircleShape)
                    .background(content.copy(alpha = MuseAlpha.titleMuted)),
            )
        }
    }
}

/** 切换语音 Bottom Sheet 内容:列出系统 TTS 可用声音,点击即切换。 */
@Composable
private fun VoicePickerContent(voices: List<Voice>, currentVoiceName: String, onSelect: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = MusePaddings.sectionGap),
    ) {
        if (voices.isEmpty()) {
            Text(
                text = stringResource(R.string.voice_conversation_no_voices),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = MusePaddings.sectionGap),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = MusePaddings.maxToolSheetListHeight),
            ) {
                items(voices, key = { it.name }) { voice ->
                    val isSelected = voice.name == currentVoiceName
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(voice.name) }
                            .padding(vertical = MusePaddings.contentGap),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = voice.name,
                                style = if (isSelected) {
                                    MaterialTheme.typography.bodyLargeStrong
                                } else {
                                    MaterialTheme.typography.bodyLarge
                                },
                                color = if (isSelected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                            )
                            Text(
                                text = voice.locale?.displayName.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (isSelected) {
                            Icon(
                                imageVector = MuseIcons.check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(MuseIconSizes.iconSmall),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 结束录音后先检查转写，只有明确发送才提交。 */
@Composable
private fun stateAccessibilityLabel(state: VoiceConversationState, isRecording: Boolean): String = when (state) {
    VoiceConversationState.IDLE -> stringResource(R.string.voice_conversation_cd_idle)
    VoiceConversationState.LISTENING -> if (isRecording) {
        stringResource(R.string.voice_conversation_cd_listening)
    } else {
        stringResource(R.string.voice_conversation_cd_listening_waiting)
    }
    VoiceConversationState.REVIEW -> stringResource(R.string.voice_conversation_record_more)
    VoiceConversationState.THINKING -> stringResource(R.string.voice_conversation_cd_thinking)
    VoiceConversationState.SPEAKING -> stringResource(R.string.voice_conversation_cd_speaking)
}

/** 主按钮下方状态文本。 */
@Composable
private fun stateStatusLabel(state: VoiceConversationState, isRecording: Boolean): String = when (state) {
    VoiceConversationState.IDLE -> stringResource(R.string.voice_conversation_state_idle)
    VoiceConversationState.LISTENING -> if (isRecording) {
        stringResource(R.string.voice_conversation_state_listening)
    } else {
        stringResource(R.string.voice_conversation_state_listening_idle)
    }
    VoiceConversationState.REVIEW -> stringResource(R.string.voice_conversation_transcript)
    VoiceConversationState.THINKING -> stringResource(R.string.voice_conversation_state_thinking)
    VoiceConversationState.SPEAKING -> stringResource(R.string.voice_conversation_state_speaking)
}
