package io.zer0.muse.proactive

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.memory.fact.FactStore
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.proactive.PendingThoughtEntity
import io.zer0.muse.data.proactive.ProactiveOutcomeEntity
import io.zer0.muse.data.proactive.ThoughtDeriver
import kotlinx.coroutines.flow.first

/**
 * 收集一轮巡检需要的外部材料：助手、会话、最近对话、以及账本的新燃料。
 *
 * 单独成类是因为它全是「从别处取东西」，失败方式也一致 ——
 * 每一样都可能因为依赖还没就绪而拿不到，而拿不到时应当降级而不是让整轮崩掉。
 * 把它们跟判定/生成分开，能让「取数据」的容错策略集中在一处。
 */
class ProactiveContextLoader internal constructor(
    private val stores: ProactiveStores,
    private val runtime: ProactiveRuntime,
    private val sources: ProactiveSources,
    private val briefings: io.zer0.muse.data.BriefingConversations? = null,
) {

    private val picker = ProactiveSessionPicker(runtime)

    companion object {
        private const val TAG = "ProactiveContext"

        /**
         * 送进生成上下文的消息条数。
         *
         * 按「轮」算：一问一答算一轮，20 轮 = 40 条。原来的 12 条只够看六轮，
         * 昨天的「我去吃饭了」根本进不来，于是主动消息只能从更早的记忆里找话题，
         * 找出来的自然是几天前的陈事。
         */
        const val RECENT_MESSAGE_COUNT = 40

        /** 取最近几条主动消息做「别再说一遍」的提醒。 */
        const val RECENT_PROACTIVE_COUNT = 4

        /**
         * 送进生成上下文的字符总预算。
         *
         * 条数上限和单条截断都管不住总量：40 条 × 单条 600 字能撜到两万多字，
         * 全塞进提示词既费钱又会把真正重要的最后几句淡化。
         * 超出时从**最旧**的一条开始丢，最近几轮对话必须留住 ——
         * 主动消息接的是「刚才那句」，接不上就干脆别说。
         */
        const val CONTEXT_CHAR_BUDGET = 6000
    }

    /** 一轮巡检需要的会话侧材料。 */
    data class SessionContext(
        val sessionId: String,
        val recentMessages: List<UIMessage>,
        val lastUserMessageAt: Long,
        /**
         * 最近几条主动消息的正文。
         *
         * 防重复不能只靠「模型看得见历史」—— 主动消息发出去后如果用户没回，
         * 下次它自己就成了历史里的最后一条，模型反而最容易被它带跑。
         * 单独列出来并标明「这些已经说过了」，比指望它自己发现更可靠。
         */
        val recentProactiveTexts: List<String> = emptyList(),
    )

    /** An empty legacy preference means the built-in assistant. A scheduled reminder always has its own owner. */
    suspend fun loadAssistant(configuredId: String, scheduled: Boolean = false): AssistantEntity? {
        val id = if (scheduled) configuredId else reminderAssistantId(configuredId)
        if (id.isBlank()) return null
        return io.zer0.common.resultOf { runtime.assistants.getById(id) }
            .onError { _, error -> Logger.w(TAG, "Could not verify reminder sender", error) }
            .getOrNull()?.takeIf { it.enabled && it.id == id }
    }

    /**
     * 取最近对话与用户最后发言时间。
     *
     * 失败返回空上下文而不是 null：没有历史对话时仍然可以主动开口
     * （比如用户刚设置了一条提醒），不该因此整轮跳过。
     */
    suspend fun loadSessionContext(sessionId: String, assistantId: String = ""): SessionContext {
        val all = runCatching { runtime.sessions.observeMessages(sessionId).first() }
            .getOrDefault(emptyList())
            .let { runtime.sessions.historyForModel(sessionId, it) }
        // 工具消息不进上下文：主动消息要接的是「人说的话」，工具往返只是过程噪音。
        val recent = all
            .filter { it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT }
            .takeLast(RECENT_MESSAGE_COUNT)
        val budgeted = applyCharBudget(recent)
        val lastUserAt = budgeted.lastOrNull { it.role == MessageRole.USER }?.createdAt ?: 0L
        return SessionContext(sessionId, budgeted, lastUserAt, recentProactiveTexts(all, assistantId, sessionId))
    }

    /**
     * 按总字符预算裁掉最旧的素材。
     *
     * 从最新一条往回装，装不下就停：丢的永远是最旧的，不是最新的。
     * 最新一条无条件保留 —— 它一条就超预算时宁可略微超出，
     * 也不能让模型拿到一份「你们还没聊过什么」的空素材。
     */
    private fun applyCharBudget(messages: List<UIMessage>): List<UIMessage> {
        if (messages.isEmpty()) return messages
        var total = 0
        var keepFrom = messages.size
        for (index in messages.indices.reversed()) {
            val next = total + messages[index].content.length
            // keepFrom < messages.size 的意思是「最新一条已经装进去了」：
            // 只有它才算例外，其余消息一律按预算卡。
            if (next > CONTEXT_CHAR_BUDGET && keepFrom < messages.size) break
            total = next
            keepFrom = index
        }
        val kept = messages.subList(keepFrom, messages.size).toList()
        val dropped = messages.size - kept.size
        if (dropped > 0) {
            Logger.i(
                TAG,
                "素材总量超预算 | budget=${CONTEXT_CHAR_BUDGET}字 | 保留=${kept.size}条/${total}字 | " +
                    "丢弃=${dropped}条(最旧)",
            )
        } else {
            Logger.d(TAG, "素材总量 | budget=${CONTEXT_CHAR_BUDGET}字 | 保留=${kept.size}条/${total}字")
        }
        return kept
    }

    /**
     * 通过 outcome 里记的 messageId 反查最近几条主动消息的正文。
     *
     * 全部失败就返回空列表 —— 防重复是锦上添花，拿不到不该让整轮巡检停下。
     */
    private suspend fun recentProactiveTexts(
        allMessages: List<UIMessage>,
        assistantId: String,
        sessionId: String,
    ): List<String> {
        if (assistantId.isBlank()) return emptyList()
        return io.zer0.common.resultOf {
            val conversationMessages = allMessages.associateBy { it.id.toString() }
            stores.outcomes.getRecent(assistantId, RECENT_PROACTIVE_COUNT).asReversed().mapNotNull { outcome ->
                val id = outcome.messageId ?: return@mapNotNull null
                if (outcome.sessionId != sessionId) return@mapNotNull null
                conversationMessages[id]?.content ?: runtime.sessions.getProactiveInboxContent(assistantId, sessionId, id)
            }
        }.onError { _, cause ->
            Logger.w(TAG, "Could not load recent proactive delivery context", cause)
        }.getOrNull().orEmpty()
    }

    /** 主动消息会话的来源。排查「消息到底发去了哪个房间」时先看这个字段。 */
    enum class SessionSource(val wireName: String) {
        /** 该助手最近有用户发言的**普通**会话（不含 Agent Tab）。主动消息的首选落点。 */
        RECENT_ACTIVE("recent_active"),

        /** 退一步：最近有用户发言的会话，**包括** Agent Tab（用户只在 Agent 里聊过时）。 */
        RECENT_ANY("recent_any"),

        /** 用户当前正在看的会话(属于该助手)。 */
        VIEWED("viewed"),

        /** 复用该助手已有的 Agent 会话（不新建，避免每次兜底都多出一个空 Agent 页）。 */
        EXISTING_AGENT("existing_agent"),

        /** 兜底新建的 Agent 会话（该助手一个会话都没有时）。 */
        NEW_AGENT("new_agent"),
    }

    /** 一次落点选择的结果:写哪个会话、为什么选了它、它的最后活动时间。 */
    data class SessionPick(
        val sessionId: String,
        val source: SessionSource,
        val lastActivityAt: Long,
    )

    /**
     * 定位主动消息要写进哪个会话(只关心会话 id)。
     *
     * 具体策略在 [ProactiveSessionPicker]（谁优先、静音怎么跳过、什么时候才新建 Agent 页）；
     * 这里只保留对外入口，类型 `SessionPick` / `SessionSource` 也仍声明在本类里 ——
     * 它们是对外契约，挪走会波及 `ProactiveManualTestRoute` 与多处测试。
     */
    suspend fun resolveSession(assistant: AssistantEntity): String? = picker.resolveSessionPick(assistant)?.sessionId

    /** 同上，但返回选中原因（日志与「消息到底发去了哪个房间」的排查靠它）。 */
    suspend fun resolveSessionPick(assistant: AssistantEntity): SessionPick? = picker.resolveSessionPick(assistant)

    /** 手动「测试发送」走的路由：诊断路径，不允许借用普通任务会话。 */
    suspend fun resolveManualTestRoute(assistant: AssistantEntity): SessionPick? = picker.resolveManualTestRoute(assistant)

    /** 最近一条主动消息的发出时间，用于抑制连发。 */
    suspend fun lastSentAt(assistantId: String): Long = runCatching {
        stores.outcomes.getRecent(assistantId, 1).firstOrNull()?.sentAt ?: 0L
    }.getOrDefault(0L)

    /** 找某会话里还在等反应的主动消息。 */
    suspend fun findPendingOutcome(sessionId: String): ProactiveOutcomeEntity? = stores.outcomes.findPendingInSession(sessionId)

    /**
     * 从记忆与里程碑推导新牵挂。
     *
     * 失败不抛：推导只是「补充燃料」，坏了不该让整轮巡检不跑。
     *
     * v17: 已出场(分数低于衰减阈值)的记忆不参与推导 —— 这里推导出来的牵挂会变成
     * 主动消息的上下文,让出场的记忆从这道口子进去等于出场没做。
     */
    internal data class MemorySelection(
        val assistant: AssistantEntity,
        val sessionId: String,
        val spaceId: String,
        val ticket: io.zer0.memory.runtime.ConversationMemoryAuthorization.Ticket?,
        val revisions: Map<io.zer0.memory.runtime.MemoryScopeKey, Long>,
        val authorizedSince: Long,
    ) {
        fun isAuthorized(): Boolean = ticket?.isCurrent() == true
    }

    internal suspend fun selectMemory(assistant: AssistantEntity, sessionId: String): MemorySelection {
        val ticket = io.zer0.memory.runtime.ConversationMemoryAuthorization.capture(assistant.id, sessionId)
        val spaceId = runtime.settings.currentSpaceIdFlow.first().ifBlank { "default" }
        val session = runtime.sessions.getSessionById(sessionId)
        val allowed = ticket?.takeIf {
            runtime.settings.memoryEnabledFlow.first() && assistant.memoryEnabled &&
                session?.ignoreMemory == false && session.deletedAt == null && it.isCurrent()
        }
        val keys = if (allowed != null) {
            buildList {
                if (assistant.id != "default") add(io.zer0.memory.runtime.MemoryScopeKey(assistant.id, assistant.id, spaceId))
                if (assistant.useGlobalMemory) add(io.zer0.memory.runtime.MemoryScopeKey("default", "main", spaceId))
            }
        } else {
            emptyList()
        }
        val revisions = keys.associateWith { store(it).scopedMutationVersion(it.scope, it.spaceId) }
        val authorizedSince = maxOf(
            runtime.settings.memoryPolicyChangedAtFlow.first(),
            assistant.memoryPolicyChangedAt,
            session?.memoryPolicyChangedAt ?: 0L,
        )
        return MemorySelection(assistant, sessionId, spaceId, allowed, revisions, authorizedSince)
    }

    private fun store(scope: io.zer0.memory.runtime.MemoryScopeKey): FactStore =
        sources.factDbProvider?.getFactStore(scope.assistantId) ?: sources.factStore

    internal fun isMemoryCurrent(selection: MemorySelection): Boolean =
        selection.isAuthorized() && selection.revisions.all { (key, version) ->
            store(key).scopedMutationVersion(key.scope, key.spaceId) == version
        }

    internal suspend fun canUseThought(thought: PendingThoughtEntity, selection: MemorySelection): Boolean {
        if (io.zer0.muse.data.milestone.CompanionshipMilestones.isRetired(thought)) return false
        val ref = thought.sourceRef.orEmpty()
        if (io.zer0.muse.data.proactive.FollowUpEvidence.isPresent(ref)) {
            val evidence = io.zer0.muse.data.proactive.FollowUpEvidence.fromSourceRef(ref) ?: return false
            return isMemoryCurrent(selection) && thought.assistantId == selection.assistant.id &&
                runtime.settings.dailyBriefingsFlow.first().none { it.slotKey != null && it.followUpId == thought.id } &&
                briefings?.sourceExcerpt(evidence.source, thought.assistantId, selection.spaceId) != null
        }
        val summary = ref.startsWith("summary:") || ref.startsWith("summary2:")
        val generatedTurn = ref.startsWith("turn:turn_") || ref.startsWith("turn2:")
        if (thought.sourceEnum() != io.zer0.muse.data.proactive.ThoughtSource.MEMORY && !generatedTurn) return true
        if (!isMemoryCurrent(selection) || thought.createdAt <= selection.authorizedSince) return false
        if (summary || generatedTurn) {
            val legacy = !ref.startsWith("summary2:") && !ref.startsWith("turn2:")
            if (legacy && generatedTurn) return false
            val fields = ref.split(':')
            val spaceId = if (legacy) "default" else fields.getOrNull(1)
            val sessionId = fields.getOrNull(if (legacy) 1 else 2) ?: return false
            if (spaceId != selection.spaceId || sessionId != selection.sessionId) return false
            return selection.revisions.keys.all { key ->
                store(key).latestScopedDeletion(key.scope, key.spaceId)?.let {
                    java.time.Instant.parse(it).toEpochMilli() < thought.createdAt
                } ?: true
            }
        }
        return selection.revisions.keys.any { key ->
            store(key).getByScopeAndSpace(key.scope, key.spaceId, includeSuppressed = false).any { fact ->
                ref == reference(key, fact) ||
                    (
                        key.assistantId == "default" && key.spaceId == "default" &&
                            ref == "fact_${fact.id}" && thought.seed == fact.fact.trim().take(200)
                        )
            }
        }
    }

    private fun reference(scope: io.zer0.memory.runtime.MemoryScopeKey, fact: FactStore.Fact): String =
        "fact2:" + io.zer0.common.Hashing.sha256Hex("${scope.assistantId}\n${scope.scope}\n${scope.spaceId}\n${fact.id}\n${fact.fact}\n${fact.time}")

    internal suspend fun deriveThoughts(assistantId: String, now: Long, selection: MemorySelection?) {
        runCatching {
            val tracked = stores.thoughts.getOpenSourceRefs(assistantId)
            val fromFacts = if (selection != null && isMemoryCurrent(selection)) {
                selection.revisions.keys.flatMap { key ->
                    val facts = store(key).getByScopeAndSpace(key.scope, key.spaceId, includeSuppressed = false)
                    ThoughtDeriver.fromFacts(facts, assistantId, now, tracked) { fact -> reference(key, fact) }
                }
            } else {
                emptyList()
            }
            if (selection != null && isMemoryCurrent(selection)) fromFacts.forEach { stores.thoughts.note(it) }

            val milestones = runCatching { sources.milestoneDao.getAll() }.getOrDefault(emptyList())
                .filterNot { it.type == "auto" && io.zer0.muse.data.milestone.CompanionshipMilestones.isCondition(it.conditionType) }
                .map {
                    ThoughtDeriver.MilestoneRecord(
                        id = it.id,
                        title = it.title,
                        message = it.message,
                        createdAt = it.createdAt,
                        dismissedAt = it.dismissedAt,
                    )
                }
            ThoughtDeriver.fromMilestones(milestones, assistantId, now, tracked)
                .forEach { stores.thoughts.note(it) }

            if (fromFacts.isNotEmpty()) {
                Logger.i(TAG, "从记忆推导出 ${fromFacts.size} 条新牵挂")
            }
        }.onFailure { e ->
            Logger.w(TAG, "牵挂推导失败（不影响巡检）: ${e.message}")
        }
    }
}
