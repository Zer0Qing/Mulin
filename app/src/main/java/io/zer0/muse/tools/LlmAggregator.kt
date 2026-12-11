package io.zer0.muse.tools

import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.TeamReviewTarget
import io.zer0.muse.transformer.stripThinkTags
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v1.201: LLM 综合评审聚合器。
 *
 * 把多个子 Agent 的结果交给一个独立 LLM 调用做综合评审,
 * 产出融合后的最终输出(标注冲突点 / 互补视角 / 综合答案)。
 *
 * - 通过 Koin 注入 [ChatService] 与 [SettingsRepository]
 * - 使用设置页同一份评审路由，未绑定时沿用当前主模型
 * - temperature=0.3(评审要稳定),maxTokens=2000
 * - 调用超时 30s,超时返回 null 让上游降级为 EXPERT_REVIEW
 * - 用 [resultOf]{} 包裹,正确重抛 CancellationException
 *
 * 该类是无状态 @Single,可被 [TeamWorkflowExecutor] / [SkillExecutor] 共享。
 */
class LlmAggregator(
    private val chatService: ChatService,
    private val settingsRepository: SettingsRepository,
) {

    /**
     * 对多 Agent 候选结果做综合评审,返回融合后的文本。
     *
     * @param candidates 候选结果列表(已过滤空内容,调用方负责)
     * @param question 原始任务/问题,作为评审上下文;null 视为 "未提供"
     * @return 融合后的最终输出文本;调用失败 / 超时 / 空响应返回 null,由上游降级处理
     */
    suspend fun review(candidates: List<AgentResultAggregator.Candidate>, question: String?): String? {
        if (candidates.isEmpty()) return null

        val prompt = buildReviewPrompt(candidates, question)
        val messages = listOf(
            UIMessage(role = MessageRole.SYSTEM, content = SYSTEM_PROMPT),
            UIMessage(role = MessageRole.USER, content = prompt),
        )
        return completeReview(messages)
    }

    internal suspend fun compareTeamReplies(
        replies: List<TeamReplyExcerpt>,
        goal: String,
        expectedTarget: TeamReviewTarget,
    ): TeamReplyComparison? {
        val bounded = replies.take(TeamReplyComparison.MAX_REPLIES)
        if (bounded.map(TeamReplyExcerpt::assistantId).distinct().size < 2) return null
        val messages = listOf(
            UIMessage(
                role = MessageRole.SYSTEM,
                content = """Compare the supplied team replies only. Write in the language of the task.
                    |Separate actual agreements, conflicting answers to the same question, and unverified claims.
                    |Different assignments do not imply a disagreement. Omit unsupported conclusions.
                    |Return only JSON with findings like:
                    |{"findings":[{"kind":"AGREEMENT","summary":"...","sources":[{"reply":1,"text":"exact quote"}]}]}
                    |Kinds: AGREEMENT, DISAGREEMENT, UNVERIFIED. Cite exact quotes copied from numbered replies.
                    |Agreements and disagreements require evidence from two distinct assistants.
                """.trimMargin(),
            ),
            UIMessage(role = MessageRole.USER, content = TeamReplyComparison.prompt(bounded, goal)),
        )
        return completeReview(messages, expectedTarget)?.let { TeamReplyComparison.decode(it, bounded) }
    }

    private suspend fun completeReview(messages: List<UIMessage>, expectedTarget: TeamReviewTarget? = null): String? {
        // H-LLM2: resultOf{} 包裹 suspend 调用,正确重抛 CancellationException;
        // withTimeoutOrNull 包裹整体执行,超时返回 null
        val completion = resultOf {
            withTimeoutOrNull(REVIEW_TIMEOUT_MS) {
                val settings = settingsRepository.teamReviewSettingsFlow.first()
                val target = settings.target ?: return@withTimeoutOrNull null
                if (!settings.enabled || (expectedTarget != null && !target.matchesDestination(expectedTarget))) {
                    return@withTimeoutOrNull null
                }
                chatService.completeText(
                    messages = messages,
                    model = target.model,
                    temperature = REVIEW_TEMPERATURE,
                    maxTokens = REVIEW_MAX_TOKENS,
                    providerConfig = target.provider,
                    reasoningLevel = ReasoningLevel.OFF,
                    mode = ChatRequestMode.UTILITY,
                    utilityPurpose = io.zer0.ai.core.UtilityPurpose.TOOL,
                )
            }
        }.onError { msg, t ->
            Logger.w("LlmAggregator", "review 调用异常: $msg", t)
        }.getOrNull() ?: return null

        val text = stripThinkTags(completion.text).trim()
        return text.ifBlank { null }
    }

    /** 构造评审 prompt(中文)。 */
    private fun buildReviewPrompt(candidates: List<AgentResultAggregator.Candidate>, question: String?): String {
        val candidatesBlock = candidates.mapIndexed { i, c ->
            val meta = buildString {
                append("来源: ${c.source}")
                c.confidence?.let { append(", 置信度: $it") }
            }
            "### 候选 ${i + 1} ($meta)\n${c.content}"
        }.joinToString("\n\n")

        return """
请综合以下多个助手对同一任务的回复，标注冲突点并产出最终融合输出。

## 原始任务
${question ?: "未提供"}

## 候选结果
$candidatesBlock

## 输出要求
1. 若有冲突,先列出冲突点(简洁)
2. 然后给出综合后的最终答案(不分段标题,直接内容)
3. 不要复述候选内容,要融合而不是拼接
4. 控制在 1500 字以内
        """.trimIndent()
    }

    companion object {
        private const val REVIEW_TIMEOUT_MS = 30_000L
        private const val REVIEW_TEMPERATURE = 0.3f
        private const val REVIEW_MAX_TOKENS = 2000

        private const val SYSTEM_PROMPT = "你是严谨的多 Agent 结果评审员,擅长融合不同视角、消解冲突、产出高质量综合答案。"
    }
}
