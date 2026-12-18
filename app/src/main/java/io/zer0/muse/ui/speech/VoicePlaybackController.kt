package io.zer0.muse.ui.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.zer0.common.Logger
import io.zer0.muse.util.GlobalCoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * 语音播放状态。
 *
 * [uri] 是"当前占用播放权"的那条语音；为空即空闲。[positionMs] 只在播放/暂停期间有效，
 * 复位后清 0。[playedUris] 跟踪本会话内点播过的语音条，用于隐藏未听红点。
 */
data class VoicePlaybackState(
    val uri: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val speed: Float = 1.0f,
    val earpieceMode: Boolean = false,
    val playedUris: Set<String> = emptySet(),
)

/** 播放引擎端口（测试注入假实现，避免触碰真实音频栈）。 */
interface VoiceAudioPlayer {
    fun load(file: File, onCompletion: () -> Unit, onError: (Throwable) -> Unit): Boolean
    fun start()
    fun pause()
    fun positionMs(): Long
    fun seekTo(positionMs: Long) {}
    fun setSpeed(speed: Float) {}
    fun setEarpieceMode(earpiece: Boolean) {}
    fun release()
}

/** 基于系统 [MediaPlayer] 的实现（支持听筒/扬声器切换与倍速）。 */
class MediaPlayerVoiceAudioPlayer : VoiceAudioPlayer {
    private var player: MediaPlayer? = null
    private var prepared = false
    private var pendingSeekMs: Long? = null
    private var pendingSpeed: Float = 1.0f
    private var earpiece: Boolean = false
    private var playRequested = false

    override fun setSpeed(speed: Float) {
        pendingSpeed = speed
        val mp = player ?: return
        if (prepared && playRequested) applySpeed(mp)
    }

    private fun applySpeed(mp: MediaPlayer) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        runCatching {
            mp.playbackParams = mp.playbackParams.setSpeed(pendingSpeed)
        }.onFailure { Logger.w(TAG, "语音倍速设置失败: ${it.message}") }
    }

    override fun setEarpieceMode(earpiece: Boolean) {
        this.earpiece = earpiece
    }

    override fun load(file: File, onCompletion: () -> Unit, onError: (Throwable) -> Unit): Boolean = runCatching {
        release()
        val mp = MediaPlayer()
        player = mp
        playRequested = true
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(if (earpiece) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        mp.setDataSource(file.absolutePath)
        mp.setOnPreparedListener { ready ->
            if (player !== ready) return@setOnPreparedListener
            prepared = true
            pendingSeekMs?.let { target ->
                pendingSeekMs = null
                runCatching { ready.seekTo(target.toInt()) }
                    .onFailure { Logger.w(TAG, "语音起播后跳转失败: ${it.message}") }
            }
            if (playRequested) {
                runCatching { start() }.onFailure { e ->
                    Logger.w(TAG, "语音起播失败: ${e.message}")
                    onError(e)
                }
            }
        }
        mp.setOnCompletionListener { onCompletion() }
        mp.setOnErrorListener { _, what, extra ->
            onError(IllegalStateException("MediaPlayer error what=$what extra=$extra"))
            true
        }
        mp.prepareAsync()
        true
    }.getOrElse { e ->
        Logger.w(TAG, "语音装载失败: ${e.message}")
        runCatching { release() }
        onError(e)
        false
    }

    override fun start() {
        val mp = player ?: return
        playRequested = true
        if (!prepared) return
        mp.start()
        applySpeed(mp)
    }

    override fun pause() {
        playRequested = false
        val mp = player ?: return
        if (!prepared) return
        runCatching { mp.pause() }.onFailure { Logger.w(TAG, "语音暂停失败: ${it.message}") }
    }

    override fun positionMs(): Long = runCatching {
        val mp = player ?: return 0L
        if (!prepared) 0L else mp.currentPosition.toLong()
    }.getOrDefault(0L)

    override fun seekTo(positionMs: Long) {
        val mp = player ?: return
        if (!prepared) {
            pendingSeekMs = positionMs
            return
        }
        runCatching { mp.seekTo(positionMs.toInt()) }
            .onFailure { Logger.w(TAG, "语音跳转失败: ${it.message}") }
    }

    override fun release() {
        val mp = player ?: return
        player = null
        prepared = false
        playRequested = false
        pendingSeekMs = null
        runCatching { mp.release() }.onFailure { Logger.w(TAG, "语音播放器释放失败: ${it.message}") }
    }

    private companion object {
        private const val TAG = "MediaPlayerVoiceAudioPlayer"
    }
}

