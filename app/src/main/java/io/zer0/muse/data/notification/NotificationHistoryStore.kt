package io.zer0.muse.data.notification

import io.zer0.common.VerificationPrivacy
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.serialization.Serializable
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter

/**
 * 通知历史的**有界**存储（对比清单 P2-02「通知历史」）。
 *
 * 现状：`MuseNotificationListenerService` 只维护"当前还在的通知"，用户问
 * "今天上午有什么通知"时什么都答不上来 —— 而这是最自然的问法之一。
 *
 * 三条约束，都是"宁可少留"：
 *  1. **条数上限**：只保留最近 [MAX_ENTRIES] 条；
 *  2. **保留期限**：超过 [SensitiveDataPolicy 的通知类别] 天数的自动清理；
 *  3. **单条截断**：标题/正文各自封顶，避免一条长推送占满存储。
 *
 * 存储用 JSONL（一行一条）而不是数据库：这类数据不需要查询能力，
 * 而引入 Room 表意味着一次 schema 迁移 —— 代价远大于收益。
 */
class NotificationHistoryStore(
    private val file: File,
    private val maxEntries: Int = MAX_ENTRIES,
    private val clock: () -> Long = System::currentTimeMillis,
) : AutoCloseable {

    /** 常驻追加句柄；@Synchronized 方法保证单写者，prune 重写前会关闭它。 */
    private var writer: BufferedWriter? = null
    private var cached: List<Entry>? = null
    private var cachedLength = -1L
    private var cachedModified = -1L

    @Serializable
    data class Entry(
        val atMillis: Long,
        val packageName: String,
        val title: String = "",
        val text: String = "",
        val sourceKey: String = "",
    )

    /** 追加一条。写失败只记日志：通知历史是附加能力，不能影响通知本身。 */
    @Synchronized
    fun append(entry: Entry) {
        appendChecked(entry, deduplicate = false)
    }

    @Synchronized
    internal fun appendChecked(entry: Entry, deduplicate: Boolean = true): Boolean {
        if (VerificationPrivacy.active) return false
        val safe = entry.safeBody()
        val normalized = safe.copy(
            title = safe.title.trim().take(MAX_TITLE_CHARS),
            text = safe.text.trim().take(MAX_TEXT_CHARS),
        )
        val now = clock()
        if (normalized.atMillis < cutoff(now)) return true
        val previous = readAll() ?: return false
        // 追加后刷新缓冲区可能报错，重试时先核实同一来源、时间和可见内容是否已写入。
        if (deduplicate && normalized.sourceKey.isNotEmpty() && normalized in previous) return true
        val all = previous + normalized
        val kept = retained(all, now)
        if (all.size != kept.size) return rewrite(kept)
        return runCatching {
            file.parentFile?.mkdirs()
            val stream = writer ?: FileWriter(file, true).buffered().also { writer = it }
            stream.write(io.zer0.common.AppJson.encodeToString(Entry.serializer(), normalized))
            stream.newLine()
            stream.flush()
            cache(kept)
        }.onFailure {
            closeWriter()
            cached = null
            Logger.w(TAG, "写入通知历史失败: ${it.message}")
        }.isSuccess
    }

    /** 最近的条目（最新在前），并按条数上限裁剪。 */
    @Synchronized
    fun recent(limit: Int = DEFAULT_QUERY_LIMIT): List<Entry> {
        val all = readAll() ?: return emptyList()
        val kept = retained(all, clock())
        if (all.size != kept.size) rewrite(kept)
        // Even when disk cleanup fails, never expose expired or excess entries.
        return kept.takeLast(limit.coerceAtLeast(1)).asReversed()
    }

    @Synchronized
    fun clear(): Boolean {
        closeWriter()
        cached = null
        return !file.exists() || file.delete() || rewrite(emptyList())
    }

    private fun cutoff(nowMillis: Long, days: Int = DEFAULT_RETENTION_DAYS): Long = nowMillis - days.coerceAtLeast(1) * 86_400_000L

    private fun retained(all: List<Entry>, nowMillis: Long, days: Int = DEFAULT_RETENTION_DAYS): List<Entry> {
        val earliest = cutoff(nowMillis, days)
        return all.filter { it.atMillis >= earliest }.sortedBy { it.atMillis }.takeLast(maxEntries.coerceAtLeast(1))
    }

    /**
     * 清理过期与超额条目。
     *
     * @return 保留下来的条数
     */
    @Synchronized
    fun prune(nowMillis: Long, retentionDays: Int = DEFAULT_RETENTION_DAYS): Int {
        val all = readAll() ?: return 0
        val kept = retained(all, nowMillis, retentionDays)
        if (kept.size == all.size) return kept.size
        rewrite(kept)
        return kept.size
    }

    @Synchronized
    fun removeRecord(packageName: String, sourceKey: String, timestamp: Long): Boolean {
        val all = readAll() ?: return false
        val kept = all.filterNot {
            it.packageName == packageName &&
                (if (it.sourceKey.isEmpty()) it.atMillis == timestamp else it.sourceKey == sourceKey)
        }
        return kept.size == all.size || rewrite(kept)
    }

    @Synchronized
    fun redactPackage(packageName: String): Boolean {
        val all = readAll() ?: return false
        if (all.none { it.packageName == packageName }) return true
        return rewrite(all.map { if (it.packageName == packageName) it.copy(title = "", text = "") else it })
    }

    private fun rewrite(entries: List<Entry>): Boolean = runCatching {
        closeWriter()
        AtomicFileStore.writeText(
            file,
            entries.joinToString("") { io.zer0.common.AppJson.encodeToString(Entry.serializer(), it) + "\n" },
        )
        cache(entries)
    }.onFailure {
        cached = null
        Logger.w(TAG, "清理通知历史失败", it)
    }.isSuccess

    private fun cache(entries: List<Entry>) {
        cached = entries
        cachedLength = file.length()
        cachedModified = file.lastModified()
    }

    /** 读全部条目；坏行跳过（一行坏了不该让整份历史不可用）。 */
    private fun Entry.safeBody(): Entry =
        if (VerificationPrivacy.privateNotification("$title\n$text")) copy(title = "", text = "") else this

    private fun readAll(): List<Entry>? {
        if (!file.exists()) {
            closeWriter()
            cached = null
            return emptyList()
        }
        if (!file.isFile) return null
        cached?.let { if (file.length() == cachedLength && file.lastModified() == cachedModified) return it }
        closeWriter()
        return runCatching {
            file.useLines { lines ->
                lines.mapNotNull { line ->
                    runCatching { io.zer0.common.AppJson.decodeFromString(Entry.serializer(), line) }.getOrNull()?.safeBody()
                }.toList()
            }.also(::cache)
        }.onFailure { Logger.w(TAG, "读取通知历史失败", it) }.getOrNull()
    }

    private fun closeWriter() {
        runCatching { writer?.close() }
            .onFailure { Logger.w(TAG, "关闭通知历史写入句柄失败: ${it.message}") }
        writer = null
    }

    @Synchronized
    override fun close() {
        cached = null
        closeWriter()
    }

    companion object {
        private const val TAG = "NotificationHistory"

        /** 最多保留多少条。 */
        const val MAX_ENTRIES = 500

        /** 默认查询条数。 */
        const val DEFAULT_QUERY_LIMIT = 50

        /** 默认保留天数（与敏感数据政策保持一致）。 */
        const val DEFAULT_RETENTION_DAYS = 3

        const val MAX_TITLE_CHARS = 120
        const val MAX_TEXT_CHARS = 300

        /** 默认文件名（放在应用私有目录）。 */
        const val FILE_NAME = "notification_history.jsonl"
    }
}
