package io.zer0.muse.data.session

import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.common.resultOf
import io.zer0.muse.ui.chat.ChatInputDraft
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Base64
import java.util.LinkedHashMap
import kotlinx.serialization.json.Json

/**
 * v1.134 P1-2: 消息图片存储服务 — base64 ↔ 文件路径双向转换。
 *
 * **背景**:Phase 8.6 起消息表 [MessageEntity.imageBase64Json] 直接存图片 base64 字符串,
 * 单张 4K 图 base64 约 1MB+,长会话 / 多图会话会让 messages 表行体积膨胀,
 * 影响 SQLite 查询 / 索引 / 备份性能。
 *
 * **改造**:此服务负责把 base64 落盘到 [storageDir],DB 只存 "file://xxx" 形式的路径;
 * 读取时识别 "file://" 前缀读文件返回 base64,否则当作旧数据直接返回 base64(向后兼容)。
 *
 * **触发阈值**:仅当 base64 长度 > [MIN_LENGTH_TO_PERSIST](默认 1024) 时才落盘,
 * 短数据(如 1x1 占位图)仍以 base64 形式存 DB,避免小文件碎片化。
 *
 * **文件命名**:`{messageId}_{index}.bin`(base64 原文,不含 MIME 前缀),
 * 同 messageId + index 覆盖式写入,避免重复。
 *
 * **线程安全**:所有方法在 [Dispatchers.IO] 上调用(由调用方保证),
 * 内部不做同步(单条消息的写入 / 读取不会并发)。
 *
 * **失败容错**:写入失败返回原始 base64(降级为旧行为),读取失败返回空字符串,
 * 避免图片存储故障阻塞主对话流。
 *
 * @param storageDir 持久化目录(filesDir/muse_images/)
 */
