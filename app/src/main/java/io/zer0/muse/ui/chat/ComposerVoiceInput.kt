package io.zer0.muse.ui.chat

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.asr.isAsrInputAvailable
import io.zer0.muse.asr.local.LocalModelStoreBridge
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.speech.SpeechFocusEffect
import io.zer0.muse.ui.speech.SpeechInput
import io.zer0.muse.ui.speech.SystemSpeechActivity
import io.zer0.muse.ui.speech.TtsManager
import io.zer0.muse.ui.speech.VoicePlaybackController
import io.zer0.muse.ui.speech.hasRecognitionService
import io.zer0.muse.ui.speech.rememberInlineSpeech
import io.zer0.muse.ui.speech.rememberSpeechActivity
import io.zer0.muse.ui.speech.rememberSystemSpeechNotice
import io.zer0.muse.util.launchSafely
import org.koin.compose.koinInject

internal data class ComposerVoiceInput(
    val recording: Boolean,
    val status: ASRStatus,
    val error: String?,
    val amplitudes: State<List<Float>>,
    val start: () -> Boolean,
    val stop: () -> Unit,
    val cancel: () -> Unit,
)

@Composable
internal fun rememberComposerVoiceInput(
    config: AsrConfig,
    currentRecipient: () -> String?,
    submit: (String, String) -> Boolean,
    systemPrompt: String = stringResource(R.string.speech_speak_prompt),
    requestSystemSpeech: ((launch: () -> Unit) -> Unit)? = null,
): ComposerVoiceInput {
    val context = LocalContext.current
    val view = LocalView.current
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val recipient by rememberUpdatedState(currentRecipient)
    val send by rememberUpdatedState(submit)
    val system = config.provider == AsrProviderType.SYSTEM
    val audio = rememberComposerAudioCapture()
    val tts = koinInject<TtsManager>()
    val playback = koinInject<VoicePlaybackController>()
    val inline = rememberInlineSpeech { system }
    val notice = rememberSystemSpeechNotice()
    val recordingState = (if (system) inline.state else audio.state).collectAsStateWithLifecycle()
    val status by remember(recordingState) {
        derivedStateOf(structuralEqualityPolicy()) { recordingState.value.status }
    }
    val error by remember(recordingState) {
        derivedStateOf(structuralEqualityPolicy()) { recordingState.value.errorMessage }
    }
    val amplitudes = remember(recordingState) { derivedStateOf { recordingState.value.amplitudes } }
    var systemRequest by remember { mutableIntStateOf(0) }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        MuseToast.show(
            resources.getString(if (granted) R.string.chat_mic_permission_granted else R.string.chat_err_mic_permission),
        )
    }
    val speech = rememberSpeechActivity(systemPrompt)
    val fallback = remember(speech) { ComposerSpeechFallback(speech) }
    val activityState by speech.state.collectAsStateWithLifecycle()
    LaunchedEffect(activityState.errorMessage) {
        activityState.errorMessage?.let { MuseToast.show(it) }
    }
    SpeechFocusEffect {
        fallback.held = null
        inline.cancelListening()
    }
    DisposableEffect(lifecycle, system, audio, inline, fallback) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) fallback.invalidatePrompt()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            systemRequest++
            fallback.cancel()
            inline.cancelListening()
            audio.cancel()
        }
    }

    fun deliver(target: String, text: String) {
        if (lifecycle.currentState != Lifecycle.State.RESUMED || !view.hasWindowFocus() || target != recipient()) return
        if (!send(target, text)) MuseToast.show(resources.getString(R.string.chat_voice_send_failed))
    }

    return ComposerVoiceInput(
        recording = status == ASRStatus.Listening || fallback.held != null,
        status = status,
        error = error,
        amplitudes = amplitudes,
        start = start@{
            if (!view.hasWindowFocus() || lifecycle.currentState != Lifecycle.State.RESUMED ||
                fallback.busy || inline.state.value.isRecording || audio.state.value.isRecording
            ) return@start false
            val target = recipient()
            if (target == null) {
                MuseToast.show(resources.getString(R.string.chat_voice_not_ready))
                return@start false
            }
            fallback.invalidatePrompt()
            when (recordingRoute(context, config, notice, requestSystemSpeech != null)) {
                RecordingRoute.Blocked -> return@start false
                RecordingRoute.Activity -> {
                    fallback.held = target
                    return@start true
                }
                RecordingRoute.Microphone -> Unit
            }
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                micPermission.launchSafely(
                    Manifest.permission.RECORD_AUDIO,
                    context,
                    resources.getString(R.string.chat_err_mic_permission),
                )
                return@start false
            }
            systemRequest++
            if (system) {
                val request = systemRequest
                tts.stop()
                playback.stop()
                inline.start({ request == systemRequest && recipient() == target }) { deliver(target, it) }
            } else {
                audio.start(config, isCurrent = { recipient() == target }, submit = { send(target, it) })
            }
        },
        stop = {
            when {
                !system -> audio.commit()
                fallback.held != null -> fallback.finish(requestSystemSpeech, { recipient() }, ::deliver)
                else -> inline.stopListening()
            }
        },
        cancel = {
            systemRequest++
            fallback.cancel()
            inline.cancelListening()
            audio.cancel()
        },
    )
}

private class ComposerSpeechFallback(private val speech: SystemSpeechActivity) {
    var held by mutableStateOf<String?>(null)
    val busy get() = held != null || speech.outstanding
    private var generation = 0L

    fun invalidatePrompt() {
        generation++
    }

    fun cancel() {
        invalidatePrompt()
        held = null
        speech.cancelListening()
    }

    fun finish(
        request: ((launch: () -> Unit) -> Unit)?,
        recipient: () -> String?,
        deliver: (String, String) -> Unit,
    ) {
        val target = held ?: return
        held = null
        if (target != recipient()) return
        val token = generation
        val launch: () -> Unit = {
            if (token == generation && !busy && target == recipient()) {
                invalidatePrompt()
                speech.startListening { deliver(target, it) }
            }
        }
        if (request == null) launch() else request(launch)
    }
}

private enum class RecordingRoute { Blocked, Activity, Microphone }

private fun recordingRoute(
    context: Context,
    config: AsrConfig,
    notice: () -> Boolean,
    activityHasNotice: Boolean,
): RecordingRoute {
    if (config.provider == AsrProviderType.SYSTEM) {
        return when {
            hasRecognitionService(context) -> if (notice()) RecordingRoute.Microphone else RecordingRoute.Blocked
            !SpeechInput.isAvailable(context) -> {
                MuseToast.show(context.getString(R.string.asr_system_unavailable))
                RecordingRoute.Blocked
            }
            activityHasNotice || notice() -> RecordingRoute.Activity
            else -> RecordingRoute.Blocked
        }
    }
    if (isAsrInputAvailable(config.provider, config.apiKey, LocalModelStoreBridge.readyFlow.value)) {
        return RecordingRoute.Microphone
    }
    val message = when (config.provider) {
        AsrProviderType.LOCAL_SENSEVOICE -> R.string.asr_local_download_unavailable
        AsrProviderType.DASHSCOPE_FILE -> R.string.agent_hub_voice_unavailable
        else -> R.string.asr_missing_api_key_error
    }
    MuseToast.show(context.getString(message))
    return RecordingRoute.Blocked
}
