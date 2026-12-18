package io.zer0.muse.data.agentbot

import io.zer0.common.Hashing
import io.zer0.muse.workspace.WorkspaceFileSnapshot
import kotlinx.serialization.Serializable

@Serializable
data class WorkspaceCandidateOwner(
    val taskId: String,
    val botId: String,
    val sessionId: String,
    val runId: String,
    val revision: Int,
    val resourceScope: String,
    val permissionScopeId: String,
) {
    internal fun matches(task: BotTaskEntity, latest: TaskRunEntity): Boolean =
        task.taskId == taskId && task.botId == botId && task.originSessionId == sessionId &&
            task.revision == revision && latest.taskId == taskId && latest.runId == runId &&
            latest.taskRevision == revision && task.resourceScope == resourceScope &&
            task.permissionScopeId == permissionScopeId
}

@Serializable
data class WorkspaceCandidateReceipt(
    val owner: WorkspaceCandidateOwner,
    val state: WorkspaceCandidateSaveState,
    val selectedDevice: TaskDeviceChoice? = null,
    val attempt: Int? = null,
) {
    // 已定位的文件可能早已存在，只有此次保存的核验结果才能声明写入地。
    val actualDevice: TaskDeviceChoice?
        get() = TaskDeviceChoice.phone.takeIf {
            state is WorkspaceCandidateSaveState.Verified && state.target.sourceDevice == "local"
        }
}

@Serializable
sealed interface WorkspaceCandidateSaveState {
    @Serializable
    data class Conflict(val observed: WorkspaceFileSnapshot) : WorkspaceCandidateSaveState

    @Serializable
    data class CopyOnly(val observed: WorkspaceFileSnapshot) : WorkspaceCandidateSaveState

    @Serializable
    data class CheckRequired(val target: WorkspaceFileSnapshot, val copy: Boolean) : WorkspaceCandidateSaveState

    @Serializable
    data class Verified(val target: WorkspaceFileSnapshot, val copy: Boolean) : WorkspaceCandidateSaveState

    @Serializable
    data class Located(val target: WorkspaceFileSnapshot) : WorkspaceCandidateSaveState

    @Serializable
    data object CheckedNotSaved : WorkspaceCandidateSaveState

    @Serializable
    data object Refused : WorkspaceCandidateSaveState
}

internal fun WorkspaceCandidateSaveState.copySource(): WorkspaceFileSnapshot? = when (this) {
    is WorkspaceCandidateSaveState.Conflict -> observed
    is WorkspaceCandidateSaveState.CopyOnly -> observed
    is WorkspaceCandidateSaveState.CheckRequired,
    is WorkspaceCandidateSaveState.Verified,
    is WorkspaceCandidateSaveState.Located,
    WorkspaceCandidateSaveState.CheckedNotSaved,
    WorkspaceCandidateSaveState.Refused,
    -> null
}

internal fun workspaceCandidateCopyPath(path: String, stagedId: String): String {
    val name = path.substringAfterLast('/')
    val parent = path.dropLast(name.length)
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    val stem = name.substring(0, dot).take(100)
    val extension = name.substring(dot).takeIf { it.length <= 20 }.orEmpty()
    val suffix = Hashing.sha256Hex(stagedId.encodeToByteArray()).take(12)
    return "$parent$stem (copy-$suffix)$extension"
}
