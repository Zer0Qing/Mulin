package io.zer0.memory.ai

import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.memory.fact.FactStore
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.memory.runtime.MemoryWriteGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/**
 * v2.6.2（用户反馈）: 记忆星座「补边」构建器。
 *
 * 背景：星座图此前几乎连不成线 —— 唯一的产边点是会话结束时 LLM 抽出的 `links`，
 * 它要求 source/target 标题精确匹配同轮抽出的实体，门槛过高，绝大多数记忆是孤立点。
 *
 * 本构建器用**离线确定性算法**补齐边，让星座连成网络（视觉密度优先，允许弱边）：
 *
 *  1. **同实体键**（强）：同 entityKey 的事实两两连 `related_to`（weight 高）
 *  2. **同会话**（弱）：同一 sessionId 抽出的事实连边（weight 低）
 *  3. **同分类 + 时间接近**（弱）：同 category 且创建时间接近的连边（weight 低）
 *  4. **语义近邻**（中）：对新增事实用 embedding 找存量近邻（可关，依赖 embedding 质量）
 *
 * 设计要点：
 *  - **增量**：只对「新增事实 × 存量事实」算边，不重算全量，几千条记忆也可控。
 *  - **幂等**：同一对事实已有边时跳过（不重复插入）。
 *  - **去重**：无向去重（A-B 与 B-A 视为同一条）。
 *  - **可关**：语义近邻依赖 embedding，本地关键词 embedding 效果有限，允许关闭。
 */
