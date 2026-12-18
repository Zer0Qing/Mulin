package io.zer0.muse.ui.chat

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.asr.isAsrInputAvailable
import io.zer0.muse.asr.local.LocalModelStoreBridge
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.speech.SpeechInput
import io.zer0.muse.util.launchSafely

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
    val resources = LocalResources.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val recipient by rememberUpdatedState(currentRecipient)
    val send by rememberUpdatedState(submit)
    val audio = rememberComposerAudioCapture()
    val recordingState = audio.state.collectAsStateWithLifecycle()
    val status by remember(recordingState) {
        derivedStateOf(structuralEqualityPolicy()) { recordingState.value.status }
    }
    val error by remember(recordingState) {
        derivedStateOf(structuralEqualityPolicy()) { recordingState.value.errorMessage }
    }
    val amplitudes = remember(recordingState) { derivedStateOf { recordingState.value.amplitudes } }
    var heldSystemTarget by remember { mutableStateOf<String?>(null) }
    var launchedSystemTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var systemRequest by remember { mutableIntStateOf(0) }
    DisposableEffect(audio) {
        onDispose { systemRequest++ }
    }

    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        MuseToast.show(
            resources.getString(if (granted) R.string.chat_mic_permission_granted else R.string.chat_err_mic_permission),
        )
    }
    val speech = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = launchedSystemTarget
        launchedSystemTarget = null
        if (target == null || target != recipient() || result.resultCode == Activity.RESULT_CANCELED) {
            return@rememberLauncherForActivityResult
        }
        val spoken = SpeechInput.parseResult(result.resultCode, result.data?.extras)
        if (spoken == null) {
            MuseToast.show(resources.getString(R.string.chat_voice_no_transcript))
        } else if (!send(target, spoken)) {
            MuseToast.show(resources.getString(R.string.chat_voice_send_failed))
        }
    }

    return ComposerVoiceInput(
        recording = status == ASRStatus.Listening || heldSystemTarget != null,
        status = status,
        error = error,
        amplitudes = amplitudes,
        start = start@{
            if (heldSystemTarget != null || launchedSystemTarget != null) return@start false
            val target = recipient()
            if (target == null) {
                MuseToast.show(resources.getString(R.string.chat_voice_not_ready))
                return@start false
            }
            if (config.provider == AsrProviderType.SYSTEM) {
                if (!SpeechInput.isAvailable(context)) {
                    MuseToast.show(resources.getString(R.string.asr_system_unavailable))
                    return@start false
                }
                systemRequest++
                heldSystemTarget = target
                return@start true
            }
            if (!isAsrInputAvailable(config.provider, config.apiKey, LocalModelStoreBridge.readyFlow.value)) {
                val message = when (config.provider) {
                    AsrProviderType.LOCAL_SENSEVOICE -> R.string.asr_local_download_unavailable
                    AsrProviderType.DASHSCOPE_FILE -> R.string.agent_hub_voice_unavailable
                    else -> R.string.asr_missing_api_key_error
                }
                MuseToast.show(resources.getString(message))
                return@start false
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
            audio.start(config, isCurrent = { recipient() == target }, submit = { send(target, it) })
        },
        stop = stop@{
            val target = heldSystemTarget
            heldSystemTarget = null
            if (target == null) {
                audio.commit()
                return@stop
            }
            val request = systemRequest
            val launch: () -> Unit = launch@{
                if (request != systemRequest || launchedSystemTarget != null || target != recipient() ||
                    lifecycle.currentState != Lifecycle.State.RESUMED
                ) {
                    return@launch
                }
                launchedSystemTarget = target
                val launched = speech.launchSafely(
                    SpeechInput.createIntent(systemPrompt),
                    context,
                    resources.getString(R.string.asr_system_unavailable),
                )
                if (!launched) launchedSystemTarget = null
            }
            if (requestSystemSpeech == null) launch() else requestSystemSpeech(launch)
        },
        cancel = {
            systemRequest++
            heldSystemTarget = null
            audio.cancel()
        },
    )
}
