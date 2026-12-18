package io.zer0.muse.workspace

import kotlinx.serialization.Serializable

@Serializable
internal data class WorkspaceDefaultDirectory(
    val assistantCreatedAt: Long,
    val mountId: String,
    val mountIdentity: String,
    val label: String,
) {
    fun isAvailable(mount: WorkspaceMount?): Boolean =
        mount != null && mount.id == mountId && !mount.removalPending && mount.canList &&
            mount.canRead && mount.artifactMoveIdentity() == mountIdentity
}

internal data class SessionWorkspaceDirectory(
    val allowed: Set<String>?,
    val directory: WorkspaceDefaultDirectory?,
) {
    fun currentScope(mount: WorkspaceMount?): Set<String>? {
        val pinned = directory ?: return allowed
        if (!pinned.isAvailable(mount) || allowed?.contains(pinned.mountId) != true) return emptySet()
        return allowed
    }

    fun toolPath(path: String): String {
        val pinned = directory ?: return path
        val trimmed = path.trim()
        // 已带挂载前缀的路径保留原样，交给现有授权检查。
        if (':' in trimmed) return path
        return WorkspacePathParser.format(pinned.mountId, trimmed)
    }
}

internal data class AssistantWorkspaceDirectoryOptions(
    val selected: WorkspaceDefaultDirectory?,
    val mounts: List<WorkspaceMount>,
) {
    val available: Boolean get() {
        val directory = selected ?: return true
        return directory.isAvailable(mounts.firstOrNull { it.id == directory.mountId })
    }
}
