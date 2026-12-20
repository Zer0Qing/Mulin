package io.zer0.muse.backup

import io.zer0.common.AppJson
import io.zer0.muse.data.assistant.UserPersonaBackup
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.Reader
import java.security.MessageDigest
import java.util.Base64

private const val FIRST_DIGESTED_PORTABLE_VERSION = 7
internal const val PORTABLE_BACKUP_VERSION = 8
internal const val PORTABLE_TRAILER = "end"
internal const val PERSONA_BACKUP_RECORD = "user_persona_library.json"
internal const val MAX_PORTABLE_BYTES = 4L * 1024 * 1024 * 1024
internal const val MAX_PORTABLE_LINE_CHARS = 16 * 1024 * 1024
internal const val BACKUP_FREE_SPACE_RESERVE = 32L * 1024 * 1024
internal const val MAX_BUFFERED_RECORD_CHARS = 24L * 1024 * 1024

internal class BackupLineReader(private val source: Reader) : AutoCloseable {
    private val buffer = CharArray(DEFAULT_BUFFER_SIZE)
    private var position = 0
    private var available = 0
    private var skipLineFeed = false

    fun readLine(limit: Int = MAX_PORTABLE_LINE_CHARS): String? {
        if (!hasInput()) return null
        if (skipLineFeed) {
            skipLineFeed = false
            if (buffer[position] == '\n') position++
            if (!hasInput()) return null
        }
        var result: StringBuilder? = null
        do {
            val start = position
            while (position < available && buffer[position] != '\r' && buffer[position] != '\n') position++
            val length = position - start
            check((result?.length ?: 0) + length <= limit) { "备份单条记录超过大小限制" }
            if (position < available) {
                skipLineFeed = buffer[position++] == '\r'
                return result?.append(buffer, start, length)?.toString() ?: String(buffer, start, length)
            }
            val accumulated = result ?: StringBuilder(length)
            accumulated.append(buffer, start, length)
            result = accumulated
        } while (hasInput())
        return result.toString()
    }

    private fun hasInput(): Boolean {
        if (position < available) return true
        position = 0
        available = source.read(buffer)
        return available > 0
    }

    override fun close() = source.close()
}

internal fun InputStream.backupReader(): BackupLineReader = BackupLineReader(reader(Charsets.UTF_8))

internal class BoundedBackupInput(input: InputStream) : FilterInputStream(input) {
    private var bytesRead = 0L

    override fun read(): Int = super.read().also { if (it >= 0) account(1) }

    override fun read(target: ByteArray, offset: Int, length: Int): Int =
        super.read(target, offset, length).also { if (it > 0) account(it.toLong()) }

    override fun skip(n: Long): Long = super.skip(n).also(::account)

    private fun account(bytes: Long) {
        bytesRead += bytes
        check(bytesRead <= MAX_PORTABLE_BYTES) { "备份内容超过大小限制" }
    }
}

internal class BackupRecordDigest {
    private val digest = MessageDigest.getInstance("SHA-256")

    fun add(line: String): Long {
        val bytes = line.toByteArray(Charsets.UTF_8)
        digest.update(bytes)
        digest.update('\n'.code.toByte())
        return bytes.size + 1L
    }

    fun finish(): String = Base64.getEncoder().encodeToString(digest.digest())
}

internal fun copyBackupToFile(input: InputStream, destination: File, ensureActive: () -> Unit) {
    BoundedBackupInput(input).use { source ->
        destination.outputStream().buffered().use { output ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                ensureActive()
                val count = source.read(buffer)
                if (count < 0) break
                check((destination.absoluteFile.parentFile?.usableSpace ?: 0L) >= BACKUP_FREE_SPACE_RESERVE + count) {
                    "备份缓存空间不足"
                }
                output.write(buffer, 0, count)
            }
        }
    }
}

internal data class PortableBackupManifest(val version: Int, val counts: Map<String, Int>)

