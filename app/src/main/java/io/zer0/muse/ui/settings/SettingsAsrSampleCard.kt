package io.zer0.muse.ui.settings

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.asr.ASR_SAMPLE_SECONDS
import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.ui.common.feedback.MuseDialog
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.common.surface.actionItem
import io.zer0.muse.ui.speech.SpeechInput
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.util.launchSafely

@Composable
internal fun SettingsAsrSampleCard(
    config: AsrConfig,
    localReady: Boolean,
    providerName: String,
    systemRecognizerAvailable: Boolean = false,
    @StringRes systemUnavailableMessage: Int = R.string.asr_system_unavailable,
    currentConfig: suspend () -> AsrConfig?,
) {
    key(config, localReady) {
        AsrSampleControls(
            config = config,
            localReady = localReady,
            providerName = providerName,
            systemRecognizerAvailable = systemRecognizerAvailable,
            systemUnavailableMessage = systemUnavailableMessage,
            currentConfig = currentConfig,
        )
    }
}

@Composable
private fun AsrSampleControls(
    config: AsrConfig,
    localReady: Boolean,
    providerName: String,
    systemRecognizerAvailable: Boolean,
    @StringRes systemUnavailableMessage: Int,
    currentConfig: suspend () -> AsrConfig?,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val session = remember(context, scope) { SettingsAsrSampleSession(context, scope) }
    var confirmUpload by remember { mutableStateOf(false) }
    val system = config.provider == AsrProviderType.SYSTEM
    val local = config.provider == AsrProviderType.LOCAL_SENSEVOICE
    val fileOnly = config.provider == AsrProviderType.DASHSCOPE_FILE
    val routeError = when {
        fileOnly -> R.string.ui107_searchmodel_file_only
        local && !localReady -> R.string.ui107_searchmodel_model_required
        !local && !system && config.apiKey.isBlank() -> R.string.asr_missing_api_key_error
        else -> null
    }
    val operation = session.operation
    val clip = session.sample
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) session.reportError(R.string.ui107_searchmodel_mic_denied)
        else session.clear()
    }
    val systemSample = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = SpeechInput.parseResult(result.resultCode, result.data?.extras)
        if (text != null) {
            session.setSystemTranscript(text)
        } else if (result.resultCode == Activity.RESULT_OK) {
            session.reportError(R.string.chat_voice_no_transcript)
        }
    }
    DisposableEffect(session) { onDispose { session.clear() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        confirmUpload = false
        session.clear()
    }

    CardGroup(
        title = { Text(stringResource(R.string.ui107_searchmodel_voice_title)) },
        modifier = Modifier.padding(top = MusePaddings.cardGap),
    ) {
        content(key = "asr_sample_info") {
            val notice = when {
                operation == AsrSampleOperation.RECORDING -> stringResource(R.string.ui107_searchmodel_recording)
                routeError != null -> stringResource(routeError)
                clip != null -> stringResource(R.string.ui107_searchmodel_clip_seconds, (clip.durationMs + 999L) / 1000L)
                else -> stringResource(R.string.ui107_searchmodel_record_notice, ASR_SAMPLE_SECONDS)
            }
            Ui106SearchModelNote(notice, Modifier.padding(MusePaddings.cardInner), announce = true)
        }
        if (routeError == null) {
            val permissionFailure = stringResource(R.string.ui107_searchmodel_mic_denied)
            actionItem(
                key = "asr_sample_record",
                title = stringResource(
                    when {
                        operation == AsrSampleOperation.RECORDING -> R.string.ui107_searchmodel_stop_recording
                        clip != null -> R.string.ui107_searchmodel_record_again
                        else -> R.string.ui107_searchmodel_record
                    },
                ),
                enabled = operation == null || operation == AsrSampleOperation.RECORDING,
                onClick = {
                    when {
                        operation == AsrSampleOperation.RECORDING -> session.stopRecording()
                        hasAsrSamplePermission(context) -> session.start(config)
                        else -> permission.launchSafely(Manifest.permission.RECORD_AUDIO, context, permissionFailure)
                    }
                },
            )
        }
        if (clip != null) {
            actionItem(
                key = "asr_sample_play",
                title = stringResource(
                    if (operation == AsrSampleOperation.PLAYING) R.string.ui107_searchmodel_stop_playing
                    else R.string.ui107_searchmodel_play,
                ),
                enabled = operation == null || operation == AsrSampleOperation.PLAYING,
                onClick = {
                    if (operation == AsrSampleOperation.PLAYING) session.cancelOperation() else session.play()
                },
            )
            if (!system && routeError == null) {
                actionItem(
                    key = "asr_sample_transcribe",
                    title = stringResource(R.string.ui107_searchmodel_transcribe),
                    loading = operation == AsrSampleOperation.TRANSCRIBING,
                    enabled = operation == null || operation == AsrSampleOperation.TRANSCRIBING,
                    onClick = {
                        if (local) session.transcribe(config, currentConfig) else confirmUpload = true
                    },
                )
            }
            actionItem(
                key = "asr_sample_delete",
                title = stringResource(R.string.ui107_searchmodel_discard),
                onClick = session::clear,
            )
        }
        if (system && systemRecognizerAvailable) {
            val systemUnavailable = stringResource(systemUnavailableMessage)
            content(key = "asr_sample_system_notice") {
                Ui106SearchModelNote(
                    stringResource(R.string.ui107_searchmodel_system_notice),
                    Modifier.padding(MusePaddings.cardInner),
                )
            }
            actionItem(
                key = "asr_sample_system",
                title = stringResource(R.string.ui107_searchmodel_system_test),
                enabled = operation == null,
                onClick = {
                    session.clear()
                    systemSample.launchSafely(SpeechInput.createIntent(), context, systemUnavailable)
                },
            )
        }
        session.error?.let { error ->
            content(key = "asr_sample_error") {
                Ui106SearchModelNote(
                    stringResource(error),
                    Modifier.padding(MusePaddings.cardInner),
                    isError = true,
                    announce = true,
                )
            }
            if (error == R.string.ui107_searchmodel_mic_denied) {
                val openFailed = stringResource(R.string.ui107_searchmodel_open_failed)
                actionItem(
                    key = "asr_sample_permission_settings",
                    title = stringResource(R.string.ui107_searchmodel_permission_settings),
                    onClick = {
                        try {
                            context.startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                            )
                        } catch (failure: ActivityNotFoundException) {
                            Logger.w("SettingsAsrSample", "App permission settings unavailable", failure)
                            MuseToast.show(openFailed)
                        }
                    },
                )
            }
        }
        session.transcript?.let { transcript ->
            content(key = "asr_sample_transcript") {
                SelectionContainer {
                    Ui106SearchModelNote(transcript, Modifier.padding(MusePaddings.cardInner), announce = true)
                }
            }
        }
    }

    if (confirmUpload && clip != null) {
        MuseDialog(
            onDismissRequest = { confirmUpload = false },
            title = stringResource(R.string.ui107_searchmodel_send_title),
            content = { Text(stringResource(R.string.ui107_searchmodel_send_notice, providerName)) },
            confirmText = stringResource(R.string.ui107_searchmodel_send),
            onConfirm = {
                confirmUpload = false
                session.transcribe(config, currentConfig)
            },
            onDismiss = { confirmUpload = false },
        )
    }
}
