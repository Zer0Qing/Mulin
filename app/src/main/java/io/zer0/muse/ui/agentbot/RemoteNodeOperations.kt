package io.zer0.muse.ui.agentbot

import io.zer0.muse.computenode.ExecEvent
import io.zer0.muse.computenode.ExecStream
import io.zer0.muse.data.computenode.ComputeNodeStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

internal fun ComputeNodeSetupUiState.ownsRunningNode(id: String) = running && nodeId == id

internal fun ComputeNodeSetupUiState.afterNodeHealth(status: ComputeNodeStatus?, failure: String): ComputeNodeSetupUiState {
    val online = status == ComputeNodeStatus.ONLINE
    return copy(
        running = false,
        finished = online,
        totalPercent = if (online) 100 else totalPercent.coerceAtMost(99),
        message = "",
        error = if (online) "" else failure,
    )
}

/** 关闭面板只取消本地收集。迟到的 finally 不能结束下一次请求。 */
internal class RemotePanelRequest {
    private var job: Job? = null

    fun cancel() {
        val old = job
        job = null
        old?.cancel()
    }

    fun launch(scope: CoroutineScope, action: suspend RemotePanelRequest.() -> Unit) {
        cancel()
        val next = scope.launch(start = CoroutineStart.LAZY) { action() }
        job = next
        next.start()
    }

    suspend fun isCurrent(): Boolean = kotlin.coroutines.coroutineContext[Job] === job
}

internal suspend fun Flow<ExecEvent>.directoryEntries(): List<RemoteFileEntry>? {
    val output = StringBuilder()
    var exitCode: Int? = null
    collect { event ->
        when (event) {
            is ExecEvent.Output -> if (event.stream == ExecStream.STDOUT) output.append(event.text)
            is ExecEvent.Exit -> exitCode = event.exitCode
        }
    }
    if (exitCode != 0) return null
    return output.lineSequence()
        .filter { it.isNotBlank() }
        .map { RemoteFileEntry(name = it.removeSuffix("/"), isDirectory = it.endsWith("/")) }
        .sortedWith(compareByDescending<RemoteFileEntry> { it.isDirectory }.thenBy { it.name })
        .toList()
}
