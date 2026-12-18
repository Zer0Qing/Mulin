package io.zer0.muse.data.lorebook

import io.zer0.common.AppJson
import io.zer0.common.Logger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.util.concurrent.ConcurrentHashMap

/**
 * Lorebook 仓库 — Phase 8.5。
 *
 * 负责 Lorebook 的 CRUD + 关键词匹配查询。
 * 关键词匹配逻辑([matchAgainst])供 LorebookTransformer 调用。
 */
class LorebookRepository(
    private val dao: LorebookDao,
) {
    /** 观察全部 Lorebook(管理页用)。 */
    fun observeAll(): Flow<List<LorebookEntity>> = dao.observeAll().map { rows -> rows.filterNot { isVolume(it.id) } }

    internal fun observeCatalog(): Flow<List<LorebookEntity>> = dao.observeAll()

    /** 观察启用的 Lorebook(注入器用)。 */
    fun observeEnabled(): Flow<List<LorebookEntity>> =
        dao.observeEnabled().map { rows -> rows.filterNot { isVolume(it.id) } }

    /**
     * 按 id 取启用条目(Assistant 绑定的)。
     * L-DAO1: 分批查询(每批 DAO_BATCH_SIZE 个 id),避免超大 ids 列表导致 SQL 参数过多。
     */
    suspend fun getByIdsEnabled(ids: List<String>): List<LorebookEntity> {
        if (ids.isEmpty()) return emptyList()
        return dao.resolveEnabled(ids).sortedWith(compareByDescending<LorebookEntity> { it.priority }.thenBy { it.name })
    }

    suspend fun getById(id: String): LorebookEntity? = dao.getById(id)

    internal suspend fun saveIfCurrent(original: LorebookEntity?, entry: LorebookEntity, generation: Long): Boolean =
        dao.saveIfCurrent(original, entry.copy(updatedAt = System.currentTimeMillis()), generation)

    internal suspend fun deleteIfCurrent(original: LorebookEntity, generation: Long): Boolean = dao.deleteIfCurrent(original, generation)

    /**
     * 在给定文本中匹配 Lorebook 条目。
     * 任一关键词命中即视为匹配;返回所有匹配的条目。
     *
     * 匹配方式:
     *  - wholeWord=false(默认): contains 子串匹配,大小写由 [LorebookEntity.caseSensitive] 控制
     *  - wholeWord=true(v1.0.47): 全词匹配,关键词前后必须是单词边界(\b),减少误触发
     *    (例如关键词"cat"不会命中"category")
     * M-LB2: 显式按 priority 降序 + name 升序排序。
     * L-LB10: 防御性过滤已禁用条目(正常情况调用方已过滤)。
     *
     * @param entries 候选 Lorebook 条目
     * @param text 待匹配文本(通常是最近一条用户消息)
     * @return 命中的条目列表(按 priority 降序 + name 升序)
     */
    fun matchAgainst(entries: List<LorebookEntity>, text: String): List<LorebookEntity> {
        if (entries.isEmpty() || text.isBlank()) return emptyList()
        return entries
            .filter { it.enabled && !isVolume(it.id) && it.content.isNotBlank() }
            .filter { entry ->
                val keywords = parseKeywords(entry.keywordsJson)
                if (keywords.isEmpty()) return@filter false
                keywords.any { kw ->
                    if (kw.isBlank()) {
                        false
                    } else {
                        matchKeyword(text, kw, entry.caseSensitive, entry.wholeWord)
                    }
                }
            }
            .sortedWith(compareByDescending<LorebookEntity> { it.priority }.thenBy { it.name }) // M-LB2
    }

    private fun matchKeyword(text: String, keyword: String, caseSensitive: Boolean, wholeWord: Boolean): Boolean {
        if (!wholeWord || keyword.codePoints().anyMatch { Character.UnicodeScript.of(it) in unsegmentedScripts }) {
            return text.contains(keyword, ignoreCase = !caseSensitive)
        }
        var start = text.indexOf(keyword, ignoreCase = !caseSensitive)
        while (start >= 0) {
            val end = start + keyword.length
            // Test the characters outside the entire keyword so terms like C++ still match.
            val hasWordBefore = start > 0 && isWordCharacter(text.codePointBefore(start))
            val hasWordAfter = end < text.length && isWordCharacter(text.codePointAt(end))
            if (!hasWordBefore && !hasWordAfter) return true
            start = text.indexOf(keyword, start + 1, ignoreCase = !caseSensitive)
        }
        return false
    }

    private fun isWordCharacter(codePoint: Int): Boolean = Character.isLetterOrDigit(codePoint) || codePoint == '_'.code ||
        Character.getType(codePoint) in combiningMarkTypes

    companion object {
        // Volumes share the entry backup and restore lifecycle while never supplying prompt text.
        internal const val VOLUME_PREFIX = "lore-volume:"
        internal fun isVolume(id: String): Boolean = id.startsWith(VOLUME_PREFIX)

        // L-DAO1: DAO 分批查询每批最大 id 数
        const val DAO_BATCH_SIZE = 500

        private val json = AppJson
        private val stringListSerializer = ListSerializer(String.serializer())
        private val unsegmentedScripts = setOf(
            Character.UnicodeScript.HAN,
            Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA,
        )
        private val combiningMarkTypes = setOf(
            Character.NON_SPACING_MARK.toInt(),
            Character.COMBINING_SPACING_MARK.toInt(),
            Character.ENCLOSING_MARK.toInt(),
        )

        // L-LB5: keywordsJson 解析缓存,避免每次 matchAgainst 重复解析
        private val keywordsCache = ConcurrentHashMap<String, List<String>>()

        /**
         * 解析 keywordsJson 为 List<String>。
         * L-LB5: 以 keywordsJson 字符串为 key 缓存解析结果,避免重复解析。
         * L-DAO2: 解析失败时 Logger.w 记录(而非静默返回 emptyList)。
         */
        fun parseKeywords(keywordsJson: String): List<String> = keywordsCache.computeIfAbsent(keywordsJson) {
            runCatching { json.decodeFromString(stringListSerializer, it) }
                .getOrElse { e ->
                    Logger.w("LorebookRepository", "keywordsJson 解析失败: ${e.message}, 返回 emptyList (raw=$keywordsJson)")
                    emptyList()
                }
        }

        /** 编码 List<String> 为 keywordsJson。 */
        fun encodeKeywords(keywords: List<String>): String = runCatching { json.encodeToString(stringListSerializer, keywords) }
            .getOrDefault("[]")
    }
}
