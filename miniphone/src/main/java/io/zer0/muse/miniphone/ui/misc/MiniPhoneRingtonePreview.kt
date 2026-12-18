package io.zer0.muse.miniphone.ui.misc

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.zer0.common.Logger

internal class MiniPhoneRingtonePreview(private val context: Context) {
    var activeId by mutableStateOf<String?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var focus: AudioFocusRequest? = null
    private var player: MediaPlayer? = null
    private var generation = 0L

    fun toggle(id: String, uri: Uri) {
        val wasActive = activeId == id
        stop()
        failed = false
        if (wasActive) return
        if (uri.scheme != "content" && uri.scheme != "android.resource") {
            failed = true
            return
        }
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val requestGeneration = generation
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { change ->
                if (change < 0 && generation == requestGeneration) stop()
            }
            .build()
        try {
            if (audioManager?.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                failed = true
                return
            }
            focus = request
            val audio = MediaPlayer()
            player = audio
            activeId = id
            audio.setAudioAttributes(attributes)
            audio.setDataSource(context, uri)
            audio.setOnPreparedListener {
                if (player === it) {
                    try {
                        it.start()
                    } catch (failure: IllegalStateException) {
                        fail(failure)
                    }
                }
            }
            audio.setOnCompletionListener { if (player === it) stop() }
            audio.setOnErrorListener { source, _, _ ->
                if (player === source) fail(null)
                true
            }
            audio.prepareAsync()
        } catch (error: Exception) {
            fail(error)
        }
    }

    fun stop() {
        generation++
        val audio = player
        player = null
        activeId = null
        val request = focus
        focus = null
        try {
            audio?.release()
        } finally {
            request?.let { audioManager?.abandonAudioFocusRequest(it) }
        }
    }

    private fun fail(error: Exception?) {
        if (error != null) Logger.w("MiniPhoneRingtone", "无法试听所选音频 (${error.javaClass.simpleName})")
        stop()
        failed = true
    }
}
