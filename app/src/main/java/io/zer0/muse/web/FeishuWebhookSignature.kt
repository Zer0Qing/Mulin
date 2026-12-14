package io.zer0.muse.web

import io.zer0.muse.channel.ChannelConfig
import io.zer0.muse.channel.ChannelPlatform
import io.zer0.muse.channel.hasActiveBinding
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

internal data class FeishuWebhookSignature(
    val timestamp: String?,
    val nonce: String?,
    val value: String?,
) {
    fun matches(body: String, key: String): Boolean {
        if (value?.length != 64 || timestamp.isNullOrBlank() || nonce.isNullOrBlank() ||
            !WebhookAuthPolicy.isFreshFeishuEvent(timestamp)
        ) {
            return false
        }
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("$timestamp$nonce$key".encodeToByteArray())
        val expected = digest.digest(body.encodeToByteArray()).toHexString()
        return MessageDigest.isEqual(expected.encodeToByteArray(), value.encodeToByteArray())
    }
}

internal fun JsonObject.feishuVerificationToken(): String? {
    val header = get("header") as? JsonObject
    val token = if (header != null || "schema" in this) header?.get("token") else get("token")
    return (token as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
}

internal fun authenticateEncryptedFeishuWebhook(
    envelope: JsonObject,
    configs: List<ChannelConfig>,
    body: String,
    signature: FeishuWebhookSignature,
): Pair<JsonObject, ChannelConfig>? {
    val encrypted = (envelope["encrypt"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
    val signed = signature.value != null
    return configs.asSequence()
        .filter {
            it.hasActiveBinding && it.webhookEnabled && it.platform == ChannelPlatform.FEISHU &&
                it.feishuWebhookEncryptKey.isNotBlank()
        }
        .mapNotNull { config ->
            val key = config.feishuWebhookEncryptKey
            if (signed && !signature.matches(body, key)) return@mapNotNull null
            val payload = decryptFeishuWebhook(encrypted, key) ?: return@mapNotNull null
            // Address verification can arrive without signature headers. Its token authenticates only the challenge.
            if (!signed && !payload.isFeishuUrlVerification()) return@mapNotNull null
            if (!WebhookAuthPolicy.verifyFeishu(config, payload.feishuVerificationToken())) return@mapNotNull null
            payload to config
        }
        .singleOrNull()
}

private fun JsonObject.isFeishuUrlVerification(): Boolean = (get("type") as? JsonPrimitive)?.contentOrNull == "url_verification" &&
    (get("challenge") as? JsonPrimitive)?.let { it.isString && !it.content.isBlank() } == true &&
    "event" !in this

private fun decryptFeishuWebhook(encrypted: String, key: String): JsonObject? = runCatching {
    val bytes = Base64.getDecoder().decode(encrypted)
    val ivSize = 16
    require(bytes.size > ivSize && bytes.size % ivSize == 0)
    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(sha256(key), "AES"), IvParameterSpec(bytes, 0, ivSize))
    parseWebhookPayload(cipher.doFinal(bytes, ivSize, bytes.size - ivSize).decodeToString(throwOnInvalidSequence = true))
}.getOrNull()

private fun sha256(value: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray())
