package io.zer0.muse.data.groupchat

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.doc.DocumentParser
import io.zer0.muse.ui.groupchat.FileAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.decodeToSequence
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.UUID

internal class GroupAttachmentTooLarge : IOException("Group attachment exceeds the size limit")

internal val groupAttachmentSerializer = ListSerializer(FileAttachment.serializer())

internal fun decodeGroupAttachments(json: String): List<FileAttachment> = if (json == "[]" || GroupUserBubbleLayout.isLayout(json)) {
    emptyList()
} else {
    resultOf { AppJson.decodeFromString(groupAttachmentSerializer, json) }
        .onError { _, error -> Logger.w("GroupAttachmentStore", "Could not read attachment metadata: " + error?.javaClass?.simpleName) }
        .getOrNull().orEmpty()
}

internal class GroupAttachmentStore(private val filesDir: File) {
    companion object {
        const val MAX_BYTES = 10L * 1024 * 1024
        const val MAX_EXCERPT_CHARS = 4_000
        private val STORAGE_ID = Regex("[a-f0-9]{32}")
        private val MIME = Regex("[A-Za-z0-9.+_-]+/[A-Za-z0-9.+_-]+")
    }

    suspend fun importDocument(chatId: String, uri: Uri, context: Context, checkRecipient: () -> Unit): FileAttachment =
        withContext(Dispatchers.IO) {
            val operation = currentCoroutineContext()
            val checkActive = {
                operation.ensureActive()
                checkRecipient()
            }
            val resolver = context.contentResolver
            val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else ""
            }.orEmpty().substringAfterLast('/').substringAfterLast('\\').filterNot(Char::isISOControl).trim().take(180)
                .ifBlank { context.getString(R.string.channel_attachment_title) }
            val mime = resolver.getType(uri)?.takeIf(MIME::matches)
                ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                ?: "application/octet-stream"
            val id = UUID.randomUUID().toString().replace("-", "")
            val file = fileFor(chatId, id)
            try {
                val size = checkNotNull(resolver.openInputStream(uri)).use { saveBounded(it, file, checkActive) }
                checkActive()
                val excerpt = readExcerpt(context, file, mime, checkActive)
                checkActive()
                FileAttachment(name, mime, storageId = id, sizeBytes = size, excerpt = excerpt)
            } catch (error: Exception) {
                delete(chatId, id)
                throw error
            }
        }

    fun resolve(chatId: String, attachment: FileAttachment): File? {
        val id = attachment.storageId?.takeIf(STORAGE_ID::matches) ?: return null
        val file = fileFor(chatId, id)
        return file.takeIf { it.isFile && it.canonicalFile == it && it.length() == attachment.sizeBytes }
    }

    fun delete(chatId: String, storageId: String?) {
        if (storageId == null || !STORAGE_ID.matches(storageId)) return
        resultOf {
            val file = fileFor(chatId, storageId)
            if (file.exists()) Files.delete(file.toPath())
        }.onError { _, error -> Logger.w("GroupAttachmentStore", "Unable to remove the attachment", error) }
    }

    fun materializeLegacy(chatId: String, messageId: String, index: Int, attachment: FileAttachment): FileAttachment {
        if (attachment.storageId != null || attachment.base64.isBlank()) return attachment
        val id = UUID.nameUUIDFromBytes("$messageId/$index".encodeToByteArray()).toString().replace("-", "")
        val file = fileFor(chatId, id)
        val size = Base64.getDecoder().wrap(attachment.base64.filterNot(Char::isWhitespace).byteInputStream()).use {
            saveBounded(it, file) {}
        }
        return attachment.copy(base64 = "", storageId = id, sizeBytes = size)
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun migrateInlineAttachments(chatId: String, messageId: String, input: InputStream): String = AppJson.encodeToString(
        groupAttachmentSerializer,
        AppJson.decodeToSequence<FileAttachment>(input, DecodeSequenceMode.ARRAY_WRAPPED)
            .mapIndexed { index, attachment -> materializeLegacy(chatId, messageId, index, attachment) }.toList(),
    )

    private fun fileFor(chatId: String, storageId: String): File {
        require(STORAGE_ID.matches(storageId))
        val root = filesDir.canonicalFile
        val groupKey = MessageDigest.getInstance("SHA-256").digest(chatId.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val file = File(root, "session_files/group-$groupKey/$storageId.bin")
        check(file.canonicalFile == file) { "Unexpected group attachment path" }
        return file
    }

    private fun saveBounded(input: InputStream, target: File, checkActive: () -> Unit): Long {
        val parent = checkNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "Unable to prepare group attachment directory" }
        val staged = File.createTempFile(".attachment-", ".part", parent)
        try {
            var size = 0L
            staged.outputStream().use { output ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    checkActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    if (size + count > MAX_BYTES) throw GroupAttachmentTooLarge()
                    output.write(buffer, 0, count)
                    size += count
                }
            }
            checkActive()
            Files.move(staged.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            return size
        } finally {
            if (staged.exists()) staged.delete()
        }
    }

    private fun readExcerpt(context: Context, file: File, mime: String, checkActive: () -> Unit): String? {
        return resultOf {
            when {
                mime.startsWith("text/") || mime == "application/json" -> file.bufferedReader().use { reader ->
                    val chars = CharArray(MAX_EXCERPT_CHARS)
                    val count = reader.read(chars)
                    if (count > 0) String(chars, 0, count) else ""
                }
                mime == "application/pdf" -> DocumentParser().parsePdfExcerpt(file, context, MAX_EXCERPT_CHARS, checkActive)
                    .getOrThrow().text
                else -> ""
            }.trim().takeIf(String::isNotBlank)
        }.onError { _, error ->
            Logger.w("GroupAttachmentStore", "Unable to extract the attachment excerpt: " + error?.javaClass?.simpleName)
        }.getOrNull()
    }
}
