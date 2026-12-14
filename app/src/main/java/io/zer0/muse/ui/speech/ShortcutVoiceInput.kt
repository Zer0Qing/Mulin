package io.zer0.muse.ui.speech

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.zer0.muse.R
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.ui.chat.ChatViewModel
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.util.launchSafely
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
internal fun rememberShortcutVoiceInput(viewModel: ChatViewModel): (String) -> Unit {
    val context = LocalContext.current
    val localizedResources = LocalResources.current
    var systemRecipient by rememberSaveable { mutableStateOf<String?>(null) }
    var permissionRecipient by rememberSaveable { mutableStateOf<String?>(null) }
    var recordingRecipient by rememberSaveable { mutableStateOf<String?>(null) }

    fun startRecorder(recipient: String) {
        if (recipient != viewModel.composerRecipient()) return
        if (viewModel.startStreamingAsr()) {
            recordingRecipient = recipient
        } else {
            val message = viewModel.state.value.asrState.errorMessage ?: localizedResources.getString(R.string.chat_voice_not_ready)
            MuseToast.show(message)
        }
    }

    fun endRecorder(keepDraft: Boolean) {
        val target = recordingRecipient
        recordingRecipient = null
        if (target != null && target == viewModel.composerRecipient()) {
            if (keepDraft) viewModel.stopStreamingAsr() else viewModel.cancelStreamingAsr()
        }
    }

    val recognize = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val target = systemRecipient
        systemRecipient = null
        SpeechInput.parseResult(result.resultCode, result.data?.extras)?.let { viewModel.applySystemVoiceDraft(target, it) }
    }
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val target = permissionRecipient
        permissionRecipient = null
        if (target != null && target == viewModel.composerRecipient()) {
            if (granted) startRecorder(target) else MuseToast.show(localizedResources.getString(R.string.chat_err_mic_permission))
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { endRecorder(keepDraft = false) }

    if (recordingRecipient != null) {
        val voice = remember(viewModel) { viewModel.state.map { it.asrState.status }.distinctUntilChanged() }
        val initialStatus = remember(viewModel) { viewModel.snapshot.asrState.status }
        val status by voice.collectAsStateWithLifecycle(initialValue = initialStatus)
        val target = recordingRecipient
        LaunchedEffect(status, target) {
            if (status == ASRStatus.Idle || status == ASRStatus.Error || target != viewModel.composerRecipient()) {
                recordingRecipient = null
            }
        }
        if (target == viewModel.composerRecipient() && status != ASRStatus.Idle && status != ASRStatus.Error) {
            MuseDialog(
                onDismissRequest = { endRecorder(keepDraft = false) },
                title = stringResource(R.string.shortcut_voice_input_long),
                content = {
                    val label = when (status) {
                        ASRStatus.Connecting -> R.string.voice_connecting
                        ASRStatus.Reconnecting -> R.string.voice_reconnecting
                        ASRStatus.Stopping -> R.string.voice_recognizing
                        ASRStatus.Listening, ASRStatus.Idle, ASRStatus.Error -> R.string.speech_speak_prompt
                    }
                    Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
                },
                confirmText = stringResource(R.string.voice_stop_recording),
                onConfirm = { endRecorder(keepDraft = true) },
                dismissText = stringResource(R.string.common_cancel),
                onDismiss = { endRecorder(keepDraft = false) },
            )
        }
    }

    return launch@{ recipient ->
        if (recipient != viewModel.composerRecipient() || systemRecipient != null || permissionRecipient != null) return@launch
        if (viewModel.shouldUseApiRecording()) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                startRecorder(recipient)
            } else {
                permissionRecipient = recipient
                if (!microphone.launchSafely(Manifest.permission.RECORD_AUDIO, context)) permissionRecipient = null
            }
        } else if (SpeechInput.isAvailable(context)) {
            systemRecipient = recipient
            val input = SpeechInput.createIntent(localizedResources.getString(R.string.speech_speak_prompt))
            if (!recognize.launchSafely(
                    input,
                    context,
                    localizedResources.getString(R.string.asr_system_unavailable),
                )
            ) {
                systemRecipient = null
            }
        } else {
            MuseToast.show(localizedResources.getString(R.string.asr_system_unavailable))
        }
    }
}