private val coreCounts = setOf(
    "sessions", "sessionSummaries", "dailyStates", "compiledSections", "facts", "assistants",
    "lorebooks", "skills", "artifacts", "quickMessages", "promptInjections", "folders", "groupChats",
    "groupChatMessages", "scheduledTasks", "scheduledTaskExecutions", "knowledgeDocs", "knowledgeChunks",
    "experiences", "milestones", "agentMessages",
)
private val v5Counts = setOf(
    "contextCheckpoints", "fileStores", "binaryFiles", "sessionTodos", "pendingThoughts", "sessionTerms",
    "conversationCommandReceipts", "conversationSelections", "conversationDisplaySlots", "assistantRelationships",
    "proactiveOutcomes", "proactiveRelations", "proactiveBacklogDispatches", "proactiveBacklogSchedule",
    "sessionProactivePreferences", "botBindings", "botTasks", "botTaskRuns", "botTaskSteps", "botEvents",
    "botApprovals", "botPublications", "botAnnotations", "botMessageCards", "botRoutines", "cardEntities",
)
private val v4Counts = setOf(
    "messages", "settings", "scopedCompiledSections", "quickNotes", "worldBookEntries", "conversationEvents",
    "conversationTurns", "messageParts", "messageOutboxes", "scopedFacts", "translateHistories",
    "knowledgeBases", "subagentThreads", "toolRounds", "sessionBranchHeads", "groupChatMemories",
)
private val v6Counts = setOf("agentWatchers", "agentGoals", "remoteComputeNodes", "mediaGenTasks", "mediaGenAssets", "knowledgeV2Portable")
private val retiredRecords = setOf("moment", "momentComment", "momentLike", "diary")
private val bufferedRecords =
    setOf("summary", "contextCheckpoint", "dailyState", "compiledSection", "scopedCompiledSection", "fact", "scopedFact", "settings", "fileStore", "binaryFile")
internal fun isBufferedBackupRecord(type: String): Boolean = type in bufferedRecords

