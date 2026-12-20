package io.zer0.muse.transformer

import io.zer0.muse.data.session.MessageMarkers
import io.zer0.muse.perf.BoundedLruCache
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.ast.ASTNode
import org.intellij.markdown.flavours.gfm.GFMFlavourDescriptor
import org.intellij.markdown.parser.CancellationToken
import org.intellij.markdown.parser.MarkdownParser

/**
 * 用户不可见的内部标记清洗器。
 *
 * 模型有时会把 mood / mod / think / reflection 直接写进 content，尤其是
 * 中转模型或流式输出被截断时。内部字段负责承载这些内容，正文、会话预览和
 * 标题生成只能使用本清洗器后的文本。
 *
 * ## v2.6.8: 统一出口
 *
 * 这里同时是 `card_state` 尾巴的清洗权威。此前 card_state 只有「一个写入点、一个剥离点
 * （气泡渲染）」，其余十余处原文读者（复制/分享/转发/编辑草稿/引用/消息地图/收藏/导出/
 * 会话预览/FTS 索引）都直接读 content，于是 JSON 漏到用户眼前、也能被全文搜索命中。
 * 现在对外只提供三个语义明确的出口，调用方按用途选一个，不再各自实现剥离：
 *
 *  - [displayContent]     展示：剥内部标记块 + 卡片状态尾巴，收敛空白。
 *  - [exportContent]      复制/分享/导出/朗读：在展示口径上再剥内联特效标签。
 *  - [searchableContent]  检索：只剥卡片状态尾巴，保留 mood/think 等既有索引文本。
 *
 * [stripForDisplay] 是展示口径的底层实现（卡片状态尾巴与 mood/think 同级处理），
 * 流式落库、推理通道、标题生成等历史调用点继续用它即可，同样不会漏 card_state。
 */
object InternalMarkupSanitizer {
    /**
     * v2.6.8: 卡片状态段的起止标记（唯一权威定义）。
     *
     * 用 U+2063 INVISIBLE SEPARATOR 包裹，降低与正常文本碰撞的概率；写入侧见
     * `CardAction.appendCardStateToMessage`，格式保持不变以兼容已落库的历史消息。
     */
    const val CARD_STATE_OPEN: String = "\u2063[card_state]\u2063"
    const val CARD_STATE_CLOSE: String = "\u2063[/card_state]\u2063"

    /**
     * 卡片状态的廉价探针。
     *
     * 刻意不含不可见字符：contains 是单趟扫描，正则才需要提前短路。
     * 任何「这段文本里有没有卡片状态」的判断都先过这一关。
     */
    private const val CARD_STATE_PROBE: String = "[card_state]"

    /** v2.6.7 性能: 空白收敛正则提取为文件级常量，避免每次调用都 new 一个 Regex。 */
    private val whitespaceRun = Regex("\\n{3,}")

    private const val INTERNAL_TAG_NAMES =
        "mood|mod|think|thinking|reflection|moodfx|proactive_thought|analysis|reasoning|draft|scratchpad"
    private val internalBlockToken = Regex(
        """(?is)<!--.*?(?:-->|\z)|([<\[])(/?)\s*($INTERNAL_TAG_NAMES)(?=[\s/>\]]|\z)""" +
            """(?:\s+[^<>\[\]\r\n]*?)?[ \t]*(/)?([>\]]|(?=\r|\n|\z))""",
    )
    private val moodBlock = Regex(
        "(?is)(?:<(?:mood|mod)>|\\[(?:mood|mod)\\])([\\s\\S]*?)(?:</(?:mood|mod)>|\\[/(?:mood|mod)\\])",
    )
    private val proactiveThoughtBlock = Regex(
        "(?is)(?:<proactive_thought(\\s[^>]*)?>|\\[proactive_thought(\\s[^\\]]*)?\\])" +
            "([\\s\\S]*?)" +
            "(?:</proactive_thought>|\\[/proactive_thought\\])",
    )
    private val thoughtAttrRegex = Regex(
        """(?i)\b(kind|urgency|due_hours|after_minutes|trigger_after_minutes|after_hours|at|trigger_at)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'\]]+))""",
    )

    val TAG_MARKER_REGEX =
        Regex("""(?i)<!--|[<\[]/?\s*(?:$INTERNAL_TAG_NAMES)(?=[\s/>\]]|\z)""")

