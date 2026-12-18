package io.zer0.muse.backup

import androidx.room.withTransaction
import io.zer0.common.AppJson
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.isInlineJpegPayload
import io.zer0.muse.ui.chat.ChatInputDraft
import io.zer0.muse.ui.chat.ChatOutboxPayload
import java.io.File
import java.net.URI
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

private const val DRAFT = "\u001eMuseDraft:1\n"
internal const val IMAGE_ROOT = "muse_images/"

// 仅识别真实私有根和已知的同包旧设备路径。外部绝对路径不能通过同名文件申请导出。
internal class BackupImageTransfer(private val filesDir: File, packageName: String) {
    private val root = filesDir.absolutePath + File.separator
    private val previous = Regex("^/data/(?:user/\\d+|data)/" + Regex.escape(packageName) + "/files/")

    private fun key(value: String, importing: Boolean): String? {
        if (value.isInlineJpegPayload()) return null
        val path = when {
            value.startsWith("file:/") && '%' in value -> {
                val uri = runCatching { URI(value) }.getOrNull() ?: return null
                if (uri.authority != null || uri.query != null || uri.fragment != null) return null
                val decoded = uri.path ?: return null
                if (File.separatorChar == '/' || decoded.startsWith("/data/")) decoded else File(uri).path
            }
            value.startsWith("file://") -> value.removePrefix("file://")
            value.startsWith("file:/") -> value.removePrefix("file:")
            else -> value
        }
        val relative = when {
            path.startsWith(root) -> path.removePrefix(root).replace(File.separatorChar, '/')
            path.startsWith(IMAGE_ROOT) && (importing || !value.startsWith("file://")) -> path
            !importing && path.startsWith("/data/data/") && previous.containsMatchIn(path) &&
                File(path).canonicalFile == File(filesDir.canonicalFile, path.replaceFirst(previous, "")) -> path.replaceFirst(previous, "")
            importing && previous.containsMatchIn(path) -> path.replaceFirst(previous, "")
            else -> return null
        }
        return relative.takeIf { it.startsWith(IMAGE_ROOT) && BackupBinaryFiles.isAllowedPath(it) }
    }

    // 已知格式必须通过严格解码才能授权导出。旧界面仍能读取的扩展字段在导入时原样保留，
    // 但未知结构不能借用本机文件，只有明确的图片槽可重写。
    private fun composer(raw: String, payload: Boolean, importing: Boolean, change: (String) -> String?): String {
        val prefix = if (payload) "" else DRAFT
        if (!raw.startsWith(prefix)) return raw
        val body = raw.removePrefix(prefix)
        val trusted = runCatching {
            if (payload) Json.decodeFromString(ChatOutboxPayload.serializer(), body).composer
            else Json.decodeFromString(ChatInputDraft.serializer(), body)
        }.getOrNull()
        val draft = trusted ?: if (importing) {
            runCatching {
                if (payload) AppJson.decodeFromString(ChatOutboxPayload.serializer(), body).composer
                else AppJson.decodeFromString(ChatInputDraft.serializer(), body)
            }.getOrNull()
        } else return raw
        val refs = draft?.imageRefs ?: return raw
        if (refs.isEmpty()) return raw
        val mapped = if (trusted != null) refs.mapNotNull(change) else refs.filterNot { it.startsWith("file:", true) }
        if (mapped == refs) return raw
        val data = AppJson.parseToJsonElement(body) as? JsonObject ?: return raw
        val source = if (payload) data["composer"] as? JsonObject ?: return raw else data
        val updated = JsonObject(source + ("imageRefs" to JsonArray(mapped.map(::JsonPrimitive))))
        return prefix + if (payload) JsonObject(data + ("composer" to updated)).toString() else updated.toString()
    }

    private fun list(raw: String, change: (String) -> String?): String {
        if (raw == "[]") return raw
        val values = runCatching { Json.decodeFromString<List<String>>(raw) }.getOrNull() ?: return raw
        val mapped = values.mapNotNull(change)
        return if (values == mapped) raw else Json.encodeToString(mapped)
    }

