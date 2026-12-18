package io.zer0.muse.computenode

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.zer0.common.AppJson
import io.zer0.muse.data.agentbot.BotLiveBinding
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

internal const val BOT_LIVE_NODE_PROTOCOL = 1
internal const val BOT_LIVE_NODE_LEASE_MS = 5 * 60_000L
internal val BOT_LIVE_NODE_UUID = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")

internal fun botLiveNodeOrigin(text: String): String? {
    val input = text.trim()
    if (input.length > 254) return null
    val url = input.toHttpUrlOrNull() ?: return null
    val host = url.host
    val origin = "https://$host"
    val validHost = host.length <= 245 && host.matches(Regex("[a-z0-9-]+(?:\\.[a-z0-9-]+)+")) &&
        host.substringAfterLast('.').any { it in 'a'..'z' }
    return origin.takeIf {
        validHost && (input.equals(origin, ignoreCase = true) || input.equals("$origin/", ignoreCase = true))
    }
}

@Serializable
internal data class BotLiveNodeBinding(
    val taskId: String,
    val botId: String,
    val originSessionId: String,
    val requestMessageId: String,
    val runId: String,
    val revision: Int,
    val spaceId: String,
    val generation: Long,
) {
    constructor(binding: BotLiveBinding) : this(
        binding.taskId, binding.botId, binding.originSessionId, binding.requestMessageId,
        binding.runId, binding.revision, binding.spaceId, binding.generation,
    )

    fun owns(binding: BotLiveBinding): Boolean =
        taskId == binding.taskId && botId == binding.botId && originSessionId == binding.originSessionId &&
            requestMessageId == binding.requestMessageId && spaceId == binding.spaceId && generation == binding.generation
}

@Serializable
internal data class BotLiveNodeGrant(
    val leaseId: String,
    val approvalId: String,
    val nodeId: String,
    val origin: String,
    val expiresAt: Long,
    val planVersion: Long,
    val planControlSequence: Long,
    val binding: BotLiveNodeBinding,
)

@Serializable
internal enum class BotLiveNodeCommand {
    @SerialName("prepare") PREPARE,
    @SerialName("open") OPEN,
    @SerialName("status") STATUS,
    @SerialName("read") READ,
    @SerialName("pause") PAUSE,
    @SerialName("takeover") TAKEOVER,
    @SerialName("return") RETURN,
    @SerialName("cancel") CANCEL,
    @SerialName("alive") ALIVE,
}

@Serializable
internal enum class BotLiveNodePhase {
    @SerialName("agent") AGENT,
    @SerialName("human") HUMAN,
    @SerialName("paused") PAUSED,
    @SerialName("manual") MANUAL,
    @SerialName("stopping") STOPPING,
    @SerialName("unknown") UNKNOWN,
    @SerialName("cancelled") CANCELLED,
    @SerialName("expired") EXPIRED;

    val closed: Boolean get() = this == CANCELLED || this == EXPIRED
}

@Serializable
internal data class BotLiveNodeRequest(
    val protocol: Int,
    val epoch: String,
    val id: String,
    val command: BotLiveNodeCommand,
    val grant: BotLiveNodeGrant,
    val sequence: Long,
    val issuedAt: Long,
)

@Serializable
internal data class BotLiveNodeEnvelope(val payload: String, val key: String, val signature: String)

@Serializable
internal data class BotLiveNodeReceipt(
    val protocol: Int,
    val epoch: String,
    val leaseId: String,
    val approvalId: String,
    val nodeId: String,
    val requestId: String,
    val lastCommandId: String?,
    val sequence: Long,
    val phase: BotLiveNodePhase,
    val checkedAt: Long,
    val pageStatus: Int,
) {
    fun matches(request: BotLiveNodeRequest): Boolean =
        protocol == BOT_LIVE_NODE_PROTOCOL && epoch == request.epoch && leaseId == request.grant.leaseId &&
            approvalId == request.grant.approvalId && nodeId == request.grant.nodeId && requestId == request.id &&
            sequence >= request.sequence && checkedAt > 0 && (pageStatus == 0 || pageStatus in 100..599) &&
            (lastCommandId == null || BOT_LIVE_NODE_UUID.matches(lastCommandId))

    fun acknowledges(request: BotLiveNodeRequest): Boolean =
        lastCommandId == request.id &&
            sequence == when (request.command) {
                BotLiveNodeCommand.PREPARE, BotLiveNodeCommand.OPEN -> 0L
                else -> request.sequence + 1
            }
}

internal object BotLiveNodeIdentity {
    private const val ALIAS = "muse.bot.live.node.v1"
    private const val STORE = "AndroidKeyStore"
    private const val SIGNATURE = "SHA256withECDSA"
    private val hexDigits = "0123456789abcdef"

    @Synchronized
    private fun keyEntry(): KeyStore.PrivateKeyEntry {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry)?.let { return it }
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).apply {
            initialize(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .build(),
            )
            generateKeyPair()
        }
        return requireNotNull(store.getEntry(ALIAS, null) as? KeyStore.PrivateKeyEntry)
    }

    fun fingerprint(): String = buildString {
        val digest = MessageDigest.getInstance("SHA-256").digest(keyEntry().certificate.publicKey.encoded)
        for (byte in digest) {
            append(hexDigits[(byte.toInt() shr 4) and 15])
            append(hexDigits[byte.toInt() and 15])
        }
    }

    fun sign(request: BotLiveNodeRequest): BotLiveNodeEnvelope {
        val entry = keyEntry()
        val payload = AppJson.encodeToString(BotLiveNodeRequest.serializer(), request)
        val encoder = Base64.getEncoder()
        return BotLiveNodeEnvelope(
            payload = payload,
            key = encoder.encodeToString(entry.certificate.publicKey.encoded),
            signature = encoder.encodeToString(signPayload(entry.privateKey, payload)),
        )
    }

    /** 用同一把已授权设备密钥签协作房间 envelope，签名原文前缀为 muse-collaboration-room-v1。 */
    fun signCollaborationRoom(payload: String): CollaborationRoomEnvelope {
        val entry = keyEntry()
        val encoder = Base64.getEncoder()
        return CollaborationRoomEnvelope(
            payload = payload,
            key = encoder.encodeToString(entry.certificate.publicKey.encoded),
            signature = encoder.encodeToString(signPayload(entry.privateKey, payload, COLLABORATION_ROOM_SIGNATURE_PREFIX)),
        )
    }

    private fun signPayload(key: PrivateKey, payload: String, prefix: String = "muse-bot-live-v1\n"): ByteArray =
        Signature.getInstance(SIGNATURE).run {
            initSign(key)
            update((prefix + payload).toByteArray(Charsets.UTF_8))
            sign()
        }
}
