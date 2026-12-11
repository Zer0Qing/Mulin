package io.zer0.muse.ui.speech

import io.zer0.common.Logger
import io.zer0.common.Result
import io.zer0.common.resultOf
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * B6-04: Fish Audio 语音克隆 Provider。
 *
 * 端点（默认 https://api.fish.audio）：
 * - POST   /model             multipart 上传样本 + 元信息，返回 _id（voice id）
 * - GET    /model?self=true&page_size=100 列出已克隆音色
 * - DELETE /model/{id}        删除音色
 *
 * v2.6.1 (#3): 修正为官方实际端点与字段 ——
 *   旧实现打的是 `/v1/voices`（该路径不存在）且只发 `name`/`files` 字段，
 *   导致用户拿正确 apiKey 也稳定报错。官方创建模型需 multipart 的
 *   `type=tts` / `title` / `train_mode=fast` / `visibility` / `voices=@file`，
 *   返回体为模型对象（`_id` 为音色 id，`state` 为训练状态）。
 *   注意：TTS 合成端点仍是 /v1/tts（见 CloudTtsService），与克隆不同域。
 *
 * 认证：`Authorization: Bearer {apiKey}`，与 [CloudTtsService.synthesizeFishAudio] 一致。
 */
class FishAudioVoiceCloningProvider(
    private val client: OkHttpClient,
    endpoint: String = DEFAULT_ENDPOINT,
) : VoiceCloningProvider {

    private val baseUrl = normalizeEndpoint(endpoint)

    private val timedClient: OkHttpClient by lazy {
        client.newBuilder()
            .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    override val providerId: String = "fish"

    override suspend fun cloneVoice(apiKey: String, name: String, sample: VoiceCloneSample): Result<ClonedVoice> =
        withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (apiKey.isBlank()) return@withContext Result.Error("Fish Audio apiKey is empty")
            resultOf {
                if (sample.bytes.isEmpty()) throw VoiceCloneFailure(VoiceCloneFailure.Kind.SAMPLE)

                val multipart = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    // v2.6.1 (#3): 官方创建模型字段 —— type=tts / title / train_mode=fast
                    //   / visibility=private / voices=样本文件。
                    .addFormDataPart("type", "tts")
                    .addFormDataPart("title", name)
                    .addFormDataPart("train_mode", "fast")
                    .addFormDataPart("visibility", "private")
                    .addFormDataPart("voices", sample.filename, sample.bytes.toRequestBody(sample.mimeType.toMediaType()))
                    .build()
                val req = Request.Builder()
                    .url("$baseUrl/model")
                    .header("Authorization", "Bearer ${apiKey.trim()}")
                    .header("Accept", "application/json")
                    .post(multipart)
                    .build()

                timedClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw VoiceCloneFailure.http(resp.code, uploading = true)
                    }
                    val root = parseJson(resp.body.string())
                    // 官方返回模型对象，音色 id 在 _id（兼容 id / voice_id 变体）。
                    root.toClonedVoice(name)?.copy(createdAt = System.currentTimeMillis())
                        ?: throw IOException("Fish Audio cloneVoice response missing _id")
                }
            }
        }

    override suspend fun listClonedVoices(apiKey: String): Result<List<ClonedVoice>> = withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.Error("Fish Audio apiKey is empty")
        resultOf {
            val req = Request.Builder()
                .url("$baseUrl/model?self=true&page_size=100")
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .header("Accept", "application/json")
                .get()
                .build()
            timedClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw VoiceCloneFailure.http(resp.code)
                }
                val root = parseJson(resp.body.string())
                // v2.6.1 (#3): 官方列表返回 {items:[...]}（兼容 voices 别名）。
                val arr = root["items"] as? JsonArray
                    ?: root["voices"] as? JsonArray
                    ?: throw IOException("Fish Audio listVoices response missing items[]")
                arr.mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    val type = obj["type"]?.jsonPrimitive?.contentOrNull
                    if (type != null && type != "tts") return@mapNotNull null
                    obj.toClonedVoice()
                }.distinctBy { it.voiceId }
            }
        }
    }

    override suspend fun deleteVoice(apiKey: String, voiceId: String): Result<Unit> = withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (apiKey.isBlank()) return@withContext Result.Error("Fish Audio apiKey is empty")
        resultOf {
            val req = Request.Builder()
                .url("$baseUrl/model".toHttpUrl().newBuilder().addPathSegment(voiceId).build())
                .header("Authorization", "Bearer ${apiKey.trim()}")
                .header("Accept", "application/json")
                .delete()
                .build()
            timedClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw VoiceCloneFailure.http(resp.code)
                }
                Logger.i(TAG, "Deleted voice: voiceId=$voiceId")
                Unit
            }
        }
    }

    private fun JsonObject.toClonedVoice(fallbackName: String? = null): ClonedVoice? {
        val voiceId = (this["_id"] ?: this["id"] ?: this["voice_id"])?.jsonPrimitive?.contentOrNull
            ?.takeIf(String::isNotBlank) ?: return null
        val name = (this["title"] ?: this["name"])?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
            ?: fallbackName ?: voiceId
        val status = when ((this["state"] ?: this["status"])?.jsonPrimitive?.contentOrNull?.lowercase()) {
            "trained", "ready", "succeeded", null -> VoiceCloneStatus.READY
            "failed", "rejected" -> VoiceCloneStatus.UNAVAILABLE
            else -> VoiceCloneStatus.PROCESSING
        }
        return ClonedVoice(voiceId, name, createdAt = 0L, status = status)
    }

    private fun parseJson(text: String): JsonObject = Json { ignoreUnknownKeys = true }.parseToJsonElement(text) as? JsonObject
        ?: throw IOException("Fish Audio response is not JSON")

    companion object {
        private const val TAG = "FishAudioVoiceClone"

        /**
         * v2.6.1 (#3): 克隆端点与 TTS 端点不同域 ——
         * 克隆走 https://api.fish.audio/model（不带 /v1），TTS 走 https://api.fish.audio/v1/tts。
         * 旧值 `.../v1` 拼出的 /v1/voices 并不存在。
         */
        const val DEFAULT_ENDPOINT = "https://api.fish.audio"

        /** B8-05: 归一化 Fish Audio 服务地址,便于纯单测。 */
        internal fun normalizeEndpoint(endpoint: String): String = endpoint.trim().trimEnd('/')
            .ifBlank { DEFAULT_ENDPOINT }
            // 兼容用户误把 TTS 端点（.../v1）填进克隆地址的情况：剥掉结尾 /v1。
            .removeSuffix("/v1")
        private const val TIMEOUT_SECONDS = 30L
    }
}
