package io.zer0.muse.ui.speech

import io.zer0.muse.data.MediaConfig
import io.zer0.muse.data.SpeechConnection

/**
 * 一次引擎切换的产物。
 *
 * @param config 要落库的新配置（引擎已换成新的）
 * @param voiceReset 旧音色不属于新引擎、已被清空 —— UI 据此提示「音色已重置，请重新选择」
 */
data class TtsEngineSwitchResult(
    val config: MediaConfig,
    val voiceReset: Boolean,
)

/**
 * 切换 TTS 引擎时同步处理音色 id。
 *
 * 只换 [MediaConfig.ttsEngine] 会留下一份上一个引擎的音色 id：上游按新引擎解析这个 id，
 * 得到的是 4xx，然后整条链路静默回落到系统 TTS。所以切换时校验一次，
 * 不属于新引擎就置空（各合成实现遇到空音色都用自家默认音色，不会再 4xx）。
 */
object TtsEngineSwitch {

    /** 系统 TTS 的引擎 id（见 [MediaConfig.ttsEngine] 默认值）。 */
    private const val SYSTEM_ENGINE = "system"

    fun apply(config: MediaConfig, newEngine: String): TtsEngineSwitchResult {
        if (newEngine == config.ttsEngine) return TtsEngineSwitchResult(config, false)
        val profiles = config.savedConnections + (
            config.ttsEngine to SpeechConnection(
                config.ttsApiKey, config.ttsEndpoint, config.ttsModel, config.ttsFollowProvider,
                config.ttsProviderId, config.ttsModelId, config.ttsVoice,
            )
            )
        val next = profiles[newEngine]
        val voice = when {
            newEngine == SYSTEM_ENGINE -> config.ttsVoice
            next != null -> next.voice
            else -> config.ttsVoice.takeIf { CloudTtsService.builtInVoiceIds(newEngine)?.contains(it) == true }.orEmpty()
        }
        return TtsEngineSwitchResult(
            config.copy(
                ttsEngine = newEngine, ttsVoice = voice, ttsApiKey = next?.key.orEmpty(),
                ttsEndpoint = next?.url.orEmpty(), ttsModel = next?.model.orEmpty(),
                ttsFollowProvider = next?.follow ?: false, ttsProviderId = next?.providerId.orEmpty(),
                ttsModelId = next?.modelId.orEmpty(), savedConnections = profiles - newEngine,
            ),
            voiceReset = config.ttsVoice.isNotBlank() && voice.isBlank(),
        )
    }
}
