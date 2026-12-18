package io.zer0.muse.ui.speech

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import io.zer0.common.Logger

internal class VoiceAudioFocus(private val context: Context) {
    private var request: AudioFocusRequest? = null
    private var focusGeneration = 0L

    fun acquire(earpiece: Boolean = false, onLoss: () -> Unit): Boolean {
        release()
        val manager = context.getSystemService(AudioManager::class.java) ?: return false
        return runCatching {
            val attributes = AudioAttributes.Builder()
                .setUsage(if (earpiece) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val generation = ++focusGeneration
            val next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener({ change ->
                    if (focusGeneration == generation && change < 0) onLoss()
                }, Handler(Looper.getMainLooper()))
                .build()
            if (manager.requestAudioFocus(next) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                focusGeneration++
                return false
            }
            request = next
            true
        }.onFailure { Logger.w("VoiceAudioFocus", "无法申请音频焦点", it) }.getOrDefault(false)
    }

    fun release() {
        val previous = request ?: return
        request = null
        focusGeneration++
        runCatching { context.getSystemService(AudioManager::class.java)?.abandonAudioFocusRequest(previous) }
            .onFailure { Logger.w("VoiceAudioFocus", "无法释放音频焦点", it) }
    }
}