    /** 只移除内部标签外壳，保留其中的思考内容，供 reasoning 面板使用。 */
    fun stripContainerTags(text: String): String = text
        .replace(Regex("(?i)</?(?:mood|mod|think|thinking|reflection|moodfx|proactive_thought)(?:\\s[^>]*)?>"), "")
        .replace(Regex("(?i)\\[/?(?:mood|mod|think|thinking|reflection|moodfx|proactive_thought)(?:\\s[^\\]]*)?\\]"), "")
        .trim()

    /** 从推理通道移除完整 mood/mod 块,但保留其中其他 think 内容。 */
    fun stripMoodBlocks(text: String): String = moodBlock.replace(text, "").trim()

    /** v2.6.8: 文本里是否带卡片状态尾巴（廉价 contains，无正则）。 */
    fun containsCardState(text: String): Boolean = text.contains(CARD_STATE_PROBE)

    /**
     * v2.6.8: 剥掉卡片状态尾巴。
     *
     * 无标记时**原样返回同一实例**（不 trim、不重建），所以可以安全地放在热路径上。
     * 有标记时剥掉整段并去掉尾部空白 —— 尾巴是追加在正文后的 `\n[card_state]…`，
     * 留着换行会让气泡多出一行空白。未闭合（只写了一半）时从标记处截断，
     * 与历史实现一致，宁可丢状态也不把 JSON 漏给用户。
     */
    fun stripCardState(text: String): String {
        if (!containsCardState(text)) return text
        var result = text
        var stripped = false
        // 循环剔除每一段尾巴（理论上只有一段，但卡片连续回传时会叠）。
        var start = result.indexOf(CARD_STATE_OPEN)
        while (start >= 0) {
            val end = result.indexOf(CARD_STATE_CLOSE, start)
            if (end < 0) {
                // 尾巴写了一半（崩溃/截断）：从标记处截断，宁丢状态不漏 JSON。
                result = result.substring(0, start)
                stripped = true
                start = -1
            } else {
                result = result.removeRange(start, end + CARD_STATE_CLOSE.length)
                stripped = true
                start = result.indexOf(CARD_STATE_OPEN)
            }
        }
        // 尾巴是追加在正文后的 `\n[card_state]…`，剥掉后会留一个尾换行；只在真剥过时收尾。
        return if (stripped) result.trimEnd() else result
    }

    /**
     * v2.6.8 出口一：可以直接展示给用户的正文。
     *
     * 等价于 [stripForDisplay]（卡片状态尾巴已在其中与 mood/think 同级处理）。
     * 单独留一个名字，是为了让调用点读起来能看出「这是给用户看的口径」，
     * 也方便以后两者分岔时不用改几十处调用。
     *
     * 结果按正文本身缓存（见 [DisplayContentCache]）：消息列表的过滤、计数、
     * 分组判定在同一次刷新里会把同一条消息问 3–4 次，取一次就够。
     * 输出与 [stripForDisplay] 逐字节一致，缓存只省重复计算，不改口径。
     */
    fun displayContent(text: String): String = displayContentCache.getOrCompute(text, ::stripForDisplay)

    /**
     * v2.6.8 出口二：复制 / 分享 / 导出 / 朗读用的正文。
     *
     * 在 [displayContent] 基础上再清掉 `[glow]…[/glow]` 这类内联特效标签（保留被包裹的文字）。
     * 与展示口径的唯一差别就是这层特效壳，用户拿到的文本里不该有协议标记。
     *
     * 中断/截断记号也在这里去掉：那是"这条停在哪儿"的状态，不是用户写下的内容，
     * 复制出去不该带上它（显示层会按当前语言把这句话单独画出来）。
     */
    fun exportContent(text: String): String = MessageMarkers.stripTruncated(
        MessageMarkers.stripInterrupted(MoodSkinParser.stripInlineEffects(displayContent(text))),
    ).trim().removeSuffix(MessageMarkers.NO_VISIBLE_REPLY).trimEnd()

    /**
     * v2.6.8 出口三：搜索索引 / 检索比对用的正文。
     *
     * 只剥卡片状态尾巴，**不动** mood/think 等内部块，也不收敛空白：
     *  - 卡片状态是机器字段（cardId、JSON 键值），既不该被用户搜到，也不该出现在结果片段里；
     *  - 用户能搜的语义已经在正文摘要里（卡片回传时的那句话），剥掉状态不丢召回；
     *  - mood/think 是否入索引是另一个决策，本次不顺手改，避免搜索行为静默漂移。
     */
    fun searchableContent(text: String): String = stripCardState(text)

