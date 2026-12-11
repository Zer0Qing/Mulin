package io.zer0.muse.channel

import io.zer0.common.AppJson
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** 媒体发送共用的 HTTP 客户端与响应检查。 */
internal object MediaHttp {
    private const val TIMEOUT_SECONDS = 60L

    val client: OkHttpClient by lazy {
        io.zer0.ai.core.ProxyProvider.applyTo(OkHttpClient.Builder())
            .connectTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    val jsonMediaType: okhttp3.MediaType = "application/json; charset=utf-8".toMediaType()

    private val deliveryClient by lazy {
        client.newBuilder()
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun deliver(request: Request): JsonObject = deliveryClient.newCall(request).execute().use { response ->
        val body = response.body.string()
        if (response.code in 300..399) throw ChannelDeliveryUnconfirmed()
        if (!response.isSuccessful) throw channelHttpFailure(response, body, includeBody = true)
        channelDeliveryObject(body)
    }

    /** 发请求并检查平台返回的 ok / errcode 字段。 */
    fun postAndCheck(req: Request, platform: String) {
        client.newCall(req).execute().use { resp ->
            val text = resp.body.string()
            if (!resp.isSuccessful) error("$platform HTTP ${resp.code}: ${text.take(300)}")
            val obj = runCatching { AppJson.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            if (obj["ok"]?.jsonPrimitive?.contentOrNull == "false") {
                error("$platform 拒绝: ${text.take(200)}")
            }
            val errcode = obj["errcode"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
            if (errcode != null && errcode != 0) {
                error("$platform 失败: errcode=$errcode ${text.take(200)}")
            }
        }
    }
}
