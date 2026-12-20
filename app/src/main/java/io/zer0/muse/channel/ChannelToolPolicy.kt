package io.zer0.muse.channel

import io.zer0.muse.data.assistant.DefaultAssistantTools
import io.zer0.muse.tools.ToolRiskLevel

/**
 * 渠道没有交互式审批链路:白名单损坏时 fail closed,且执行端只接受本轮实际暴露的非 HIGH 工具。
 */
internal fun parseChannelToolAllowlist(json: String): Set<String>? = DefaultAssistantTools.parseSelection(json)?.toSet()

internal fun mayExecuteChannelToolCall(toolName: String, offeredToolNames: Set<String>, risk: ToolRiskLevel): Boolean {
    return toolName in offeredToolNames && risk != ToolRiskLevel.HIGH
}
