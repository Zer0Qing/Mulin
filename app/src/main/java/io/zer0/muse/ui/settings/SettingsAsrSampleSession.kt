package io.zer0.muse.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.asr.AsrClientFactory
import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.asr.SettingsAsrSample
import io.zer0.muse.asr.captureSettingsAsrSample
import io.zer0.muse.asr.local.LocalModelStoreBridge
import io.zer0.muse.asr.playSettingsAsrSample
import io.zer0.muse.asr.sampleCaptureRate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal enum class AsrSampleOperation { RECORDING, PLAYING, TRANSCRIBING }

internal class SettingsAsrSampleSession(private val context: Context, private val scope: CoroutineScope) {
    var sample by mutableStateOf<SettingsAsrSample?>(null)
        private set
    var operation by mutableStateOf<AsrSampleOperation?>(null)
        private set
    var transcript by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<Int?>(null)
        private set
    private var active: Job? = null
    private var finishRecording: CompletableDeferred<Unit>? = null

    fun setSystemTranscript(text: String) {
        transcript = text
    }

    fun reportError(message: Int) {
        error = message
    }

    fun start(config: AsrConfig) {
        if (!hasAsrSamplePermission(context)) {
            reportError(R.string.ui107_searchmodel_mic_denied)
            return
        }
        if (active?.isCompleted == false) return
        val finish = CompletableDeferred<Unit>()
        sample = null
        transcript = null
        finishRecording = finish
        run(AsrSampleOperation.RECORDING, R.string.asr_error_capture_generic) {
            val recorded = captureSettingsAsrSample(config.sampleCaptureRate(), finish)
            if (recorded == null) reportError(R.string.asr_error_capture_generic) else sample = recorded
        }
    }

    fun stopRecording() {
        finishRecording?.complete(Unit)
    }

    fun play() {
        val clip = sample ?: return
        if (!hasPermissionForSample()) return
        run(AsrSampleOperation.PLAYING, R.string.ui107_searchmodel_play_failed) {
            if (!playSettingsAsrSample(clip)) reportError(R.string.ui107_searchmodel_play_failed)
        }
    }

    fun transcribe(config: AsrConfig, currentConfig: suspend () -> AsrConfig?) {
        val clip = sample ?: return
        if (!hasPermissionForSample()) return
        if (active?.isCompleted == false) return
        transcript = null
        run(AsrSampleOperation.TRANSCRIBING, R.string.ui107_searchmodel_transcribe_failed) {
            if (config != currentConfig()) {
                clear()
                reportError(R.string.ui107_searchmodel_config_changed)
                return@run
            }
            if (!hasPermissionForSample()) return@run
            if (config.provider == AsrProviderType.LOCAL_SENSEVOICE &&
                !withContext(Dispatchers.IO) { LocalModelStoreBridge.isReady() }
            ) {
                reportError(R.string.ui107_searchmodel_model_required)
                return@run
            }
            val text = withTimeoutOrNull(45_000L) {
                AsrClientFactory.transcribeComposerAudio(config.copy(sampleRate = clip.sampleRate), context, clip.pcm)
            }?.trim()
            if (text.isNullOrBlank()) reportError(R.string.ui107_searchmodel_transcribe_failed) else transcript = text
        }
    }

    fun cancelOperation() {
        active?.cancel()
    }

    fun clear() {
        cancelOperation()
        sample = null
        transcript = null
        error = null
    }

    private fun hasPermissionForSample(): Boolean {
        if (hasAsrSamplePermission(context)) return true
        clear()
        reportError(R.string.ui107_searchmodel_mic_denied)
        return false
    }

    private fun run(next: AsrSampleOperation, failedMessage: Int, block: suspend () -> Unit) {
        if (active?.isCompleted == false) return
        operation = next
        error = null
        active = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                Logger.w("SettingsAsrSample", "Audio check failed (${failure.javaClass.simpleName})")
                reportError(failedMessage)
            } finally {
                finishRecording = null
                operation = null
            }
        }
    }
}

internal fun hasAsrSamplePermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
