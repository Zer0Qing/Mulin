package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.TerminalExecTool
import io.zer0.muse.tools.ToolResultJudge
import io.zer0.muse.tools.WorkspaceTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

internal object ForegroundToolReceipt {
    const val RETURNED = "RETURNED"
    const val SUBMITTED = "SUBMITTED"

    private val uncountedTools = setOf(
        AgentStreamCoordinator.TOOL_MISSION_STATUS,
        "terminal_job_status",
        "terminal_job_list",
        "current_status",
        "tool_status",
        "plan_update",
        "update_plan",
        "todo_write",
    )
    private val fileTargets = setOf(WorkspaceTool.NAME_READ, WorkspaceTool.NAME_WRITE, WorkspaceTool.NAME_EDIT)
    private val exitHeader = Regex("""^exit=(-?\d+)(?:\s|$)""")
    private val jobHeader = Regex("""^(?:已提交：)?job_id=[A-Za-z0-9_-]+(?:\s|$)""")
    private val publicFilename = Regex("""[\p{L}\p{N}][\p{L}\p{N} _.-]{0,59}""")
    private val sensitiveFilename = Regex("""(?i)(secret|token|password|passwd|credential|private[_ -]?key|\.pem$|\.key$|\.env$)""")

    fun counts(toolName: String): Boolean = toolName !in uncountedTools

    fun publicTarget(name: String, arguments: String, sourceUserText: String): String? {
        if (name !in fileTargets) return null
        val args = runCatching { Json.parseToJsonElement(arguments) }.getOrNull() as? JsonObject ?: return null
        val path = (args["path"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        val basename = path.substringAfterLast('/').substringAfterLast('\\')
        return basename.takeIf {
            publicFilename.matches(it) && !sensitiveFilename.containsMatchIn(it) &&
                AgentReplyCompletion.isSafeText(it) &&
                Regex("(?<![\\p{L}\\p{N}._-])${Regex.escape(it)}(?![\\p{L}\\p{N}._-])")
                    .containsMatchIn(sourceUserText)
        }
    }

    fun status(name: String, result: String): String {
        val text = result.trimStart()
        val detail = if (text.startsWith("Error:", ignoreCase = true)) text.substringAfter(':').trimStart() else text
        if (text.isBlank() || detail.startsWith("[结果未知]") || detail.startsWith("[中断]") ||
            detail.startsWith("[工具输出已截断")
        ) {
            return BotTaskStatus.UNKNOWN
        }
        if (detail.startsWith("[取消]") || detail.startsWith("[未派发]")) return StepExecutionStatus.CANCELLED
        if (!ToolResultJudge.isSuccess(text)) return StepExecutionStatus.FAILED

        if (name == TerminalExecTool.NAME) {
            val exit = exitHeader.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return BotTaskStatus.UNKNOWN
            return if (exit == 0) StepExecutionStatus.SUCCEEDED else StepExecutionStatus.FAILED
        }
        if (name == "terminal_job_start" && jobHeader.containsMatchIn(text)) return SUBMITTED
        if (text.startsWith("OK: 候选已暂存")) return RETURNED
        if (text.startsWith("OK:")) return StepExecutionStatus.SUCCEEDED
        if (text.startsWith('{') && text.length <= 8_192) {
            val fields = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject
            val flags = listOfNotNull(
                (fields?.get("ok") as? JsonPrimitive)?.booleanOrNull,
                (fields?.get("success") as? JsonPrimitive)?.booleanOrNull,
            )
            if (false in flags) return StepExecutionStatus.FAILED
            if (true in flags) return StepExecutionStatus.SUCCEEDED
        }
        return RETURNED
    }
}
