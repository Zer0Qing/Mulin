@file:Suppress("TooManyFunctions")

package io.zer0.muse.ui.memory

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.memory.ai.MemoryLinkDao
import io.zer0.memory.fact.FactDbProvider
import io.zer0.memory.fact.FactStore
import io.zer0.memory.runtime.DeleteMemoryRequest
import io.zer0.memory.runtime.DeleteMemoryResult
import io.zer0.memory.runtime.FactPinResult
import io.zer0.memory.runtime.MemoryScopeKey
import io.zer0.memory.runtime.MemoryUseCases
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 记忆星座 ViewModel。
 *
 * 阶段 2: 从 FactStore 和 MemoryLinkDao 读取真实记忆关系数据。
 * 阶段 3: 支持节点编辑、删除、置顶;关系确认、删除。
 * 阶段 4: 支持聚类候选生成和保存。
 */
class MemoryGraphViewModel(
    application: Application,
    private val factStore: FactStore,
    private val memoryLinkDao: MemoryLinkDao,
    private val factDbProvider: FactDbProvider? = null,
    /** v2.6.2（用户反馈）: 补边构建器（手动重建关联用）。 */
    private val edgeBuilder: io.zer0.memory.ai.MemoryEdgeBuilder? = null,
    /** v2.6.2: 语义近邻向量提供者。 */
    private val semanticProvider: io.zer0.memory.ai.MemoryEdgeBuilder.SemanticProvider? = null,
    /**
     * 统一记忆入口。置顶/删除都走它 —— 星座页的节点操作与记忆页必须同一套规则,
     * 否则同一条事实在两个页面上会有两种置顶状态(一个改了事实行、一个另写了一份副本)。
     * null = 未装配的测试宿主,退化为直接写事实行。
     */
    private val memoryUseCases: MemoryUseCases? = null,
) : AndroidViewModel(application) {

    data class GraphState(
        val nodes: List<MemoryGraphNode> = emptyList(),
        val edges: List<MemoryGraphEdge> = emptyList(),
        val clusters: List<MemoryGraphCluster> = emptyList(),
        val isLoading: Boolean = false,
        val error: String? = null,
        val scope: String? = null,
        val spaceId: String? = null,
    )

    private fun storeForScope(scope: String?): FactStore = if (scope.isNullOrBlank() || scope == "main") {
        factStore
    } else {
        requireNotNull(factDbProvider).getFactStore(scope)
    }

    private fun linksForScope(scope: String?): MemoryLinkDao = if (scope.isNullOrBlank() || scope == "main") {
        memoryLinkDao
    } else {
        requireNotNull(factDbProvider).getFactDb(scope).memoryLinkDao()
    }

    private val _state = MutableStateFlow(GraphState(isLoading = true))
    val state: StateFlow<GraphState> = _state.asStateFlow()
    private var loadJob: Job? = null
    private val graphIds = mutableMapOf<Pair<String, Long>, Long>()

    private fun reloadCurrentScope(scope: String?, spaceId: String) {
        val current = _state.value
        if (current.spaceId == spaceId && (current.scope == null || current.scope == scope)) load(current.scope, spaceId)
    }

    private fun graphScopes(scope: String?): List<String> = if (scope != null) {
        listOf(scope)
    } else {
        (listOf("main") + factDbProvider?.listAssistantDbIds().orEmpty()).distinct()
    }

    private fun failure(message: Int) {
        MuseToast.show(getApplication<Application>().getString(message))
    }

    fun load(scope: String?, spaceId: String) {
        loadJob?.cancel()
        _state.value = GraphState(isLoading = true, scope = scope, spaceId = spaceId)
        loadJob = viewModelScope.launch {
            try {
                val (facts, links, owners) = withContext(Dispatchers.IO) {
                    val nodes = mutableListOf<FactStore.Fact>()
                    val edges = mutableListOf<io.zer0.memory.ai.MemoryLinkEntity>()
                    val originals = mutableMapOf<Long, Long>()
                    for (owner in graphScopes(scope)) {
                        val rows = storeForScope(owner).getByScopeAndSpace(owner, spaceId)
                        val ids = rows.associate { fact ->
                            val key = if (scope == null) {
                                synchronized(graphIds) {
                                    graphIds.getOrPut(owner to fact.id) { -(graphIds.size.toLong() + 1) }
                                }
                            } else {
                                fact.id
                            }
                            originals[key] = fact.id
                            nodes += fact.copy(id = key)
                            fact.id to key
                        }
                        linksForScope(owner).listBySpaceAndScope(spaceId, owner).forEach { edge ->
                            val source = ids[edge.sourceFactId] ?: return@forEach
                            val target = ids[edge.targetFactId] ?: return@forEach
                            edges += edge.copy(sourceFactId = source, targetFactId = target)
                        }
                    }
                    Triple(nodes, edges, originals)
                }
                val factIdsInLinks = links.flatMapTo(mutableSetOf()) { setOf(it.sourceFactId, it.targetFactId) }
                // 普通事实也必须可见；关系/重要度/置顶只用于排序优先级。
                val nodeFacts = selectGraphFacts(facts, factIdsInLinks, MAX_NODES)
                val nodeIdSet = nodeFacts.map { it.id }.toSet()
                val nodeEdges = links.filter { it.sourceFactId in nodeIdSet && it.targetFactId in nodeIdSet }.take(MAX_EDGES)

                val nodes = nodeFacts.map { fact ->
                    MemoryGraphNode(
                        factId = fact.id,
                        localId = owners.getValue(fact.id),
                        owner = fact.scope,
                        title = fact.fact.take(NODE_TITLE_MAX_LENGTH),
                        category = fact.category,
                        importance = fact.importance,
                        confidence = fact.confidence,
                        isPinned = fact.pinnedAt != null,
                        isExpired = false,
                    )
                }
                val edges = nodeEdges.mapIndexed { index, link ->
                    MemoryGraphEdge(
                        id = if (scope == null) -(index.toLong() + 1) else link.id,
                        localId = link.id,
                        owner = link.scope,
                        sourceFactId = link.sourceFactId,
                        targetFactId = link.targetFactId,
                        relationType = link.linkType,
                        weight = link.weight,
                        sourceTitle = link.sourceTitle,
                        targetTitle = link.targetTitle,
                    )
                }
                // 阶段 4: 自动聚类(按 category 初步分组)
                val clusters = generateClusters(nodes)
                currentCoroutineContext().ensureActive()
                _state.value = GraphState(nodes = nodes, edges = edges, clusters = clusters, scope = scope, spaceId = spaceId)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                _state.value = GraphState(error = e.message ?: "load failed", scope = scope, spaceId = spaceId)
            }
        }
    }

    // ── 阶段 3: 节点操作 ──

    /**
     * 删除节点。
     *
     * 删除键一律取事实行自身的 scope/space:星座图在"全部作用域"视图下也会展示
     * 子助手作用域的行,拿界面上的 scope 猜归属会删到同号的其他行。
     * 只有确实删掉了才重载 —— 删除被拒(行已不在、跨 Space)时刷新只会让用户
     * 看到节点闪一下又回来。
     */
    fun deleteNode(factId: Long, scope: String?, spaceId: String) {
        viewModelScope.launch {
            val deleted = resultOf { deleteFactScoped(factId, scope, spaceId) }.getOrNull() == true
            if (deleted) reloadCurrentScope(scope, spaceId) else failure(R.string.memory_remove_retry)
        }
    }

    /** 按事实行自身的作用域键删除;false = 没删。 */
    private suspend fun deleteFactScoped(factId: Long, scope: String?, spaceId: String): Boolean {
        val store = storeForScope(scope)
        val fact = store.getById(factId)
        return when {
            fact == null -> false
            fact.spaceId != spaceId -> false
            scope != null && fact.scope != scope -> false
            memoryUseCases != null -> {
                val key = MemoryScopeKey(assistantIdForScope(fact.scope), fact.scope, fact.spaceId)
                when (memoryUseCases.delete(DeleteMemoryRequest(key, factId))) {
                    is DeleteMemoryResult.Deleted -> true
                    is DeleteMemoryResult.Missing -> false
                    is DeleteMemoryResult.Rejected -> false
                }
            }
            else -> store.delete(factId, store.assistantId, fact.scope, fact.spaceId)
        }
    }

    /**
     * v2.6.11: 取事实全文。星座节点只带截断标题（[NODE_TITLE_MAX_LENGTH]），
     * 编辑前必须先拿全文，否则保存会把长事实永久写回成标题那几十个字。
     */
    fun loadFactContent(factId: Long, scope: String?, onLoaded: (String?) -> Unit) {
        viewModelScope.launch {
            val space = _state.value.spaceId
            val content = resultOf {
                storeForScope(scope).getById(factId)?.takeIf {
                    it.scope == (scope ?: "main") && it.spaceId == space
                }?.fact
            }.getOrNull()
            onLoaded(content)
        }
    }

    fun editNode(
        factId: Long,
        newContent: String,
        scope: String?,
        spaceId: String,
        expected: String? = null,
        onResult: (Boolean) -> Unit = {},
    ) {
        viewModelScope.launch {
            val saved = resultOf {
                val store = storeForScope(scope)
                val fact = store.getById(factId)
                if (fact == null || fact.spaceId != spaceId || (scope != null && fact.scope != scope)) return@resultOf false
                val current = fact.fact
                if (expected != null && current != expected) return@resultOf false
                // v2.6.11: 兜底护栏 —— 传入内容若正好是现存全文的截断标题，说明调用方
                // 拿的是显示用标题而不是全文，落库会把长事实截断，这里直接拒写。
                val looksTruncated =
                    current.length > NODE_TITLE_MAX_LENGTH &&
                        newContent == current.take(NODE_TITLE_MAX_LENGTH)
                val owner = MemoryScopeKey(assistantIdForScope(fact.scope), fact.scope, spaceId)
                if (looksTruncated) false else store.correctFact(factId, owner, current, newContent)
            }.onError { _, error ->
                Logger.w("MemoryGraphViewModel", "Could not correct graph memory", error)
            }.getOrNull() == true
            if (saved) reloadCurrentScope(scope, spaceId) else failure(R.string.memory_audit_save_failed)
            onResult(saved)
        }
    }

    fun togglePin(factId: Long, scope: String? = null, spaceId: String = "default") {
        viewModelScope.launch {
            val result = resultOf { withContext(Dispatchers.IO) { toggleFactPin(factId, scope, spaceId) } }.getOrNull()
            if (result !is FactPinResult.Changed) {
                failure(R.string.memory_pin_failed)
                return@launch
            }
            // 只有确实改了事实行才动 UI —— 先翻图标再写库,失败时用户会以为已置顶。
            if ((_state.value.scope == scope || _state.value.scope == null) && _state.value.spaceId == spaceId) {
                _state.value = _state.value.copy(
                    nodes = _state.value.nodes.map {
                        if (it.localId == factId && it.owner == scope) it.copy(isPinned = result.pinned) else it
                    },
                )
            }
        }
    }

    /**
     * 统一置顶切换:事实表 `pinned_at` 是唯一事实源。
     *
     * 行不属于当前 scope/Space 时直接拒绝 —— 同一 id 在别的库/别的 Space 下
     * 可能是另一条事实,拿裸 id 改置顶会改错行。
     */
    private suspend fun toggleFactPin(factId: Long, scope: String?, spaceId: String): FactPinResult {
        val store = storeForScope(scope)
        val fact = store.getById(factId)
        return when {
            fact == null -> FactPinResult.Missing
            fact.scope != (scope ?: "main") || fact.spaceId != spaceId -> {
                FactPinResult.Rejected("memory belongs to another space")
            }
            memoryUseCases != null -> memoryUseCases.toggleFactPinned(
                MemoryScopeKey(assistantIdForScope(fact.scope), fact.scope, fact.spaceId),
                factId,
            )
            else -> {
                val target = fact.pinnedAt == null
                if (store.setPinned(factId, target, fact.scope, fact.spaceId)) {
                    FactPinResult.Changed(target)
                } else {
                    FactPinResult.Missing
                }
            }
        }
    }

    /** 主助手在 assistantId 维度的名字是 "default",子助手用自己的 scope 名。 */
    private fun assistantIdForScope(scope: String): String = if (scope == "main") "default" else scope

    // ── 阶段 3: 关系操作 ──
    fun deleteEdge(edgeId: Long, scope: String?, spaceId: String) {
        viewModelScope.launch {
            val result = resultOf { linksForScope(scope).deleteOwned(edgeId, scope ?: "main", spaceId) }
            if (result.getOrNull() != 1) failure(R.string.memory_remove_retry)
            reloadCurrentScope(scope, spaceId)
        }
    }

    /**
     * v2.6.2（用户反馈）: 手动建立一条边（用户在星座页点两个节点连起来）。
     *
     * @param sourceFactId 起点事实
     * @param targetFactId 终点事实
     * @param relationType 关系类型（related_to / causes / part_of / contradicts）
     */
    fun addManualEdge(sourceFactId: Long, targetFactId: Long, relationType: String, scope: String?, spaceId: String) {
        if (sourceFactId == targetFactId) return
        viewModelScope.launch {
            val saved = resultOf<Unit> {
                val scopedLinks = linksForScope(scope)
                // 无向去重：已有同对边时跳过
                val existing = scopedLinks.listBySpaceAndScope(spaceId, scope ?: "main")
                val dup = existing.any {
                    (it.sourceFactId == sourceFactId && it.targetFactId == targetFactId) ||
                        (it.sourceFactId == targetFactId && it.targetFactId == sourceFactId)
                }
                if (dup) return@resultOf
                val scopedStore = storeForScope(scope)
                val src = scopedStore.getById(sourceFactId)
                val tgt = scopedStore.getById(targetFactId)
                val owner = scope ?: "main"
                check(
                    src != null && tgt != null && src.scope == owner && tgt.scope == owner &&
                        src.spaceId == spaceId && tgt.spaceId == spaceId,
                )

                scopedLinks.insert(
                    io.zer0.memory.ai.MemoryLinkEntity(
                        sourceFactId = sourceFactId,
                        targetFactId = targetFactId,
                        sourceTitle = src.fact.take(60),
                        targetTitle = tgt.fact.take(60),
                        linkType = relationType,
                        weight = 0.7f,
                        spaceId = spaceId,
                        scope = owner,
                        createdAt = java.time.Instant.now().toString(),
                    ),
                )
            }
            if (saved.isError) failure(R.string.memory_audit_save_failed)
            reloadCurrentScope(scope, spaceId)
        }
    }

    /**
     * v2.6.2（用户反馈）: 手动重建关联 —— 对当前 scope+space 的全部事实跑一次补边。
     * 供星座设置面板的“立即重建关联”按钮调用。
     */
    fun rebuildEdges(scope: String?, spaceId: String, enhance: Boolean = false) {
        viewModelScope.launch {
            val result = resultOf {
                withContext(Dispatchers.IO) {
                    for (owner in graphScopes(scope)) {
                        val store = storeForScope(owner)
                        val version = store.scopedMutationVersion(owner, spaceId)
                        val all = store.getByScopeAndSpace(owner, spaceId)
                        if (all.size < 2) continue
                        val dao = linksForScope(owner)
                        val allowed = { store.scopedMutationVersion(owner, spaceId) == version }
                        edgeBuilder?.buildEdges(
                            io.zer0.memory.ai.MemoryEdgeBuilder.BuildRequest(
                                newFacts = all, existingFacts = all, scope = owner, spaceId = spaceId,
                                semanticProvider = semanticProvider, llmEnhance = enhance,
                                assistantId = assistantIdForScope(owner), mayWrite = allowed,
                                commit = { edges ->
                                    store.runAuthorizedMutation(allowed) {
                                        dao.insertBatch(edges)
                                        true
                                    } == true
                                },
                            ),
                            targetDao = dao,
                        )
                    }
                }
            }
            if (result.isError) failure(R.string.memory_graph_load_failed)
            reloadCurrentScope(scope, spaceId)
        }
    }

    fun confirmEdge(edgeId: Long, scope: String? = null, spaceId: String = "default") {
        viewModelScope.launch {
            val result = resultOf {
                linksForScope(scope).strengthenOwned(edgeId, scope ?: "main", spaceId)
            }
            if (result.getOrNull() != 1) failure(R.string.memory_audit_save_failed)
            reloadCurrentScope(scope, spaceId)
        }
    }

    // ── 阶段 4: 聚类 ──
    private fun generateClusters(nodes: List<MemoryGraphNode>): List<MemoryGraphCluster> {
        // 第一版:按 category 分组,同组 >=2 个节点才成 cluster
        return nodes.groupBy { it.category }
            .filter { it.value.size >= 2 }
            .map { (category, groupNodes) ->
                MemoryGraphCluster(
                    id = "auto_$category",
                    name = category,
                    nodeIds = groupNodes.map { it.factId }.toSet(),
                )
            }
    }

    companion object {
        private const val MAX_NODES = 500
        private const val MAX_EDGES = 1000
        private const val NODE_TITLE_MAX_LENGTH = 24
    }
}

data class MemoryGraphNode(
    val factId: Long,
    val title: String,
    val category: String,
    val importance: Int,
    val confidence: Float,
    val isPinned: Boolean,
    val isExpired: Boolean,
    val localId: Long = factId,
    val owner: String = "main",
)

data class MemoryGraphEdge(
    val id: Long,
    val sourceFactId: Long,
    val targetFactId: Long,
    val relationType: String,
    val weight: Float,
    val sourceTitle: String,
    val targetTitle: String,
    val localId: Long = id,
    val owner: String = "main",
)

/**
 * 阶段 4: 记忆聚类(星座)。
 */
data class MemoryGraphCluster(
    val id: String,
    val name: String,
    val nodeIds: Set<Long>,
)
