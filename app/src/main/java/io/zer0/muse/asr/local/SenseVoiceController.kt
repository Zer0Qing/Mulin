package io.zer0.muse.asr.local

import android.content.Context
import io.zer0.common.Logger
import io.zer0.muse.asr.ASRController
import io.zer0.muse.asr.ASRState
import io.zer0.muse.asr.ASRStatus
import io.zer0.muse.asr.AsrAudioCapture
import io.zer0.muse.asr.AudioAmplitude.appendAmplitude
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import android.media.AudioRecord

/**
 * 本地 SenseVoice 识别控制器（整段识别，非流式）。
 *
 * 与流式 Provider 的差异：录音期间只更新振幅波形，不出中间字；松手后才做
 * 前处理 + ONNX 推理，一次性出最终文本。状态映射沿用现有枚举：
 * Listening（录音）→ Stopping（推理）→ Idle（出字）。
 *
 * 模型加载是懒式的：第一次识别要等模型进内存（数秒），期间状态停在 Stopping。
 * 空闲超时释放由 [IdleWatcher] 配合 [SenseVoiceEngine.release] 完成 —— 调用方
 * dispose 本控制器不释放引擎，因为引擎是进程级共享的。
 */
internal class SenseVoiceController(
    private val appContext: Context,
    private val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    private val withItn: Boolean = true,
) : ASRController {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler)

    private val _state = MutableStateFlow(ASRState(isAvailable = true))
    override val state: StateFlow<ASRState> = _state.asStateFlow()

    private class Capture(sampleRate: Int, val onTranscript: ((String) -> Unit)?) {
        val pcm = BoundedAsrPcm(sampleRate)
        var recording: Job? = null
    }

    private val stateLock = Any()
    private var active: Capture? = null
    private var disposed = false

    override fun start(onTranscriptChange: ((String) -> Unit)?) {
        synchronized(stateLock) {
            if (disposed || active != null) return
            if (!LocalModelStore.isReady(appContext)) {
                _state.value = ASRState(
                    status = ASRStatus.Error,
                    errorMessage = appContext.getString(io.zer0.muse.R.string.asr_local_error_model_missing),
                )
                return
            }
            val capture = Capture(sampleRate, onTranscriptChange)
            active = capture
            _state.value = ASRState(status = ASRStatus.Connecting, isAvailable = true)
            capture.recording = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
                captureDevice.withLock { record(capture) }
            }
            capture.recording?.start()
        }
    }

    private suspend fun record(capture: Capture) {
        var ownedRecorder: AudioRecord? = null
        try {
            synchronized(stateLock) {
                if (active !== capture || _state.value.status != ASRStatus.Connecting) return
            }
            val session = AsrAudioCapture.create(sampleRate, TAG)
            if (session == null) {
                failRecording(capture, appContext.getString(io.zer0.muse.R.string.asr_error_mic_init_failed))
                return
            }
            val recorder = session.recorder
            ownedRecorder = recorder
            synchronized(stateLock) {
                if (active !== capture || _state.value.status != ASRStatus.Connecting) return
            }
            recorder.startRecording()
            synchronized(stateLock) {
                if (active !== capture || _state.value.status != ASRStatus.Connecting) return
                _state.value = _state.value.copy(status = ASRStatus.Listening)
            }
            val buffer = ByteArray(session.bufferSize)
            while (true) {
                val read = recorder.read(buffer, 0, buffer.size, AudioRecord.READ_NON_BLOCKING)
                when {
                    read > 0 -> {
                        val atLimit = synchronized(stateLock) {
                            if (active !== capture || _state.value.status != ASRStatus.Listening) return
                            val amplitude = io.zer0.muse.asr.AudioAmplitude.calculateRmsAmplitude(buffer, read)
                            _state.value = _state.value.copy(amplitudes = _state.value.amplitudes.appendAmplitude(amplitude))
                            capture.pcm.append(buffer, read)
                        }
                        // Keep the capped clip pending until the same gesture commits or cancels it.
                        if (atLimit) return
                    }
                    read == 0 -> delay(10L)
                    else -> {
                        failRecording(capture, appContext.getString(io.zer0.muse.R.string.asr_error_capture_failed, read))
                        return
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "录音失败", e)
            failRecording(capture, e.message ?: appContext.getString(io.zer0.muse.R.string.asr_error_capture_generic))
        } finally {
            ownedRecorder?.let { recorder ->
                runCatching {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
                }.onFailure { Logger.w(TAG, "录音停止失败，继续释放麦克风", it) }
                runCatching { recorder.release() }.onFailure { Logger.w(TAG, "录音器释放失败", it) }
            }
        }
    }

    override fun stop() {
        synchronized(stateLock) { active?.let(::stopCapture) }
    }

    private fun stopCapture(capture: Capture) {
        synchronized(stateLock) {
            if (active !== capture || !isCapturing()) return
            _state.value = _state.value.copy(status = ASRStatus.Stopping)
            capture.recording?.cancel()
            scope.launch(Dispatchers.IO) {
                try {
                    // The capture coroutine is the sole owner of the recorder and releases it before inference.
                    capture.recording?.join()
                    val text = transcribePcm(capture.pcm.toByteArray()).orEmpty()
                    synchronized(stateLock) {
                        if (active !== capture) return@launch
                        active = null
                        _state.value = _state.value.copy(status = ASRStatus.Idle, transcript = text, amplitudes = emptyList())
                        if (text.isNotBlank()) capture.onTranscript?.invoke(text)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w(TAG, "本地识别失败", e)
                    synchronized(stateLock) {
                        if (active === capture) {
                            finishWithError(e.message ?: appContext.getString(io.zer0.muse.R.string.asr_local_error_inference))
                        }
                    }
                }
            }
        }
    }

    private fun failRecording(capture: Capture, message: String) {
        synchronized(stateLock) {
            if (active === capture && isCapturing()) finishWithError(message)
        }
    }

    private fun isCapturing(): Boolean =
        _state.value.status == ASRStatus.Connecting || _state.value.status == ASRStatus.Listening

    private fun finishWithError(message: String) {
        active = null
        _state.value = _state.value.copy(status = ASRStatus.Error, errorMessage = message, amplitudes = emptyList())
    }

    /**
     * PCM → 文本。模型未加载时先加载（首次约数秒），失败抛异常给 [stop] 转 Error。
     */
    private suspend fun transcribePcm(pcm: ByteArray): String? = withContext(Dispatchers.Default) {
        if (pcm.size < MIN_PCM_BYTES) {
            Logger.d(TAG, "音频过短(${pcm.size} bytes)，跳过识别")
            return@withContext null
        }
        val shorts = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val samples = ShortArray(shorts.remaining())
        shorts.get(samples)

        val modelDir = LocalModelStore.modelDir(appContext)
        SenseVoiceEngine.ensureLoaded(modelDir)
        val vocab = LocalModelStore.loadTokens(appContext)
        val ids = SenseVoiceEngine.recognize(samples, sampleRate, withItn)
        SenseVoiceTokens.decode(ids.toList(), vocab).trim().takeIf { it.isNotEmpty() }
    }

    override fun dispose() {
        synchronized(stateLock) {
            if (disposed) return
            disposed = true
            active = null
            scope.cancel()
            _state.value = _state.value.copy(status = ASRStatus.Idle, amplitudes = emptyList())
        }
    }

    companion object {
        private const val TAG = "SenseVoiceController"
        private val captureDevice = Mutex()

        /** 16 kHz 固定采样率（模型训练采样率）。 */
        const val DEFAULT_SAMPLE_RATE = 16_000

        /** 最短音频：16 kHz 16-bit 单声道 200 ms ≈ 6400 bytes，过短识别必空。 */
        private const val MIN_PCM_BYTES = 6_400
    }
}

/**
 * WAV 字节 → PCM short 数组（小工具，供 [OneShotAsrTranscriber] 本地分支复用）。
 *
 * 只解析 16-bit PCM WAV；其他格式返回 null（调用方按"不支持"处理）。
 */
internal fun parseWavPcm(wavBytes: ByteArray): Pair<ShortArray, Int>? {
    if (wavBytes.size < 44) return null
    val buf = ByteBuffer.wrap(wavBytes).order(ByteOrder.LITTLE_ENDIAN)
    if (buf.int != 0x46464952) return null // "RIFF"
    buf.int // riff size
    if (buf.int != 0x45564157) return null // "WAVE"
    var sampleRate = 0
    var channels = 0
    var bitsPerSample = 0
    var data: ByteArray? = null
    while (buf.remaining() >= 8) {
        val chunkId = buf.int
        val chunkSize = buf.int
        when (chunkId) {
            0x20746D66 -> { // "fmt "
                if (chunkSize < 16) return null
                buf.getShort() // audio format
                channels = buf.short.toInt()
                sampleRate = buf.int
                buf.int // byte rate
                buf.getShort() // block align
                bitsPerSample = buf.short.toInt()
                val skip = chunkSize - 16
                if (skip > 0) buf.position(buf.position() + skip)
            }
            0x61746164 -> { // "data"
                val size = minOf(chunkSize, buf.remaining())
                data = ByteArray(size)
                buf.get(data)
            }
            else -> {
                val skip = chunkSize + (chunkSize and 1) // RIFF chunk 对齐到 2 字节
                if (skip > buf.remaining()) return null
                buf.position(buf.position() + skip)
            }
        }
    }
    if (sampleRate <= 0 || channels <= 0 || bitsPerSample != 16 || data == null) return null
    val shortBuf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    val interleaved = ShortArray(shortBuf.remaining())
    shortBuf.get(interleaved)
    // 多声道混到单声道（取平均）
    val mono = if (channels == 1) {
        interleaved
    } else {
        ShortArray(interleaved.size / channels) { i ->
            var sum = 0
            for (c in 0 until channels) sum += interleaved[i * channels + c]
            (sum / channels).toShort()
        }
    }
    return mono to sampleRate
}
