package io.zer0.muse.channel

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.io.File

/** 自动发送前的占位结果。 */
internal sealed interface UnknownDeliveryClaim {
    /** 占位成功，可以发送（结束后必须 settle 或 releaseInFlight）。 */
    data object Accepted : UnknownDeliveryClaim

    /** 之前同一内容的送达结果未知，禁止自动重发。 */
    data object BlockedUnknown : UnknownDeliveryClaim

    /** 同一内容已有自动发送在途，防并发重发。 */
    data object BlockedInFlight : UnknownDeliveryClaim
}

/** 落盘记录：只有内容哈希与记录时间，不含消息原文、收件人或账号。 */
@Serializable
internal data class UnknownDeliveryRecord(
    val digest: String,
    val recordedAt: Long,
)

/**
 * H78：未知送达结果台账。
 *
 * - 只按内容哈希记账：落盘文件里没有原文、收件人与账号；
 * - 同一哈希的自动发送在途占位，并发请求只有一个能发出去；
 * - 成功只清当前这一个键，不连带清同收件人的其他内容。
 */
internal class ChannelUnknownDeliveryLedger(
    private val file: File,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val unknown = HashMap<String, Long>()
    private val inFlight = HashSet<String>()

    init {
        runCatching { load() }.onFailure { error ->
            Logger.w(TAG, "Unknown delivery ledger unreadable: ${error.javaClass.simpleName}")
        }
    }

    fun isUnknown(digest: String): Boolean = synchronized(lock) { digest in unknown }

    fun tryBeginAutomatic(digest: String): UnknownDeliveryClaim = synchronized(lock) {
        when {
            digest in unknown -> UnknownDeliveryClaim.BlockedUnknown
            digest in inFlight -> UnknownDeliveryClaim.BlockedInFlight
            else -> {
                inFlight += digest
                UnknownDeliveryClaim.Accepted
            }
        }
    }

    fun releaseInFlight(digest: String) {
        synchronized(lock) { inFlight.remove(digest) }
    }

    /**
     * 结束一次发送并记账。
     * @param resultUnknown 送达结果未知 → 记入未知台账并落盘。
     * @param resultOk 发送确认成功 → 只清当前这个键（其他键不受影响）。
     */
    fun settle(digest: String, resultUnknown: Boolean, resultOk: Boolean) {
        synchronized(lock) {
            inFlight.remove(digest)
            when {
                resultUnknown -> {
                    unknown[digest] = now()
                    persistLocked()
                }
                resultOk && unknown.remove(digest) != null -> persistLocked()
            }
        }
    }

    private fun load() {
        if (!file.isFile) return
        val text = file.readText()
        if (text.isBlank()) return
        val records = AppJson.decodeFromString(ListSerializer(UnknownDeliveryRecord.serializer()), text)
        synchronized(lock) {
            records.forEach { record ->
                if (record.digest.isNotBlank()) unknown[record.digest] = record.recordedAt
            }
        }
    }

    private fun persistLocked() {
        val records = unknown.entries.map { UnknownDeliveryRecord(it.key, it.value) }
        val text = AppJson.encodeToString(ListSerializer(UnknownDeliveryRecord.serializer()), records)
        runCatching { AtomicFileStore.writeText(file, text) }.onFailure { error ->
            Logger.w(TAG, "Unknown delivery ledger not saved: ${error.javaClass.simpleName}")
        }
    }

    companion object {
        private const val TAG = "ChannelUnknownDelivery"

        /** 内容哈希：把绑定、收件人与内容混成一个 SHA-256，不保留原文。 */
        fun deliveryDigest(platform: ChannelPlatform, channelId: String, accountId: String, target: String, text: String): String =
            Hashing.sha256Hex(
                listOf(
                    "channel-unknown-delivery-v1",
                    platform.name,
                    channelId,
                    accountId,
                    target.trim(),
                    text.trim(),
                ).joinToString("\u0000"),
            )
    }
}
