package io.zer0.muse.channel

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.SecureKeyStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

/**
 * v1.0.92: 渠道配置存储 — 持久化到 filesDir/channel_configs.json(原子写)。
 *
 * APP Secret 经 [SecureKeyStore] 加密后落盘,内存中保持明文。
 */
class ChannelStore(private val file: File) {

    @Serializable
    private data class Payload(val channels: List<ChannelConfig>)

    @Volatile private var writable = !file.exists()
    private var loadedContent: String? = null

    suspend fun load(): List<ChannelConfig> = withContext(Dispatchers.IO) {
        try {
            val raw = if (file.exists()) file.readText() else null
            val channels = raw?.let { storageJson.decodeFromString(Payload.serializer(), it).channels }.orEmpty()
            val decoded = channels.map { decrypt(it) }
            loadedContent = raw
            writable = true
            decoded
        } catch (error: CancellationException) {
            writable = false
            throw error
        } catch (error: Exception) {
            writable = false
            Logger.w(TAG, "Cannot read channel settings (${error.javaClass.simpleName})")
            emptyList()
        }
    }

    internal val readFailed: Boolean get() = !writable

    suspend fun save(channels: List<ChannelConfig>) = withContext(Dispatchers.IO) {
        check(writable)
        val payload = Payload(channels.map { encrypt(it) })
        val encoded = AppJson.encodeToString(Payload.serializer(), payload)
        // A second manager or a restore may have replaced the file since refresh.
        check(loadedContent == if (file.exists()) file.readText() else null)
        AtomicFileStore.writeText(file, encoded)
        loadedContent = encoded
    }

    private suspend fun decodeSecret(stored: String): String =
        checkNotNull(SecureKeyStore.decryptOrNull(stored)?.takeIf(String::isNotBlank))

    private suspend fun encrypt(config: ChannelConfig): ChannelConfig = config.copy(
        appSecret = if (config.appSecret.isBlank()) "" else SecureKeyStore.encrypt(config.appSecret),
        feishuWebhookEncryptKey = config.feishuWebhookEncryptKey.takeIf(String::isNotBlank)
            ?.let { SecureKeyStore.encrypt(it) }.orEmpty(),
        webhookVerificationToken =
        if (config.webhookVerificationToken.isBlank()) {
            ""
        } else {
            SecureKeyStore.encrypt(config.webhookVerificationToken)
        },
    )

    private suspend fun decrypt(config: ChannelConfig): ChannelConfig = config.copy(
        appSecret = if (config.appSecret.isBlank()) "" else decodeSecret(config.appSecret),
        feishuWebhookEncryptKey = config.feishuWebhookEncryptKey.takeIf(String::isNotBlank)
            ?.let { decodeSecret(it) }.orEmpty(),
        webhookVerificationToken =
        if (config.webhookVerificationToken.isBlank()) {
            ""
        } else {
            decodeSecret(config.webhookVerificationToken)
        },
    )

    companion object {
        private const val TAG = "ChannelStore"
        private val storageJson = kotlinx.serialization.json.Json(AppJson) { coerceInputValues = false }
    }
}
