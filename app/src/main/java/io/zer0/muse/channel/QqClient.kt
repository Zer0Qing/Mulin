package io.zer0.muse.channel

import io.zer0.common.AppJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * v2.0.1: QQ 机器人客户端 — access_token / WSS Gateway / 被动回复缓存。
 *
 * 接收:WebSocket Gateway 长连接(免公网,见 [QqReceiver]);
 * 发送:v2 HTTP API(见 QqChannelSender;被动回复携带 msg_id + 递增 msg_seq)。
 */
internal object QqClient {

    /** v2 API 基址。 */
    const val API_BASE = "https://api.sgroup.qq.com"

    /** access_token 获取端点。 */
    private const val TOKEN_URL = "https://bots.qq.com/app/getAppAccessToken"

    private val HTTP: OkHttpClient by lazy {
        io.zer0.ai.core.ProxyProvider.applyTo(OkHttpClient.Builder())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** WebSocket 专用客户端(长连接保活)。 */
    val WEB_SOCKET: OkHttpClient by lazy {
        io.zer0.ai.core.ProxyProvider.applyTo(OkHttpClient.Builder())
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .pingInterval(30, TimeUnit.SECONDS)
            .build()
    }

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    data class TokenInfo(val accessToken: String, val expiresInSeconds: Long)

    /** 获取 access_token(QQBot 鉴权用)。 */
    suspend fun fetchAccessToken(appId: String, appSecret: String): Result<TokenInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val body = buildJsonObject {
                put("appId", appId)
                put("clientSecret", appSecret)
            }.toString()
            val resp = postJson(TOKEN_URL, body).getOrThrow()
            val obj = AppJson.parseToJsonElement(resp).jsonObject
            TokenInfo(
                accessToken = obj["access_token"]?.jsonPrimitive?.contentOrNull
                    ?: error("QQ token 响应缺字段: ${resp.take(200)}"),
                expiresInSeconds = obj["expires_in"]?.jsonPrimitive?.contentOrNull
                    ?.toLongOrNull() ?: 7200L,
            )
        }
    }

    /** 获取通用 WSS 接入点(AUTHORIZATION: QQBot {access_token})。 */
    suspend fun getGateway(accessToken: String, config: ChannelConfig): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            // 注意:此处是 REST 调 `/gateway` 取 wss 地址;`/websocket/` 是 WS 端点本身
            // (直接 HTTP GET 会被返回 426 Upgrade Required)。
            val resp = getJson(
                "${config.qqApiBase}/gateway",
                mapOf("Authorization" to "QQBot $accessToken"),
            ).getOrThrow()
            val obj = AppJson.parseToJsonElement(resp).jsonObject
            val url = obj["url"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
                ?: error("QQ gateway response has no endpoint")
            val origin = java.net.URI(url)
            check(origin.scheme == "wss" && origin.userInfo == null && origin.fragment == null) { "QQ gateway returned an invalid endpoint" }
            val host = origin.host.orEmpty()
            val permitted = when (config.qqEnvironment) {
                QqEnvironment.PRODUCTION -> host == "api.bot.qq.com" || host == "api.sgroup.qq.com"
                QqEnvironment.SANDBOX -> host == "sandbox.api.sgroup.qq.com"
            }
            check(permitted) { "QQ gateway returned an endpoint outside the selected environment" }
            url
        }
    }

    private fun getJson(url: String, headers: Map<String, String>): Result<String> = runCatching {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        HTTP.newCall(builder.build()).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: ${text.take(300)}")
            text
        }
    }

    private fun postJson(url: String, body: String): Result<String> = runCatching {
        val request = Request.Builder().url(url).post(body.toRequestBody(JSON_MEDIA)).build()
        HTTP.newCall(request).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: ${text.take(300)}")
            text
        }
    }
}

internal val ChannelConfig.qqApiBase: String
    get() = when (qqEnvironment) {
        QqEnvironment.PRODUCTION -> QqClient.API_BASE
        QqEnvironment.SANDBOX -> {
            check(io.zer0.muse.BuildConfig.DEBUG) { "QQ sandbox is limited to debug builds" }
            "https://sandbox.api.sgroup.qq.com"
        }
    }

internal fun qqTextPayload(text: String, messageId: String?, sequence: Int?): String =
    buildJsonObject {
        put("content", text)
        put("msg_type", 0)
        if (messageId != null) {
            require(messageId.isNotBlank() && sequence == 1) { "QQ reply requires its original message and sequence" }
            put("msg_id", messageId)
            put("msg_seq", sequence)
        } else {
            require(sequence == null) { "QQ proactive delivery has no reply sequence" }
        }
    }.toString()
