package io.zer0.muse.workspace

import android.net.Uri
import io.zer0.common.Hashing

internal data class WorkspaceAudioSource(
    val path: String,
    val sessionId: String?,
    val uri: Uri,
    val identity: String,
) {
    companion object {
        fun from(media: WorkspaceManager.MediaTarget, path: String, sessionId: String? = null): WorkspaceAudioSource? {
            if (media.kind != WorkspaceFileKind.AUDIO) return null
            val uri = media.uri ?: return null
            val identity = Hashing.sha256Hex("$uri\n${media.sizeBytes}\n${media.lastModified}")
            return WorkspaceAudioSource(path, sessionId, uri, identity)
        }
    }
}