/**
 * 语音消息共享播放控制器（单例）。
 *
 *  - 与 TTS 朗读互斥（起播前触发 [onBeforePlay]）并托管系统音频焦点；
 *  - 支持倍速循环（1.0x / 1.5x / 2.0x）、听筒/扬声器切换与自然播完连续回调。
 */
class VoicePlaybackController(
    private val appContext: Context? = null,
    private val onBeforePlay: (() -> Unit)? = null,
    private val requestEarpiece: (() -> Boolean)? = null,
    private val playerFactory: () -> VoiceAudioPlayer = { MediaPlayerVoiceAudioPlayer() },
) {
    var state: VoicePlaybackState by mutableStateOf(VoicePlaybackState())
        private set

    private var player: VoiceAudioPlayer? = null
    private var activeCompletion: (() -> Unit)? = null

    /** 播放代次：每次 stop/play 递增，旧引擎迟到的回调不得停掉新播放。 */
    private var playbackGeneration = 0L
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + GlobalCoroutineExceptionHandler) }
    private var ticker: Job? = null
    private val focus = appContext?.let(::VoiceAudioFocus)
    private var restoreRoute: (() -> Unit)? = null

    /** 点按：切换同一条语音的播放/暂停；换一条则停掉上一条再起播。 */
    fun toggle(uri: String, file: File, onCompleted: (() -> Unit)? = null) {
        val current = state
        if (current.uri == uri) {
            activeCompletion = onCompleted
            if (current.isPlaying) pause() else resume(file)
            return
        }
        stop()
        play(uri, file, onCompleted)
    }

    /** 拖动进度。不是当前条时先起播再跳；位置钳到 >=0。 */
    fun seek(uri: String, file: File, positionMs: Long, onCompleted: (() -> Unit)? = null) {
        val ms = positionMs.coerceAtLeast(0L)
        if (state.uri != uri) {
            stop()
            play(uri, file, onCompleted)
        } else {
            activeCompletion = onCompleted
        }
        if (state.uri != uri) return
        player?.seekTo(ms)
        state = state.copy(positionMs = ms)
    }

    /** 循环切换倍速：1.0x → 1.5x → 2.0x → 1.0x。 */
    fun cycleSpeed() {
        val next = when {
            state.speed < 1.25f -> 1.5f
            state.speed < 1.75f -> 2.0f
            else -> 1.0f
        }
        state = state.copy(speed = next)
        player?.setSpeed(next)
    }

    /** 切换听筒/扬声器并在需要时保持当前进度续播。 */
    fun toggleEarpiece(file: File?) {
        val nextEarpiece = !state.earpieceMode
        val activeUri = state.uri
        val savedPos = player?.positionMs()?.takeIf { it > 0L } ?: state.positionMs
        val wasPlaying = state.isPlaying
        val completion = activeCompletion
        if (wasPlaying && file == null) return
        state = state.copy(earpieceMode = nextEarpiece)
        if (activeUri == null) return
        if (file != null && wasPlaying) {
            stop()
            play(activeUri, file, completion, savedPos)
        } else if (!wasPlaying) {
            playbackGeneration++
            player?.release()
            player = null
        }
    }

    /** 停掉当前语音并释放播放器与音频焦点（切后台/离开页面/换条时调用）。 */
    fun stop() {
        playbackGeneration++
        ticker?.cancel()
        ticker = null
        activeCompletion = null
        val current = player
        player = null
        current?.let { runCatching { it.release() } }
        releaseOutput()
        if (state.uri != null || state.isPlaying || state.positionMs != 0L) {
            state = state.copy(uri = null, isPlaying = false, positionMs = 0L)
        }
    }

    /** 只有 [uri] 正是当前那条时才停。 */
    fun stopIfActive(uri: String) {
        if (state.uri == uri) stop()
    }

    private fun play(uri: String, file: File, onCompleted: (() -> Unit)? = null, positionMs: Long = 0L) {
        onBeforePlay?.invoke()
        if (!acquireOutput()) {
            if (state.earpieceMode) {
                activeCompletion = onCompleted
                state = state.copy(uri = uri, positionMs = positionMs, earpieceMode = false, isPlaying = false)
                reportRouteFailure()
            }
            return
        }
        activeCompletion = onCompleted
        val generation = playbackGeneration
        val engine = playerFactory()
        engine.setEarpieceMode(state.earpieceMode)
        engine.setSpeed(state.speed)
        val loaded = runCatching {
            engine.load(
                file = file,
                onCompletion = {
                    if (playbackGeneration == generation) {
                        val cb = activeCompletion
                        stop()
                        cb?.invoke()
                    }
                },
                onError = { if (playbackGeneration == generation) stop() },
            )
        }.getOrElse { e ->
            Logger.w(TAG, "语音播放器装载异常: ${e.message}")
            false
        }
        if (!loaded) {
            runCatching { engine.release() }
            stop()
            return
        }
        player = engine
        if (positionMs > 0L) engine.seekTo(positionMs)
        state = state.copy(
            uri = uri,
            isPlaying = true,
            positionMs = positionMs,
            playedUris = state.playedUris + uri,
        )
        startTicker()
    }

    private fun pause() {
        ticker?.cancel()
        ticker = null
        player?.let { runCatching { it.pause() } }
        releaseOutput()
        state = state.copy(isPlaying = false, positionMs = player?.positionMs() ?: state.positionMs)
    }

    private fun resume(file: File) {
        val engine = player
        val uri = state.uri
        if (engine == null || uri == null) {
            if (uri != null) play(uri, file, activeCompletion, state.positionMs)
            return
        }
        onBeforePlay?.invoke()
        if (!acquireOutput()) {
            if (state.earpieceMode) {
                state = state.copy(earpieceMode = false)
                playbackGeneration++
                engine.release()
                player = null
                reportRouteFailure()
            }
            return
        }
        engine.setEarpieceMode(state.earpieceMode)
        val started = runCatching { engine.start() }.isSuccess
        if (!started) {
            stop()
            return
        }
        state = state.copy(isPlaying = true)
        startTicker()
    }

    private fun reportRouteFailure() {
        appContext?.let { io.zer0.muse.ui.common.feedback.MuseToast.show(it.getString(io.zer0.muse.R.string.audio_earpiece_failed)) }
    }

    private fun acquireOutput(): Boolean {
        if (focus?.acquire(state.earpieceMode) { if (state.isPlaying) pause() } == false) return false
        if (!state.earpieceMode || (requestEarpiece?.invoke() ?: routeToEarpiece())) return true
        releaseOutput()
        return false
    }

    private fun releaseOutput() {
        val restore = restoreRoute
        restoreRoute = null
        runCatching { restore?.invoke() }.onFailure { Logger.w(TAG, "无法恢复原有音频路由", it) }
        focus?.release()
    }

    @Suppress("DEPRECATION")
    private fun routeToEarpiece(): Boolean {
        val context = appContext ?: return true
        return runCatching {
            val manager = context.getSystemService(AudioManager::class.java) ?: return false
            val previousMode = manager.mode
            if (previousMode == AudioManager.MODE_IN_CALL) return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val previousDevice = manager.communicationDevice
                val earpiece = manager.availableCommunicationDevices
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE } ?: return false
                restoreRoute = {
                    try {
                        if (previousMode != AudioManager.MODE_IN_COMMUNICATION || previousDevice == null ||
                            !manager.setCommunicationDevice(previousDevice)
                        ) {
                            manager.clearCommunicationDevice()
                        }
                    } finally {
                        manager.mode = previousMode
                    }
                }
                manager.mode = AudioManager.MODE_IN_COMMUNICATION
                manager.setCommunicationDevice(earpiece)
            } else {
                if (manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).none {
                        it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
                    }
                ) {
                    return false
                }
                val previousSpeaker = manager.isSpeakerphoneOn
                restoreRoute = {
                    try {
                        manager.isSpeakerphoneOn = previousSpeaker
                    } finally {
                        manager.mode = previousMode
                    }
                }
                manager.mode = AudioManager.MODE_IN_COMMUNICATION
                manager.isSpeakerphoneOn = false
                true
            }
        }.onFailure { Logger.w(TAG, "无法切换到听筒", it) }.getOrDefault(false)
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                delay(PROGRESS_INTERVAL_MS)
                val engine = player ?: break
                val position = runCatching { engine.positionMs() }.getOrDefault(0L)
                if (state.isPlaying && position != state.positionMs) {
                    state = state.copy(positionMs = position)
                }
            }
        }
    }

    private companion object {
        private const val TAG = "VoicePlaybackController"
        private const val PROGRESS_INTERVAL_MS = 100L
    }
}