internal fun readPortableManifest(meta: JsonObject): PortableBackupManifest {
    require((meta["type"] as? JsonPrimitive)?.contentOrNull == "meta") { "备份缺少清单" }
    val version = (meta["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull?.toIntOrNull()
        ?: error("备份清单缺少有效版本")
    val required = portableRequiredCounts(version)
    val counts = backupDeclaredCounts(meta, ndjsonTypeToMetaKey.values.toSet())
    require(counts.keys.containsAll(required)) { "备份清单缺少必需计数：${(required - counts.keys).sorted().joinToString()}" }
    if (isSelectiveBackupVersion(version)) require(counts.keys == required) { "Unexpected scoped backup counts" }
    return PortableBackupManifest(version, counts)
}

internal fun portableRequiredCounts(version: Int): Set<String> = when (version) {
    3 -> coreCounts
    4 -> coreCounts + v4Counts
    5 -> coreCounts + v4Counts + v5Counts + "knowledgeFolders"
    6 -> coreCounts + v4Counts + v5Counts + v6Counts + "knowledgeFolders"
    FIRST_DIGESTED_PORTABLE_VERSION -> ndjsonTypeToMetaKey.values.toSet() - "scheduledTaskCreations"
    PORTABLE_BACKUP_VERSION -> ndjsonTypeToMetaKey.values.toSet()
    SELECTIVE_BACKUP_VERSION -> setOf("sessions", "messages", "quickNotes")
    SCOPED_CONTENT_BACKUP_VERSION -> SelectiveBackupCategory.entries.flatMap { category ->
        category.recordTypes.map(ndjsonTypeToMetaKey::getValue)
    }.toSet()
    else -> error("不支持的便携备份版本")
}

internal fun validatePortableRecords(
    firstLine: String,
    records: Sequence<String>,
    binaryFiles: BackupStreamFiles.Staging,
    allowEmpty: Boolean = false,
    copyLine: (String) -> Unit = {},
): PortableBackupManifest {
    val manifest = readPortableManifest(decodeBackupRecord(firstLine))
    require(allowEmpty || manifest.counts.values.any { it > 0 }) { "空备份文件，已拒绝导入" }
    val actual = mutableMapOf<String, Int>()
    val paths = mutableSetOf<String>()
    val legacyFiles = BackupBinaryFiles.Buffer()
    val digest = BackupRecordDigest()
    digest.add(firstLine)
    copyLine(firstLine)
    var trailerSeen = false
    var bufferedChars = 0L
    for (line in records) {
        check(!trailerSeen) { "备份校验尾部之后还有数据" }
        if (line.isBlank()) continue
        val record = decodeBackupRecord(line)
        val type = record.requiredText("type")
        if (type == PORTABLE_TRAILER) {
            require(manifest.version >= FIRST_DIGESTED_PORTABLE_VERSION && record.requiredText("sha256") == digest.finish()) {
                "备份内容完整性校验失败"
            }
            trailerSeen = true
            copyLine(line)
            continue
        }
        if (isSelectiveBackupVersion(manifest.version)) {
            require(ndjsonTypeToMetaKey[type] in manifest.counts) { "Unexpected scoped backup record" }
        }
        if (manifest.version >= FIRST_DIGESTED_PORTABLE_VERSION) digest.add(line)
        binaryFiles.read(type, record)
        val key = ndjsonTypeToMetaKey[type]
        require(type != "scheduledTaskCreation" || manifest.version >= PORTABLE_BACKUP_VERSION) {
            "The schedule creation record requires the current portable backup format"
        }
        when (type) {
            "fileStore" -> {
                val name = record.requiredText("name")
                require(paths.add("store:$name")) { "备份文件存储记录重复" }
                val content = record.requiredText("content")
                if (name == PERSONA_BACKUP_RECORD) validatePersonaBackup(content)
            }
            "binaryFile" -> {
                val path = record.requiredText("path")
                require(BackupBinaryFiles.isAllowedPath(path) && paths.add("binary:$path")) { "备份附件路径无效或重复" }
                val encoded = record.requiredText("content")
                Base64.getDecoder().decode(encoded)
                legacyFiles.offer(path, encoded)
                check(legacyFiles.stats.skippedFiles == 0) { "备份附件超出恢复限制，已停止导入。" }
            }
            BackupStreamFiles.START -> require(paths.add("binary:${record.requiredText("path")}")) { "备份附件路径重复" }
            BackupStreamFiles.CHUNK, BackupStreamFiles.END -> Unit
            "scopedFact" -> {
                require(paths.add("scope:${record.requiredText("scope")}")) { "备份分库记录重复" }
                val facts = record["data"] as? JsonArray ?: error("备份分库记录格式无效")
                validatePortableRecordData(type, facts)
            }
            else -> {
                require(
                    key != null || (manifest.version < FIRST_DIGESTED_PORTABLE_VERSION && type in retiredRecords),
                ) { "不支持的备份记录类型：$type" }
                val data = record["data"]
                require(data != null && data != JsonNull && (data is JsonObject || data is JsonArray)) { "备份记录缺少有效数据：$type" }
                if (key != null) validatePortableRecordData(type, data)
            }
        }
        if (isBufferedBackupRecord(type)) {
            bufferedChars += line.length
            check(bufferedChars <= MAX_BUFFERED_RECORD_CHARS) { "备份中的跨库存储内容超过恢复内存预算" }
        }
        if (key != null) {
            val count = (actual[key] ?: 0) + 1
            val declared = manifest.counts[key]
            check(declared == null || count <= declared) { "备份记录数超过清单声明：$key" }
            actual[key] = count
        }
        copyLine(line)
    }
    binaryFiles.requireComplete()
    check(manifest.version < FIRST_DIGESTED_PORTABLE_VERSION || trailerSeen) { "备份缺少完整性校验尾部" }
    manifest.counts.forEach { (key, expected) ->
        check((actual[key] ?: 0) == expected) { "备份记录数与清单不一致：$key" }
    }
    return manifest
}

internal fun decodeBackupRecord(line: String): JsonObject = portableRecordJson.decodeFromString(JsonObject.serializer(), line)

internal fun validatePersonaBackup(content: String) {
    AppJson.decodeFromString(UserPersonaBackup.serializer(), content).validate()
}

private fun JsonObject.requiredText(key: String): String =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: error("备份记录缺少 $key")
