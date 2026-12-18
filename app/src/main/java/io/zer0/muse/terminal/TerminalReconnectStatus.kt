package io.zer0.muse.terminal

/**
 * 观察端看到的终端状态。
 *
 * 离开查看、远端进程崩溃、输出被截断是三种不同情况，界面不应合并成同一句「已断开」。
 */
enum class TerminalObservationState {
    ATTACHED,
    DETACHED_RUNNING,
    OUTPUT_TRUNCATED,
    EXITED,
    CRASHED_UNKNOWN,
    STOPPED_BY_USER,
    START_FAILED,
}

/** 重连前的状态摘要：先确认进程与输出位置，再恢复输入权。 */
data class TerminalReconnectStatus(
    val observation: TerminalObservationState,
    val running: Boolean,
    val exitCode: Int?,
    val unreadBytes: Long,
    val truncated: Boolean,
    val lastOutputAt: Long,
    val detachedSince: Long,
) {
    /** 只有当前观察者 attach 后才允许输入；离开或退出后旧句柄不再写入。 */
    val acceptsInput: Boolean get() = observation == TerminalObservationState.ATTACHED && running
}

object TerminalReconnectSummary {
    fun from(
        state: TerminalSessionManager.State,
        snapshot: TerminalSnapshot?,
    ): TerminalReconnectStatus {
        val current = snapshot?.takeIf { it.generation == state.generation }
        val observation = when {
            !state.running && state.end == TerminalSessionManager.End.EXIT_UNKNOWN ->
                TerminalObservationState.CRASHED_UNKNOWN
            !state.running && state.end == TerminalSessionManager.End.STOPPED_BY_USER ->
                TerminalObservationState.STOPPED_BY_USER
            !state.running && state.end == TerminalSessionManager.End.START_FAILED ->
                TerminalObservationState.START_FAILED
            !state.running -> TerminalObservationState.EXITED
            current == null -> TerminalObservationState.DETACHED_RUNNING
            current.truncated -> TerminalObservationState.OUTPUT_TRUNCATED
            current.detachedSince > 0L -> TerminalObservationState.DETACHED_RUNNING
            else -> TerminalObservationState.ATTACHED
        }
        return TerminalReconnectStatus(
            observation = observation,
            running = state.running,
            exitCode = state.exitCode,
            unreadBytes = current?.unreadBytes ?: 0L,
            truncated = current?.truncated == true,
            lastOutputAt = maxOf(state.lastOutputAt, current?.lastOutputAt ?: 0L),
            detachedSince = current?.detachedSince ?: 0L,
        )
    }
}
