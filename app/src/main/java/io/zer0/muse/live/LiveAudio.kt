package io.zer0.muse.live

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

internal class LiveAudio(
    context: Context,
    private val scope: CoroutineScope,
    private val failed: () -> Unit,
    private val audible: ((LiveAudioItem) -> Unit)? = null,
    routeChanged: (LiveRoute?, Set<LiveRoute>, Boolean) -> Unit = { _, _, _ -> },
    private val drained: (LiveAudioItem, Boolean) -> Unit,
) {
    private val app = context.applicationContext
    private val manager = app.getSystemService(AudioManager::class.java)
    @Volatile private var activeGate: LivePlaybackGate? = null
    private val routing = manager?.let { LiveAudioRoutes(app, it) { route, choices, failed ->
        // 路由变化时重置回声状态，避免旧路由的扬声器回声在新路由上误打断。
        activeGate?.resetEcho(SystemClock.elapsedRealtime())
        routeChanged(route, choices, failed)
    } }
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val guard = Any()
    private var player: AudioTrack? = null
    private var target: LiveAudioItem? = null
    private var frames = 0L
    private var generation = 0L
    private var microphone: Job? = null
    private val microphoneJobs = mutableSetOf<Job>()
    private var closed = false
    private var focus: AudioFocusRequest? = null
    private var previousMode: Int? = null

    private sealed interface Output {
        val item: LiveAudioItem
        val generation: Long

        data class Chunk(override val item: LiveAudioItem, override val generation: Long, val bytes: ByteArray) : Output
        data class Seal(override val item: LiveAudioItem, override val generation: Long) : Output
    }

    private val queue = Channel<Output>(192)
    private val playback = scope.launch(Dispatchers.IO) {
        try {
            for (event in queue) {
                when (event) {
                    is Output.Chunk -> write(event)
                    is Output.Seal -> drain(event)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("MuseLive", "Live audio playback failed (${error.javaClass.simpleName})")
            failed()
        }
    }

    fun acquireFocus(): Boolean {
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        val audioManager = manager ?: return false
        if (focus != null) return true
        return try {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener { change -> if (change < 0 && focus != null) failed() }
                .build()
            if (audioManager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
            focus = request
            previousMode = audioManager.mode
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            routing?.start()
            true
        } catch (error: Exception) {
            Logger.w("MuseLive", "Live audio setup failed (${error.javaClass.simpleName})")
            stopCapture()
            false
        }
    }

    fun selectRoute(route: LiveRoute) = routing?.select(route)

    fun record(send: (ByteArray) -> Unit) = startRecording(handsFree = false) { input -> input.frames.forEach(send) }

    fun startRecording(handsFree: Boolean, send: (LiveCapturedAudio) -> Unit) {
        val job = synchronized(guard) {
            if (closed || microphone?.isCompleted == false) return
            scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                recordingGuard.withLock { capture(handsFree, send) }
            }.also {
                microphone = it
                microphoneJobs.add(it)
            }
        }
        job.invokeOnCompletion { synchronized(guard) { microphoneJobs.remove(job) } }
        job.start()
    }

    fun stopRecording() {
        val previous = synchronized(guard) { microphone.also { microphone = null } }
        previous?.cancel()
    }

    private suspend fun capture(handsFree: Boolean, send: (LiveCapturedAudio) -> Unit) {
        var record: AudioRecord? = null
        var echo: AcousticEchoCanceler? = null
        var noise: NoiseSuppressor? = null
        try {
            if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                failed()
                return
            }
            val buffer = AudioRecord.getMinBufferSize(LIVE_SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            check(buffer > 0)
            record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioFormat(format(AudioFormat.CHANNEL_IN_MONO))
                .setBufferSizeInBytes(maxOf(buffer, FRAME_BYTES * 4))
                .build()
            val echoActive = AtomicBoolean(false)
            try {
                if (AcousticEchoCanceler.isAvailable()) {
                    echo = AcousticEchoCanceler.create(record.audioSessionId)
                    echo?.let { effect ->
                        effect.setEnableStatusListener { _, enabled -> echoActive.set(enabled) }
                        effect.enabled = true
                        echoActive.set(effect.enabled)
                    }
                }
            } catch (error: RuntimeException) {
                Logger.w("MuseLive", "Echo cancellation unavailable (${error.javaClass.simpleName})")
            }
            try {
                if (NoiseSuppressor.isAvailable()) {
                    noise = NoiseSuppressor.create(record.audioSessionId)
                    noise?.enabled = true
                }
            } catch (error: RuntimeException) {
                Logger.w("MuseLive", "Noise suppression unavailable (${error.javaClass.simpleName})")
            }
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val data = ByteArray(FRAME_BYTES)
            val gate = LivePlaybackGate()
            activeGate = gate
            try {
                while (kotlin.coroutines.coroutineContext.isActive) {
                    val length = record.read(data, 0, data.size, AudioRecord.READ_NON_BLOCKING)
                    when {
                        length < 0 -> error("microphone read failed")
                        length > 0 -> {
                            val pcm = data.copyOf(length)
                            if (handsFree) {
                                val separated = echoActive.get() || routing?.current?.kind == LiveRoute.Kind.HEADSET
                                gate.read(pcm, audiblePlayback(), separated, SystemClock.elapsedRealtime())?.let(send)
                            } else {
                                send(LiveCapturedAudio(listOf(pcm)))
                            }
                        }
                        else -> delay(10)
                    }
                }
            } finally {
                if (activeGate === gate) activeGate = null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("MuseLive", "Live microphone failed (${error.javaClass.simpleName})")
            failed()
        } finally {
            try {
                try {
                    noise?.release()
                } finally {
                    echo?.release()
                }
            } finally {
                record?.release()
            }
        }
    }

    fun offer(item: LiveAudioItem, data: ByteArray): Boolean = synchronized(guard) {
        if (closed || data.size !in 2..MAX_AUDIO_CHUNK_BYTES || data.size % 2 != 0) return@synchronized false
        if (target == null) target = item
        target == item && queue.trySend(Output.Chunk(item, generation, data)).isSuccess
    }

    fun seal(item: LiveAudioItem): Boolean = synchronized(guard) {
        target == item && queue.trySend(Output.Seal(item, generation)).isSuccess
    }

    fun audiblePlayback(): Long? = synchronized(guard) {
        generation.takeIf { target != null && heardFrames() > 0L }
    }

    fun interrupt(expectedPlayback: Long? = null): Pair<LiveAudioItem, Long>? = synchronized(guard) {
        if (expectedPlayback != null && (generation != expectedPlayback || target == null)) return@synchronized null
        val result = target?.let { it to (heardFrames() * 1_000 / LIVE_SAMPLE_RATE) }
        releasePlayer()
        result
    }

    fun stopCapture() {
        stopRecording()
        val audioManager = manager
        val request = focus
        focus = null
        val saved = previousMode
        previousMode = null
        try {
            routing?.stop()
        } finally {
            try {
                if (request != null) audioManager?.abandonAudioFocusRequest(request)
            } finally {
                if (audioManager?.mode == AudioManager.MODE_IN_COMMUNICATION && saved != null) audioManager.mode = saved
            }
        }
    }

    fun close(onReleased: ((Boolean) -> Unit)? = null) {
        val recording = synchronized(guard) {
            if (closed) return
            closed = true
            microphoneJobs.toList()
        }
        val releaseSucceeded = AtomicBoolean(true)
        try {
            stopCapture()
        } catch (error: RuntimeException) {
            releaseSucceeded.set(false)
            Logger.w("MuseLive", "Live audio focus release failed (${error.javaClass.simpleName})")
        }
        try {
            interrupt()
        } catch (error: RuntimeException) {
            releaseSucceeded.set(false)
            Logger.w("MuseLive", "Live audio output release failed (${error.javaClass.simpleName})")
        }
        queue.cancel()
        playback.cancel()
        if (onReleased != null) {
            val jobs = recording + playback
            val outstanding = AtomicInteger(jobs.size)
            jobs.forEach { job ->
                job.invokeOnCompletion { cause ->
                    if (cause != null && cause !is CancellationException) releaseSucceeded.set(false)
                    if (outstanding.decrementAndGet() == 0) onReleased(releaseSucceeded.get())
                }
            }
        }
    }

    private suspend fun write(event: Output.Chunk) {
        var offset = 0
        while (offset < event.bytes.size) {
            val written = synchronized(guard) {
                if (event.generation != generation || event.item != target) return
                val current = player ?: createTrack(event.item).also {
                    player = it
                    routing?.setTrack(it)
                }
                current.write(event.bytes, offset, event.bytes.size - offset, AudioTrack.WRITE_NON_BLOCKING)
                    .also { if (it > 0) frames += it / 2 }
            }
            if (written < 0) error("playback write failed")
            if (written == 0) delay(10) else offset += written
        }
    }

    private suspend fun drain(event: Output.Seal) {
        val played = withTimeoutOrNull(20_000) {
            var complete = false
            while (!complete) {
                complete = synchronized(guard) {
                    if (generation != event.generation || target != event.item) return@withTimeoutOrNull false
                    frames <= heardFrames()
                }
                if (!complete) delay(20)
            }
            true
        } == true
        synchronized(guard) {
            if (generation != event.generation || target != event.item) return
            releasePlayer()
        }
        drained(event.item, played)
    }

    private fun heardFrames(): Long = (player?.playbackHeadPosition?.toLong() ?: 0L).and(0xffff_ffffL).coerceAtMost(frames)

    private fun releasePlayer() {
        generation++
        target = null
        frames = 0
        while (queue.tryReceive().isSuccess) {
            // Chunks from the interrupted item must not play after the next response begins.
        }
        val active = player ?: return
        player = null
        routing?.setTrack(null)
        try {
            active.pause()
            active.flush()
        } finally {
            active.release()
        }
    }

    private fun createTrack(item: LiveAudioItem): AudioTrack {
        val min = AudioTrack.getMinBufferSize(LIVE_SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        return AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format(AudioFormat.CHANNEL_OUT_MONO))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(min, FRAME_BYTES * 4))
            .build()
            .also { track ->
                try {
                    if (audible != null && track.setNotificationMarkerPosition(1) == AudioTrack.SUCCESS) {
                        track.setPlaybackPositionUpdateListener(
                            object : AudioTrack.OnPlaybackPositionUpdateListener {
                                override fun onMarkerReached(rendered: AudioTrack) {
                                    if (synchronized(guard) { rendered === player }) audible.invoke(item)
                                }

                                override fun onPeriodicNotification(track: AudioTrack) = Unit
                            },
                            Handler(Looper.getMainLooper()),
                        )
                    }
                    routing?.prepareTrack(track)
                    track.play()
                } catch (error: RuntimeException) {
                    track.release()
                    throw error
                }
            }
    }

    private fun format(channels: Int) = AudioFormat.Builder()
        .setSampleRate(LIVE_SAMPLE_RATE)
        .setChannelMask(channels)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .build()

    private companion object {
        val recordingGuard = Mutex()
        const val FRAME_BYTES = 1_920
        const val MAX_AUDIO_CHUNK_BYTES = LIVE_SAMPLE_RATE * 2
    }
}
