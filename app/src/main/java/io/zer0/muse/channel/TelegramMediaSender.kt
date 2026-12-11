package io.zer0.muse.channel

import io.zer0.common.Logger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Telegram 媒体发送：sendPhoto / sendVideo / sendAudio / sendDocument。 */
internal object TelegramMediaSender {
    private const val TAG = "TelegramMedia"

    suspend fun send(
        config: ChannelConfig,
        media: OutboundMedia,
        targetOverride: String?,
        reply: ManualMediaDestination? = null,
        canSend: suspend () -> Boolean = { true },
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val token = config.appSecret.trim()
            require(token.isNotBlank()) { "Telegram Bot Token 未配置" }
            val chatId = targetOverride?.takeIf { it.isNotBlank() } ?: config.targetId
            require(chatId.isNotBlank()) { "缺少 chat_id" }
            val (method, field) = methodOf(media.kind)
            val body = telegramMediaAddress(chatId, reply)
            if (media is OutboundMedia.RemoteUrl) {
                body.addFormDataPart(field, media.url)
            } else {
                val payload = MediaPayload.from(media) ?: error("无法读取媒体内容")
                body.addFormDataPart(
                    field,
                    payload.fileName,
                    payload.bytes.toRequestBody(payload.mimeType.toMediaTypeOrNull()),
                )
            }
            val req = Request.Builder()
                .url("https://api.telegram.org/bot$token/$method")
                .post(body.build().forChannelDelivery(true))
                .build()
            if (!canSend()) throw ChannelWorkflowFileRouteChanged()
            val receipt = MediaHttp.deliver(req)
            val accepted = (receipt["ok"] as? JsonPrimitive)?.contentOrNull
            if (accepted == "false") {
                val code = (receipt["error_code"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 400
                val parameters = receipt["parameters"] as? JsonObject
                val wait = parseChannelRetryAfter((parameters?.get("retry_after") as? JsonPrimitive)?.contentOrNull)
                throw ChannelHttpFailure(code, wait)
            }
            val result = receipt["result"] as? JsonObject
            val messageId = (result?.get("message_id") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            if (accepted != "true" || messageId == null) throw ChannelDeliveryUnconfirmed()
        }.onFailure { e -> Logger.w(TAG, "Telegram media delivery failed (${e.javaClass.simpleName})") }
    }

    private fun methodOf(kind: MediaKind): Pair<String, String> = when (kind) {
        MediaKind.IMAGE -> "sendPhoto" to "photo"
        MediaKind.VIDEO -> "sendVideo" to "video"
        MediaKind.AUDIO -> "sendAudio" to "audio"
        MediaKind.DOCUMENT -> "sendDocument" to "document"
    }
}

internal fun telegramMediaAddress(destination: String, reply: ManualMediaDestination?): MultipartBody.Builder {
    val body = MultipartBody.Builder()
        .setType(MultipartBody.FORM)
        .addFormDataPart("chat_id", telegramChatId(destination))
    telegramTopicId(destination)?.let { body.addFormDataPart("message_thread_id", it.toString()) }
    if (reply != null) {
        require(destination == reply.target)
        val source = requireNotNull(reply.sourceMessageId.toLongOrNull()?.takeIf { it > 0 })
        body.addFormDataPart("reply_parameters", """{"message_id":$source}""")
    }
    return body
}
