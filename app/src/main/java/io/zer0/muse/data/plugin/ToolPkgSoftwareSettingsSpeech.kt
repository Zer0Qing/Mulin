package io.zer0.muse.data.plugin

import io.zer0.muse.asr.AsrConfig
import io.zer0.muse.asr.AsrProviderType
import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.speech.TtsManager
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.put

internal class ToolPkgSoftwareSettingsSpeech(
    private val settings: SettingsRepository,
    private val tts: () -> TtsManager,
) {
    suspend fun call(
        method: ToolPkgSettingsMethod,
        args: JsonObject,
        approve: suspend (ToolPkgSettingsReview) -> Unit,
        recheck: suspend () -> Unit,
    ): JsonObject {
        val media = settings.mediaConfigFlow.first()
        val asr = settings.asrConfigFlow.first()
        return when (method) {
            ToolPkgSettingsMethod.getSpeechServicesConfig -> buildJsonObject {
                put("ttsServiceType", ttsType(media))
                put("sttServiceType", sttType(asr))
                put("ttsSpeechRate", media.ttsSpeechRate)
                put("ttsPitch", media.ttsPitch)
                put("ttsCleanerRegexs", JsonArray(emptyList()))
                put("ttsHttpConfig", buildJsonObject {})
                put("sttHttpConfig", buildJsonObject {})
            }
            ToolPkgSettingsMethod.setSpeechServicesConfig -> {
                val options = args.settingsOptions()
                options.requireSettingsFields(setOf("tts_speech_rate", "tts_pitch"))
                val rate = options.multiplier("tts_speech_rate")
                val pitch = options.multiplier("tts_pitch")
                requireSettings(rate != null || pitch != null) { "Supply a speech rate or pitch" }
                approve(ToolPkgSettingsReview(method, "").displayData(options))
                recheck()
                val updated = media.withSpeechControls(rate, pitch)
                settings.updateMediaConfig { current ->
                    requireSettings(
                        current.ttsSpeechRate == media.ttsSpeechRate && current.ttsPitch == media.ttsPitch &&
                            current.ttsEngine == media.ttsEngine,
                    ) { "Speech settings changed while awaiting approval" }
                    current.withSpeechControls(rate, pitch)
                }
                buildJsonObject {
                    put("updated", true)
                    put("changedFields", JsonArray(options.keys.map(::JsonPrimitive)))
                    put("ttsServiceType", ttsType(updated))
                    put("sttServiceType", sttType(asr))
                }
            }
            ToolPkgSettingsMethod.testTtsPlayback -> {
                val text = args.requiredText("text", 512)
                val options = args.settingsOptions()
                options.requireSettingsFields(setOf("speech_rate", "pitch", "interrupt"))
                val interrupt = options["interrupt"]?.let {
                    requireSettingsValue((it as? JsonPrimitive)?.booleanOrNull) { "Invalid interrupt" }
                } ?: true
                val rate = options.multiplier("speech_rate") ?: media.ttsSpeechRate
                val pitch = options.multiplier("pitch") ?: media.ttsPitch
                requireSettings(media.ttsEngine == "system") { "Use Voice Settings to test cloud speech" }
                approve(ToolPkgSettingsReview(method, text, "$rate× / $pitch"))
                recheck()
                requireSettings(settings.mediaConfigFlow.first() == media) { "Speech settings changed while awaiting approval" }
                requireSettings(tts().playToolPkgSystemSample(text, media, rate, pitch, interrupt, recheck)) {
                    "System speech playback did not complete"
                }
                buildJsonObject {
                    put("ttsServiceType", "SIMPLE_TTS")
                    put("providerClass", "system")
                    put("initialized", true)
                    put("playbackTriggered", true)
                    put("interrupt", interrupt)
                    put("textLength", text.length)
                    put("speechRate", rate)
                    put("pitch", pitch)
                }
            }
            else -> throw ToolPkgSettingsRejection("Unknown speech operation")
        }
    }

    private fun ttsType(media: MediaConfig): String = when (media.ttsEngine) {
        "system" -> "SIMPLE_TTS"
        "openai" -> "OPENAI_TTS"
        "minimax" -> "MINIMAX_TTS"
        "siliconflow" -> "SILICONFLOW_TTS"
        else -> "HTTP_TTS"
    }

    private fun sttType(asr: AsrConfig): String = when (asr.provider) {
        AsrProviderType.OPENAI_WHISPER, AsrProviderType.AGNES -> "OPENAI_STT"
        else -> asr.provider.name
    }

    private fun JsonObject.multiplier(name: String): Float? = get(name)?.let {
        val value = (it as? JsonPrimitive)?.floatOrNull
        requireSettings(value != null && value in 0.5f..2f) { "$name must be between 0.5 and 2" }
        value
    }
}
