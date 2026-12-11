package io.zer0.muse.tools

import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.muse.data.AgentTeam
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.transformer.stripThinkTags
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v1.200: Agent 自动路由。
 *
 * 当用户请求需要多 Agent 协作但未显式指定子助手时,
 * AgentRouter 根据任务文本 + 可用助手能力标签 + 团队配置,
 * 推荐最合适的助手或团队。
 *
 * 默认走规则路由:按关键词命中能力标签,匹配度最高的助手胜出。
 * v2.x: 新增 [routeWithLlm] —— 可选的 LLM 语义路由,在 [chatService] 非空时可用,
 * 由 [MultiAgentConfig.llmRoutingEnabled] 开关控制。LLM 路由失败时自动降级到规则路由。
 */
class AgentRouter(
    private val assistantRepository: AssistantRepository,
    private val settingsRepository: SettingsRepository,
    /** v2.x: 可选的 ChatService,非空时支持 [routeWithLlm] LLM 语义路由。 */
    private val chatService: ChatService? = null,
) {

    /**
     * 路由结果。
     *
     * @param targetType 目标类型("assistant" | "team" | null)
     * @param targetId 目标 assistantId 或 teamId
     * @param confidence 0..1 匹配置信度
     * @param reason 路由原因(供 LLM/用户理解)
     * @param source 路由来源:"rule"(规则路由) | "llm"(LLM 语义路由)
     */
    data class RouteResult(
        val targetType: String?,
        val targetId: String?,
        val targetName: String?,
        val confidence: Float,
        val reason: String,
        val source: String = "rule",
    ) {
        val isAvailable: Boolean get() = targetType != null && targetId != null
    }

    /**
     * 根据任务文本自动选择最佳 Agent/团队。
     *
     * @param task 用户任务描述
     * @param excludeAssistantId 排除的助手 id(通常是当前主助手,避免自委托)
     */
    suspend fun route(task: String, excludeAssistantId: String? = null): RouteResult {
        val assistants = assistantRepository.getAll()
        val teams = settingsRepository.multiAgentConfigCache.teams
        return withContext(Dispatchers.Default) { rank(task, assistants, teams, excludeAssistantId) }
    }

    /**
     * v2.x: LLM 语义路由(可选)。
     *
     * 当 [chatService] 非空时,把任务文本 + 可用助手/团队清单交给 LLM 判断,
     * LLM 只回复最合适的目标 ID。比规则路由更准,但多一次 LLM 调用开销。
     *
     * 降级策略(任何环节失败均回退 [route]):
     *  - [chatService] 为 null:直接走规则路由
     *  - LLM 调用异常:走规则路由
     *  - LLM 回复的 ID 无法匹配任何助手/团队:走规则路由
     *
     * @param task 用户任务描述
     * @param excludeAssistantId 排除的助手 id(通常是当前主助手,避免自委托)
     * @return 路由结果,[RouteResult.source] = "llm" 表示 LLM 路由命中,"rule" 表示降级回规则路由
     */
    suspend fun routeWithLlm(task: String, excludeAssistantId: String? = null): RouteResult {
        // chatService 未注入:无法走 LLM 路由,直接降级
        if (chatService == null) return route(task, excludeAssistantId)

        val assistants = assistantRepository.getAll()
            .filter { it.enabled && it.id != excludeAssistantId }
        val config = settingsRepository.multiAgentConfigCache
        val teams = eligibleTeams(config.teams, assistants)

        // 没有候选目标时直接走规则路由(route 内部会返回"无可委托目标")
        if (assistants.isEmpty() && teams.isEmpty()) {
            return route(task, excludeAssistantId)
        }

        // 构造助手/团队花名册,让 LLM 知道每个候选的 id 和能力描述
        val roster = buildString {
            append("可用助手:\n")
            assistants.forEach { a ->
                // 优先用 summary,为空时降级到 systemPrompt 前 80 字
                val desc = a.summary.ifBlank { a.systemPrompt.take(80) }
                appendLine("- ${a.id} | ${a.name}${if (desc.isBlank()) "" else ": $desc"}${capabilitySuffix(AgentCapability.fromEntity(a))}")
            }
            if (teams.isNotEmpty()) {
                append("\n可用团队:\n")
                teams.forEach { t ->
                    val capabilities = assistants.filter { it.id in t.memberIds }.flatMap(AgentCapability::fromEntity)
                    appendLine("- ${t.id} | ${t.name}${if (t.description.isBlank()) "" else ": ${t.description}"}${capabilitySuffix(capabilities)}")
                }
            }
        }

        val prompt = """
你是一个轻量路由器。只有当候选助手/团队明显比当前助手更合适时才选择它。
只输出一个候选 ID;如果没有明显匹配,输出 NONE。不要解释。

用户任务:
$task

$roster

候选 ID:
        """.trimIndent()

        return try {
            // v2.x: 轻量分类优先走辅助模型路由「小工具」档(留空回退主对话模型)
            val routed = runCatching {
                io.zer0.muse.data.routing.UtilityModelRouter(settingsRepository)
                    .resolve(io.zer0.muse.data.routing.UtilityTier.SMALL)
            }.getOrNull()
            val completion = withTimeoutOrNull(4_000L) {
                chatService.completeText(
                    messages = listOf(
                        UIMessage(role = MessageRole.SYSTEM, content = "只做轻量分类,只输出候选 ID 或 NONE,不要思考长文。"),
                        UIMessage(role = MessageRole.USER, content = prompt),
                    ),
                    model = routed?.second,
                    providerConfig = routed?.first,
                    temperature = 0f,
                    maxTokens = 64,
                    reasoningLevel = io.zer0.ai.core.ReasoningLevel.OFF,
                    mode = ChatRequestMode.UTILITY,
                    utilityPurpose = io.zer0.ai.core.UtilityPurpose.AGENT_ROUTER,
                )
            } ?: return route(task, excludeAssistantId)
            val id = stripThinkTags(completion.text)
                .trim()
                .lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                ?.removePrefix("`")
                ?.removeSuffix("`")
                ?.trim()
                .orEmpty()
            // 显式尊重 NONE：LLM 已判定当前助手即可处理，不再回退规则路由强选候补
            if (id.equals("NONE", ignoreCase = true)) {
                return RouteResult(
                    targetType = null,
                    targetId = null,
                    targetName = null,
                    confidence = 0f,
                    reason = "LLM 路由判定当前助手即可处理，无需委托其他助手或团队",
                    source = "llm",
                )
            }
            // 匹配助手
            val matchedAssistant = assistants.find { it.id == id }
            if (matchedAssistant != null) {
                RouteResult(
                    targetType = "assistant",
                    targetId = matchedAssistant.id,
                    targetName = matchedAssistant.name,
                    confidence = 0.8f,
                    reason = "LLM 路由命中助手「${matchedAssistant.name}」",
                    source = "llm",
                )
            } else {
                // 匹配团队
                val matchedTeam = teams.find { it.id == id }
                if (matchedTeam != null) {
                    RouteResult(
                        targetType = "team",
                        targetId = matchedTeam.id,
                        targetName = matchedTeam.name,
                        confidence = 0.8f,
                        reason = "LLM 路由命中团队「${matchedTeam.name}」",
                        source = "llm",
                    )
                } else {
                    // LLM 回复的 ID 无法匹配,降级规则路由
                    Logger.d("AgentRouter", "LLM 路由回复『$id』未匹配任何助手/团队,降级规则路由")
                    route(task, excludeAssistantId)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("AgentRouter", "LLM 路由异常,降级规则路由", e)
            route(task, excludeAssistantId)
        }
    }

    companion object {
        internal const val AUTO_DELEGATION_MIN_CONFIDENCE = 0.55f
        private const val CONFIDENCE_THRESHOLD = 0.35f

        internal fun rank(
            task: String,
            assistants: List<AssistantEntity>,
            teams: List<AgentTeam>,
            currentAssistantId: String? = null,
        ): RouteResult {
            val query = RoutingText(task)
            val enabled = assistants.filter(AssistantEntity::enabled)
            val allCaps = enabled.associateBy(AssistantEntity::id, AgentCapability::fromEntity)
            val customKeys = allCaps.values.asSequence().flatten().filter(AgentCapability::hasReadableLabel)
                .map(AgentCapability::key).filterNot { it in presetKeys }.distinct().filter(query::containsKey).toList()
            val required = KEYWORD_MAP.entries.filter { (_, aliases) -> aliases.any(query::contains) }
                .mapTo(mutableSetOf()) { (id, _) -> AgentCapability.key(id) }
            required.addAll(customKeys)

            fun assistantScore(assistant: AssistantEntity): Float {
                val nameScore = if (query.contains(assistant.name)) 0.8f else 0f
                val description = RoutingText(assistant.summary.ifBlank { assistant.systemPrompt })
                val descriptionScore = if (required.any(description::containsKey)) 0.2f else 0f
                return nameScore + coverage(allCaps[assistant.id].orEmpty(), required) + descriptionScore
            }

            val peers = enabled.filter { it.id != currentAssistantId }
            val selections = buildList {
                for (assistant in peers) {
                    add(RouteResult("assistant", assistant.id, assistant.name, assistantScore(assistant), "助手能力匹配"))
                }
                for (team in eligibleTeams(teams, peers)) {
                    val memberLabels = peers.filter { it.id in team.memberIds }.flatMap { allCaps[it.id].orEmpty() }
                    val nameScore = if (query.contains(team.name)) 0.6f else 0f
                    val description = RoutingText(team.description)
                    val descriptionScore = if (required.any(description::containsKey)) 0.3f else 0f
                    add(RouteResult("team", team.id, team.name, nameScore + coverage(memberLabels, required) + descriptionScore, "团队能力匹配"))
                }
            }
            val best = selections.maxByOrNull(RouteResult::confidence)
            if (best == null || best.confidence < CONFIDENCE_THRESHOLD) {
                return RouteResult(null, null, null, 0f, "未找到匹配的助手或团队")
            }
            val current = enabled.find { it.id == currentAssistantId }
            if (current != null && assistantScore(current) >= best.confidence) {
                return RouteResult(null, null, null, 0f, "当前助手已经匹配该任务")
            }
            return best.copy(confidence = best.confidence.coerceAtMost(1f))
        }

        private fun coverage(labels: List<String>, required: Set<String>): Float {
            if (required.isEmpty()) return 0f
            val capabilities = labels.filter(AgentCapability::hasReadableLabel).mapTo(mutableSetOf(), AgentCapability::key)
            val matched = required.count { it in capabilities }
            if (matched == 0) return 0f
            val extra = (capabilities - required).size.coerceAtMost(5)
            return (matched.toFloat() / required.size * 0.7f + matched * 0.25f - extra * 0.03f).coerceIn(0f, 1f)
        }

        private fun eligibleTeams(teams: List<AgentTeam>, assistants: List<AssistantEntity>): List<AgentTeam> {
            val ids = assistants.mapTo(mutableSetOf(), AssistantEntity::id)
            return teams.filter { team -> team.memberIds.any(ids::contains) }
        }

        private fun capabilitySuffix(labels: List<String>): String = AgentCapability.promptLabels(labels)
            .takeIf(String::isNotEmpty)?.let { " | 能力: $it" }.orEmpty()

        private class RoutingText(text: String) {
            private val haystack = AgentCapability.key(text)

            fun contains(term: String): Boolean = containsKey(AgentCapability.key(term))

            fun containsKey(term: String): Boolean {
                if (term.isEmpty()) return false
                var offset = haystack.indexOf(term)
                while (offset >= 0) {
                    val end = offset + term.length
                    val before = haystack.getOrNull(offset - 1)
                    val after = haystack.getOrNull(end)
                    if ((!term.first().isAsciiWordCharacter() || before?.isAsciiWordCharacter() != true) &&
                        (!term.last().isAsciiWordCharacter() || after?.isAsciiWordCharacter() != true)
                    ) return true
                    offset = haystack.indexOf(term, offset + 1)
                }
                return false
            }

            private fun Char.isAsciiWordCharacter(): Boolean = this in 'a'..'z' || this in '0'..'9'
        }

        private val presetKeys = AgentCapability.ALL_CAPABILITIES.mapTo(mutableSetOf(), AgentCapability::key)

        /** 能力 → 关键词映射。 */
        private val KEYWORD_MAP = mapOf(
            AgentCapability.CODE to listOf("代码", "编程", "program", "code", "debug", "bug", "kotlin", "java", "python", "js", "javascript", "ts", "typescript", "compose", "android"),
            AgentCapability.MATH to listOf("数学", "计算", "math", "calculate", "公式", "statistics", "概率", "代数", "微积分"),
            AgentCapability.RESEARCH to listOf("调研", "研究", "research", "搜索", "search", "调查", "分析", "竞品", "市场"),
            AgentCapability.WRITING to listOf("写作", "写文章", "write", "文案", "essay", "draft", "润色", "改写", "邮件", "report", "故事"),
            AgentCapability.CREATIVE to listOf("创意", "brainstorm", "idea", "创意", "灵感", "设计", "plot", "角色"),
            AgentCapability.TRANSLATION to listOf("翻译", "译成", "英译", "互译", "translate", "translation"),
            AgentCapability.REVIEW to listOf("审阅", "review", "检查", "校对", "critique", "评估", "评分"),
            AgentCapability.DATA to listOf("数据", "data", "csv", "json", "表格", "统计", "可视化", "chart", "分析"),
            AgentCapability.LEGAL to listOf("法律", "legal", "合同", "law", "条款", "合规"),
            AgentCapability.MEDICAL to listOf("医疗", "医学", "medical", "健康", "症状", "药", "诊断"),
            AgentCapability.FINANCE to listOf("金融", "财务", "finance", "投资", "股票", "基金", "理财", "预算"),
            AgentCapability.EDUCATION to listOf("教育", "学习", "teach", "tutorial", "解释", "课程", "知识点"),
            AgentCapability.IMAGE to listOf("图片", "图像", "image", "画图", "生成图", "插画", "photo", "dall"),
            AgentCapability.VIDEO to listOf("视频", "video", "生成视频", "剪辑", "动画"),
            AgentCapability.WEB_SEARCH to listOf("联网", "网上", "最新", "新闻", "web", "online", "资讯"),
            AgentCapability.MEMORY to listOf("记忆", "整理", "memory", "归档", "回顾", "总结"),
            AgentCapability.SCHEDULE to listOf("日程", "定时", "schedule", "提醒", "待办", "todo", "闹钟"),
            AgentCapability.KNOWLEDGE to listOf("知识库", "文档", "knowledge", "pdf", "笔记", "资料"),
            AgentCapability.CHAT to listOf("聊天", "闲聊", "chat", "对话", "谈心"),
            AgentCapability.REASONING to listOf("推理", "逻辑", "reasoning", "逻辑题", "证明", "推导"),
        )
    }
}