    /**
     * Plain-text preview helper for list subtitles, quote bars, pinned banners, and search snippets.
     * Strips internal tags/card state first, then removes common Markdown syntax while collapsing
     * whitespace to a single line. Neutral [[muse:...]] markers are preserved for downstream localization.
     */
    fun plainTextPreview(text: String, collapseWhitespace: Boolean = true): String {
        val stripped = stripForDisplay(text)
        if (stripped.isBlank()) return ""
        val withoutBlocks = previewCodeFenceRegex.replace(stripped, " ")
            .replace(previewImageRegex, "")
            .replace(previewLinkRegex, "$1")
            .replace(previewHeadingRegex, "")
            .replace(previewQuoteRegex, "")
            .replace(previewListRegex, "")
            .replace(previewInlineCodeRegex, "$1")
            .replace(previewBoldRegex, "$1")
            .replace(previewBoldUnderscoreRegex, "$1")
            .replace(previewItalicRegex, "$1")
            .replace(previewUnclosedBoldRegex, "")
            .replace(previewHrRegex, " ")
        return if (collapseWhitespace) {
            previewWhitespaceRegex.replace(withoutBlocks, " ").trim()
        } else {
            withoutBlocks.trim()
        }
    }

    private val previewCodeFenceRegex = Regex("(?m)^```[^\\n]*$")
    private val previewImageRegex = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val previewLinkRegex = Regex("\\[([^\\]]+)]\\([^)]*\\)")
    private val previewHeadingRegex = Regex("(?m)^\\s{0,3}#{1,6}\\s+")
    private val previewQuoteRegex = Regex("(?m)^\\s*>+\\s?")
    private val previewListRegex = Regex("(?m)^\\s*(?:[-*+]|\\d+\\.)\\s+")
    private val previewInlineCodeRegex = Regex("`([^`]+)`")
    private val previewBoldRegex = Regex("\\*\\*([^*]+)\\*\\*")
    private val previewBoldUnderscoreRegex = Regex("__([^_]+)__")
    private val previewItalicRegex = Regex("(?<!\\*)\\*([^*\n]+)\\*(?!\\*)")
    private val previewUnclosedBoldRegex = Regex("\\*\\*")
    private val previewHrRegex = Regex("(?m)^\\s*([-*_])(?:\\s*\\1){2,}\\s*$")
    private val previewWhitespaceRegex = Regex("\\s+")

    /** 返回可以直接展示给用户的正文（内部标记块 + 卡片状态尾巴）。 */
    fun stripForDisplay(text: String): String {
        // v2.6.7 性能: 快速路径。所有内部标记都以 '<' 或 '[' 开头，
        // 两者都不含时标记正则必然无法命中，只需做空白收敛。
        // 本方法在消息列表过滤里每帧被调用 N 次（N = 消息数），是主线程真实热点。
        // v2.6.8: card_state 标记以 '[' 开头，含它的文本必然走慢路径 ——
        // 所以快速路径不需要额外探针，剥离放在慢路径里，热路径成本不变。
        val hasMarkup = text.contains('<') || text.contains('[')
        val result = if (text.isBlank() || !hasMarkup) {
            text
        } else {
            stripMarkupBlocks(stripCardState(text))
        }
        return whitespaceRun.replace(result, "\n\n").trim()
    }

    /** 慢路径：跑完整标记清洗。仅在文本含 '<' 或 '[' 时调用。 */
    private fun stripMarkupBlocks(text: String): String {
        val open = ArrayDeque<Pair<String, String>>()
        val literals = markdownReplyLiterals(text).iterator()
        var literal = if (literals.hasNext()) literals.next() else null
        return buildString {
            var cursor = 0
            for (token in internalBlockToken.findAll(text)) {
                while (literal?.let { it.endOffset <= token.range.first } == true) {
                    literal = if (literals.hasNext()) literals.next() else null
                }
                if (literal?.let { token.range.first >= it.startOffset } == true ||
                    text.isEscapedReplyMarker(token.range.first)
                ) {
                    continue
                }
                if (open.isEmpty()) append(text, cursor, token.range.first)
                if (!token.value.startsWith("<!--")) {
                    val tag = token.groupValues[1] to token.groupValues[3].lowercase()
                    val complete = token.groupValues[5] == if (tag.first == "<") ">" else "]"
                    if (token.groupValues[2].isNotEmpty()) {
                        if (complete && open.lastOrNull() == tag) open.removeLast()
                    } else if (!complete || token.groupValues[4].isEmpty()) {
                        open.addLast(tag)
                    }
                }
                cursor = token.range.last + 1
            }
            if (open.isEmpty()) append(text, cursor, text.length)
        }
    }

