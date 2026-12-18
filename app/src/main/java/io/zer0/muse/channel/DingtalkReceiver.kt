package io.zer0.muse.channel

import android.content.Context
import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap

internal class DingtalkStreamStatus(
    private val config: ChannelConfig,
    private val whileCurrent: (() -> Unit) -> Unit,
) {
    private val disconnected = CompletableDeferred<Unit>()

    fun opened() = whileCurrent {
        if (!disconnected.isCompleted) {
            ChannelRuntimeRegistry.markConnected(config.id, config.platform, config.botDisplayName)
        }
    }

    fun ended(reason: String) {
        whileCurrent {
            if (!disconnected.isCompleted) ChannelRuntimeRegistry.markReconnecting(config.id, config.platform, reason)
        }
        disconnected.complete(Unit)
    }

    suspend fun awaitEnd() = disconnected.await()
}

internal fun sanitizeDingtalkPayloadForStorage(payload: JsonObject): String = JsonObject(
    payload.toMutableMap().apply {
        remove("sessionWebhook")
        remove("sessionWebhookExpiredTime")
    },
).toString()

/**
 * v2.0: 钉钉接收器 — Stream 模式 WebSocket 长连接（支持多实例并行）。
 */
class DingtalkReceiver(
    private val channelManager: ChannelManager,
    private val context: Context,
    private val appScope: CoroutineScope,
) : ChannelReceiver {
    override val platform: ChannelPlatform = ChannelPlatform.DINGTALK

    private val lock = Any()
    private var watcherJob: Job? = null
    private val channelJobs = ConcurrentHashMap<String, Job>()
    private val channelFingerprints = ConcurrentHashMap<String, String>()

    /** 启动长连接(幂等;已有连接先停再起)。 */
    override fun restart() {
        synchronized(lock) {
            stopAllLocked()
            watcherJob = appScope.launch {
                ChannelInbox.attach(context)
                channelManager.refresh()
                reconcile(channelManager.channels.value)
                channelManager.channels.collect { channels ->
                    reconcile(channels)
                }
            }
        }
    }

    /** 停止长连接。 */
    override fun stop() {
        synchronized(lock) {
            stopAllLocked()
        }
    }

    private fun stopAllLocked() {
        watcherJob?.cancel()
        watcherJob = null
        channelJobs.keys.toList().forEach { id ->
            channelJobs.remove(id)?.cancel()
            channelFingerprints.remove(id)
            ChannelRuntimeRegistry.markStopped(id, platform)
        }
    }

    private fun reconcile(channels: List<ChannelConfig>) {
        synchronized(lock) {
            val active = channels.filter {
                it.hasActiveBinding && it.platform == platform &&
                    it.appId.isNotBlank() && it.appSecret.isNotBlank()
            }
            val activeMap = active.associateBy { it.id }
            val allIds = channels.filter { it.platform == platform }.mapTo(HashSet()) { it.id }

            channelJobs.keys.toList().forEach { id ->
                val nextCfg = activeMap[id]
                val nextFp = nextCfg?.replyScope
                if (nextCfg == null || channelFingerprints[id] != nextFp) {
                    channelJobs.remove(id)?.cancel()
                    channelFingerprints.remove(id)
                    if (id !in allIds) {
                        ChannelRuntimeRegistry.remove(id)
                    } else if (nextCfg == null) {
                        ChannelRuntimeRegistry.markStopped(id, platform)
                    }
                }
            }

            channels.filter { it.platform == platform && !it.enabled }.forEach { disabled ->
                ChannelRuntimeRegistry.markStopped(disabled.id, platform)
            }

            active.forEach { cfg ->
                val existing = channelJobs[cfg.id]
                if (existing == null || !existing.isActive) {
                    channelFingerprints[cfg.id] = cfg.replyScope
                    channelJobs[cfg.id] = appScope.launch {
                        connectLoopForChannel(cfg)
                    }
                }
            }
        }
    }

    private suspend fun connectLoopForChannel(config: ChannelConfig) {
        while (currentCoroutineContext().isActive) {
            ChannelRuntimeRegistry.markConnecting(config.id, platform)
            runCatching {
                connectOnce(config)
            }.onFailure { e ->
                if (!currentCoroutineContext().isActive) return
                Logger.w(TAG, "钉钉 Stream 连接异常: ${e.message}")
                if (ChannelRuntimeRegistry.looksLikeAuthError(e.message)) {
                    ChannelRuntimeRegistry.markAuthError(config.id, platform, e.message.orEmpty())
                } else {
                    ChannelRuntimeRegistry.markReconnecting(config.id, platform, e.message.orEmpty())
                }
            }
            if (!currentCoroutineContext().isActive) return
            delay(RECONNECT_DELAY_MS)
        }
    }

    /** 建立一次 WebSocket 并挂起至断开。 */
    private suspend fun connectOnce(config: ChannelConfig) {
        val connection = DingtalkClient.openStreamConnection(
            config.appId,
            config.appSecret,
            config.dingtalkApiBase,
        ).getOrElse { e ->
            if (!currentCoroutineContext().isActive) return
            Logger.w(TAG, "钉钉 Stream 注册失败: ${e.message}")
            if (ChannelRuntimeRegistry.looksLikeAuthError(e.message)) {
                ChannelRuntimeRegistry.markAuthError(config.id, platform, e.message.orEmpty())
            } else {
                ChannelRuntimeRegistry.markReconnecting(config.id, platform, e.message.orEmpty())
            }
            return
        }
        val owner = currentCoroutineContext()[Job]
        val session = DingtalkStreamStatus(config) { publish ->
            synchronized(lock) {
                if (owner?.isActive == true &&
                    channelManager.channels.value.any { it.id == config.id && it.replyScope == config.replyScope && it.hasActiveBinding }
                ) {
                    publish()
                }
            }
        }
        val request = Request.Builder().url(DingtalkClient.streamUrl(connection)).build()
        val socket = DingtalkClient.WEB_SOCKET.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    session.opened()
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    appScope.launch {
                        runCatching { handleFrame(webSocket, text, config) }
                            .onFailure { e -> Logger.w(TAG, "钉钉帧处理失败: ${e.message}") }
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    Logger.i(TAG, "钉钉 WebSocket 关闭: code=$code $reason")
                    session.ended(reason)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Logger.w(TAG, "钉钉 WebSocket 断开: ${t.message}")
                    session.ended(t.message.orEmpty())
                }
            },
        )
        try {
            session.awaitEnd()
        } finally {
            socket.cancel()
        }
    }

    /** 处理 Stream 推送帧(协议见钉钉开发者文档)。 */
    private suspend fun handleFrame(webSocket: WebSocket, frame: String, config: ChannelConfig) {
        val obj = runCatching { AppJson.parseToJsonElement(frame).jsonObject }.getOrNull() ?: return
        val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val headers = obj["headers"] as? JsonObject
        val messageId = headers?.get("messageId")?.jsonPrimitive?.contentOrNull.orEmpty()
        val topic = headers?.get("topic")?.jsonPrimitive?.contentOrNull.orEmpty()
        val data = obj["data"]?.jsonPrimitive?.contentOrNull.orEmpty()
        when {
            type == "SYSTEM" && topic == "ping" -> {
                val opaque = runCatching {
                    AppJson.parseToJsonElement(data).jsonObject["opaque"]?.jsonPrimitive?.contentOrNull
                }.getOrNull().orEmpty()
                webSocket.send(DingtalkClient.ackFrame(messageId, "{\"opaque\":\"$opaque\"}"))
            }
            type == "SYSTEM" && topic == "disconnect" -> {
                Logger.i(TAG, "钉钉服务端请求断开: ${data.take(200)}")
                webSocket.cancel()
            }
            type == "CALLBACK" && topic == "/v1.0/im/bot/messages/get" -> {
                handleRobotMessage(data, config, messageId)
                webSocket.send(DingtalkClient.ackFrame(messageId, "{\"response\": null}"))
            }
            else -> {
                // 其他推送(事件/卡片回调)礼貌 ACK,不影响主链路
                if (messageId.isNotBlank()) {
                    webSocket.send(DingtalkClient.ackFrame(messageId, "{\"response\": null}"))
                }
            }
        }
    }

    /** 解析机器人消息回调并写入收件箱。 */
    private suspend fun handleRobotMessage(dataJson: String, config: ChannelConfig, eventId: String) {
        val payload = runCatching { AppJson.parseToJsonElement(dataJson).jsonObject }.getOrNull() ?: return
        // text 字段为对象 {"content": "..."};防御式兼容纯字符串形式
        val content = (payload["text"] as? JsonObject)
            ?.get("content")?.jsonPrimitive?.contentOrNull
            ?: (payload["text"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull
        val text = content?.trim().orEmpty()

        // v2.7: 图片消息的 text 为空，不能在这里丢弃；先取 downloadCode。

        val downloadCode = ChannelImageFetcher.dingtalkDownloadCode(payload)

        if (text.isBlank() && downloadCode == null) return
        val conversationId = payload["conversationId"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val senderStaffId = payload["senderStaffId"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val conversationType = payload["conversationType"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val senderNick = payload["senderNick"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val conversationTitle = payload["conversationTitle"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val isInAtList = payload["isInAtList"]?.jsonPrimitive?.booleanOrNull == true
        val webhook = dingtalkReplyUrl(payload["sessionWebhook"]?.jsonPrimitive?.contentOrNull.orEmpty()).orEmpty()
        val expireAt = payload["sessionWebhookExpiredTime"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
        val live = channelManager.channels.value.firstOrNull { it.id == config.id && it.acceptsReplyRoute(config.replyRouteId, automatic = false) }
            ?: return
        val encryptedReplyContextToken = protectDingtalkReplyContextToken(webhook)
        // 群聊(conversationType=2)用会话 id,单聊用发送人 id,与发送侧目标语义一致
        val isGroup = conversationType == "2"
        val from = if (isGroup) conversationId else senderStaffId
        if (from.isBlank() || conversationType !in setOf("1", "2")) return
        val displayName = if (isGroup) conversationTitle else senderNick
        val messageId = payload["msgId"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { eventId }
        if (messageId.isBlank()) return
        DingtalkSessionCache.put(config.replyScope, listOf(from), webhook, expireAt)
        val source = ChannelInbox.Source(
            platform = "DINGTALK",
            from = from,
            channelId = config.id,
            eventId = messageId,
            replyPolicyVersion = live.replyPolicyVersion,
            anchor = ChannelMessageAnchor(
                messageId = messageId,
                deliveryEventId = eventId,
                senderId = senderStaffId,
                platformTimeMillis = (payload["createAt"] ?: payload["createA"])?.jsonPrimitive?.contentOrNull?.toLongOrNull(),
                expiresAtMillis = expireAt.takeIf { it > 0 },
            ),
            replyRouteId = config.replyRouteId,
            encryptedReplyContextToken = encryptedReplyContextToken,
            isGroup = isGroup,
            isMentioned = isInAtList,
            senderDisplayName = displayName,
        )
        ChannelInbox.record(
            source,
            text.ifBlank { "[图片]" },
            "",
            media = if (downloadCode == null) {
                ChannelInbox.Media()
            } else {
                ChannelInbox.Media(kind = "image", dingtalkImageCode = downloadCode)
            },
        )
        ChannelRuntimeRegistry.markInbound(config.id, platform)
    }

    companion object {
        private const val TAG = "DingtalkReceiver"

        /** 断开后重连退避(毫秒)。 */
        private const val RECONNECT_DELAY_MS = 5_000L
    }
}

internal fun dingtalkReplyUrl(value: String): String? {
    val url = value.toHttpUrlOrNull() ?: return null
    return url.toString().takeIf {
        url.isHttps && url.port == 443 && url.host == "oapi.dingtalk.com" &&
            url.encodedPath == "/robot/sendBySession" && url.username.isEmpty() && url.password.isEmpty()
    }
}
