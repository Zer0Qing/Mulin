package io.zer0.muse.ui.speech

import io.zer0.ai.core.MessageRole
import io.zer0.muse.asr.ASRState
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.asr.StreamingAsrCoordinator
import io.zer0.muse.ui.chat.adaptiveSpeakingWatchdogMs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

enum class VoiceConversationState { IDLE, LISTENING, REVIEW, THINKING, SPEAKING }

/**
 * 打断时的已播报位置：未播部分不算已听到，界面只标出真正说出口的时长。
 */
data class SpokenCut(val spokenMs: Long, val totalMs: Long)

/**
 * H38 实验开关：停顿时预想，句尾确认后再出声。默认关闭，低电量与高费用时强制关闭。
 */
data class VoiceSpeculationConfig(
    val enabled: Boolean = false,
    val lowBattery: Boolean = false,
    val highCost: Boolean = false,
) {
    val active: Boolean get() = enabled && !lowBattery && !highCost
}

/** 句尾否定或撤回时，预想中的那一句必须整句丢弃，不发消息也不播旧答案。 */
internal fun isSpeculativeCancellation(text: String): Boolean =
    io.zer0.muse.chat.VoiceDraftCancellation.isSpeculativeCancellation(text)

/**
 * 轻量文本整理：只收拢多余空白并补句末标点，不改写任何字词。
 * 结果仍要经 [resolveTranscriptPostProcess] 校验，数字、代码与英文专名被改动时回退原稿。
 */
internal fun polishTranscriptLight(text: String): String {
    val collapsed = text.trim().replace(Regex("\\s+"), " ")
    if (collapsed.isEmpty()) return collapsed
    val hasTerminal = collapsed.last() in "。！？.!?;；"
    val cjk = collapsed.any { it.code in 0x4E00..0x9FFF }
    return if (!hasTerminal && cjk) "$collapsed。" else collapsed
}

internal interface VoiceConversationAsr {
    val state: StateFlow<ASRState>
    fun shouldUseApiRecording(): Boolean
    fun startListening(onTranscript: (String) -> Unit): Boolean
    fun stopListening()
    fun cancelListening()
}

internal interface VoiceConversationTts {
    val playbackState: StateFlow<PlaybackState>
    fun speak(text: String, utteranceId: String): Boolean
    fun stop(utteranceId: String)
}

