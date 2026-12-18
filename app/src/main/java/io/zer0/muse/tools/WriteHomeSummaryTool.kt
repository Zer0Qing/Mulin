package io.zer0.muse.tools

import io.zer0.muse.data.DailyBriefingRecord
import io.zer0.muse.data.HomeSummaryRecord

internal object WriteHomeSummaryTool {
    const val NAME = "write_daily_summary"
    private const val MAX_LENGTH = 1200

    fun toolDef() = ToolRegistry.ToolDef(
        name = NAME,
        description = "在首页的助手留言/牵挂小笺卡片中写一段给用户的话。适合在用户提到重要事项（如考试、出行、状态）或值得回顾的进展时留下温暖简短的寄语。" +
            "可以在一天内分别写入多条。只写有真实依据的关心或进展，不写空洞寒暄、相伴天数或重复内容。" +
            "一条留言归当前执行的助手，工具调用后不会发送通知。",
        parameters = mapOf("summary" to "用用户的语言写一段可独立阅读的简洁总结（最多 $MAX_LENGTH 字符）。"),
        required = setOf("summary"),
        category = "built-in",
        riskLevel = ToolRiskLevel.NORMAL,
    )

    suspend fun execute(
        args: Map<String, String>,
        context: ToolExecutionContext,
        assistantName: suspend (String) -> String?,
        save: suspend (HomeSummaryRecord) -> Unit,
        now: () -> Long = System::currentTimeMillis,
    ): String {
        val text = args["summary"]?.trim().orEmpty()
        if (text.length !in 1..MAX_LENGTH) return "Error: 请提供 1 到 $MAX_LENGTH 字符的总结。"
        val owner = context.assistantId?.takeIf(String::isNotBlank)
        val turn = context.messageId ?: context.memoryUserMessageId ?: context.taskId
        if (context.isSubagentContext || owner == null || turn.isNullOrBlank()) {
            return "Error: 当前操作没有可验证的总结归属。"
        }
        val name = assistantName(owner) ?: return "Error: 所属助手不可用。"
        if (context.mayExecute?.invoke() == false) return "Error: 当前操作已取消。"
        // A replay of the same text in one turn reuses its record. Different text and turns can append freely.
        val id = DailyBriefingRecord.stableUuid("home-summary:$owner:${context.sessionId}:$turn:$text")
        save(HomeSummaryRecord(id, owner, name, now(), text, spaceId = context.spaceId))
        return "已保存到首页的每日总结。"
    }
}
