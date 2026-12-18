package io.zer0.muse.workspace

import kotlinx.serialization.Serializable

@Serializable
internal data class WorkspaceFileVersion(
    val mountId: String,
    val mountCreatedAt: Long,
    val path: String,
    val name: String,
    val mimeType: String,
    val bytes: Long,
    val modifiedAt: Long,
    val identity: String,
    val sha256: String,
)

@Serializable
internal data class WorkspaceFileAccess(
    val id: String,
    val file: WorkspaceFileVersion,
    val createdAt: Long,
    val expiresAt: Long? = null,
    val sessionId: String? = null,
    val revokedAt: Long? = null,
) {
    fun stateAt(now: Long): WorkspaceFileAccessState = when {
        sessionId == null -> WorkspaceFileAccessState.DENIED
        revokedAt != null -> WorkspaceFileAccessState.REVOKED
        now < createdAt || expiresAt == null || now >= expiresAt -> WorkspaceFileAccessState.EXPIRED
        else -> WorkspaceFileAccessState.ACTIVE
    }

    fun permits(candidate: WorkspaceFileVersion, now: Long): Boolean =
        stateAt(now) == WorkspaceFileAccessState.ACTIVE && file == candidate

    companion object {
        const val SCOPE_PREFIX = "@file/"
        const val HOUR_MS = 60L * 60L * 1000L
    }
}

internal enum class WorkspaceFileAccessState { ACTIVE, EXPIRED, DENIED, REVOKED }