class MessageImageStore internal constructor(
    private val storageDir: File,
    private val readImageBytes: (File) -> ByteArray,
) {
    constructor(storageDir: File) : this(storageDir, File::readBytes)

    /** base64 长度阈值,超过此值才落盘(短数据仍存 base64)。 */
    private val minLengthToPersist: Int = MIN_LENGTH_TO_PERSIST

    /**
     * R-DB-04: 文件→base64 LRU 缓存(access-order)。
     * 同时按条目数(MAX_CACHE_ENTRIES)与总字节数淘汰,
     * 避免多张 base64 大图滞留数百 MB(审计 J-P2)。
     * 避免消息列表映射时对同一张图片重复磁盘读(N+1)。
     *
     * 字节上限取自 [io.zer0.muse.perf.MemoryBudget] 的统一图片预算,
     * 不再自己定一个固定值。
     */
    private var imageCacheBytes = 0L
    private var imageCacheRevision = ProcessWriteGate.restoreChanges.value
    private val imageCache = object : LinkedHashMap<String, String>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            if (size > MAX_CACHE_ENTRIES || imageCacheBytes > maxCacheBytes) {
                eldest?.let { imageCacheBytes -= it.value.length }
                true
            } else {
                false
            }
    }

    /**
     * 把 base64 列表转为可持久化形式(路径或原始 base64)。
     *
     * - base64 长度 ≤ [minLengthToPersist]:原样返回(存 DB)
     * - base64 长度 > [minLengthToPersist]:落盘,返回 "file://{absolutePath}"
     * - 已是 "file://" 前缀:原样返回(已落盘,避免重复写)
     *
     * 审查修复 (2.0 B-04/A-03): 文件名带内容哈希后缀 — 同轮并行生图工具对同一消息
     * 并发调用本方法时,不同内容的文件互不覆盖(旧命名 {messageId}_{idx}.bin 路径相同、
     * 后写者胜,两条 imageUrls 会指向同一文件);同内容重复写入命中同名文件,覆盖无害。
     *
     * @param messageId 消息 id(用作文件名前缀)
     * @param base64List 原始 base64 列表(可能含 data:image/...;base64, 前缀)
     * @return 可持久化形式列表(路径或 base64)
     */
    fun toPersistable(messageId: String, base64List: List<String>): List<String> =
        toPersistable(messageId, base64List, null)

    internal fun toPersistable(
        messageId: String,
        base64List: List<String>,
        validate: (() -> Unit)?,
    ): List<String> {
        if (base64List.isEmpty()) return emptyList()
        return base64List.mapIndexed { idx, value ->
            validate?.invoke()
            // 已是路径,原样返回(避免重复写)
            if (value.startsWith(FILE_PREFIX)) return@mapIndexed value
            // 短数据,原样返回
            if (value.length < minLengthToPersist) return@mapIndexed value
            // 长数据,落盘
            runCatching {
                // 剥离 data:image/...;base64, 前缀后写入
                val raw = stripDataUriPrefix(value)
                val file = File(storageDir, "${messageId}_${idx}_${contentHash(raw)}.bin")
                require('/' !in messageId && '\\' !in messageId && file.parentFile == storageDir)
                if (!storageDir.exists()) storageDir.mkdirs()
                check(safeRoot() && !Files.isSymbolicLink(file.toPath()) && file.canonicalFile.parentFile == storageDir.canonicalFile)
                // B-03: 上游可能按 76 字符换行输出 base64,JDK basic 解码遇换行抛异常
                // (此前 runCatching 降级为把整串 base64 存 DB);改用 MIME 解码器忽略换行
                if (!file.isFile || file.length() == 0L) {
                    val bytes = Base64.getMimeDecoder().decode(raw)
                    validate?.invoke()
                    io.zer0.muse.data.AtomicFileStore.write(file) { stream ->
                        stream.write(bytes)
                        validate?.invoke()
                    }
                }
                validate?.invoke()
                FILE_PREFIX + file.absolutePath
            }.getOrElse { e ->
                // 过期草稿和图片保存失败都要交给原输入框处理，不能降级写入新库。
                if (validate != null) throw e
                Logger.w(TAG, "图片落盘失败,降级为 base64: ${e.message}")
                value
            }
        }
    }

    /**
     * 把持久化形式(路径或 base64)转为 UI 用的 base64 列表。
     *
     * - "file://" 前缀:读文件返回纯 base64(不含 data: 前缀;调用方渲染时自行拼前缀,
     *   见 MessageBubble.displayImageUris 的 "data:image/png;base64,$it" 包装)
     * - 其他:当作 base64 直接返回(向后兼容旧数据)
     *
     * 审查修复 (2.0 C-02): 修正文档与实际不符 — 本方法返回的是无前缀纯 base64。
     *
     * 读取失败返回空字符串(不抛异常,避免阻塞消息列表加载)。
     */
    fun toBase64List(persistableList: List<String>): List<String> = persistableList.map { value ->
        if (value.startsWith(FILE_PREFIX)) readFileImage(value.removePrefix(FILE_PREFIX)) else value
    }

    private fun readFileImage(path: String, retryAfterRestore: Boolean = true): String {
        val revision = ProcessWriteGate.restoreChanges.value
        val wasRestoring = ProcessWriteGate.restoring
        if (!wasRestoring) {
            synchronized(imageCache) {
                if (revision == ProcessWriteGate.restoreChanges.value && !ProcessWriteGate.restoring) {
                    if (imageCacheRevision != revision) {
                        imageCache.clear()
                        imageCacheBytes = 0
                        imageCacheRevision = revision
                    }
                    imageCache[path]?.let { return it }
                }
            }
        }
        val encoded = runCatching {
            Base64.getEncoder().encodeToString(readImageBytes(File(path)))
        }.getOrElse { error ->
            Logger.w(TAG, "图片读取失败: ${error.message}")
            ""
        }
        val retry = synchronized(imageCache) {
            val changed = revision != ProcessWriteGate.restoreChanges.value
            val restoring = ProcessWriteGate.restoring
            // 旧读可能在回滚或同路径替换后才结束。盘读仍在锁外，过期结果不进缓存。
            if (!changed && !restoring && !wasRestoring && imageCacheRevision == revision && encoded.isNotEmpty()) {
                imageCache.remove(path)?.let { imageCacheBytes -= it.length }
                imageCacheBytes += encoded.length
                imageCache[path] = encoded
            }
            changed && !restoring
        }
        return if (retryAfterRestore && retry) readFileImage(path, retryAfterRestore = false) else encoded
    }

    internal fun readImageForRequest(value: String, maxEncodedLength: Int): String {
        if (!value.startsWith(FILE_PREFIX)) return value
        if (maxEncodedLength <= 0 || !isOwnedImageReference(value)) return ""
        val maxBytes = maxEncodedLength / 4 * 3
        val file = File(value.removePrefix(FILE_PREFIX))
        return try {
            if (!file.isFile || file.length() !in 1L..maxBytes.toLong()) return ""
            file.inputStream().use { input ->
                val sink = StringBuilder((file.length().coerceIn(0L, maxBytes.toLong()).toInt() + 2) / 3 * 4)
                val output = object : java.io.OutputStream() {
                    override fun write(value: Int) {
                        sink.append(value.toChar())
                    }
                }
                Base64.getEncoder().wrap(output).use { encoder ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var read = input.read(buffer)
                    var remaining = maxBytes
                    while (read >= 0) {
                        if (read > remaining) return ""
                        encoder.write(buffer, 0, read)
                        remaining -= read
                        read = input.read(buffer)
                    }
                }
                sink.toString()
            }
        } catch (error: java.io.IOException) {
            Logger.w(TAG, "读取请求图片失败", error)
            ""
        }
    }

    internal fun isOwnedImageReference(value: String): Boolean {
        if (!value.startsWith(FILE_PREFIX)) return !value.contains("://")
        return runCatching {
            File(value.removePrefix(FILE_PREFIX)).canonicalFile.parentFile == storageDir.canonicalFile
        }.getOrElse {
            Logger.w(TAG, "无法解析草稿图片路径", it)
            false
        }
    }

    /**
     * 删除指定消息的所有图片文件(删除消息时调用,避免孤儿文件)。
     * 文件不存在静默忽略。
     *
     * 只匹配完整的所有者及命名格式，所以除了本类落盘的 `{messageId}_{idx}_{hash}.bin`，
     * 也会清理历史内联图片 `{messageId}_inline_{hash}.{ext}`，避免留下孤儿文件。
     */
    fun deleteByMessageId(messageId: String) {
        deleteMessageFiles(messageId)
    }

    internal fun deleteMessageFiles(messageId: String): Boolean = runCatching {
        if (!storageDir.exists()) return@runCatching true
        if (!safeRoot()) return@runCatching false
        val files = checkNotNull(storageDir.listFiles { f -> ownerOf(f) == messageId && isDirectFile(f) })
        var complete = true
        files.forEach { file ->
            if (!file.delete() && file.exists()) complete = false
        }
        complete
    }.onFailure { Logger.w(TAG, "删除消息图片失败", it) }.getOrDefault(false)

    /** 恢复事务成功前记录候选 sidecar;新写入的文件不纳入旧文件清理。 */
    fun snapshotStoredFilePaths(): Set<String> {
        return storageDir.listFiles { file -> file.isFile && file.name.endsWith(".bin") }
            ?.map { it.absolutePath }
            ?.toSet()
            .orEmpty()
    }

    private fun ownerOf(file: File): String? =
        SIDECAR.matchEntire(file.name)?.groupValues?.get(1) ?: INLINE.matchEntire(file.name)?.groupValues?.get(1)

    internal fun storedFilePathsForMessages(messageIds: Set<String>): Set<String> =
        storageDir.listFiles { file -> ownerOf(file) in messageIds && file.isFile }
            ?.mapTo(HashSet()) { it.absolutePath }
            .orEmpty()

    private fun safeRoot(): Boolean {
        val root = storageDir.absoluteFile.toPath()
        val parent = root.parent ?: return false
        return Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) && root.toRealPath() == parent.toRealPath().resolve(root.fileName)
    }

    private fun isDirectFile(file: File): Boolean =
        file.absoluteFile.parentFile == storageDir.absoluteFile &&
            Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) &&
            file.canonicalFile.parentFile == storageDir.canonicalFile

    // 异主引用必须来自被删行本身。草稿由发件箱管理，不能从消息引用推断其生命周期。
    internal suspend fun deletionPaths(ids: Collection<String>, read: suspend (List<String>) -> List<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        return resultOf {
            if (!safeRoot()) return@resultOf emptySet<String>()
            val paths = storedFilePathsForMessages(ids.toSet()).toMutableSet()
            for (page in ids.chunked(8)) {
                for (json in read(page)) {
                    if (json == "[]") continue
                    for (value in Json.decodeFromString<List<String>>(json)) {
                        // 原始路径和编码 URI 指向两个现存文件时，无法唯一确定候选。
                        val file = localFiles(value).filter(::isDirectFile).singleOrNull() ?: continue
                        if (!file.name.startsWith("draft-") && file.name.endsWith(".bin")) {
                            paths.add(file.absolutePath)
                        }
                    }
                }
            }
            paths
        }.onError { _, error -> Logger.w(TAG, "无法确认待删图片，保留文件", error) }.getOrNull().orEmpty()
    }

    // 与消息引用在同一事务读取。回收站内仍可恢复，不能按会话可见性过滤。
    internal fun draftImagePaths(db: MuseDb): Set<String>? = resultOf {
        val paths = mutableSetOf<String>()
        val prefix = "\u001eMuseDraft:1\n"
        // 普通旧文本不含附件。仅逐行读取带格式标记的草稿，不让正文或内联图片留在引用集合中。
        val sql = "SELECT input_draft FROM sessions WHERE substr(input_draft, 1, 1) = char(30)"
        db.openHelper.writableDatabase.query(sql).use { rows ->
            while (rows.moveToNext()) {
                val raw = rows.getString(0)
                require(raw.startsWith(prefix))
                val draft = Json.decodeFromString(ChatInputDraft.serializer(), raw.removePrefix(prefix))
                for (value in draft.imageRefs) localFiles(value).mapTo(paths) { it.path }
            }
        }
        db.openHelper.writableDatabase.query(
            "SELECT imageBase64Json, payloadJson FROM message_outbox WHERE imageBase64Json != '[]' OR payloadJson IS NOT NULL",
        ).use { rows ->
            while (rows.moveToNext()) {
                localImageFiles(rows.getString(0)).mapTo(paths) { it.path }
                if (!rows.isNull(1)) {
                    val payload = Json.parseToJsonElement(rows.getString(1)) as? kotlinx.serialization.json.JsonObject
                    val composer = payload?.get("composer") ?: continue
                    val draft = Json.decodeFromJsonElement(ChatInputDraft.serializer(), composer)
                    for (value in draft.imageRefs) localFiles(value).mapTo(paths) { it.path }
                }
            }
        }
        paths
    }.onError { _, _ -> Logger.w(TAG, "无法确认草稿图片引用，保留快照") }.getOrNull()

    /** 全部引用解析成功后才允许删除。保留别名的目标，但绝不沿候选链接删除目标。 */
    fun deleteSnapshotFilesNotReferenced(snapshot: Set<String>, referencedValues: Set<String>) {
        val referencedPaths = runCatching {
            if (!safeRoot()) return
            referencedValues.flatMapTo(HashSet()) { value -> localFiles(value).map { it.canonicalFile } }
        }.getOrElse {
            Logger.w(TAG, "无法确认图片引用，保留快照")
            return
        }
        snapshot.forEach { path ->
            runCatching {
                val candidate = File(path)
                // 草稿与待发队列共用此命名空间，消息快照无权回收它。
                if (candidate.name.startsWith("draft-")) return@runCatching
                if (isDirectFile(candidate) && candidate.canonicalFile !in referencedPaths && candidate.delete()) {
                    synchronized(imageCache) {
                        imageCache.remove(candidate.path)?.let { imageCacheBytes -= it.length }
                    }
                }
            }.onFailure { error ->
                Logger.w(TAG, "恢复后清理孤立图片失败: ${error.message}")
            }
        }
    }

    /** 剥离 data:image/...;base64, 前缀,返回纯 base64 字符串。 */
    private fun stripDataUriPrefix(value: String): String {
        val commaIdx = value.indexOf(',')
        // data:image/png;base64,xxx 形式
        if (value.startsWith("data:") && commaIdx > 0 && commaIdx < 100) {
            return value.substring(commaIdx + 1)
        }
        return value
    }

    /** base64 内容短哈希(文件名后缀,防同消息并行写入互覆盖;内容相同则文件名相同,覆盖无害)。 */
    private fun contentHash(raw: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-1")
            .digest(raw.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(8)
    }

    private companion object {
        private const val TAG = "MessageImageStore"
        private val SIDECAR = Regex("""(.+)_[0-9]+(?:_[0-9a-f]{8})?[.]bin""")
        private val INLINE = Regex("""(.+)_inline_[0-9a-fA-F]+[.][a-zA-Z0-9]+""")

        /** base64 长度阈值,超过此值才落盘(约 1KB,对应 ~750 字节二进制)。 */
        private const val MIN_LENGTH_TO_PERSIST = 1024

        /** 文件路径前缀,用于识别已落盘的图片。 */
        private const val FILE_PREFIX = "file://"

        /** LRU 缓存条目数上限。 */
        private const val MAX_CACHE_ENTRIES = 64

        /** LRU 缓存字节上限：由 [io.zer0.muse.perf.MemoryBudget] 统一分配。 */
        private val maxCacheBytes: Long get() = io.zer0.muse.perf.MemoryBudget.base64StringBytes
    }
}

