package io.zer0.muse.channel

import io.zer0.common.AppJson
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

internal fun ChannelPlatform.manualMediaLimit(kind: MediaKind): Long = when (this) {
    ChannelPlatform.TELEGRAM -> when (kind) {
        MediaKind.IMAGE -> 10 * MediaLimits.MB
        MediaKind.DOCUMENT, MediaKind.VIDEO, MediaKind.AUDIO -> 30 * MediaLimits.MB
    }
    ChannelPlatform.FEISHU -> when (kind) {
        MediaKind.IMAGE -> 10 * MediaLimits.MB
        MediaKind.DOCUMENT, MediaKind.VIDEO -> 30 * MediaLimits.MB
        MediaKind.AUDIO -> 0L
    }
    ChannelPlatform.WECLAW -> when (kind) {
        MediaKind.IMAGE -> 10 * MediaLimits.MB
        MediaKind.DOCUMENT, MediaKind.VIDEO -> 20 * MediaLimits.MB
        MediaKind.AUDIO -> 0L
    }
    ChannelPlatform.QQ, ChannelPlatform.DINGTALK -> 0L
}

internal fun ChannelPlatform.acceptsManualMedia(kind: MediaKind, mime: String): Boolean =
    manualMediaLimit(kind) > 0 && when (kind) {
        MediaKind.IMAGE -> mime in setOf("image/jpeg", "image/png")
        MediaKind.DOCUMENT -> true
        MediaKind.VIDEO -> mime == "video/mp4"
        MediaKind.AUDIO -> mime in setOf("audio/mpeg", "audio/mp4", "audio/x-m4a")
    }

internal data class ManualMediaRoute(val channelId: String, val replyRouteId: String, val target: String)

@Serializable
internal enum class ManualMediaStage { ATTACHMENT_READY, ATTACHMENT_SENDING, TEXT_READY, TEXT_SENDING, DONE, BLOCKED }

@Serializable
internal data class ManualMediaAction(
    val id: String,
    val owner: String,
    val policyVersion: String,
    val sourceMessageId: String,
    val deadline: Long,
    val name: String,
    val mime: String,
    val kind: String,
    val storedName: String,
    val text: String,
    val stage: ManualMediaStage = ManualMediaStage.ATTACHMENT_READY,
    val attachmentAccepted: Boolean = false,
    val attachmentHistorySaved: Boolean = false,
    val textHistorySaved: Boolean = false,
    val retryAfter: Long = 0L,
    val encryptedContext: String = "",
) {
    val awaitingReceipt: Boolean
        get() = stage == ManualMediaStage.ATTACHMENT_SENDING || stage == ManualMediaStage.TEXT_SENDING
}

internal class ManualMediaDestination(
    val target: String,
    val sourceMessageId: String,
    val actionId: String,
    val replyContext: String? = null,
)

internal class ManualMediaStore(private val filesDir: File) {
    private val root = File(filesDir, "channel_manual_outbox")
    private val media = File(filesDir, CHANNEL_MEDIA_DIRECTORY)

    private fun record(route: ManualMediaRoute): File {
        val key = listOf(route.channelId, route.replyRouteId, route.target).joinToString("\u0000")
        return File(root, "${UUID.nameUUIDFromBytes(key.encodeToByteArray())}.json")
    }

    suspend fun load(route: ManualMediaRoute): ManualMediaAction? = withContext(Dispatchers.IO) {
        val file = record(route)
        if (file.isFile) AppJson.decodeFromString(ManualMediaAction.serializer(), file.readText()) else null
    }

    suspend fun save(route: ManualMediaRoute, action: ManualMediaAction) = withContext(Dispatchers.IO) {
        AtomicFileStore.writeText(record(route), AppJson.encodeToString(ManualMediaAction.serializer(), action))
    }

    suspend fun discard(route: ManualMediaRoute) = withContext(Dispatchers.IO) {
        val file = record(route)
        check(!file.exists() || file.delete())
    }

    suspend fun copyAttachment(source: OutboundMedia.LocalFile, id: String, limit: Long): File? = withContext(Dispatchers.IO) {
        val input = File(source.path)
        if (!input.isFile || input.length() !in 1..limit) return@withContext null
        val target = File(media, "${UUID.fromString(id)}_${safeChannelFileName(source.fileName).take(120).ifBlank { "attachment" }}")
        AtomicFileStore.write(target) { output ->
            input.inputStream().use { stream ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var total = 0L
                while (true) {
                    val read = stream.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= limit)
                    output.write(buffer, 0, read)
                }
                require(total > 0)
            }
        }
        target
    }

    fun attachment(action: ManualMediaAction): File? =
        resolveChannelAttachment(filesDir, File(media, action.storedName).absolutePath)
}
