package io.zer0.muse.runtime

/**
 * 升级、环境修复与进程清理的统一修复入口说明。
 *
 * 规则：按持久化安装操作的最后成功阶段（[RuntimeInstallOperation.phase] 可续装即还有未完成阶段），
 * 结合最近一次启动失败阶段与最近成功清单，给出下一步建议；诊断与清理不删除主会话。
 * 纯计算，不读盘、不改状态。
 */
enum class RuntimeRepairAction {
    RESUME_INSTALL,
    REPAIR_RUNTIME,
    RESTORE_LAST_GOOD,
    RECONNECT_EXTENSIONS,
    NONE,
}

data class RuntimeRepairGuide(
    val action: RuntimeRepairAction,
    /** 最近一次失败的阶段；无失败记录时为 null（未知）。 */
    val stage: StartupStage?,
)

object RuntimeRepairGuidePolicy {

    fun forState(
        state: RuntimeRecoveryState,
        operation: RuntimeInstallOperation? = null,
    ): RuntimeRepairGuide {
        val phase = operation?.phase
        if (phase != null && phase.canResume && phase != RuntimeInstallPhase.COMPLETED) {
            return RuntimeRepairGuide(RuntimeRepairAction.RESUME_INSTALL, state.lastFailure?.stage)
        }
        val stage = state.lastFailure?.stage
        if (stage != null) {
            return when (stage) {
                StartupStage.RUNTIME -> RuntimeRepairGuide(
                    if (state.lastGood != null) RuntimeRepairAction.RESTORE_LAST_GOOD
                    else RuntimeRepairAction.REPAIR_RUNTIME,
                    stage,
                )
                StartupStage.MCP, StartupStage.PLUGIN, StartupStage.SERVICE -> RuntimeRepairGuide(
                    if (state.lastGood != null) RuntimeRepairAction.RESTORE_LAST_GOOD
                    else RuntimeRepairAction.RECONNECT_EXTENSIONS,
                    stage,
                )
                StartupStage.OTHER -> RuntimeRepairGuide(
                    if (state.lastGood != null) RuntimeRepairAction.RESTORE_LAST_GOOD
                    else RuntimeRepairAction.NONE,
                    stage,
                )
            }
        }
        if (state.safeMode.active) {
            return RuntimeRepairGuide(
                if (state.lastGood != null) RuntimeRepairAction.RESTORE_LAST_GOOD
                else RuntimeRepairAction.REPAIR_RUNTIME,
                null,
            )
        }
        return RuntimeRepairGuide(RuntimeRepairAction.NONE, null)
    }
}
