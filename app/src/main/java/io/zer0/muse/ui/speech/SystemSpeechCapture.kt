package io.zer0.muse.ui.speech

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.asr.ASRState
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.asr.AudioAmplitude.appendAmplitude
import io.zer0.muse.asr.StreamingAsrCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal interface SystemSpeechDevice {
    fun start(onFinal: (String?) -> Unit, onError: (Int) -> Unit, onLevel: (Float) -> Unit)
    fun stop()
    fun close(cancel: Boolean)
}

internal fun hasRecognitionService(context: Context): Boolean = try {
    SpeechRecognizer.isRecognitionAvailable(context)
} catch (error: RuntimeException) {
    Logger.w("SystemSpeech", "Cannot query recognition services: ${error.javaClass.simpleName}")
    false
}

private class AndroidSpeechDevice(private val context: Context) : SystemSpeechDevice {
    private val recognizer = SpeechRecognizer.createSpeechRecognizer(context)

    override fun start(onFinal: (String?) -> Unit, onError: (Int) -> Unit, onLevel: (Float) -> Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            return
        }
        val fail = onError
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                val candidates = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                onFinal(candidates?.firstOrNull { it.isNotBlank() })
            }

            override fun onError(error: Int) = fail(error)
            override fun onRmsChanged(rmsdB: Float) {
                if (rmsdB.isFinite()) onLevel((rmsdB / 12f).coerceIn(0f, 1f))
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onEndOfSpeech() = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        recognizer.startListening(SpeechInput.createIntent())
    }

    override fun stop() = recognizer.stopListening()

    override fun close(cancel: Boolean) {
        try {
            if (cancel) recognizer.cancel()
        } finally {
            recognizer.destroy()
        }
    }
}

internal fun androidSystemSpeechCapture(
    context: Context,
    scope: CoroutineScope,
    inForeground: () -> Boolean,
): SystemSpeechCapture = SystemSpeechCapture(
    scope = scope,
    open = { AndroidSpeechDevice(context.applicationContext) },
    allowed = {
        inForeground() &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    },
    failure = { code ->
        context.getString(
            when (code) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> R.string.chat_err_mic_permission
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.chat_voice_no_transcript
                SpeechRecognizer.ERROR_AUDIO -> R.string.asr_error_mic_init_failed
                else -> R.string.asr_error_capture_generic
            },
        )
    },
)

/** 每轮独占一个识别器。系统可能提前断句，只有用户结束录音才允许交付转写。 */
internal class SystemSpeechCapture(
    private val scope: CoroutineScope,
    private val open: () -> SystemSpeechDevice,
    private val allowed: () -> Boolean,
    private val failure: (Int) -> String,
) : VoiceConversationAsr {
    private class Turn(val current: () -> Boolean, val deliver: (String) -> Unit) {
        var device: SystemSpeechDevice? = null
        var deadline: Job? = null
        var finalText: String? = null
        var stopping = false
    }

    private var active: Turn? = null
    private val mutableState = MutableStateFlow(ASRState())
    override val state = mutableState.asStateFlow()

    override fun shouldUseApiRecording() = true

    override fun startListening(onTranscript: (String) -> Unit): Boolean = start({ true }, onTranscript)

    fun start(current: () -> Boolean, deliver: (String) -> Unit): Boolean {
        if (active != null || !allowed() || !current()) return false
        val turn = Turn(current, deliver)
        active = turn
        mutableState.value = ASRState(status = ASRStatus.Listening, isAvailable = true)
        armDeadline(turn, 120_000L)
        try {
            val device = open()
            turn.device = device
            device.start(
                onFinal = { received(turn, it) },
                onError = { if (isListening(turn)) fail(turn, it) },
                onLevel = { level ->
                    if (isListening(turn) && !turn.stopping) {
                        val snapshot = mutableState.value
                        mutableState.value = snapshot.copy(amplitudes = snapshot.amplitudes.appendAmplitude(level))
                    }
                },
            )
        } catch (error: RuntimeException) {
            Logger.w("SystemSpeech", "Could not start recognizer: ${error.javaClass.simpleName}")
            fail(turn, SpeechRecognizer.ERROR_CLIENT)
        }
        return active === turn
    }

    private fun isListening(turn: Turn) = active === turn && turn.device != null

    private fun received(turn: Turn, text: String?) {
        if (!isListening(turn)) return
        if (!allowed() || !turn.current()) {
            cancelListening()
            return
        }
        if (text.isNullOrBlank()) {
            fail(turn, SpeechRecognizer.ERROR_NO_MATCH)
            return
        }
        turn.finalText = text.trim()
        close(turn, cancel = false)
        if (turn.stopping) deliver(turn)
    }

    override fun stopListening() {
        val turn = active ?: return
        if (turn.stopping) return
        if (!allowed() || !turn.current()) {
            cancelListening()
            return
        }
        turn.stopping = true
        if (turn.finalText != null) {
            deliver(turn)
        } else {
            mutableState.value = mutableState.value.copy(status = ASRStatus.Stopping)
            armDeadline(turn, StreamingAsrCoordinator.DRAFT_SETTLE_WAIT_MS)
            try {
                turn.device?.stop()
            } catch (error: RuntimeException) {
                Logger.w("SystemSpeech", "Could not finish recognition: ${error.javaClass.simpleName}")
                fail(turn, SpeechRecognizer.ERROR_CLIENT)
            }
        }
    }

    private fun deliver(turn: Turn) {
        val text = turn.finalText ?: return
        if (active !== turn) return
        active = null
        turn.deadline?.cancel()
        if (allowed() && turn.current()) {
            mutableState.value = ASRState(isAvailable = true, transcript = text)
            turn.deliver(text)
        } else {
            mutableState.value = ASRState()
        }
    }

    private fun armDeadline(turn: Turn, timeout: Long) {
        turn.deadline?.cancel()
        turn.deadline = scope.launch {
            delay(timeout)
            fail(turn, SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        }
    }

    private fun fail(turn: Turn, error: Int) {
        if (active !== turn) return
        active = null
        turn.deadline?.cancel()
        close(turn, cancel = true)
        mutableState.value = ASRState(status = ASRStatus.Error, errorMessage = failure(error))
    }

    override fun cancelListening() {
        val turn = active
        active = null
        turn?.deadline?.cancel()
        if (turn != null) close(turn, cancel = true)
        mutableState.value = ASRState()
    }

    private fun close(turn: Turn, cancel: Boolean) {
        val device = turn.device ?: return
        turn.device = null
        try {
            device.close(cancel)
        } catch (error: RuntimeException) {
            // 厂商服务可能先断开，已解绑的回调不能影响下一轮。
            Logger.w("SystemSpeech", "Could not release recognizer: ${error.javaClass.simpleName}")
        }
    }
}
