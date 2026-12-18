package io.zer0.muse.worldbook

import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

data class WorldBookTriggerReason(
    val keyword: String,
    val messageOffset: Int,
    val regex: Boolean,
    val entryUpdatedAt: Long,
)

internal data class WorldBookKeywordHit(val entry: WorldBookEntryEntity, val reason: WorldBookTriggerReason)

/**
 * P1-2: Worldbook 仓库。
 *
 * 负责 CRUD + 关键词匹配查询 + SillyTavern World Info JSON 导入导出。
 *
 * 关键词匹配两种模式:
 *  - isRegex=false: 子串匹配(contains),大小写由 [WorldBookEntryEntity.caseSensitive] 控制
 *  - isRegex=true:  正则匹配,关键词作为正则源串;caseSensitive 控制 RegexOption.IGNORE_CASE
 *
 * 正则编译结果缓存在 [regexCache],避免每次扫描重复编译(正则编译开销远大于子串匹配)。
 */
class WorldBookRepository(
    private val dao: WorldBookDao,
) {
    private val _recentKeywordHits = MutableStateFlow<Map<String, WorldBookTriggerReason>>(emptyMap())
    val recentKeywordHits = _recentKeywordHits.asStateFlow()

    internal fun recordKeywordHits(hits: List<WorldBookKeywordHit>) {
        _recentKeywordHits.value = hits.associate { it.entry.id to it.reason }
    }

    fun observeAll(): Flow<List<WorldBookEntryEntity>> = dao.observeAll()

    fun observeEnabled(): Flow<List<WorldBookEntryEntity>> = dao.observeEnabled()

    suspend fun getEnabled(): List<WorldBookEntryEntity> = dao.getEnabled()

    suspend fun getAlwaysActive(assistantId: String?): List<WorldBookEntryEntity> = dao.getAlwaysActive(assistantId)

    suspend fun getById(id: String): WorldBookEntryEntity? = dao.getById(id)

    suspend fun upsert(entity: WorldBookEntryEntity) = dao.upsert(entity)

    suspend fun delete(id: String) = dao.deleteById(id)

    internal suspend fun saveIfCurrent(original: WorldBookEntryEntity?, updated: WorldBookEntryEntity): Boolean =
        dao.saveIfCurrent(original, updated.copy(updatedAt = maxOf(System.currentTimeMillis(), updated.updatedAt + 1)))

    internal suspend fun deleteIfCurrent(original: WorldBookEntryEntity): Boolean = dao.deleteIfCurrent(original)

    /**
     * 在给定文本中匹配 Worldbook 条目。
     * 任一关键词命中即视为匹配;返回所有匹配的条目(按 priority DESC, name ASC)。
     *
     * @param entries 候选条目(应已过滤 enabled)
     * @param text 待匹配文本
     */
    fun matchAgainst(entries: List<WorldBookEntryEntity>, text: String): List<WorldBookEntryEntity> {
        if (entries.isEmpty() || text.isBlank()) return emptyList()
        return entries
            .filter { it.enabled && !it.alwaysActive } // 常驻条目由 alwaysActive 路径处理
            .filter { entry -> firstMatchingKeyword(entry, parseKeywords(entry.keywordsJson), text) != null }
            .sortedWith(compareByDescending<WorldBookEntryEntity> { it.priority }.thenBy { it.name })
    }

    /**
     * 扫描最近 [scanDepth] 层 USER 消息,返回命中的条目。
     * scanDepth 由每条 entry 自身控制;此处取全部候选条目的最大 scanDepth 作为扫描窗口,
     * 然后对每条 entry 仅扫描其自身 scanDepth 范围内的消息。
     *
     * @param userMessages 全部 USER 消息(按时间正序)
     * @param assistantId 当前助手 id(用于过滤绑定条目)
     * @return 命中条目列表(已排序、去重)
     */
    internal suspend fun getKeywordHits(userMessages: List<UIMessage>, assistantId: String?): List<WorldBookKeywordHit> {
        val candidates = dao.getEnabled()
            .filter { it.alwaysActive.not() } // 常驻由 alwaysActive 路径处理
            .filter { it.assistantId == null || it.assistantId == assistantId }
        if (candidates.isEmpty() || userMessages.isEmpty()) return emptyList()

        val matched = LinkedHashMap<String, WorldBookKeywordHit>()
        for (entry in candidates) {
            val keywords = parseKeywords(entry.keywordsJson)
            val window = userMessages.asReversed().take(entry.scanDepth.coerceAtLeast(1))
            for ((index, message) in window.withIndex()) {
                val keyword = firstMatchingKeyword(entry, keywords, message.content) ?: continue
                matched[entry.id] = WorldBookKeywordHit(
                    entry, WorldBookTriggerReason(keyword, index + 1, entry.isRegex, entry.updatedAt),
                )
                break
            }
        }
        return matched.values
            .sortedWith(compareByDescending<WorldBookKeywordHit> { it.entry.priority }.thenBy { it.entry.name })
    }

    private fun firstMatchingKeyword(entry: WorldBookEntryEntity, keywords: List<String>, text: String): String? = if (text.isBlank()) {
        null
    } else {
        keywords.firstOrNull { keyword ->
            keyword.isNotBlank() && matchKeyword(text, keyword, entry.caseSensitive, entry.isRegex, entry.wholeWord)
        }
    }

    /**
     * 关键词匹配核心逻辑。
     *
     * 正则模式:关键词作为正则源串,caseSensitive=false 时加 IGNORE_CASE。
     * 正则编译失败时记日志并返回 false(避免单条坏正则阻塞整个扫描)。
     * 正则编译结果按 "源串|ignoreCase" 缓存。
     */
    private fun matchKeyword(text: String, keyword: String, caseSensitive: Boolean, isRegex: Boolean, wholeWord: Boolean): Boolean {
        return if (isRegex) {
            val cacheKey = "$keyword|$caseSensitive"
            val pattern = regexCache.computeIfAbsent(cacheKey) {
                runCatching {
                    val opts = if (caseSensitive) emptySet() else setOf(kotlin.text.RegexOption.IGNORE_CASE)
                    Regex(keyword, opts)
                }.getOrElse { e ->
                    Logger.w(TAG, "正则编译失败: ${e.message}, keyword=$keyword")
                    null
                }
            } ?: return false
            pattern.containsMatchIn(text)
        } else if (wholeWord && keyword.none { it.code > 0x2E80 }) {
            // v2.x: 全词匹配(英文/数字场景,关键词前后为 \b 边界);
            // 含 CJK 的关键词无单词边界概念,自动退化为下方子串匹配。
            val cacheKey = "ww|$keyword|$caseSensitive"
            val pattern = regexCache.computeIfAbsent(cacheKey) {
                runCatching {
                    val opts = if (caseSensitive) emptySet() else setOf(kotlin.text.RegexOption.IGNORE_CASE)
                    Regex("\\b" + Regex.escape(keyword) + "\\b", opts)
                }.getOrElse { e ->
                    Logger.w(TAG, "全词正则编译失败: ${e.message}, keyword=$keyword")
                    null
                }
            } ?: return false
            pattern.containsMatchIn(text)
        } else {
            if (caseSensitive) {
                text.contains(keyword)
            } else {
                text.contains(keyword, ignoreCase = true)
            }
        }
    }

    // ── SillyTavern World Info JSON 导入导出 ──

    /**
     * 导出为 SillyTavern World Info JSON 格式(兼容 SillyTavern 导入)。
     *
     * 字段映射(Muse → SillyTavern):
     *  - name → comment
     *  - keywordsJson → key (数组)
     *  - content → content
     *  - alwaysActive → constant
     *  - priority → order
     *  - enabled → disable (取反)
     *  - caseSensitive → caseSensitive
     *  - scanDepth → scanDepth
     *  - injectTarget → role (0=system/1=user/2=assistant)
     *  - injectPosition → position (0=before/1=after/4=at_depth)
     *  - insertionDepth → depth
     */
    suspend fun exportSillyTavernJson(): String {
        val entries = dao.getAll().sortedWith(compareByDescending<WorldBookEntryEntity> { it.priority }.thenBy { it.name }.thenBy { it.id })
        val entriesObj = buildJsonObject {
            entries.forEachIndexed { index, entry ->
                put(index.toString(), buildSillyTavernEntry(entry, index))
            }
        }
        val root = buildJsonObject {
            put("entries", entriesObj)
        }
        return json.encodeToString(JsonObject.serializer(), root)
    }

    internal fun previewSillyTavernJson(jsonText: String): WorldBookImportPreview {
        val root = json.parseToJsonElement(jsonText.removePrefix("\uFEFF")) as? JsonObject
        val entries = when (val value = root?.get("entries")) {
            is JsonObject -> value.values
            is JsonArray -> value
            else -> throw IllegalArgumentException("Expected a world book entries object or array")
        }
        val now = System.currentTimeMillis()
        val objects = entries.mapNotNull { it as? JsonObject }
        val mixedDepths = mixedDepthRoles(objects)
        val parsed = objects.mapNotNull { entry -> parseSillyTavernEntry(entry, now, mixedDepths) }
        val ignored = parsed.mapNotNull { item ->
            item.ignored.takeIf { it.isNotEmpty() }?.let { WorldBookImportIgnored(item.entity.name, it) }
        }
        return WorldBookImportPreview(parsed.map { it.entity }, entries.size - parsed.size, ignored)
    }

    private fun mixedDepthRoles(entries: List<JsonObject>): Set<Int> {
        val rolesByDepth = mutableMapOf<Int, MutableSet<Int>>()
        entries.forEach { entry ->
            val position = (entry["position"] as? JsonPrimitive)?.intOrNull ?: 1
            val disabled = (entry["disable"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val role = (entry["role"] as? JsonPrimitive)?.intOrNull ?: 0
            val depth = (entry["depth"] as? JsonPrimitive)?.intOrNull ?: 0
            if (position == 4 && !disabled && role in 0..2 && depth >= 0) {
                rolesByDepth.getOrPut(depth) { mutableSetOf() }.add(role)
            }
        }
        return rolesByDepth.filterValues { it.size > 1 }.keys
    }

    internal suspend fun importPreview(preview: WorldBookImportPreview): Int =
        if (preview.entries.isEmpty()) 0 else dao.insertAll(preview.entries).count { it != -1L }

    private fun buildSillyTavernEntry(entry: WorldBookEntryEntity, uid: Int): JsonObject = buildJsonObject {
        put("uid", uid)
        val keys = parseKeywords(entry.keywordsJson)
        val exportedKeys = if (entry.isRegex) {
            val flags = if (entry.caseSensitive) "" else "i"
            keys.map { key ->
                val escaped = UNESCAPED_REGEX_DELIMITER.replace(key) { it.value.dropLast(1) + "\\/" }
                "/$escaped/$flags"
            }
        } else {
            keys
        }
        put("key", JsonArray(exportedKeys.map(::JsonPrimitive)))
        if (entry.isRegex) {
            put(
                "extensions",
                buildJsonObject {
                    put("museRegexKeys", JsonArray(keys.map(::JsonPrimitive)))
                },
            )
        }
        put("keysecondary", JsonArray(emptyList()))
        put("comment", entry.name)
        put("content", entry.content)
        put("constant", entry.alwaysActive)
        put("vectorized", false)
        put("selective", true)
        put("selectiveLogic", 0)
        put("addMemo", false)
        put("order", entry.priority)
        put(
            "position",
            when (WorldBookInjectPosition.fromStorage(entry.injectPosition)) {
                WorldBookInjectPosition.PREPEND -> 0
                WorldBookInjectPosition.APPEND -> 1
                WorldBookInjectPosition.AT_DEPTH -> 4
            },
        )
        // A portable book has no local assistant binding. Keep scoped entries inactive when reopened.
        put("disable", !entry.enabled || entry.assistantId != null)
        put("excludeRecursion", false)
        put("preventRecursion", false)
        put("delayUntilRecursion", false)
        put("probability", 100)
        put("useProbability", true)
        put("title", entry.name)
        put(
            "role",
            when (WorldBookInjectTarget.fromStorage(entry.injectTarget)) {
                WorldBookInjectTarget.SYSTEM -> 0
                WorldBookInjectTarget.USER -> 1
                WorldBookInjectTarget.ASSISTANT -> 2
            },
        )
        put("depth", entry.insertionDepth)
        put("group", "")
        put("groupOverride", false)
        put("groupWeight", 100)
        put("scanDepth", entry.scanDepth)
        put("caseSensitive", entry.caseSensitive)
        put("matchWholeWords", entry.wholeWord)
        put("automationId", "")
        put("displayIndex", uid)
    }

    private data class ParsedSillyTavernEntry(val entity: WorldBookEntryEntity, val ignored: List<String>)

    private fun parseSillyTavernEntry(obj: JsonObject, now: Long, mixedDepths: Set<Int>): ParsedSillyTavernEntry? {
        return runCatching {
            val rawKeys = (obj["key"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val museKeys = ((obj["extensions"] as? JsonObject)?.get("museRegexKeys") as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val importedRegexes = rawKeys.map { EXTERNAL_REGEX.matchEntire(it) }
            val hasExternalRegex = museKeys == null && importedRegexes.any { it != null }
            val comment = (obj["comment"] as? JsonPrimitive)?.contentOrNull
            val title = (obj["title"] as? JsonPrimitive)?.contentOrNull
            val content = (obj["content"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            val name = comment?.takeIf { it.isNotBlank() } ?: title?.takeIf { it.isNotBlank() }
                ?: content.lineSequence().first { it.isNotBlank() }.trim().take(60)
            val alwaysActive = (obj["constant"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val priority = (obj["order"] as? JsonPrimitive)?.intOrNull ?: 50
            val disabled = (obj["disable"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val caseSensitive = (obj["caseSensitive"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val wholeWord = (obj["matchWholeWords"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val keys = museKeys ?: if (hasExternalRegex) {
                rawKeys.zip(importedRegexes).map { (key, match) ->
                    if (match == null) {
                        val escaped = Regex.escape(key)
                        val literal = if (wholeWord && key.none { it.code > 0x2E80 }) "\\b" + escaped + "\\b" else escaped
                        if (caseSensitive) literal else "(?i:$literal)"
                    } else {
                        val source = match.groupValues[1]
                        val flags = match.groupValues[2].filter { it == 'i' || it == 'm' || it == 's' }
                        require(match.groupValues[2].all { it in "imsug" }) { "Unsupported regex flags" }
                        if (flags.isEmpty()) source else "(?$flags:$source)"
                    }
                }
            } else {
                rawKeys
            }
            val isRegex = museKeys != null || hasExternalRegex
            if (isRegex) keys.forEach { Regex(it) }
            val scanDepth = (obj["scanDepth"] as? JsonPrimitive)?.intOrNull ?: 3
            val role = (obj["role"] as? JsonPrimitive)?.intOrNull ?: 0
            val position = (obj["position"] as? JsonPrimitive)?.intOrNull ?: 1
            val depth = (obj["depth"] as? JsonPrimitive)?.intOrNull ?: 0
            val entity = WorldBookEntryEntity(
                id = "wb-${UUID.randomUUID()}",
                name = name,
                keywordsJson = encodeKeywords(keys),
                content = content,
                priority = priority,
                enabled = !disabled,
                caseSensitive = caseSensitive || hasExternalRegex,
                wholeWord = wholeWord,
                isRegex = isRegex,
                alwaysActive = alwaysActive,
                scanDepth = scanDepth.coerceAtLeast(1),
                injectTarget = when (role) {
                    1 -> WorldBookInjectTarget.USER.storage
                    2 -> WorldBookInjectTarget.ASSISTANT.storage
                    else -> WorldBookInjectTarget.SYSTEM.storage
                },
                injectPosition = when (position) {
                    0 -> WorldBookInjectPosition.PREPEND.storage
                    4 -> WorldBookInjectPosition.AT_DEPTH.storage
                    else -> WorldBookInjectPosition.APPEND.storage
                },
                insertionDepth = depth.coerceAtLeast(0),
                assistantId = null,
                createdAt = now,
                updatedAt = now,
            )
            val ignored = ignoredSillyTavernFields(
                obj = obj,
                alwaysActive = alwaysActive,
                position = position,
                role = role,
                depth = depth,
                scanDepth = scanDepth,
                mixedDepthRoles = position == 4 && !disabled && role in 0..2 && depth in mixedDepths,
            )
            ParsedSillyTavernEntry(entity, ignored)
        }.getOrElse { e ->
            Logger.w(TAG, "SillyTavern 条目解析失败: ${e.message}")
            null
        }
    }

    companion object {
        private const val TAG = "WorldBookRepository"

        private val json = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
        }
        private val stringListSerializer = ListSerializer(String.serializer())
        private val EXTERNAL_REGEX = Regex("""^/(.*)/([dgimsuvy]*)$""")
        private val UNESCAPED_REGEX_DELIMITER = Regex("""(?<!\\)(?:\\\\)*/""")

        /** 正则编译缓存:key = "源串|caseSensitive"。 */
        private val regexCache = ConcurrentHashMap<String, Regex?>()

        /** keywordsJson 解析缓存。 */
        private val keywordsCache = ConcurrentHashMap<String, List<String>>()

        fun parseKeywords(keywordsJson: String): List<String> = keywordsCache.computeIfAbsent(keywordsJson) {
            runCatching { json.decodeFromString(stringListSerializer, it) }
                .getOrElse { e ->
                    Logger.w(TAG, "keywordsJson 解析失败: ${e.message}, raw=$keywordsJson")
                    emptyList()
                }
        }

        fun encodeKeywords(keywords: List<String>): String = runCatching { json.encodeToString(stringListSerializer, keywords) }
            .getOrDefault("[]")
    }
}