@Suppress("TooManyFunctions")
internal class VoiceConversationController(
    private val bridge: VoiceConversationBridge,
    private val asr: VoiceConversationAsr,
    private val tts: VoiceConversationTts,
    private val unavailableMessage: String,
    private val retryHint: String,
    private val sendFailedHint: String,
    private val replyFailedHint: String,
    private val playbackFailedHint: String,
    private val scope: CoroutineScope,
    private val speculation: VoiceSpeculationConfig = VoiceSpeculationConfig(),
) {
    private val _state = MutableStateFlow(VoiceConversationState.IDLE)
    val state = _state.asStateFlow()
    private val _transcript = MutableStateFlow("")
    val transcript = _transcript.asStateFlow()
    private val _aiReply = MutableStateFlow("")
    val aiReply = _aiReply.asStateFlow()
    private val _hint = MutableStateFlow<String?>(null)
    val hint = _hint.asStateFlow()
    private val _finishing = MutableStateFlow(false)
    val finishing = _finishing.asStateFlow()
    /** 润色前的可编辑原稿，用于「还原原稿」。 */
    private val _rawTranscript = MutableStateFlow("")
    val rawTranscript = _rawTranscript.asStateFlow()
    private val _polished = MutableStateFlow(false)
    val polished = _polished.asStateFlow()
    /** 最近一次被打断时真正播出的位置。 */
    private val _spokenCut = MutableStateFlow<SpokenCut?>(null)
    val spokenCut = _spokenCut.asStateFlow()
    val asrState = asr.state
    val playbackState = tts.playbackState

    private var observeJob: Job? = null
    private var deadline: Job? = null
    private var captureGeneration = 0L
    private var baseDraft = ""
    private var segmentText = ""
    private var sawRecording = false
    private var replyId: String? = null
    private var spokenUtteranceId: String? = null
    private var heardOwnPlayback = false

    fun startConversation(): Boolean {
        if (_state.value != VoiceConversationState.IDLE && _state.value != VoiceConversationState.REVIEW) return false
        if (!bridge.isCurrentSession() || bridge.isGeneratingReply()) return false
        if (!asr.shouldUseApiRecording()) {
            _hint.value = unavailableMessage
            return false
        }
        if (playbackState.value.isActive) return false

        baseDraft = _transcript.value
        segmentText = ""
        sawRecording = false
        _finishing.value = false
        _hint.value = null
        _aiReply.value = ""
        _spokenCut.value = null
        _state.value = VoiceConversationState.LISTENING
        val generation = ++captureGeneration
        val started = asr.startListening { incoming ->
            scope.launch {
                if (generation == captureGeneration && bridge.isCurrentSession()) {
                    saveSegment(incoming)
                }
            }
        }
        if (!started) {
            finishCapture(asrState.value.errorMessage ?: retryHint)
            return false
        }
        armCaptureDeadline()
        observe()
        return true
    }

    fun toggleConversation() {
        when (_state.value) {
            VoiceConversationState.IDLE, VoiceConversationState.REVIEW -> startConversation()
            VoiceConversationState.LISTENING -> finishListening()
            VoiceConversationState.THINKING, VoiceConversationState.SPEAKING -> interruptConversation()
        }
    }

    fun updateTranscript(value: String) {
        if (_state.value == VoiceConversationState.REVIEW) {
            _transcript.value = value
            _polished.value = false
        }
    }

    /**
     * 把可选文本整理（润色）结果并入可编辑原稿。
     * 原稿中的数字、代码和英文专名被改写时拒绝采用，原稿保持可编辑、可还原。
     */
    fun applyPolishedText(polishedText: String?) {
        if (_state.value != VoiceConversationState.REVIEW) return
        val raw = _rawTranscript.value.ifBlank { _transcript.value }
        val result = resolveTranscriptPostProcess(raw, polishedText, null)
        _transcript.value = result.visibleText
        _polished.value = result.usedPostProcessedText
    }

    /** 还原到润色前的原稿。 */
    fun restoreRawTranscript() {
        if (_state.value != VoiceConversationState.REVIEW) return
        val raw = _rawTranscript.value
        if (raw.isNotEmpty()) _transcript.value = raw
        _polished.value = false
    }

    /** 用户主动要求轻量整理：只收拢空白与补句末标点，原稿保留供还原。 */
    fun polishTranscript() {
        if (_state.value != VoiceConversationState.REVIEW) return
        val raw = _rawTranscript.value.ifBlank { _transcript.value }
        applyPolishedText(polishTranscriptLight(raw))
    }

    fun sendDraft() {
        if (_state.value != VoiceConversationState.REVIEW || !bridge.isCurrentSession()) return
        val text = _transcript.value.trim()
        if (text.isEmpty()) return
        if (bridge.handleInquiry(text)) {
            _transcript.value = ""
            _rawTranscript.value = ""
            _polished.value = false
            _hint.value = null
            _state.value = VoiceConversationState.IDLE
            return
        }
        val reply = bridge.sendVoiceUtterance(text)
        if (reply == null) {
            _hint.value = sendFailedHint
            return
        }
        replyId = reply
        _transcript.value = ""
        _rawTranscript.value = ""
        _polished.value = false
        _hint.value = null
        _state.value = VoiceConversationState.THINKING
        observe()
    }

    fun pauseConversation() {
        if (_state.value == VoiceConversationState.LISTENING) {
            finishCapture()
            return
        }
        if (_state.value == VoiceConversationState.THINKING || _state.value == VoiceConversationState.SPEAKING) {
            interruptConversation(stopGeneration = false)
        }
    }

    fun stopConversation() {
        interruptConversation(stopGeneration = false)
        observeJob?.cancel()
        observeJob = null
        _transcript.value = ""
    }

    private fun interruptConversation(stopGeneration: Boolean = true) {
        deadline?.cancel()
        val activeReply = replyId
        replyId = null
        val utterance = spokenUtteranceId
        spokenUtteranceId = null
        val wasListening = _state.value == VoiceConversationState.LISTENING
        val wasSpeaking = _state.value == VoiceConversationState.SPEAKING
        if (wasSpeaking) {
            // 先记下真正播到的位置，再停播放；未播部分不计入已听到。
            val played = playbackState.value
            _spokenCut.value = SpokenCut(played.positionMs.coerceAtLeast(0L), played.durationMs.coerceAtLeast(0L))
        }
        _state.value = VoiceConversationState.IDLE
        _finishing.value = false
        _aiReply.value = ""
        _hint.value = null
        if (wasListening) {
            captureGeneration++
            asr.cancelListening()
        }
        utterance?.let(tts::stop)
        if (stopGeneration && bridge.isCurrentSession()) activeReply?.let(bridge::stopGeneration)
    }

    private fun finishListening() {
        if (_finishing.value) return
        if (!asrState.value.isRecording) {
            finishCapture()
            return
        }
        _finishing.value = true
        asr.stopListening()
        armCaptureDeadline()
    }

    private fun saveSegment(incoming: String) {
        if (incoming.isNotBlank()) segmentText = incoming
        _transcript.value = SpeechInput.appendSegment(baseDraft, segmentText)
    }

    private fun finishCapture(error: String? = null) {
        captureGeneration++
        deadline?.cancel()
        saveSegment(asrState.value.transcript)
        val cancelledSpeculation = speculation.active && isSpeculativeCancellation(_transcript.value)
        if (cancelledSpeculation) {
            // 预想期间禁止执行任何外部动作：句尾撤回就整句丢弃，不发消息也不播旧答案。
            _transcript.value = ""
            _rawTranscript.value = ""
            _polished.value = false
        }
        val hasText = _transcript.value.isNotBlank()
        _state.value = if (hasText) VoiceConversationState.REVIEW else VoiceConversationState.IDLE
        if (hasText) {
            _rawTranscript.value = _transcript.value
            _polished.value = false
        }
        _finishing.value = false
        _hint.value = error ?: retryHint.takeUnless { hasText }
        baseDraft = ""
        segmentText = ""
        asr.cancelListening()
    }

    private fun armCaptureDeadline() {
        deadline?.cancel()
        deadline = scope.launch {
            delay(StreamingAsrCoordinator.DRAFT_SETTLE_WAIT_MS)
            if (_state.value == VoiceConversationState.LISTENING && (!sawRecording || _finishing.value)) {
                finishCapture()
            }
        }
    }

    private fun observe() {
        if (observeJob?.isActive == true) return
        observeJob = scope.launch {
            combine(asrState, bridge.isCurrent, bridge.isGenerating, bridge.messages, playbackState) { _, _, _, _, _ -> Unit }
                .collect {
                    if (!bridge.isCurrentSession()) {
                        stopConversation()
                        return@collect
                    }
                    when (_state.value) {
                        VoiceConversationState.IDLE, VoiceConversationState.REVIEW -> Unit
                        VoiceConversationState.LISTENING -> handleListening(asrState.value)
                        VoiceConversationState.THINKING -> handleThinking()
                        VoiceConversationState.SPEAKING -> handleSpeaking(playbackState.value)
                    }
                }
        }
    }

    private fun handleListening(asrSnapshot: ASRState) {
        if (asrSnapshot.isRecording) {
            sawRecording = true
            saveSegment(asrSnapshot.transcript)
        } else if (sawRecording || _finishing.value || asrSnapshot.status == ASRStatus.Error || asrSnapshot.transcript.isNotBlank()) {
            finishCapture(asrSnapshot.errorMessage)
        }
    }

    private fun handleThinking() {
        if (bridge.isGeneratingReply()) return
        val expected = replyId ?: return
        val reply = bridge.messages.value.firstOrNull { it.role == MessageRole.ASSISTANT && it.id.toString() == expected }
            ?.content.orEmpty().trim()
        replyId = null
        if (reply.isBlank()) {
            _state.value = VoiceConversationState.IDLE
            _hint.value = replyFailedHint
            return
        }

        _aiReply.value = reply
        val utterance = "voice-turn-$expected"
        if (!tts.speak(reply, utterance)) {
            finishPlayback(playbackFailedHint)
            return
        }
        spokenUtteranceId = utterance
        heardOwnPlayback = false
        _state.value = VoiceConversationState.SPEAKING
        deadline = scope.launch {
            val timeout = adaptiveSpeakingWatchdogMs(reply.length)
            delay(timeout)
            if (playbackState.value.utteranceId == utterance && playbackState.value.isActive) {
                delay(timeout)
            }
            if (spokenUtteranceId == utterance) {
                tts.stop(utterance)
                finishPlayback(playbackFailedHint)
            }
        }
    }

    private fun handleSpeaking(playback: PlaybackState) {
        if (playback.utteranceId == spokenUtteranceId) {
            when (playback.status) {
                PlaybackStatus.Preparing, PlaybackStatus.Playing, PlaybackStatus.Paused -> heardOwnPlayback = true
                PlaybackStatus.Ended -> {
                    finishPlayback()
                    startConversation()
                }
                PlaybackStatus.Idle, PlaybackStatus.Failed -> finishPlayback(playbackFailedHint)
            }
        } else if (heardOwnPlayback) {
            finishPlayback(playbackFailedHint)
        }
    }

    private fun finishPlayback(error: String? = null) {
        deadline?.cancel()
        spokenUtteranceId = null
        _state.value = VoiceConversationState.IDLE
        _hint.value = error
    }
}
