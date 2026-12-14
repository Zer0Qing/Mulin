package io.zer0.muse.backup

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import io.zer0.common.Logger
import java.io.Closeable
import java.io.File
import java.util.zip.ZipFile

/** 快照里的一条会话；只读投影，不指向当前主库。 */
data class SnapshotChatSession(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val assistantId: String,
    val assistantName: String,
    val isAgentSession: Boolean,
    val messageCount: Int,
)

/** 快照里的一条消息。 */
data class SnapshotChatMessage(
    val id: String,
    val role: String,
    val content: String,
    val createdAt: Long,
)

internal sealed interface SnapshotMessageRequest {
    data object Latest : SnapshotMessageRequest
    data class Around(val messageId: String) : SnapshotMessageRequest
    data class Earlier(val messageId: String) : SnapshotMessageRequest
    data class Later(val messageId: String) : SnapshotMessageRequest
}

internal data class SnapshotMessagePage(
    val messages: List<SnapshotChatMessage>,
    val earlier: SnapshotMessageRequest.Earlier?,
    val later: SnapshotMessageRequest.Later?,
    val matchedId: String?,
)

/** 快照搜索命中；[snippet] 只围绕命中位置截取，不回写任何内容。 */
data class SnapshotSearchHit(
    val sessionId: String,
    val sessionTitle: String,
    val messageId: String,
    val role: String,
    val snippet: String,
)

/**
 * 本机快照的只读聊天浏览器。
 *
 * 打开时只读取备份副本（ZIP 内 muse.db 先解到临时目录，`.db` 直接用只读连接）；
 * 不打开当前主库、不执行恢复、不修改备份文件。旧库缺列时按可用列降级展示。
 */