    private fun transform(column: String, raw: String, importing: Boolean = false, change: (String) -> String?): String = when (column) {
        "inputDraft", "input_draft" -> composer(raw, false, importing, change)
        "payloadJson" -> composer(raw, true, importing, change)
        "imageUrlsJson", "imageBase64Json" -> list(raw, change)
        else -> error("Unknown image column")
    }

    // 相对键由同一条实际写出的记录产生，不从目录名、正文或旧数据库另行推断。
    inner class Export {
        private val referenced = mutableSetOf<String>()
        fun include(path: String): Boolean = !path.startsWith(IMAGE_ROOT) ||
            (path in referenced && BackupBinaryFiles.hasDirectPath(filesDir, path))

        fun field(column: String, raw: String) {
            transform(column, raw) { value ->
                key(value, importing = false)?.let(referenced::add)
                value
            }
        }

        fun record(type: String, record: JsonObject) {
            val fields = when (type) {
                "session" -> listOf("inputDraft")
                "message" -> listOf("imageBase64Json", "imageUrlsJson")
                "groupChatMessage" -> listOf("imageBase64Json")
                "messageOutbox" -> listOf("imageBase64Json", "payloadJson")
                else -> return
            }
            val data = record["data"] as? JsonObject ?: return
            for (column in fields) {
                val raw = data[column] as? JsonPrimitive ?: continue
                if (raw.isString) field(column, raw.content)
            }
        }
    }

    fun register(column: String, raw: String?, destination: MutableSet<String>) {
        if (raw != null) transform(column, raw) { value ->
            key(value, importing = true)?.let(destination::add)
            value
        }
    }

    fun restore(column: String, raw: String, resolve: (String) -> File?): String = transform(column, raw, importing = true) { value ->
        val path = key(value, importing = true)
        when {
            path != null -> resolve(path)?.let { "file://" + it.absolutePath }
                ?: if (column == "imageUrlsJson" || column == "imageBase64Json" || column == "input_draft" || column == "payloadJson") null else value
            value.startsWith("file:", ignoreCase = true) && (column == "input_draft" || column == "payloadJson") -> null
            else -> value
        }
    }

    // 只在本次写入和分块发布都成功后绑定图片。缺件、超限和被隔离的附件不能借用同名本地字节。
    suspend fun bindPublished(db: MuseDb, published: (String) -> Boolean) = db.withTransaction {
        val sql = db.openHelper.writableDatabase
        suspend fun bind(table: String, column: String, condition: String) {
            var start = Long.MIN_VALUE
            while (true) {
                currentCoroutineContext().ensureActive()
                val rows = sql.query(
                    "SELECT rowid, $column FROM $table WHERE rowid >= ? AND $condition ORDER BY rowid LIMIT 8",
                    arrayOf(start),
                ).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) }
                }
                for ((id, raw) in rows) {
                    val mapped = restore(column, raw) { path ->
                        if (published(path)) BackupBinaryFiles.resolveTarget(filesDir, path) else null
                    }
                    if (mapped != raw) sql.execSQL("UPDATE $table SET $column = ? WHERE rowid = ?", arrayOf<Any>(mapped, id))
                }
                val last = rows.lastOrNull()?.first ?: break
                if (last == Long.MAX_VALUE) break
                start = last + 1
            }
        }
        bind("sessions", "input_draft", "substr(input_draft, 1, 1) = char(30)")
        bind("messages", "imageUrlsJson", "imageUrlsJson != '[]'")
        bind("messages", "imageBase64Json", "imageBase64Json != '[]'")
        bind("group_chat_messages", "imageBase64Json", "imageBase64Json != '[]'")
        bind("message_outbox", "imageBase64Json", "imageBase64Json != '[]'")
        bind("message_outbox", "payloadJson", "payloadJson IS NOT NULL")
    }
}
