package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.session.MessageAttachmentPayload
import io.zer0.muse.data.session.MessageEntity
import io.zer0.muse.data.session.MessagePartEntity
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.UUID

internal class BackupMergeAttachments(
    private val filesDir: File,
    private val packageName: String,
    private val staged: BackupStreamFiles.Staging,
) : AutoCloseable {
    private val directory = "merge-${UUID.randomUUID()}"
    private val published = mutableMapOf<String, File>()
    private var committed = false

    private val images = BackupImageTransfer(filesDir, packageName)

    fun draft(raw: String): String = images.restore("input_draft", raw, ::publishImage)

    // 草稿读取只接受直属文件，同一键在消息和草稿之间共用本次唯一映射。
    private fun publishImage(path: String): File? {
        published[path]?.let { return it }
        if (!staged.containsFile(path)) return null
        val target = requireNotNull(BackupBinaryFiles.resolveTarget(filesDir, IMAGE_ROOT + directory + "-" + UUID.randomUUID() + ".bin"))
        if (!staged.publishMergedFile(path, target)) return null
        published[path] = target
        return target
    }

    fun message(source: MessageEntity, isolatedFavorite: Boolean = false): MessageEntity = source.copy(
        imageUrlsJson = rewriteImages("imageUrlsJson", source.imageUrlsJson),
        imageBase64Json = rewriteImages("imageBase64Json", source.imageBase64Json),
        attachmentsJson = if (isolatedFavorite) rewriteFavoriteAttachments(source.attachmentsJson) else rewriteJson(source.attachmentsJson),
        toolCallInfoJson = source.toolCallInfoJson?.let(::rewriteJson),
        voiceUri = source.voiceUri?.let(::rewritePath),
        videoFileUri = source.videoFileUri?.let(::rewritePath),
    )

    private fun rewriteImages(column: String, raw: String): String {
        val mapped = images.restore(column, raw, ::publishImage)
        return if (mapped == raw) rewriteJson(raw) else mapped
    }

    private fun rewriteFavoriteAttachments(encoded: String): String {
        val payload = MessageAttachmentPayload.decode(encoded)
        val workspace = File(filesDir, "workspace").absoluteFile.toPath().normalize()
        return payload.copy(attachments = payload.attachments.map { attachment ->
            val path = attachment.workspacePath ?: return@map attachment
            val source = "workspace/$path"
            val rewritten = rewritePath(source)
            if (rewritten == source) return@map attachment
            val target = File(rewritten).absoluteFile.toPath().normalize()
            check(target.startsWith(workspace)) { "无法安全映射恢复的收藏附件" }
            attachment.copy(workspacePath = workspace.relativize(target).joinToString("/"))
        }).encode()
    }

    fun part(source: MessagePartEntity): MessagePartEntity = source.copy(
        text = rewritePath(source.text),
        metadataJson = rewriteJson(source.metadataJson),
    )

    private fun rewriteJson(encoded: String): String {
        val decoded = runCatching { AppJson.parseToJsonElement(encoded) }.getOrNull() ?: return encoded
        val result = rewriteElement(decoded)
        return if (decoded == result) encoded else result.toString()
    }

    private fun rewriteElement(element: JsonElement): JsonElement = when (element) {
        is JsonArray -> JsonArray(element.map(::rewriteElement))
        is JsonObject -> JsonObject(element.mapValues { (_, value) -> rewriteElement(value) })
        is JsonPrimitive -> if (element.isString) JsonPrimitive(rewritePath(element.content)) else element
    }

    private fun rewritePath(value: String): String {
        val path = BackupBinaryFiles.privateFileReferencePath(value, packageName) ?: return value
        val prefix = BackupBinaryFiles.prefixOf(path) ?: return value
        if (prefix == BackupStreamFiles.inboxPrefix) return value
        if (prefix == IMAGE_ROOT) {
            val target = publishImage(path) ?: return ""
            return if (value.startsWith("file://")) "file://$target" else target.absolutePath
        }
        val destination = published[path] ?: run {
            val name = path.substringAfterLast('/')
            val target = requireNotNull(BackupBinaryFiles.resolveTarget(filesDir, "$prefix$directory/${UUID.randomUUID()}-$name"))
            if (!staged.publishMergedFile(path, target)) return value
            published[path] = target
            target
        }
        return if (value.startsWith("file://")) "file://${destination.absolutePath}" else destination.absolutePath
    }

    fun commit() {
        committed = true
    }

    override fun close() {
        if (committed) return
        for (file in published.values) {
            if (!file.delete()) Logger.w("BackupService", "无法撤回未完成叠加导入的附件")
            if (file.parentFile?.name == directory) file.parentFile?.delete()
        }
    }
}