    /** 仅提取 mood/mod 内容，兼容历史消息和不同模型的标签习惯。 */
    fun extractMood(text: String): String? = moodBlock.findAll(text)
        .map { it.groupValues[1].trim() }
        .filter { it.isNotBlank() }
        .joinToString("\n")
        .trim()
        .ifBlank { null }

    data class ExtractedProactiveThought(
        val seed: String,
        val kind: String? = null,
        val urgency: String? = null,
        val dueHours: Float? = null,
        val triggerAfterMinutes: Int? = null,
        val triggerAtIso: String? = null,
    ) {
        /**
         * 解析模型给出的定时唤醒时间戳；未给出具体触发时刻时返回 null，交由常规巡检挑选。
         * 结果夹紧到 `[now + 5min, now + 30d]`，避免短时间刷屏或过期时间错乱。
         */
        fun resolveTriggerAtMillis(
            now: Long = System.currentTimeMillis(),
            zoneId: java.time.ZoneId = java.time.ZoneId.systemDefault(),
        ): Long? {
            val minAt = now + MIN_TRIGGER_DELAY_MS
            val maxAt = now + MAX_TRIGGER_DELAY_MS
            val parsedIso = triggerAtIso?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
                parseIsoToEpochMillis(raw, zoneId)
            }
            if (parsedIso != null) {
                return parsedIso.coerceIn(minAt, maxAt)
            }
            val delayMin = triggerAfterMinutes?.takeIf { it > 0 } ?: return null
            return (now + delayMin * 60_000L).coerceIn(minAt, maxAt)
        }

        private fun parseIsoToEpochMillis(raw: String, zoneId: java.time.ZoneId): Long? {
            val offsetMillis = runCatching {
                java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli()
            }.getOrNull()
            if (offsetMillis != null) return offsetMillis
            val instantMillis = runCatching {
                java.time.Instant.parse(raw).toEpochMilli()
            }.getOrNull()
            if (instantMillis != null) return instantMillis
            val localMillis = runCatching {
                java.time.LocalDateTime.parse(raw).atZone(zoneId).toInstant().toEpochMilli()
            }.getOrNull()
            if (localMillis != null) return localMillis
            return runCatching {
                java.time.LocalDateTime.parse(raw.replace(' ', 'T'))
                    .atZone(zoneId)
                    .toInstant()
                    .toEpochMilli()
            }.getOrNull()
        }

        companion object {
            private const val MIN_TRIGGER_DELAY_MS = 5 * 60_000L
            private const val MAX_TRIGGER_DELAY_MS = 30L * 86_400_000L
        }
    }

    /** 提取每轮回复末尾内联的 `<proactive_thought>` 牵挂建议。 */
    fun extractProactiveThoughts(text: String): List<ExtractedProactiveThought> {
        if (!text.contains("proactive_thought", ignoreCase = true)) return emptyList()
        return proactiveThoughtBlock.findAll(text).mapNotNull { match ->
            val attrsRaw = match.groupValues[1].ifBlank { match.groupValues[2] }
            val body = match.groupValues[3].trim()
            if (body.isBlank()) return@mapNotNull null
            var kind: String? = null
            var urgency: String? = null
            var dueHours: Float? = null
            var afterMinutes: Int? = null
            var triggerAtIso: String? = null
            thoughtAttrRegex.findAll(attrsRaw).forEach { attr ->
                val value = attr.groupValues[2]
                    .ifBlank { attr.groupValues[3] }
                    .ifBlank { attr.groupValues[4] }
                    .trim()
                when (attr.groupValues[1].lowercase()) {
                    "kind" -> kind = value.uppercase().takeIf { it.isNotBlank() }
                    "urgency" -> urgency = value.uppercase().takeIf { it.isNotBlank() }
                    "due_hours" -> dueHours = value.toFloatOrNull()?.takeIf { it > 0f }
                    "after_minutes", "trigger_after_minutes" ->
                        afterMinutes = value.toIntOrNull()?.takeIf { it > 0 }
                    "after_hours" ->
                        if (afterMinutes == null) {
                            afterMinutes = value.toFloatOrNull()?.takeIf { it > 0f }
                                ?.let { kotlin.math.round(it * 60f).toInt().coerceAtLeast(1) }
                        }
                    "at", "trigger_at" ->
                        triggerAtIso = value.takeIf { it.isNotBlank() }
                }
            }
            ExtractedProactiveThought(
                seed = body,
                kind = kind,
                urgency = urgency,
                dueHours = dueHours,
                triggerAfterMinutes = afterMinutes,
                triggerAtIso = triggerAtIso,
            )
        }.toList()
    }
}

