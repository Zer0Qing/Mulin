package io.zer0.muse.ui.artifact

import io.zer0.muse.data.artifact.ArtifactEntity

internal enum class ArtifactLibraryRemoval {
    REMOVED,
    MISSING,
    CHANGED,
}

/** The caller uses one transaction so the confirmed row cannot change between the read and delete. */
internal suspend fun removeConfirmedLibraryArtifact(
    expected: ArtifactEntity,
    getById: suspend (String) -> ArtifactEntity?,
    deleteById: suspend (String) -> Boolean,
): ArtifactLibraryRemoval {
    val current = getById(expected.id) ?: return ArtifactLibraryRemoval.MISSING
    if (current != expected) return ArtifactLibraryRemoval.CHANGED
    return if (deleteById(expected.id)) ArtifactLibraryRemoval.REMOVED else ArtifactLibraryRemoval.MISSING
}
