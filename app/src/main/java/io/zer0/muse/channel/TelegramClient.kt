package io.zer0.muse.channel

import io.zer0.common.AppJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * v2.0: Telegram Bot API 客户端 — 纯 HTTP/JSON,长轮询收消息(免公网)。
 *
 * 接入:用户在 Telegram 里找 @BotFather 创建机器人拿到 Bot Token(填 appSecret);
 * 收消息用 getUpdates 长轮询,回复用 sendMessage 发到 chat_id。
 * 与微信 ClawBot 同构:出站连接,不需要公网地址与隧道。
 */
internal object TelegramClient {

    private val HTTP: OkHttpClient by lazy {
        io.zer0.ai.core.ProxyProvider.applyTo(OkHttpClient.Builder())
            .connectTimeout(15, TimeUnit.SECONDS)
            // 长轮询服务端 hold 约 30s,读超时需大于该值
            .readTimeout(45, TimeUnit.SECONDS)
            .build()
    }

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    /** 一条入站消息。 */
    data class InboundMsg(
        val chatId: Long,
        val text: String,
        val chatType: String,
        val updateId: Long? = null,
        /** 图片消息的 file_id；非图片为 null。 */
        val photoFileId: String? = null,
        val senderDisplayName: String = "",
        val isMentioned: Boolean = false,
        val messageId: Long? = null,
        val senderId: String = "",
        val threadId: Long? = null,
        val platformTimeMillis: Long? = null,
        val replyToId: String = "",
        val attachment: TelegramInboundAttachment? = null,
    )

    /** getUpdates 结果。nextOffset 为下次请求应携带的 offset(最后 update_id + 1)。 */
    data class Updates(val messages: List<InboundMsg>, val nextOffset: Long?)

    /** 长轮询收消息。 */
    suspend fun getUpdates(token: String, offset: Long?, timeoutSeconds: Int = 30, botHandle: String = ""): Result<Updates> =
        withContext(Dispatchers.IO) {
            runCatching {
                val params = buildString {
                    append("?timeout=").append(timeoutSeconds)
                    append("&allowed_updates=%5B%22message%22%5D")
                    if (offset != null) append("&offset=").append(offset)
                }
                val resp = request(
                    "GET",
                    "https://api.telegram.org/bot$token/getUpdates$params",
                ).getOrThrow()
                val obj = AppJson.parseToJsonElement(resp).jsonObject
                checkTelegramReadResponse(obj)
                val array = obj["result"] as? JsonArray ?: JsonArray(emptyList())
                var maxUpdateId: Long? = null
                val messages = mutableListOf<InboundMsg>()
                for (element in array) {
                    val update = element as? JsonObject ?: continue
                    val updateId = update["update_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()
                    if (updateId != null && (maxUpdateId == null || updateId > maxUpdateId)) {
                        maxUpdateId = updateId
                    }
                    val message = update["message"] as? JsonObject ?: continue
                    val text = message["text"]?.jsonPrimitive?.contentOrNull
                        ?: message["caption"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    // photo 是尺寸数组，最后一项最大。
                    val photoFileId = (message["photo"] as? JsonArray)
                        ?.lastOrNull()
                        ?.let { it as? JsonObject }
                        ?.get("file_id")?.jsonPrimitive?.contentOrNull
                    val attachment = telegramInboundAttachment(message)
                    if (text.isBlank() && photoFileId.isNullOrBlank() && attachment == null) continue
                    val chat = message["chat"] as? JsonObject ?: continue
                    val chatId = chat["id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: continue
                    val chatType = chat["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val chatTitle = chat["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val senderObj = message["from"] as? JsonObject
                    val senderName = listOfNotNull(
                        senderObj?.get("first_name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                        senderObj?.get("last_name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() },
                    ).joinToString(" ").ifBlank {
                        senderObj?.get("username")?.jsonPrimitive?.contentOrNull?.let { "@$it" }.orEmpty()
                    }
                    val displayName = if (chatType != "private" && chatTitle.isNotBlank()) chatTitle else senderName
                    if (senderObj?.get("is_bot")?.jsonPrimitive?.booleanOrNull == true) continue
                    val entities = (message["entities"] ?: message["caption_entities"]) as? JsonArray
                    val replied = message["reply_to_message"] as? JsonObject
                    val botId = token.substringBefore(':')
                    val hasMention = telegramBotMentioned(text, entities, botHandle, botId) ||
                        ((replied?.get("from") as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull == botId)
                    messages += InboundMsg(
                        chatId = chatId,
                        text = text,
                        chatType = chatType,
                        updateId = updateId,
                        photoFileId = photoFileId,
                        senderDisplayName = displayName,
                        isMentioned = hasMention,
                        messageId = message["message_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
                        senderId = senderObj?.get("id")?.jsonPrimitive?.contentOrNull.orEmpty(),
                        threadId = message["message_thread_id"]?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
                        platformTimeMillis = message["date"]?.jsonPrimitive?.contentOrNull?.toLongOrNull()?.times(1_000L),
                        replyToId = replied?.get("message_id")?.jsonPrimitive?.contentOrNull.orEmpty(),
                        attachment = attachment,
                    )
                }
                Updates(
                    messages = messages,
                    nextOffset = maxUpdateId?.plus(1) ?: offset,
                )
            }
        }

    /** 取文件路径：getFile 换 file_path。 */

    suspend fun getFile(token: String, fileId: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val resp = request(

                "GET",

                "https://api.telegram.org/bot$token/getFile?file_id=$fileId",

            ).getOrThrow()

            val obj = AppJson.parseToJsonElement(resp).jsonObject

            if (obj["ok"]?.jsonPrimitive?.booleanOrNull == false) {
                error("Telegram getFile 失败")
            }

            obj["result"]?.jsonObject

                ?.get("file_path")?.jsonPrimitive?.contentOrNull.orEmpty()
                .ifBlank { error("getFile 未返回 file_path") }
        }
    }

    /** 按 file_path 下载字节。 */

    suspend fun downloadFile(token: String, filePath: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("https://api.telegram.org/file/bot$token/$filePath")
                .get()
                .build()

            HTTP.newCall(req).execute().use { resp ->

                if (!resp.isSuccessful) error("HTTP ${resp.code}")

                resp.body.readChannelBytes(20L * 1024L * 1024L)
            }
        }
    }

    /** 发送文本到指定会话(chat_id 兼容数字与 @channelusername 两种形式)。 */
    suspend fun sendMessage(token: String, destination: String, text: String, replyTo: Long? = null): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = buildJsonObject {
                    put("chat_id", telegramChatId(destination))
                    telegramTopicId(destination)?.let { put("message_thread_id", it) }
                    replyTo?.let { messageId ->
                        put("reply_parameters", buildJsonObject { put("message_id", messageId) })
                    }
                    put("text", text)
                }.toString()
                val resp = request(
                    "POST",
                    "https://api.telegram.org/bot$token/sendMessage",
                    body,
                    delivery = true,
                ).getOrThrow()
                val obj = channelDeliveryObject(resp)
                val ok = (obj["ok"] as? kotlinx.serialization.json.JsonPrimitive)?.booleanOrNull
                    ?: throw ChannelDeliveryUnconfirmed()
                if (!ok) {
                    error(
                        "Telegram 发送失败: " +
                            obj["description"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    )
                }
            }
        }

    /** v2.0.1: 校验 Bot Token — getMe 成功时返回 bot 用户名(如 @xxx_bot)。 */
    suspend fun getMe(token: String): Result<String> = try {
        Result.success(telegramIdentityHandle(identityResponse(token).getOrThrow()))
    } catch (error: CancellationException) {
        throw error
    } catch (error: ChannelHttpFailure) {
        Result.failure(error)
    } catch (error: Exception) {
        // 传输异常可能带请求 URL，认证错误只传递稳定类别。
        Result.failure(IllegalStateException("Telegram identity request failed"))
    }

    private suspend fun identityResponse(token: String): Result<String> = suspendCancellableCoroutine { continuation ->
        val call = HTTP.newCall(Request.Builder().url("https://api.telegram.org/bot$token/getMe").build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.success(Result.failure(e)))
            }

            override fun onResponse(call: Call, response: Response) {
                val payload = runCatching { response.use { it.telegramResponseBody() } }
                continuation.resumeWith(Result.success(payload))
            }
        })
    }

