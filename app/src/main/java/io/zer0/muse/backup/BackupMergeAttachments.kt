package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.common.Logger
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

    fun message(source: MessageEntity): MessageEntity = source.copy(
        imageUrlsJson = rewriteJson(source.imageUrlsJson),
        imageBase64Json = rewriteJson(source.imageBase64Json),
        attachmentsJson = rewriteJson(source.attachmentsJson),
        toolCallInfoJson = source.toolCallInfoJson?.let(::rewriteJson),
        voiceUri = source.voiceUri?.let(::rewritePath),
        videoFileUri = source.videoFileUri?.let(::rewritePath),
    )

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
            file.parentFile?.delete()
        }
    }
}
