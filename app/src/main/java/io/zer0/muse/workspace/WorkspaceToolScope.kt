package io.zer0.muse.workspace

internal object WorkspaceToolScope {
    // 这些入口直接使用宿主的文件权限，无法逐次校验工作区的目录作用域。
    private val unrestrictedTools = setOf(
        "terminal_exec",
        "terminal_job_start",
        "terminal_job_status",
        "terminal_job_list",
        "execute_shell",
        "termux_exec",
        "execute_node_script",
        "execute_python_script",
        "read_file",
        "write_file",
        "list_dir",
        "delete_file",
        "file_exists",
        "file_download",
        "read_public_file",
        "save_to_downloads",
        "list_public_files",
    )

    suspend fun refusal(toolName: String, sessionId: String?, bindings: WorkspaceSessionBindingStore): String? {
        if (toolName !in unrestrictedTools || sessionId.isNullOrBlank()) return null
        return refusalForBoundDirectory(toolName, bindings.allowedMountIds(sessionId) != null)
    }

    internal fun refusalForBoundDirectory(toolName: String, restricted: Boolean): String? =
        if (restricted && toolName in unrestrictedTools) {
            "此会话按目录授权，请使用工作区工具处理已授权的文件。"
        } else {
            null
        }

    /**
     * 任务声明的写入范围在当前目录授权下是否仍可用。
     *
     * 切目录/移除挂载之后，已排队任务不能静默落到旧项目或新项目上：
     * 声明的每条路径必须指向仍存在、未在移除、且当前会话仍可访问的挂载。
     * 返回 null 表示仍可用；否则为拒绝原因。
     */
    internal fun staleResourceScope(
        declaredScope: String,
        mounts: List<WorkspaceMount>,
        sessionScope: Set<String>?,
    ): String? {
        val declared = declaredScope.split(',', ';', '\n').map(String::trim).filter(String::isNotEmpty)
        if (declared.isEmpty()) return null
        val known = mounts.mapTo(mutableSetOf()) { it.id }
        for (raw in declared) {
            val explicit = raw.substringBefore(WorkspacePathParser.PREFIX_SEPARATOR, "")
            if (WorkspaceMount.isValidId(explicit) && explicit !in known) return "任务声明的目录已移除"
            val parsed = WorkspacePathParser.parse(raw, known)
            if (WorkspacePathParser.hasParentSegment(parsed.relative)) return "任务声明的目录范围无效"
            val mountId = parsed.mountId ?: WorkspacePathParser.DEFAULT_MOUNT_ID
            val mount = mounts.firstOrNull { it.id == mountId } ?: return "任务声明的目录已移除"
            if (mount.removalPending) return "任务声明的目录正在移除"
            if (sessionScope != null && mountId !in sessionScope) return "当前会话已不再包含任务声明的目录"
        }
        return null
    }
}
