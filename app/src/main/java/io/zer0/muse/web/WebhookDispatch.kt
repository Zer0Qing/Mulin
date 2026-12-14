package io.zer0.muse.web

import io.ktor.http.HttpStatusCode
import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelInbox
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.FeishuBotIdentity
import io.zer0.muse.channel.FeishuInboundAttachment
import io.zer0.muse.channel.QqInboundEvent
import io.zer0.muse.channel.feishuDestination
import io.zer0.muse.channel.feishuMessageAnchor
import io.zer0.muse.channel.parseQqInbound
import io.zer0.muse.channel.qqConversationEvents
import io.zer0.muse.channel.verifiedFeishuWorkflowSender
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal sealed interface FeishuDispatch {
    data class Rejected(val status: HttpStatusCode, val message: String) : FeishuDispatch
    data class Challenge(val value: String) : FeishuDispatch
    data class Inbound(
        val source: ChannelInbox.Source,
        val text: String?,
        val rawPayload: String,
        val media: ChannelInbox.Media = ChannelInbox.Media(),
    ) : FeishuDispatch
    data object Acknowledge : FeishuDispatch
}

internal sealed interface QqDispatch {
    data class Rejected(val status: HttpStatusCode, val message: String) : QqDispatch
    data class Challenge(val plainToken: String, val signature: String) : QqDispatch
    data class Inbound(val event: QqInboundEvent) : QqDispatch
    data object Acknowledge : QqDispatch
}

internal fun resolveFeishuPayload(
    payload: JsonObject,
    configs: List<ChannelConfig>,
    body: String,
    signature: FeishuWebhookSignature,
): FeishuDispatch {
    val authorized = if ("encrypt" in payload) {
        authenticateEncryptedFeishuWebhook(payload, configs, body, signature)
    } else {
        WebhookAuthPolicy.selectFeishuConfig(configs, payload.feishuVerificationToken())
            ?.takeIf { it.feishuWebhookEncryptKey.isBlank() }
            ?.let { payload to it }
    }
    val (authenticated, config) = authorized
        ?: return FeishuDispatch.Rejected(HttpStatusCode.Unauthorized, "unauthorized")
    val header = authenticated["header"] as? JsonObject
    val appId = (header?.get("app_id") as? JsonPrimitive)?.contentOrNull
    if (!appId.isNullOrBlank() && appId != config.appId) {
        return FeishuDispatch.Rejected(HttpStatusCode.Unauthorized, "unauthorized")
    }
    val challenge = (authenticated["challenge"] as? JsonPrimitive)?.contentOrNull
    val event = authenticated["event"] as? JsonObject
    return when {
        !challenge.isNullOrBlank() -> FeishuDispatch.Challenge(challenge)
        event == null -> FeishuDispatch.Acknowledge
        else -> resolveFeishuEvent(authenticated, header, config, event)
    }
}