private val possibleMarkdownReplyLiteral = Regex("""(?m)[`~\[]|^(?: {4}|\t)""")

internal fun markdownReplyLiterals(text: String): List<ASTNode> {
    if (!possibleMarkdownReplyLiteral.containsMatchIn(text)) return emptyList()
    val document: CharSequence = text
    val root = MarkdownParser(GFMFlavourDescriptor(), cancellationToken = CancellationToken {})
        .buildMarkdownTreeFromString(document)
    val pending = ArrayDeque<ASTNode>().apply { addLast(root) }
    return buildList {
        while (pending.isNotEmpty()) {
            val node = pending.removeLast()
            when (node.type) {
                MarkdownElementTypes.CODE_SPAN, MarkdownElementTypes.CODE_BLOCK, MarkdownElementTypes.CODE_FENCE,
                MarkdownElementTypes.INLINE_LINK, MarkdownElementTypes.IMAGE,
                -> add(node)
                else -> node.children.asReversed().forEach(pending::addLast)
            }
        }
    }
}

internal fun String.isEscapedReplyMarker(offset: Int): Boolean {
    var start = offset
    while (start > 0 && this[start - 1] == '\\') start--
    return (offset - start) % 2 != 0
}

/** [DisplayContentCache] 的条数上限：约等于「两屏消息 + 前后各留一段」。 */
internal const val DISPLAY_CONTENT_CACHE_MAX_ENTRIES: Int = 512

/**
 * 超过这个字符数的正文只算不存。
 *
 * 单条结果的大小随正文线性增长，几条万字消息就能把 LRU 挤空、反而降低命中率；
 * 这类超长消息在列表里都很少，重算代价可以接受。
 */
internal const val DISPLAY_CONTENT_CACHE_MAX_CHARS: Int = 8_000

/**
 * `displayContent` 结果的有界缓存。
 *
 * key 直接用正文本身，而不是「消息 id + 内容哈希」：清洗结果只由正文决定，
 * 用正文做 key 让「同输入必得同输出」不依赖哈希不碰撞 —— 命中比较先看引用、
 * 再看内容，同一帧里传进来的都是同一个 [String] 实例，比较是常数时间起步。
 *
 * 淘汰：底层是 access-order 的 LRU（[BoundedLruCache]），超出 [maxEntries]
 * 时从最久未使用的一端淘汰，容量恒定，不会随消息总数增长。
 *
 * 线程安全：容器逐操作加锁。渲染调用在主线程，但导出/索引侧不保证单线程，
 * 所以这里不假设只有一个调用方。
 */
internal class DisplayContentCache(
    maxEntries: Int = DISPLAY_CONTENT_CACHE_MAX_ENTRIES,
) {
    private val entries = BoundedLruCache<String, String>(maxEntries) { 1 }

    /** 命中直接返回上次结果，未命中才调用 [compute] 并把结果写回。 */
    fun getOrCompute(text: String, compute: (String) -> String): String {
        entries.get(text)?.let { return it }
        val computed = compute(text)
        if (text.length <= DISPLAY_CONTENT_CACHE_MAX_CHARS) entries.put(text, computed)
        return computed
    }

    fun containsKey(text: String): Boolean = entries.containsKey(text)

    fun size(): Int = entries.size()

    fun clear() = entries.clear()
}

/** 进程级实例：缓存的价值就在跨重组、跨帧复用，per-call 建一份等于没有。 */
private val displayContentCache = DisplayContentCache()