@Suppress("LongParameterList", "ReturnCount", "LoopWithTooManyJumpStatements")
class MemoryEdgeBuilder(
    private val linkDao: MemoryLinkDao,
    /**
     * v2.6.2（用户反馈）: LLM 深化关联（可选）。
     *
     * 开启后，对“语义近邻但关系不明”的边，用大工具模型判定具体关系类型
     * （causes / contradicts / part_of）。
     */
    private val llmClient: io.zer0.memory.llm.MemoryLlmClient? = null,
    rejectionCacheFile: File? = null,
    private val writeGate: MemoryWriteGate? = null,
) {
    // Read existing edges while holding the same lock as judgment and publication.
    private val buildMutex = Mutex()
    private val rejectionCache = MemoryEdgeRejectionCache(rejectionCacheFile)

    enum class Trigger { MANUAL_REBUILD, FIRST_CHAT_TURN, CHAT_SESSION_END, BOT_TURN, BOT_SESSION_END, AUTO_SAVE }

    /** 补边结果。 */
    data class BuildResult(
        val entityEdges: Int = 0,
        val sessionEdges: Int = 0,
        val categoryEdges: Int = 0,
        val semanticEdges: Int = 0,
    ) {
        val total: Int get() = entityEdges + sessionEdges + categoryEdges + semanticEdges
    }

    /** 补边请求参数（收敛 buildEdges 的参数，便于阅读与演进）。 */
    data class BuildRequest(
        val newFacts: List<FactStore.Fact>,
        val existingFacts: List<FactStore.Fact>,
        val scope: String,
        val spaceId: String,
        val semanticProvider: SemanticProvider? = null,
        val semanticThreshold: Float = DEFAULT_SEMANTIC_THRESHOLD,
        val semanticTopK: Int = DEFAULT_SEMANTIC_TOPK,
        /** 是否用 LLM 深化弱边的具体关系类型（需 llmClient 非空）。 */
        val llmEnhance: Boolean = false,
        val model: io.zer0.ai.core.Model? = null,
        val assistantId: String = "default",
        val trigger: Trigger = Trigger.MANUAL_REBUILD,
        val isRetry: Boolean = false,
        val mayWrite: () -> Boolean = { true },
        val commit: (suspend (List<MemoryLinkEntity>) -> Boolean)? = null,
    )

    /** 兼容旧签名的便捷入口。 */
    suspend fun buildEdges(
        newFacts: List<FactStore.Fact>,
        existingFacts: List<FactStore.Fact>,
        scope: String,
        spaceId: String,
        semanticProvider: SemanticProvider? = null,
        semanticThreshold: Float = DEFAULT_SEMANTIC_THRESHOLD,
        semanticTopK: Int = DEFAULT_SEMANTIC_TOPK,
        llmEnhance: Boolean = false,
        model: io.zer0.ai.core.Model? = null,
    ): BuildResult = buildEdges(
        BuildRequest(
            newFacts = newFacts,
            existingFacts = existingFacts,
            scope = scope,
            spaceId = spaceId,
            semanticProvider = semanticProvider,
            semanticThreshold = semanticThreshold,
            semanticTopK = semanticTopK,
            llmEnhance = llmEnhance,
            model = model,
        ),
    )

    /**
     * 为一批「新增事实」补齐与存量事实之间的边。
     *
     * 只做增量：新事实 × 存量（含其他新事实）。已有边（无向）跳过，保证幂等。
     */
    @Suppress("CyclomaticComplexMethod")
    suspend fun buildEdges(req: BuildRequest, targetDao: MemoryLinkDao = linkDao): BuildResult = withContext(Dispatchers.IO) {
        val owner = MemoryScopeKey(req.assistantId, req.scope, req.spaceId)
        val fence = writeGate?.fence()
        val mayWrite = { req.mayWrite() && writeGate?.blocksWrite(owner, fence) != true }
        buildMutex.withLock {
            if (req.newFacts.isEmpty() || req.existingFacts.size < 2 || !mayWrite()) return@withLock BuildResult()
            // 手动重建时两侧都可能是整库。分批读取相邻 ID，上一批写入的反向边也参与去重。
            val batchSize = (MAX_PAIR_WINDOW / req.existingFacts.size).coerceIn(1, MAX_NEW_FACTS)
            var result = BuildResult()
            for (batch in req.newFacts.asSequence().chunked(batchSize)) {
                if (!mayWrite()) break
                val part = buildEdgesLocked(req.copy(newFacts = batch), targetDao, mayWrite)
                result = BuildResult(
                    result.entityEdges + part.entityEdges,
                    result.sessionEdges + part.sessionEdges,
                    result.categoryEdges + part.categoryEdges,
                    result.semanticEdges + part.semanticEdges,
                )
            }
            result
        }
    }

    private suspend fun buildEdgesLocked(req: BuildRequest, dao: MemoryLinkDao, mayWrite: () -> Boolean): BuildResult {
        // 已有边集合（无向去重）—— 避免重复插入
        val existingPairs = mutableSetOf<Pair<Long, Long>>()
        for (fact in req.newFacts) {
            if (!mayWrite()) return BuildResult()
            dao.neighborIds(req.spaceId, req.scope, fact.id).forEach { existingPairs.add(pairKey(fact.id, it)) }
        }
        val ctx = MutableBuildContext(req, existingPairs)

        addSameEntityEdges(req, ctx)

        // 2) 同会话（弱）
        val bySession = req.existingFacts.mapNotNull { fact ->
            fact.sessionId?.takeIf(String::isNotBlank)?.let { it to fact }
        }.groupBy({ it.first }, { it.second })
        for (newFact in req.newFacts) {
            val sid = newFact.sessionId?.takeIf { it.isNotBlank() } ?: continue
            bySession[sid]?.forEach { other ->
                if (other.id != newFact.id) ctx.tryAdd(newFact, other, SESSION_WEIGHT, Kind.SESSION)
            }
        }

        addRecentCategoryEdges(req, ctx)

        // 4) 语义近邻（中）—— 依赖 embedding，可能失败，失败即跳过
        val semanticCount = if (req.semanticProvider != null && mayWrite()) {
            resultOf { ctx.buildSemanticEdges() }
                .onError { _, _ -> Logger.w(TAG, "Could not compute semantic edge candidates") }
                .getOrNull() ?: 0
        } else {
            0
        }

        val client = llmClient
        if (ctx.pending.isNotEmpty() && mayWrite()) {
            if (req.llmEnhance && client != null) {
                val facts = (req.existingFacts + req.newFacts).associateBy { it.id }
                classifyAndSave(req, client, dao, ctx.pending, facts, mayWrite)
            } else {
                saveEdges(req, dao, ctx.pending)
            }
        }
        Logger.i(
            TAG,
            "补边完成: 实体=${ctx.counts[Kind.ENTITY]} 会话=${ctx.counts[Kind.SESSION]} " +
                "分类=${ctx.counts[Kind.CATEGORY]} 语义=$semanticCount",
        )
        return BuildResult(
            entityEdges = ctx.counts[Kind.ENTITY] ?: 0,
            sessionEdges = ctx.counts[Kind.SESSION] ?: 0,
            categoryEdges = ctx.counts[Kind.CATEGORY] ?: 0,
            semanticEdges = semanticCount,
        )
    }

    private fun addSameEntityEdges(req: BuildRequest, ctx: MutableBuildContext) {
        val byEntity = req.existingFacts.mapNotNull { fact ->
            fact.entityKey?.takeIf(String::isNotBlank)?.let { it to fact }
        }.groupBy({ it.first }, { it.second })
        for (newFact in req.newFacts) {
            val key = newFact.entityKey?.takeIf { it.isNotBlank() } ?: continue
            byEntity[key]?.forEach { other ->
                if (other.id != newFact.id) ctx.tryAdd(newFact, other, ENTITY_WEIGHT, Kind.ENTITY)
            }
        }
    }

    private fun addRecentCategoryEdges(req: BuildRequest, ctx: MutableBuildContext) {
        val byCategory = req.existingFacts.groupBy { it.category }
        for (newFact in req.newFacts) {
            byCategory[newFact.category]?.forEach { other ->
                if (other.id == newFact.id) return@forEach
                if (withinWindow(newFact.createdAt, other.createdAt)) {
                    ctx.tryAdd(newFact, other, CATEGORY_WEIGHT, Kind.CATEGORY)
                }
            }
        }
    }

    /** 边类别（用于统计）。 */
    private enum class Kind { ENTITY, SESSION, CATEGORY }

    /** 一次补边的可变状态。 */
    private inner class MutableBuildContext(
        private val req: BuildRequest,
        private val existingPairs: MutableSet<Pair<Long, Long>>,
    ) {
        val pending = mutableListOf<MemoryLinkEntity>()
        val counts = mutableMapOf<Kind, Int>()
        private val now = Instant.now().toString()

        fun tryAdd(a: FactStore.Fact, b: FactStore.Fact, weight: Float, kind: Kind) {
            if (a.id == b.id) return
            val key = pairKey(a.id, b.id)
            if (!existingPairs.add(key)) return
            pending.add(makeEdge(a.id, b.id, a.fact, b.fact, "related_to", weight))
            counts[kind] = (counts[kind] ?: 0) + 1
        }

        fun makeEdge(sourceId: Long, targetId: Long, sourceText: String, targetText: String, type: String, weight: Float) =
            MemoryLinkEntity(
                sourceFactId = sourceId,
                targetFactId = targetId,
                sourceTitle = sourceText.take(TITLE_MAX),
                targetTitle = targetText.take(TITLE_MAX),
                linkType = type,
                weight = weight.coerceIn(0f, 1f),
                spaceId = req.spaceId,
                scope = req.scope,
                createdAt = now,
            )

        suspend fun buildSemanticEdges(): Int {
            val provider = req.semanticProvider ?: return 0
            val others = req.existingFacts
            if (others.isEmpty()) return 0
            val texts = req.newFacts.map { it.fact } + others.map { it.fact }
            val vectors = provider.embed(texts)
            if (vectors.size != texts.size) return 0
            val newVectors = vectors.subList(0, req.newFacts.size)
            val otherVectors = vectors.subList(req.newFacts.size, vectors.size)
            var count = 0
            for (i in req.newFacts.indices) {
                val nv = newVectors[i]
                val scored = others.mapIndexed { j, other -> other to cosine(nv, otherVectors[j]) }
                    .filter { it.second >= req.semanticThreshold && it.first.id != req.newFacts[i].id }
                    .sortedByDescending { it.second }
                    .take(req.semanticTopK)
                for ((other, sim) in scored) {
                    if (!existingPairs.add(pairKey(req.newFacts[i].id, other.id))) continue
                    pending.add(
                        makeEdge(req.newFacts[i].id, other.id, req.newFacts[i].fact, other.fact, "related_to", sim),
                    )
                    count++
                }
            }
            return count
        }
    }

    /** 语义向量提供者抽象（避免 memory 模块依赖 app 的 EmbeddingService）。 */
    fun interface SemanticProvider {
        suspend fun embed(texts: List<String>): List<FloatArray>
    }

    private suspend fun classifyAndSave(
        req: BuildRequest,
        client: io.zer0.memory.llm.MemoryLlmClient,
        dao: MemoryLinkDao,
        candidates: List<MemoryLinkEntity>,
        facts: Map<Long, FactStore.Fact>,
        mayWrite: () -> Boolean,
    ) {
        val judge = MemoryEdgeJudge(client, req.model, mayWrite, ::parseLinkType)
        val route = resultOf { client.relationCacheIdentity(req.model) }
            .onError { _, _ -> Logger.w(TAG, "Could not resolve the edge judgment cache identity") }
            .getOrNull()
        val namespace = route?.let {
            MemoryEdgeRejectionCache.digest(listOf("edge-relation-v1", req.assistantId, req.scope, req.spaceId) + it)
        }
        var cacheHits = 0
        var rejected = 0
        var saved = 0
        val remaining = candidates.mapNotNull { edge ->
            val digest = namespace?.takeIf { edge.weight < ENTITY_WEIGHT }?.let { prefix ->
                fun endpoint(id: Long, title: String) = listOf(id.toString(), facts[id]?.createdAt.orEmpty(), title)
                val source = endpoint(edge.sourceFactId, edge.sourceTitle)
                val target = endpoint(edge.targetFactId, edge.targetTitle)
                // A rejection is symmetric. Accepted directional edges still retain the original A/B order.
                val endpoints = if (edge.sourceFactId < edge.targetFactId) source + target else target + source
                MemoryEdgeRejectionCache.digest(listOf(prefix) + endpoints)
            }
            if (digest != null && rejectionCache.contains(digest)) {
                cacheHits++
                null
            } else {
                EdgeCandidate(edge, digest)
            }
        }
        try {
            for (batch in remaining.chunked(MemoryEdgeJudge.BATCH_SIZE)) {
                if (!mayWrite()) break
                val relations = judge.classify(batch.map(EdgeCandidate::edge))
                if (!mayWrite()) break
                val plan = resolveEdgeBatch(batch, relations)
                rejected += plan.rejectedCount
                if (!saveEdges(req, dao, plan.edges)) break
                saved += plan.edges.size
                if (mayWrite()) rejectionCache.record(plan.rejections)
            }
        } finally {
            Logger.i(
                TAG,
                "utility=memory_edge trigger=${req.trigger} retry=${req.isRetry} candidates=${candidates.size} " +
                    "cacheHits=$cacheHits batches=${judge.batchCalls} single=${judge.singleCalls} " +
                    "formatFallback=${judge.formatFallbacks} requestFailures=${judge.failures} " +
                    "rejected=$rejected saved=$saved gated=${!mayWrite()}",
            )
        }
    }

    private fun resolveEdgeBatch(batch: List<EdgeCandidate>, relations: Map<Int, String>): EdgeBatchPlan {
        val edges = ArrayList<MemoryLinkEntity>(batch.size)
        val rejections = mutableListOf<String>()
        var rejectedCount = 0
        for ((index, candidate) in batch.withIndex()) {
            val edge = candidate.edge
            when (val relation = relations[index]) {
                LINK_NONE -> if (edge.weight < ENTITY_WEIGHT) {
                    rejectedCount++
                    candidate.rejectionDigest?.let(rejections::add)
                } else {
                    edges.add(edge)
                }
                null -> edges.add(edge)
                else -> edges.add(edge.copy(linkType = relation))
            }
        }
        return EdgeBatchPlan(edges, rejections, rejectedCount)
    }

    private data class EdgeBatchPlan(
        val edges: List<MemoryLinkEntity>,
        val rejections: List<String>,
        val rejectedCount: Int,
    )

    private data class EdgeCandidate(val edge: MemoryLinkEntity, val rejectionDigest: String?)

    private suspend fun saveEdges(req: BuildRequest, dao: MemoryLinkDao, edges: List<MemoryLinkEntity>): Boolean {
        if (edges.isEmpty()) return true
        return resultOf {
            req.commit?.invoke(edges) ?: run {
                dao.insertBatch(edges)
                true
            }
        }
            .onError { _, _ -> Logger.w(TAG, "Could not save computed edges") }
            .getOrNull() == true
    }

    /**
     * 从 LLM 输出中解析关系类型；识别不到返回 null，明确无关联返回 [LINK_NONE]。
     *
     * 严格使用词边界与否定前置检查，避免 `"unrelated"` 误命中 `"related"`、
     * 或 `"not contradicts"` 误命中 `"contradicts"` 等子串假阳性。
     */
    internal fun parseLinkType(raw: String): String? {
        val stripped = raw
            .replace(THINK_CLOSED_REGEX, "")
            .replace(THINK_UNCLOSED_REGEX, "")
            .trim()
        if (stripped.isEmpty()) return null
        val firstLine = stripped.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        val lower = firstLine.lowercase()
        val exactToken = lower.trim('"', '\'', '`', '.', '。', '!', '！', ':', '：', ' ')
        when (exactToken) {
            "none", "unrelated", "无关联", "无明显关联", "无关" -> return LINK_NONE
            "causes", "因果" -> return "causes"
            "contradicts", "contradict", "矛盾" -> return "contradicts"
            "part_of", "part of", "包含", "属于" -> return "part_of"
            "related_to", "related", "关联" -> return "related_to"
        }
        // 非单词回复时只接受明确词边界匹配，并优先排除无关联与否定句。
        if (UNRELATED_REGEX.containsMatchIn(lower) || "无明显关联" in firstLine || "无关联" in firstLine || "不相关" in firstLine) {
            return LINK_NONE
        }
        if (NEGATION_PREFIX_REGEX.containsMatchIn(lower)) return null
        if (CONTRADICT_WORD_REGEX.containsMatchIn(lower) || "矛盾" in firstLine) return "contradicts"
        if (CAUSES_WORD_REGEX.containsMatchIn(lower) || "因果" in firstLine) return "causes"
        if (PART_OF_WORD_REGEX.containsMatchIn(lower)) return "part_of"
        if (RELATED_TO_WORD_REGEX.containsMatchIn(lower)) return "related_to"
        return null // 模型回复未匹配任何已知关系标签，保留原始边类型
    }

    private fun pairKey(a: Long, b: Long): Pair<Long, Long> = if (a < b) a to b else b to a

    private fun withinWindow(a: String, b: String): Boolean {
        val ta = runCatching { Instant.parse(a).toEpochMilli() }.getOrNull() ?: return false
        val tb = runCatching { Instant.parse(b).toEpochMilli() }.getOrNull() ?: return false
        return kotlin.math.abs(ta - tb) <= CATEGORY_TIME_WINDOW_MS
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = kotlin.math.sqrt(na) * kotlin.math.sqrt(nb)
        return if (denom <= 0f) 0f else dot / denom
    }

    companion object {
        private const val TAG = "MemoryEdgeBuilder"
        private const val TITLE_MAX = 60
        private const val MAX_PAIR_WINDOW = 8192
        private const val MAX_NEW_FACTS = 64

        /** 同实体键：强关系。 */
        const val ENTITY_WEIGHT = 0.85f

        /** 同会话：中弱。 */
        const val SESSION_WEIGHT = 0.45f

        /** 同分类 + 时间接近：弱。 */
        const val CATEGORY_WEIGHT = 0.3f

        /** 语义近邻默认阈值（偏松，追求 B 视觉密度）。 */
        const val DEFAULT_SEMANTIC_THRESHOLD = 0.55f

        /** 每条新事实最多连几个语义近邻。 */
        const val DEFAULT_SEMANTIC_TOPK = 5

        /** 同分类 + 时间窗口（24 小时）。 */
        private const val CATEGORY_TIME_WINDOW_MS = 24 * 60 * 60 * 1000L

        /** LLM 判定两条事实无明显关联的内部哨兵。 */
        internal const val LINK_NONE = "none"

        private val THINK_CLOSED_REGEX = Regex("<think(?:ing)?>[\\s\\S]*?</think(?:ing)?>", RegexOption.IGNORE_CASE)
        private val THINK_UNCLOSED_REGEX = Regex("<think(?:ing)?>[\\s\\S]*$", RegexOption.IGNORE_CASE)
        private val UNRELATED_REGEX = Regex("""\b(?:none|unrelated|not\s+related|no\s+relation(?:ship)?)\b""")
        private val NEGATION_PREFIX_REGEX = Regex("""\b(?:not|no|never|neither|don't|doesn't|do\s+not|does\s+not)\b""")
        private val CONTRADICT_WORD_REGEX = Regex("""\bcontradicts?\b""")
        private val CAUSES_WORD_REGEX = Regex("""\bcauses?\b""")
        private val PART_OF_WORD_REGEX = Regex("""\bpart[_\s]of\b""")
        private val RELATED_TO_WORD_REGEX = Regex("""\brelated_to\b""")
    }
}