class SnapshotChatBrowser private constructor(
    private val database: SQLiteDatabase,
    private val temporaryCopy: File?,
) : Closeable {

    private val sessionColumns: Set<String> = columns("sessions")
    private val messageColumns: Set<String> = columns("messages")
    private val assistantColumns: Set<String> = columns("assistants")

    private val messageOrderColumn = when {
        "seq" in messageColumns -> "seq"
        "createdAt" in messageColumns -> "createdAt"
        else -> null
    }
    private val pageColumns = listOfNotNull("id", "role", "content", "createdAt".takeIf { it in messageColumns }, messageOrderColumn)
        .distinct().joinToString { "m.$it" }

    @Synchronized
    fun listSessions(limit: Int = 500): List<SnapshotChatSession> = readSessions(null, limit)

    @Synchronized
    fun session(id: String): SnapshotChatSession? = readSessions(id, 1).singleOrNull()

    private fun readSessions(id: String?, limit: Int): List<SnapshotChatSession> {
        if (!sessionColumns.containsAll(listOf("id", "title"))) return emptyList()
        val assistants = assistantNames()
        val selected = mutableListOf<String>().apply {
            add("id")
            add("title")
            if ("updatedAt" in sessionColumns) add("updatedAt")
            if ("assistantId" in sessionColumns) add("assistantId")
            if ("isAgentSession" in sessionColumns) add("isAgentSession")
            if ("messageCount" in sessionColumns) add("messageCount")
        }
        val deleted = if ("deletedAt" in sessionColumns) "deletedAt IS NULL" else "1=1"
        val where = if (id == null) "WHERE $deleted" else "WHERE $deleted AND id = ?"
        val order = if ("updatedAt" in sessionColumns) "ORDER BY updatedAt DESC" else ""
        val counts = if ("messageCount" in sessionColumns) emptyMap() else messageCounts(id)
        val sessions = mutableListOf<SnapshotChatSession>()
        val sql = "SELECT " + selected.joinToString(", ") + " FROM sessions " + where + " " + order + " LIMIT " + limit
        database.rawQuery(sql, id?.let { arrayOf(it) }).use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.string("id")
                val assistantId = if ("assistantId" in sessionColumns) cursor.string("assistantId") else ""
                sessions += SnapshotChatSession(
                    id = id,
                    title = cursor.string("title").ifBlank { id },
                    updatedAt = if ("updatedAt" in sessionColumns) cursor.long("updatedAt") else 0L,
                    assistantId = assistantId,
                    assistantName = assistants[assistantId] ?: assistantId,
                    isAgentSession = if ("isAgentSession" in sessionColumns) cursor.int("isAgentSession") != 0 else false,
                    messageCount = if ("messageCount" in sessionColumns) cursor.int("messageCount") else counts[id] ?: 0,
                )
            }
        }
        return sessions
    }

    @Synchronized
    fun messages(sessionId: String, limit: Int = 5000, hitId: String? = null): List<SnapshotChatMessage> {
        if (session(sessionId) == null || "sessionId" !in messageColumns) return emptyList()
        val order = when {
            "seq" in messageColumns -> "ORDER BY seq ASC"
            "createdAt" in messageColumns -> "ORDER BY createdAt ASC"
            else -> ""
        }
        val whereDeleted = if ("deletedAt" in messageColumns) "AND deletedAt IS NULL" else ""
        val hit = hitId?.takeIf { it.isNotEmpty() }
        val filter = if (hit == null) "" else "AND id = ?"
        return database.rawQuery(
            "SELECT * FROM messages WHERE sessionId = ? $whereDeleted $filter $order LIMIT ?",
            listOfNotNull(sessionId, hit, limit.toString()).toTypedArray(),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(
                        SnapshotChatMessage(
                            id = cursor.string("id"),
                            role = cursor.string("role"),
                            content = cursor.string("content"),
                            createdAt = if ("createdAt" in messageColumns) cursor.long("createdAt") else 0L,
                        ),
                    )
                }
            }
        }
    }

    @Synchronized
    internal fun messagePage(sessionId: String, request: SnapshotMessageRequest): SnapshotMessagePage? {
        if (!messageColumns.containsAll(listOf("id", "sessionId", "role", "content"))) {
            return SnapshotMessagePage(emptyList(), null, null, null)
        }
        val anchorId = when (request) {
            SnapshotMessageRequest.Latest -> null
            is SnapshotMessageRequest.Around -> request.messageId
            is SnapshotMessageRequest.Earlier -> request.messageId
            is SnapshotMessageRequest.Later -> request.messageId
        }
        val anchor = if (anchorId == null) null else findPageMessage(sessionId, anchorId) ?: return null
        val rows = when (request) {
            SnapshotMessageRequest.Latest -> readPageRows(sessionId, null, descending = true).asReversed()
            is SnapshotMessageRequest.Earlier -> readPageRows(sessionId, anchor, descending = true).asReversed()
            is SnapshotMessageRequest.Later -> readPageRows(sessionId, anchor, descending = false)
            is SnapshotMessageRequest.Around -> {
                val matched = checkNotNull(anchor)
                val earlier = readPageRows(sessionId, matched, descending = true, limit = PAGE_SIZE / 2)
                earlier.asReversed() + matched +
                    readPageRows(sessionId, matched, descending = false, limit = PAGE_SIZE - earlier.size - 1)
            }
        }
        return SnapshotMessagePage(
            messages = rows.map { it.message },
            earlier = rows.firstOrNull()?.takeIf { hasPageRows(sessionId, it, descending = true) }
                ?.let { SnapshotMessageRequest.Earlier(it.message.id) },
            later = rows.lastOrNull()?.takeIf { hasPageRows(sessionId, it, descending = false) }
                ?.let { SnapshotMessageRequest.Later(it.message.id) },
            matchedId = (request as? SnapshotMessageRequest.Around)?.messageId,
        )
    }

    private data class PageMessage(val message: SnapshotChatMessage, val order: Long?)

    private fun visibleMessages(): String {
        val visibleSession = if ("deletedAt" in sessionColumns) "AND s.deletedAt IS NULL" else ""
        val visibleMessage = if ("deletedAt" in messageColumns) "AND m.deletedAt IS NULL" else ""
        return "FROM messages m JOIN sessions s ON s.id = m.sessionId " +
            "WHERE m.sessionId = ? AND m.id <> '' $visibleSession $visibleMessage"
    }

    private fun findPageMessage(sessionId: String, messageId: String): PageMessage? = database.rawQuery(
        "SELECT $pageColumns ${visibleMessages()} AND m.id = ? LIMIT 1",
        arrayOf(sessionId, messageId),
    ).use { cursor -> if (cursor.moveToFirst()) cursor.pageMessage() else null }

    private fun readPageRows(sessionId: String, anchor: PageMessage?, descending: Boolean, limit: Int = PAGE_SIZE): List<PageMessage> {
        val (boundary, arguments) = pageBoundary(anchor, descending)
        val direction = if (descending) "DESC" else "ASC"
        val order = listOfNotNull(messageOrderColumn, "id").joinToString { "m.$it $direction" }
        return database.rawQuery(
            "SELECT $pageColumns ${visibleMessages()} $boundary ORDER BY $order LIMIT ?",
            (listOf(sessionId) + arguments + limit.toString()).toTypedArray(),
        ).use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.pageMessage()) }
        }
    }

    private fun hasPageRows(sessionId: String, anchor: PageMessage, descending: Boolean): Boolean {
        val (boundary, arguments) = pageBoundary(anchor, descending)
        return database.rawQuery(
            "SELECT 1 ${visibleMessages()} $boundary LIMIT 1",
            (listOf(sessionId) + arguments).toTypedArray(),
        ).use { it.moveToFirst() }
    }

    private fun pageBoundary(anchor: PageMessage?, descending: Boolean): Pair<String, List<String>> {
        if (anchor == null) return "" to emptyList()
        val comparison = if (descending) "<" else ">"
        val id = anchor.message.id
        val idBoundary = "m.id $comparison ?"
        val column = messageOrderColumn ?: return "AND $idBoundary" to listOf(id)
        val position = anchor.order?.toString()
        // SQLite sorts NULL first in ascending order, including in snapshots from older schemas.
        if (position == null) {
            val differentPosition = if (descending) "" else "m.$column IS NOT NULL OR "
            return "AND ($differentPosition(m.$column IS NULL AND $idBoundary))" to listOf(id)
        }
        val nulls = if (descending) "m.$column IS NULL OR " else ""
        return "AND ($nulls" + "m.$column $comparison ? OR (m.$column = ? AND $idBoundary))" to
            listOf(position, position, id)
    }

    private fun Cursor.pageMessage(): PageMessage {
        val column = messageOrderColumn?.let(::getColumnIndex)
        val order = if (column != null && column >= 0 && !isNull(column)) getLong(column) else null
        return PageMessage(
            message = SnapshotChatMessage(string("id"), string("role"), string("content"), long("createdAt")),
            order = order,
        )
    }

    @Synchronized
    fun search(query: String, limit: Int = 100): List<SnapshotSearchHit> {
        val needle = query.trim()
        if (needle.isEmpty() || limit <= 0 || !sessionColumns.containsAll(listOf("id", "title"))) return emptyList()
        val visibleSession = if ("deletedAt" in sessionColumns) "s.deletedAt IS NULL" else "1=1"
        val sessionOrder = if ("updatedAt" in sessionColumns) "ORDER BY s.updatedAt DESC" else ""
        val titleHits = database.rawQuery(
            "SELECT s.id, s.title FROM sessions s WHERE $visibleSession " +
                "AND instr(lower(s.title), lower(?)) > 0 $sessionOrder LIMIT $limit",
            arrayOf(needle),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.string("id")
                    add(SnapshotSearchHit(id, cursor.string("title").ifBlank { id }, "", "", ""))
                }
            }
        }
        val remaining = limit - titleHits.size
        if (remaining == 0 || !messageColumns.containsAll(listOf("id", "sessionId", "role", "content"))) return titleHits
        val visibleMessage = if ("deletedAt" in messageColumns) "m.deletedAt IS NULL" else "1=1"
        val messageOrder = if ("createdAt" in messageColumns) "ORDER BY m.createdAt DESC" else ""
        val bodyHits = database.rawQuery(
            "SELECT m.id, m.sessionId, m.role, m.content, s.title FROM messages m " +
                "JOIN sessions s ON s.id = m.sessionId WHERE $visibleSession AND $visibleMessage " +
                "AND instr(lower(m.content), lower(?)) > 0 AND instr(lower(coalesce(s.title, '')), lower(?)) = 0 " +
                "$messageOrder LIMIT $remaining",
            arrayOf(needle, needle),
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    val content = cursor.string("content")
                    val index = content.indexOf(needle, ignoreCase = true).coerceAtLeast(0)
                    val start = (index - 40).coerceAtLeast(0)
                    val end = (index + needle.length + 80).coerceAtMost(content.length)
                    val snippet = (if (start > 0) "…" else "") + content.substring(start, end) + (if (end < content.length) "…" else "")
                    val sessionId = cursor.string("sessionId")
                    add(
                        SnapshotSearchHit(
                            sessionId = sessionId,
                            sessionTitle = cursor.string("title").ifBlank { sessionId },
                            messageId = cursor.string("id"),
                            role = cursor.string("role"),
                            snippet = snippet,
                        ),
                    )
                }
            }
        }
        return titleHits + bodyHits
    }

    @Synchronized
    override fun close() {
        runCatching { database.close() }.onFailure { Logger.w(TAG, "关闭快照数据库失败", it) }
        temporaryCopy?.let { file ->
            if (!file.delete() && file.exists()) Logger.w(TAG, "删除快照临时副本失败")
        }
    }

    private fun columns(table: String): Set<String> = runCatching {
        database.rawQuery("PRAGMA table_info(" + table + ")", null).use { cursor ->
            buildSet {
                while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name")))
            }
        }
    }.getOrElse {
        Logger.w(TAG, "读取快照表结构失败: " + table, it)
        emptySet()
    }

    private fun tables(): Set<String> = runCatching {
        database.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table'", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
    }.getOrElse {
        Logger.w(TAG, "读取快照表清单失败", it)
        emptySet()
    }

    private fun assistantNames(): Map<String, String> {
        if ("assistants" !in tables() || "id" !in assistantColumns) return emptyMap()
        val nameColumn = when {
            "name" in assistantColumns -> "name"
            "displayName" in assistantColumns -> "displayName"
            else -> return emptyMap()
        }
        return runCatching {
            database.rawQuery("SELECT id, " + nameColumn + " FROM assistants", null).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) {
                        val id = cursor.getString(0)
                        val name = cursor.getString(1).orEmpty()
                        if (id.isNotBlank() && name.isNotBlank()) put(id, name)
                    }
                }
            }
        }.getOrElse {
            Logger.w(TAG, "读取快照助手名失败", it)
            emptyMap()
        }
    }

    private fun messageCounts(sessionId: String?): Map<String, Int> {
        if ("messages" !in tables() || "sessionId" !in messageColumns) return emptyMap()
        val filters = listOfNotNull(
            "deletedAt IS NULL".takeIf { "deletedAt" in messageColumns },
            "sessionId = ?".takeIf { sessionId != null },
        )
        val where = if (filters.isEmpty()) "" else filters.joinToString(" AND ", prefix = "WHERE ")
        return runCatching {
            database.rawQuery(
                "SELECT sessionId, COUNT(*) FROM messages $where GROUP BY sessionId",
                sessionId?.let { arrayOf(it) },
            ).use { cursor ->
                buildMap {
                    while (cursor.moveToNext()) put(cursor.getString(0), cursor.getInt(1))
                }
            }
        }.getOrElse {
            Logger.w(TAG, "统计快照消息数失败", it)
            emptyMap()
        }
    }

    private fun Cursor.string(column: String): String {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getString(index).orEmpty() else ""
    }

    private fun Cursor.long(column: String): Long {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getLong(index) else 0L
    }

    private fun Cursor.int(column: String): Int {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getInt(index) else 0
    }

    companion object {
        private const val TAG = "SnapshotChatBrowser"
        private const val PAGE_SIZE = 50
        private const val MAX_DATABASE_BYTES = 512L * 1024 * 1024

        /** 打开快照；ZIP 中取 muse.db 的临时副本，`.db` 直接只读打开。 */
        fun open(cacheDir: File, snapshot: File): SnapshotChatBrowser {
            require(snapshot.isFile) { "快照文件不存在" }
            val (dbFile, temporary) = if (snapshot.extension.equals("db", ignoreCase = true)) {
                snapshot to null
            } else {
                extractDatabase(cacheDir, snapshot)
            }
            return try {
                val database = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
                SnapshotChatBrowser(database, temporary)
            } catch (error: android.database.sqlite.SQLiteException) {
                temporary?.delete()
                throw error
            }
        }

        private fun extractDatabase(cacheDir: File, snapshot: File): Pair<File, File> {
            ZipFile(snapshot).use { zip ->
                val entry = zip.entries().asSequence().firstOrNull {
                    !it.isDirectory && it.name.substringAfterLast('/') == "muse.db"
                } ?: error("快照缺少 muse.db")
                check(entry.size in 0..MAX_DATABASE_BYTES) { "快照数据库体积超出限制" }
                val temp = File.createTempFile("muse_snapshot_", ".db", cacheDir)
                var complete = false
                try {
                    zip.getInputStream(entry).use { input -> copyLimited(input, temp) }
                    complete = true
                    return temp to temp
                } finally {
                    if (!complete && !temp.delete()) Logger.w(TAG, "无法清理快照临时副本")
                }
            }
        }

        /** 边写边计数：ZIP 里的 entry.size 可被伪造，必须以实际读到的字节为准。 */
        private fun copyLimited(input: java.io.InputStream, target: File) {
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    check(total <= MAX_DATABASE_BYTES) { "快照数据库体积超出限制" }
                    output.write(buffer, 0, read)
                }
            }
        }
    }
}
