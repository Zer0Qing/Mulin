package io.zer0.muse.ui.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.asr.local.RecordingAudioDecoder
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import io.zer0.muse.ui.common.form.IosCapsuleButtonVariant
import io.zer0.muse.ui.common.form.MuseCapsuleButton
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

@Composable
internal fun Ui106MediaVoiceSamplePreview(uri: Uri, enabled: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val audioFocus = remember(context, uri) { VoiceAudioFocus(context.applicationContext) }
    var player by remember(context, uri) { mutableStateOf<MediaPlayer?>(null) }
    var playback by remember(context, uri) { mutableStateOf(SamplePlayback.Idle) }
    var positionMs by remember(context, uri) { mutableStateOf(0) }
    var durationMs by remember(context, uri) { mutableStateOf(0) }
    var envelope by remember(context, uri) { mutableStateOf<VoiceSampleEnvelope?>(null) }
    val errorMessage = stringResource(R.string.voice_clone_sample_unreadable)

    fun stop() {
        val current = player
        player = null
        playback = SamplePlayback.Idle
        positionMs = 0
        audioFocus.release()
        current?.release()
    }

    fun fail(error: Throwable) {
        Logger.w("VoiceSamplePreview", "无法试听样本 (${error.javaClass.simpleName})")
        stop()
        MuseToast.show(errorMessage)
    }

    DisposableEffect(context, uri, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) stop()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            stop()
        }
    }

    LaunchedEffect(enabled) { if (!enabled) stop() }

    LaunchedEffect(context, uri, enabled) {
        if (enabled && envelope == null && uri.scheme == "content") {
            envelope = withContext(Dispatchers.IO) {
                withTimeoutOrNull(WAVEFORM_TIMEOUT_MS) {
                    resultOf { readVoiceSampleEnvelope(context, uri) }.onError { _, error ->
                        Logger.w("VoiceSamplePreview", "Sample waveform unavailable (${error?.javaClass?.simpleName})")
                    }.getOrNull()
                }
            }
        }
    }
    LaunchedEffect(player, playback) {
        val current = player ?: return@LaunchedEffect
        if (playback != SamplePlayback.Playing) return@LaunchedEffect
        while (player === current) {
            val elapsed = runCatching { current.currentPosition }.onFailure(::fail).getOrNull() ?: break
            positionMs = elapsed
            delay(250)
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(MuseSpacing.xs)) {
        val totalMs = durationMs.takeIf { it > 0 } ?: envelope?.durationMs ?: 0
        val progress = if (totalMs > 0) (positionMs.toFloat() / totalMs).coerceIn(0f, 1f) else 0f
        envelope?.let { SampleWaveform(it.peaks, progress) }
        if (totalMs > 0) {
            Text(
                stringResource(
                    R.string.ui107_media_sample_time,
                    DateUtils.formatElapsedTime(positionMs.toLong() / 1_000),
                    DateUtils.formatElapsedTime(totalMs.toLong() / 1_000),
                ),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        val playing = playback == SamplePlayback.Playing
        val loading = playback == SamplePlayback.Loading
        MuseCapsuleButton(
            text = stringResource(if (playing) R.string.ui107_media_pause_sample else R.string.ui106_media_sample_preview),
            enabled = enabled && !loading,
            loading = loading,
            fillWidth = false,
            variant = IosCapsuleButtonVariant.Text,
            leadingIcon = if (playing) MuseIcons.pause else MuseIcons.play,
            labelMaxLines = 2,
            onClick = {
                runCatching {
                    val current = player
                    when {
                        loading -> Unit
                        playing && current != null -> {
                            current.pause()
                            positionMs = current.currentPosition
                            playback = SamplePlayback.Paused
                            audioFocus.release()
                        }
                        current != null -> {
                            check(audioFocus.acquire { stop() })
                            current.start()
                            playback = SamplePlayback.Playing
                        }
                        else -> {
                            check(uri.scheme == "content")
                            check(audioFocus.acquire { stop() })
                            val next = MediaPlayer()
                            player = next
                            playback = SamplePlayback.Loading
                            next.setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build(),
                            )
                            next.setDataSource(context, uri)
                            next.setOnPreparedListener {
                                if (player === it) runCatching {
                                    durationMs = it.duration
                                    it.start()
                                    playback = SamplePlayback.Playing
                                }.onFailure(::fail)
                            }
                            next.setOnCompletionListener { if (player === it) stop() }
                            next.setOnErrorListener { failed, _, _ ->
                                if (player === failed) fail(IllegalStateException("Audio preview could not play"))
                                true
                            }
                            next.prepareAsync()
                        }
                    }
                }.onFailure(::fail)
            },
        )
    }
}

private enum class SamplePlayback { Idle, Loading, Playing, Paused }

private data class VoiceSampleEnvelope(val peaks: List<Float>, val durationMs: Int)

private class SampleTooLongForWaveform : IllegalStateException("Sample exceeds waveform duration limit")

private const val WAVEFORM_TIMEOUT_MS = 4_000L
private const val WAVEFORM_MAX_100MS_WINDOWS = 1_200
private const val WAVEFORM_BARS = 32

private suspend fun readVoiceSampleEnvelope(context: Context, uri: Uri): VoiceSampleEnvelope? {
    val peaks = FloatArray(WAVEFORM_MAX_100MS_WINDOWS)
    var durationSeconds = 0.0
    RecordingAudioDecoder().read(
        context = context,
        uri = uri,
        onPcm = { samples, rate ->
            val start = durationSeconds
            durationSeconds += samples.size.toDouble() / rate
            if (durationSeconds > WAVEFORM_MAX_100MS_WINDOWS / 10.0) throw SampleTooLongForWaveform()
            samples.forEachIndexed { index, sample ->
                val window = ((start + index.toDouble() / rate) * 10.0).toInt().coerceIn(peaks.indices)
                peaks[window] = maxOf(peaks[window], abs(sample.toInt()) / 32_768f)
            }
        },
        onSegment = { error("Voice sample decoder must return PCM") },
        onProgress = { _, _ -> error("Voice sample progress is calculated from PCM") },
    )
    val windows = kotlin.math.ceil(durationSeconds * 10.0).toInt().coerceAtMost(peaks.size)
    if (windows == 0) return null
    val bars = (0 until WAVEFORM_BARS).map { index ->
        val start = index * windows / WAVEFORM_BARS
        val end = maxOf(start + 1, (index + 1) * windows / WAVEFORM_BARS)
        (start until end).maxOf { peaks[it] }
    }
    return VoiceSampleEnvelope(bars, (durationSeconds * 1_000).toInt())
}

@Composable
private fun SampleWaveform(peaks: List<Float>, progress: Float) {
    val playedColor = MaterialTheme.colorScheme.primary
    val remainingColor = MaterialTheme.colorScheme.outline
    Canvas(Modifier.fillMaxWidth().height(MuseIconSizes.waveformHeight)) {
        val step = size.width / peaks.size
        val width = minOf(MuseIconSizes.waveformBarWidth.toPx(), step / 2)
        val radius = CornerRadius(minOf(MuseIconSizes.waveformBarRadius.toPx(), width / 2))
        peaks.forEachIndexed { index, peak ->
            val height = maxOf(width, size.height * peak)
            drawRoundRect(
                color = if (index < peaks.size * progress) playedColor else remainingColor,
                topLeft = Offset((index + 0.5f) * step - width / 2, (size.height - height) / 2),
                size = Size(width, height),
                cornerRadius = radius,
            )
        }
    }
}