// A JPEG often starts with a slash. A file with a suffix, e.g. /9j/album/photo.jpg, is still a path.
internal fun String.isInlineJpegPayload(): Boolean =
    startsWith("/9j/") && length >= 16 && all { char ->
        char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "+/=\r\n"
    }

// 只保留路径投影，避免旧库的内联图片随全表结果一起常驻内存。
data class ImageReferenceRow(val position: Long, val imageBase64Json: String, val imageUrlsJson: String)

internal suspend fun collectImageReferences(page: suspend (Long) -> List<ImageReferenceRow>): List<String> {
    val paths = mutableSetOf<String>()
    var start = Long.MIN_VALUE
    while (true) {
        val rows = page(start)
        if (rows.isEmpty()) break
        for (row in rows) {
            localImageFiles(row.imageBase64Json).mapTo(paths) { it.path }
            localImageFiles(row.imageUrlsJson).mapTo(paths) { it.path }
        }
        val last = rows.last().position
        if (last == Long.MAX_VALUE) break
        start = last + 1
    }
    return paths.chunked(128) { Json.encodeToString(it) }
}

private fun localImageFiles(json: String): List<File> =
    if (json == "[]") emptyList() else Json.decodeFromString<List<String>>(json).flatMap(::localFiles)

private fun localFiles(value: String): List<File> {
    // 合法受管图片都有扩展名。旧 JPEG 正文可能以斜线开头且长达数 MB。
    if (value.isInlineJpegPayload()) return emptyList()
    if (!value.startsWith("file:", ignoreCase = true)) {
        if (!value.startsWith('/') && File.separatorChar == '/') return emptyList()
        return listOfNotNull(File(value).takeIf { it.isAbsolute })
    }
    // 存储层直接拼接前缀，标准 URI 还可能含百分号编码。
    val raw = File(value.substringAfter(':').removePrefix("//"))
    if (raw.isAbsolute && '%' !in value && '?' !in value && '#' !in value) return listOf(raw)
    val uri = URI(value)
    require(uri.authority.isNullOrEmpty() || uri.authority.equals("localhost", ignoreCase = true))
    val decoded = File(URI("file", null, uri.path, null))
    return listOfNotNull(raw.takeIf { it.isAbsolute }, decoded).distinct()
}
