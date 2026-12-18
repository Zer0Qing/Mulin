package io.zer0.muse.tools

/**
 * 工具输出（过程记录）清理的安全边界。
 *
 * 只删除本应用生成的 `tool_output_<调用id>_<时间戳>.txt`，且必须同时满足：
 *  - 当前没有进行中的生成/任务（[activeTasks] > 0 时整轮跳过）；
 *  - 不属于仍在运行的调用（[runningToolCallIds]）；
 *  - 不是已交付文件（[deliveredNames]）；
 *  - 超过保留期。未知命名文件一律不动（不碰用户/主会话文件）。
 */
internal data class ToolOutputFile(val name: String, val lastModified: Long)

internal data class ToolOutputCleanupPlan(
    val delete: List<String>,
    val skippedActiveTasks: Boolean = false,
    val skippedDelivered: List<String> = emptyList(),
    val skippedRunning: List<String> = emptyList(),
    val skippedRecent: List<String> = emptyList(),
    val skippedUnknown: List<String> = emptyList(),
) {
    val hasWork: Boolean get() = delete.isNotEmpty()
}

private val OWNED_TOOL_OUTPUT_NAME = Regex("^tool_output_.+_\\d+\\.txt$")

internal fun planToolOutputCleanup(
    files: List<ToolOutputFile>,
    nowMs: Long,
    retentionMs: Long,
    activeTasks: Int = 0,
    runningToolCallIds: Set<String> = emptySet(),
    deliveredNames: Set<String> = emptySet(),
): ToolOutputCleanupPlan {
    if (activeTasks > 0) {
        return ToolOutputCleanupPlan(delete = emptyList(), skippedActiveTasks = true)
    }
    val cutoff = nowMs - retentionMs
    val delete = mutableListOf<String>()
    val delivered = mutableListOf<String>()
    val running = mutableListOf<String>()
    val recent = mutableListOf<String>()
    val unknown = mutableListOf<String>()
    files.forEach { file ->
        when {
            !OWNED_TOOL_OUTPUT_NAME.matches(file.name) -> unknown += file.name
            file.name in deliveredNames -> delivered += file.name
            runningToolCallIds.any { id -> file.name.startsWith("tool_output_${id}_") } -> running += file.name
            file.lastModified <= 0L || file.lastModified >= cutoff -> recent += file.name
            else -> delete += file.name
        }
    }
    return ToolOutputCleanupPlan(
        delete = delete,
        skippedDelivered = delivered,
        skippedRunning = running,
        skippedRecent = recent,
        skippedUnknown = unknown,
    )
}
