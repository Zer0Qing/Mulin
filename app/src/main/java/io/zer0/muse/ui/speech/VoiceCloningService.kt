package io.zer0.muse.ui.speech

import io.zer0.common.AppDispatchers
import io.zer0.common.Logger
import io.zer0.common.Result
import kotlinx.coroutines.withContext

/**
 * P2-9: 语音克隆抽象 — 多 Provider 统一接口。
 *
 * 与既有 [CloudTtsService] 解耦:CloudTtsService 负责"文本→音频"合成,
 * 本接口负责"样本音频→可复用 voiceId"的克隆管理(增/列/删)。
 *
 * 按 Provider 抽象组织,单文件内按 provider 分发;
 * 当前实现 [ElevenLabsVoiceCloningProvider],后续可扩展 OpenVoice / Fish Audio 等。
 *
 */
interface VoiceCloningProvider {
    /** Provider 唯一标识(如 "elevenlabs"),与 [VoiceCloningService] 注册键对应。 */
    val providerId: String

    /**
     * 上传样本音频并返回新音色的状态。
     *
     * @param name 用户可读的语音名称
     * @param sample 样本音频和上传元数据
     */
    suspend fun cloneVoice(apiKey: String, name: String, sample: VoiceCloneSample): Result<ClonedVoice>

    /** 列出已克隆的语音。 */
    suspend fun listClonedVoices(apiKey: String): Result<List<ClonedVoice>>

    /** 删除克隆语音。 */
    suspend fun deleteVoice(apiKey: String, voiceId: String): Result<Unit>
}

class VoiceCloneSample(val bytes: ByteArray, val filename: String, val mimeType: String)

enum class VoiceCloneStatus { READY, PROCESSING, VERIFICATION, UNAVAILABLE }

/**
 * 克隆语音数据模型。
 *
 * @param voiceId Provider 返回的 voice id(用于 TTS 合成时引用)
 * @param name 用户可读名称
 * @param createdAt 创建时间戳(毫秒),由 Provider 返回(无则 0)
 * @param category Provider 分类标签(默认 "cloned",便于与预设 voice 区分)
 */
data class ClonedVoice(
    val voiceId: String,
    val name: String,
    val createdAt: Long,
    val category: String = "cloned",
    val status: VoiceCloneStatus = VoiceCloneStatus.READY,
)

/**
 * 语音克隆服务 — 按 providerId 分发到具体 [VoiceCloningProvider]。
 *
 * 构造时注入 providerId → Provider 映射(由 Koin 装配),
 * 所有方法都在 [AppDispatchers.io] 上执行,保证 UI 线程不阻塞。
 */
class VoiceCloningService(
    private val providers: Map<String, VoiceCloningProvider>,
) {
    companion object {
        private const val TAG = "VoiceCloningService"
    }

    /** 获取已注册的 Provider 列表(供 UI 渲染服务商选择器)。 */
    fun availableProviders(): List<String> = providers.keys.toList()

    /**
     * 克隆新语音。
     *
     * @param providerId 服务商标识(必须已注册)
     * @param name 语音名称
     * @param sample 样本音频
     */
    suspend fun cloneVoice(providerId: String, apiKey: String, name: String, sample: VoiceCloneSample): Result<ClonedVoice> =
        withContext(AppDispatchers.io) {
            val provider = providers[providerId]
            if (provider == null) {
                Logger.w(TAG, "未知 voice cloning provider: $providerId")
                return@withContext Result.Error("Unknown provider: $providerId")
            }
            provider.cloneVoice(apiKey.trim(), name, sample)
        }

    /** 列出指定 Provider 的已克隆语音。 */
    suspend fun listClonedVoices(providerId: String, apiKey: String): Result<List<ClonedVoice>> = withContext(AppDispatchers.io) {
        val provider = providers[providerId]
        if (provider == null) {
            Logger.w(TAG, "未知 voice cloning provider: $providerId")
            return@withContext Result.Error("Unknown provider: $providerId")
        }
        provider.listClonedVoices(apiKey.trim())
    }

    /** 删除指定 Provider 的克隆语音。 */
    suspend fun deleteVoice(providerId: String, apiKey: String, voiceId: String): Result<Unit> = withContext(AppDispatchers.io) {
        val provider = providers[providerId]
        if (provider == null) {
            Logger.w(TAG, "未知 voice cloning provider: $providerId")
            return@withContext Result.Error("Unknown provider: $providerId")
        }
        provider.deleteVoice(apiKey.trim(), voiceId)
    }
}
