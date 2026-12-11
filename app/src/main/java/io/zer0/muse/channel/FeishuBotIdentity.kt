package io.zer0.muse.channel

import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.ConcurrentHashMap

internal object FeishuBotIdentity {
    private val identities = ConcurrentHashMap<String, Identity>()

    fun remember(config: ChannelConfig, openId: String) {
        identities[config.id] = Identity(config.appId, config.region, openId)
    }

    fun forget(channelId: String) {
        identities.remove(channelId)
    }

    fun wasMentioned(config: ChannelConfig, mentionedOpenIds: List<String>): Boolean {
        val bot = identities[config.id] ?: return false
        return bot.appId == config.appId && bot.region == config.region && bot.openId in mentionedOpenIds
    }

    fun mentionedOpenIds(message: JsonObject?): List<String> =
        (message?.get("mentions") as? JsonArray).orEmpty().mapNotNull { mention ->
            val id = (mention as? JsonObject)?.get("id") as? JsonObject
            (id?.get("open_id") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
        }.distinct()

    fun webhookMentions(payload: String): List<String> {
        if (payload.isBlank()) return emptyList()
        val root = runCatching { AppJson.parseToJsonElement(payload) as? JsonObject }.getOrNull()
        return mentionedOpenIds((root?.get("event") as? JsonObject)?.get("message") as? JsonObject)
    }

    private data class Identity(val appId: String, val region: String, val openId: String)
}
