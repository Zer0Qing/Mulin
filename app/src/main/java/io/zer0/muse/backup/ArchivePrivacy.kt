package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.common.VerificationPrivacy
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.ui.chat.ChatInputDraft
import java.io.Closeable
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.Base64
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Reject unsafe plaintext before publication. A restore archive must never be a redacted chat view. */
internal object ArchivePrivacy {
    private const val NEED_PASSWORD = "检测到验证信息或凭据，未写入明文备份。请设置备份密码后重试。"

    fun requireSafe(record: JsonElement, protectedOutput: Boolean) {
        if (!protectedOutput) check(!privateValue(record)) { NEED_PASSWORD }
    }

    // Branch-specific drafts are outside the portable schema. Do not replace their parent conversations.
    fun requireReplaceable(filesDir: File) {
        val root = File(filesDir, "conversation_tree_snapshots")
        if (!root.exists()) return
        check(root.canonicalFile.parentFile == filesDir.canonicalFile) { "无法检查分支草稿，已停止覆盖。" }
        val folders = checkNotNull(root.listFiles()) { "无法检查分支草稿，已停止覆盖。" }
        for (folder in folders) {
            if (!folder.name.endsWith(".json.drafts")) continue
            check(folder.canonicalFile.parentFile == root.canonicalFile) { "无法检查分支草稿，已停止覆盖。" }
            val drafts = checkNotNull(folder.listFiles()) { "无法检查分支草稿，已停止覆盖。" }
            for (draft in drafts) {
                if (!draft.name.endsWith(".json")) continue
                check(draft.canonicalFile.parentFile == folder.canonicalFile &&
                    !ChatInputDraft.decode(draft.readText()).hasContent
                ) { "本机有单独保存的分支草稿。当前备份格式无法保留这些草稿。请先保存草稿内容，恢复时可选择追加导入。" }
            }
        }
    }

    // Inspect textual attachments as bytes are serialized, including labels split across chunks.
    class Attachment(path: String, protectedOutput: Boolean) {
        init {
            check(protectedOutput || !VerificationPrivacy.sensitive(path)) { NEED_PASSWORD }
        }
        private val scan = !protectedOutput
        private var tail = byteArrayOf()

        fun checkChunk(buffer: ByteArray, length: Int) {
            check(!sensitiveChunk(buffer, length)) { NEED_PASSWORD }
        }

        fun sensitiveChunk(buffer: ByteArray, length: Int): Boolean {
            if (!scan) return false
            val combined = tail + (if (length == buffer.size) buffer else buffer.copyOf(length))
            tail = combined.copyOfRange((combined.size - 512).coerceAtLeast(0), combined.size)
            // Treat UTF-8 text under opaque names just like a .txt file.
            return VerificationPrivacy.sensitive(combined.decodeToString())
        }
    }

    // Stored draft, outbox and settings fields can themselves contain JSON with escaped labels and values.
    private fun privateText(text: String, depth: Int): Boolean {
        if (VerificationPrivacy.sensitive(text)) return true
        val json = text.removePrefix("\u001eMuseDraft:1\n").trimStart()
        if (!json.startsWith("{") && !json.startsWith("[")) return false
        if (depth >= 4) return true
        val nested = runCatching { AppJson.parseToJsonElement(json) }.getOrNull() ?: return false
        return privateValue(nested, depth + 1)
    }

    fun privateValue(record: JsonElement, depth: Int = 0): Boolean = when (record) {
        is JsonObject -> record.any { (key, value) ->
            if (key == "binaryFiles" && value is JsonObject) {
                value.any { (path, data) ->
                    val bytes = Base64.getDecoder().decode(requireNotNull(data as? JsonPrimitive).content)
                    val scan = Attachment(path, protectedOutput = false)
                    (bytes.indices step (256 * 1024)).any { start ->
                        val chunk = bytes.copyOfRange(start, minOf(start + 256 * 1024, bytes.size))
                        scan.sensitiveChunk(chunk, chunk.size)
                    }
                }
            } else if (value is JsonPrimitive && value !is kotlinx.serialization.json.JsonNull) {
                VerificationPrivacy.sensitive(key) || privateText(value.content, depth) ||
                    (value.content.isNotBlank() && VerificationPrivacy.sensitive("$key=${value.content.take(64)}"))
            } else {
                privateValue(value, depth)
            }
        }
        is JsonArray -> record.any { privateValue(it, depth) }
        is JsonPrimitive -> record.isString && privateText(record.content, depth)
    }
}

/** Scratch data has no durable key. Losing the process invalidates the file. */
internal class BackupScratch(val file: File) : AbstractCoroutineContextElement(Key), Closeable {
    companion object Key : CoroutineContext.Key<BackupScratch> {
        fun newPassword(): String = Base64.getEncoder().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })

        fun open(input: InputStream, password: String): InputStream {
            val header = ByteArray(5)
            DataInputStream(input).readFully(header)
            check(BackupCrypto.isEncrypted(header) && header.last().toInt() == FramedBackupCrypto.VERSION)
            return FramedBackupCrypto.decryptingStream(input, password)
        }
    }

    private val password = newPassword()

    suspend fun wrapPassword(): String? {
        val wrapped = SecureKeyStore.encrypt(password)
        return wrapped.takeIf { it.isNotBlank() && it != password && SecureKeyStore.decryptOrNull(it) == password }
    }

    suspend fun <T> write(block: suspend (OutputStream) -> T): T = file.outputStream().use { sink ->
        FramedBackupCrypto.encryptingStream(sink, password).use { block(it) }
    }

    suspend fun <T> writeText(block: suspend (java.io.BufferedWriter) -> T): T = write { output ->
        val writer = output.bufferedWriter(Charsets.UTF_8)
        block(writer).also { writer.flush() }
    }

    fun input(): InputStream {
        val source = file.inputStream()
        try {
            return open(source, password)
        } catch (failure: Exception) {
            source.close()
            throw failure
        }
    }

    suspend fun <T> consume(read: suspend (File) -> T): T = withContext(this) { read(file) }

    override fun close() {
        if (file.exists() && !file.delete()) io.zer0.common.Logger.w("BackupScratch", "未能移除加密备份缓存")
    }
}

/** Public readers may also be called on legacy files. Only the current validated copy is decrypted here. */
internal suspend fun File.validatedBackupInput(): InputStream {
    val scratch = currentCoroutineContext()[BackupScratch]
    return if (scratch != null && scratch.file == this) scratch.input() else inputStream()
}

/** Finish and verify the complete local candidate before asking SAF to truncate anything. */
internal suspend fun <T> publishBackup(
    scratch: BackupScratch,
    publish: (InputStream) -> Unit,
    write: suspend (OutputStream) -> T,
): T = scratch.use {
    val result = scratch.write(write)
    val discard = ByteArray(DEFAULT_BUFFER_SIZE)
    scratch.input().use { source ->
        while (source.read(discard) >= 0) currentCoroutineContext().ensureActive()
    }
    currentCoroutineContext().ensureActive()
    scratch.input().use(publish)
    result
}
