package io.zer0.muse.ui.screen

import io.zer0.common.Logger
import io.zer0.muse.workspace.WorkspaceManager
import io.zer0.muse.workspace.WorkspaceMount
import io.zer0.muse.workspace.WorkspacePathParser
import io.zer0.muse.workspace.artifactMoveIdentity
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_SEARCH_DIRECTORIES = 120
private const val MAX_SEARCH_FILES = 120
private const val MAX_SEARCH_ENTRIES = 12_000

internal data class WorkspaceSearchHit(
    val entry: WorkspaceManager.WorkspaceEntry,
    val mountIdentity: String,
    val sessionId: String?,
) {
    val id: String get() = entry.relativePath
}

internal data class WorkspaceSearchResults(
    val hits: List<WorkspaceSearchHit>,
    val partial: Boolean,
    val places: List<WorkspaceSearchPlace> = emptyList(),
)

/** 一个搜索来源（目录/设备）本次是否真的搜到，以及没搜到的原因。 */
internal enum class WorkspaceSearchPlaceState {
    SEARCHED,
    PARTIAL,
    REMOVAL_PENDING,
    NOT_AUTHORIZED,
    NOT_ACCESSIBLE,
}

internal data class WorkspaceSearchPlace(
    val mountId: String,
    val label: String,
    val state: WorkspaceSearchPlaceState,
    val hitCount: Int = 0,
)

private fun WorkspaceMount.canSearch() = canList && canRead && !removalPending

internal suspend fun searchWorkspaceFiles(
    manager: WorkspaceManager,
    sessionId: String?,
    query: String,
): WorkspaceSearchResults {
    if (query.isBlank()) return WorkspaceSearchResults(emptyList(), partial = false)
    val scopes = manager.sessionMountIds(sessionId)
    val mounts = manager.mounts()
        .filter { it.canSearch() && (scopes == null || it.id in scopes) }
        .associateBy(WorkspaceMount::id)
    val allowed = mounts.keys
    val pending = ArrayDeque<String>()
    mounts.values.forEach { mount -> pending.addLast(WorkspacePathParser.format(mount.id, "")) }
    val visited = mutableSetOf<String>()
    val hits = linkedMapOf<String, WorkspaceSearchHit>()
    val failedMounts = mutableSetOf<String>()
    // 根目录真正列成功的挂载；没走到根、或被目录/条目上限截断的挂载不能算「已搜完」。
    val searchedRoots = mutableSetOf<String>()
    var entryCount = 0
    var partial = false
    val truncatedMounts = mutableSetOf<String>()
    search@ while (pending.isNotEmpty() && visited.size < MAX_SEARCH_DIRECTORIES) {
        currentCoroutineContext().ensureActive()
        val directory = pending.removeFirst()
        if (!visited.add(directory)) continue
        when (val result = manager.listDir(directory, allowed)) {
            is WorkspaceManager.ListResult.Error -> {
                Logger.w("GlobalSearch", "Could not list an authorized workspace directory")
                partial = true
                failedMounts += directory.substringBefore(WorkspacePathParser.PREFIX_SEPARATOR)
            }
            is WorkspaceManager.ListResult.Success -> {
                searchedRoots += directory.substringBefore(WorkspacePathParser.PREFIX_SEPARATOR)
                for (entry in result.entries) {
                    currentCoroutineContext().ensureActive()
                    if (++entryCount > MAX_SEARCH_ENTRIES || hits.size == MAX_SEARCH_FILES) {
                        partial = true
                        truncatedMounts += directory.substringBefore(WorkspacePathParser.PREFIX_SEPARATOR)
                        break@search
                    }
                    val mount = mounts[entry.mountId] ?: continue
                    if (entry.isDirectory) {
                        val path = WorkspacePathParser.format(mount.id, entry.mountRelativePath)
                        if (path !in visited) pending.addLast(path)
                    } else if (ui106FindMatches(query, entry.name, entry.mountRelativePath)) {
                        hits[entry.relativePath] = WorkspaceSearchHit(entry, mount.artifactMoveIdentity(), sessionId)
                    }
                }
            }
        }
    }
    val pendingMounts = pending.mapTo(mutableSetOf()) { it.substringBefore(WorkspacePathParser.PREFIX_SEPARATOR) }
    val currentScopes = manager.sessionMountIds(sessionId)
    val currentMounts = manager.mounts()
    val searchableNow = currentMounts.filter(WorkspaceMount::canSearch).associateBy(WorkspaceMount::id)
    val currentHits = hits.values.filter { hit ->
        val id = hit.entry.mountId
        (currentScopes == null || id in currentScopes) && searchableNow[id]?.artifactMoveIdentity() == hit.mountIdentity
    }
    val places = currentMounts.map { mount ->
        val state = when {
            mount.removalPending -> WorkspaceSearchPlaceState.REMOVAL_PENDING
            currentScopes != null && mount.id !in currentScopes -> WorkspaceSearchPlaceState.NOT_AUTHORIZED
            !mount.canSearch() -> WorkspaceSearchPlaceState.NOT_ACCESSIBLE
            // 列目录失败、还有目录排队未搜、被上限截断或根本没走到根，都只能算部分搜到。
            mount.id in truncatedMounts ||
                mount.id in failedMounts || mount.id in pendingMounts || mount.id !in searchedRoots ->
                WorkspaceSearchPlaceState.PARTIAL
            else -> WorkspaceSearchPlaceState.SEARCHED
        }
        WorkspaceSearchPlace(
            mountId = mount.id,
            label = mount.label.ifBlank { mount.id },
            state = state,
            hitCount = currentHits.count { it.entry.mountId == mount.id },
        )
    }
    return WorkspaceSearchResults(currentHits, partial || pending.isNotEmpty(), places)
}

internal suspend fun WorkspaceManager.canOpenSearchFile(hit: WorkspaceSearchHit): Boolean {
    val saved = hit.entry
    val scope = sessionMountIds(hit.sessionId)
    if (scope != null && saved.mountId !in scope) return false
    val mount = findMount(saved.mountId) ?: return false
    if (!mount.canSearch() || mount.artifactMoveIdentity() != hit.mountIdentity) return false
    val parent = WorkspacePathParser.format(saved.mountId, saved.mountRelativePath.substringBeforeLast('/', ""))
    val contents = listDir(parent, setOf(saved.mountId))
    return when (contents) {
        is WorkspaceManager.ListResult.Error -> false
        is WorkspaceManager.ListResult.Success -> contents.entries.any { current ->
            !current.isDirectory && current.mountId == saved.mountId &&
                current.relativePath == saved.relativePath && current.identity == saved.identity &&
                current.lastModified == saved.lastModified && current.size == saved.size
        } && resolveExisting(saved.relativePath, sessionMountIds(hit.sessionId)) != null
    }
}