    private fun request(method: String, url: String, body: String? = null, delivery: Boolean = false): Result<String> = runCatching {
        val builder = Request.Builder().url(url)
        when (method) {
            "GET" -> builder.get()
            else -> builder.post((body ?: "{}").toRequestBody(JSON_MEDIA).forChannelDelivery(delivery))
        }
        HTTP.newCall(builder.build()).execute().use { it.telegramResponseBody() }
    }

    private fun Response.telegramResponseBody(): String {
        val text = body.string()
        if (!isSuccessful) {
            val failure = channelHttpFailure(this)
            val wait = if (code == 429) telegramRetryAfter(text) else null
            throw ChannelHttpFailure(code, maxOf(wait ?: 0L, failure.retryAfterMillis ?: 0L).takeIf { it > 0L })
        }
        return text
    }
}

internal fun telegramIdentityHandle(body: String): String {
    val obj = AppJson.parseToJsonElement(body).jsonObject
    checkTelegramReadResponse(obj)
    val handle = obj["result"]?.jsonObject?.get("username")?.jsonPrimitive?.contentOrNull
    return handle?.let { "@$it" } ?: "Bot"
}

private fun checkTelegramReadResponse(obj: JsonObject) {
    if ((obj["ok"] as? JsonPrimitive)?.booleanOrNull != false) return
    val status = (obj["error_code"] as? JsonPrimitive)?.intOrNull
    if (status != null && status in 400..599) {
        throw ChannelHttpFailure(status, if (status == 429) telegramRetryAfter(obj) else null)
    }
    error("Telegram read request failed")
}

private fun telegramRetryAfter(body: String): Long? = runCatching {
    telegramRetryAfter(channelDeliveryObject(body))
}.getOrNull()

private fun telegramRetryAfter(obj: JsonObject): Long? {
    val parameters = obj["parameters"] as? JsonObject
    return (parameters?.get("retry_after") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
        ?.coerceIn(0L, 86_400L)?.times(1_000L)
}