private fun resolveFeishuEvent(payload: JsonObject, header: JsonObject?, config: ChannelConfig, event: JsonObject): FeishuDispatch {
    val eventId = sequenceOf(
        (header?.get("event_id") as? JsonPrimitive)?.contentOrNull,
        (payload["event_id"] as? JsonPrimitive)?.contentOrNull,
        (payload["uuid"] as? JsonPrimitive)?.contentOrNull,
    ).filterNotNull().firstOrNull().orEmpty()
    val createTime = sequenceOf(
        (header?.get("create_time") as? JsonPrimitive)?.contentOrNull,
        (payload["ts"] as? JsonPrimitive)?.contentOrNull,
    ).filterNotNull().firstOrNull()
    val sender = event["sender"] as? JsonObject
    val senderType = (sender?.get("sender_type") as? JsonPrimitive)?.contentOrNull
    val message = event["message"] as? JsonObject
    val chatType = (message?.get("chat_type") as? JsonPrimitive)?.contentOrNull.orEmpty()
    val isGroup = chatType == "group"
    val senderIds = sender?.get("sender_id") as? JsonObject
    val from = if (isGroup) {
        message?.get("chat_id")?.jsonPrimitive?.contentOrNull.orEmpty()
    } else {
        (senderIds?.get("open_id") as? JsonPrimitive)?.contentOrNull.orEmpty()
    }
    val mentionedIds = FeishuBotIdentity.mentionedOpenIds(message)
    val anchor = feishuMessageAnchor(message, eventId, (senderIds?.get("open_id") as? JsonPrimitive)?.contentOrNull.orEmpty())
    val attachment = FeishuInboundAttachment.fromMessage(message)
    // v2.6.0 (AUD-CHANNEL-F8): 与长连接路径统一解析 —— 原实现直接取 content
    // 原始串({"text":"你好"})当正文,模型收到 JSON 并可能复读。
    val text = io.zer0.muse.channel.FeishuReceiver.parseFeishuMessageText(
        content = message?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty(),
        messageType = message?.get("message_type")?.jsonPrimitive?.contentOrNull.orEmpty(),
    )
    val validMetadata = eventId.isNotBlank() && WebhookAuthPolicy.isFreshFeishuEvent(createTime)
    val senderIsUser = senderType == null || senderType == "user"
    return when {
        !validMetadata -> FeishuDispatch.Rejected(HttpStatusCode.Forbidden, "invalid event metadata")
        !senderIsUser -> FeishuDispatch.Acknowledge
        else -> FeishuDispatch.Inbound(
            source = ChannelInbox.Source(
                ChannelPlatform.FEISHU.name, feishuDestination(from, message), config.id, anchor?.messageId ?: eventId,
                replyRouteId = config.replyRouteId, isGroup = isGroup,
                feishuMentionedOpenIds = mentionedIds,
                replyPolicyVersion = config.replyPolicyVersion,
                anchor = anchor,
                feishuWorkflowSender = verifiedFeishuWorkflowSender(sender, chatType),
            ),
            text = text,
            rawPayload = WebhookAuthPolicy.sanitizeFeishuPayloadForStorage(payload),
            media = attachment?.let { ChannelInbox.Media(kind = it.kind, feishuAttachment = it) } ?: ChannelInbox.Media(),
        )
    }
}

internal fun resolveQqPayload(
    config: ChannelConfig,
    payload: JsonObject,
    body: String,
    signature: String?,
    timestamp: String?,
): QqDispatch {
    return if (payload["op"]?.jsonPrimitive?.contentOrNull == "13") {
        resolveQqChallenge(config, payload)
    } else {
        resolveQqEvent(config, payload, body, signature, timestamp)
    }
}

private fun resolveQqChallenge(config: ChannelConfig, payload: JsonObject): QqDispatch {
    val challenge = payload["d"]?.jsonObject
    val plainToken = challenge?.get("plain_token")?.jsonPrimitive?.contentOrNull.orEmpty()
    val eventTimestamp = challenge?.get("event_ts")?.jsonPrimitive?.contentOrNull.orEmpty()
    return if (WebhookAuthPolicy.isValidQqChallenge(plainToken, eventTimestamp, System.currentTimeMillis() / 1000)) {
        QqDispatch.Challenge(
            plainToken,
            WebhookSignatures.signChallenge(config.appSecret, eventTimestamp, plainToken),
        )
    } else {
        QqDispatch.Rejected(HttpStatusCode.BadRequest, "invalid challenge")
    }
}

private fun resolveQqEvent(config: ChannelConfig, payload: JsonObject, body: String, signature: String?, timestamp: String?): QqDispatch {
    val rejection = when {
        signature.isNullOrBlank() || timestamp.isNullOrBlank() ->
            QqDispatch.Rejected(HttpStatusCode.Unauthorized, "missing signature")
        !WebhookAuthPolicy.verifyQq(config, timestamp, body, signature) ->
            QqDispatch.Rejected(HttpStatusCode.Forbidden, "forbidden")
        else -> null
    }
    return if (rejection != null) rejection else buildQqInbound(config, payload)
}

private fun buildQqInbound(config: ChannelConfig, payload: JsonObject): QqDispatch {
    val type = (payload["t"] as? JsonPrimitive)?.contentOrNull
    if (type !in qqConversationEvents) return QqDispatch.Acknowledge
    val inbound = parseQqInbound(payload, config)
        ?: return QqDispatch.Rejected(HttpStatusCode.BadRequest, "invalid event metadata")
    return QqDispatch.Inbound(inbound)
}
