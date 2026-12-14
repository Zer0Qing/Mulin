package io.zer0.muse.tools

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * P1-3b 拆域：TTS 工具实现。
 * 由 TtsToolsRegistrar 注册到 ToolRegistry。
 */
class TtsToolsImpl(
    private val context: Context,
    private val mediaGenTools: MediaGenToolsImpl? = null,
) {

    suspend fun speak(args: Map<String, String>): String {
        val text = args["text"]?.takeIf { it.isNotBlank() }
            ?: return context.getString(R.string.tool_url_missing)
        val gen = mediaGenTools
        if (gen != null && gen.hasActiveHost()) {
            return gen.execSendVoice(args)
        }
        val language = args["language"]
        val rate = args["rate"]?.toFloatOrNull()?.coerceIn(0.25f, 4.0f) ?: 1.0f
        return resultOf {
            val result = speakWithTts(text, language, rate)
            if (result) {
                context.getString(R.string.tool_speak_text_success, text.take(50))
            } else {
                context.getString(R.string.tool_speak_text_failed)
            }
        }.onError { msg, _ -> Logger.w("TtsTools", "TTS 失败: $msg") }
            .getOrNull() ?: context.getString(R.string.tool_speak_text_failed)
    }

    private suspend fun speakWithTts(text: String, language: String?, rate: Float): Boolean {
        val initialized = CompletableDeferred<Int>()
        val completed = CompletableDeferred<Boolean>()
        val engine = TextToSpeech(context) { initialized.complete(it) }
        try {
            if (withTimeoutOrNull(10_000L) { initialized.await() } != TextToSpeech.SUCCESS) return false
            if (engine.setSpeechRate(rate) != TextToSpeech.SUCCESS) return false
            if (!language.isNullOrBlank() && engine.setLanguage(java.util.Locale.forLanguageTag(language)) < 0) return false
            val id = java.util.UUID.randomUUID().toString()
            val listener = object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    if (utteranceId == id) completed.complete(true)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    if (utteranceId == id) completed.complete(false)
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    if (utteranceId == id) completed.complete(false)
                }
                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    if (utteranceId == id) completed.complete(false)
                }
            }
            if (engine.setOnUtteranceProgressListener(listener) != TextToSpeech.SUCCESS) return false
            return acceptedSpeech(engine.speak(text, TextToSpeech.QUEUE_FLUSH, android.os.Bundle(), id), completed)
        } finally {
            runCatching { engine.shutdown() }.onFailure { Logger.w("TtsTools", "Speech engine cleanup failed", it) }
        }
    }
}

internal suspend fun acceptedSpeech(status: Int, completed: kotlinx.coroutines.Deferred<Boolean>): Boolean =
    status == TextToSpeech.SUCCESS && withTimeoutOrNull(180_000L) { completed.await() } == true
