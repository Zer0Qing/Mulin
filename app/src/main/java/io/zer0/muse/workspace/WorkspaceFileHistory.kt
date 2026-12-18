package io.zer0.muse.workspace

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

@Serializable
internal data class WorkspaceHistoryOwner(
    val sessionId: String,
    val assistantId: String,
    val sessionCreatedAt: Long = 0L,
)

@Serializable
internal data class WorkspaceTextRevision(
    val id: String,
    val owner: WorkspaceHistoryOwner,
    val rootIdentity: String,
    val written: WorkspaceFileSnapshot,
    val atEpochMs: Long,
    val before: String?,
    val beforeDigest: String?,
    val after: String,
    val restoredFrom: String? = null,
) {
    fun content(point: WorkspaceHistoryPoint): String? = when (point) {
        WorkspaceHistoryPoint.BEFORE -> before
        WorkspaceHistoryPoint.AFTER -> after
    }

    fun editDiff(): UnifiedDiffSummary = UnifiedLineDiff.compute(before, after, written.path)
}

internal enum class WorkspaceHistoryPoint { BEFORE, AFTER }

internal enum class WorkspaceHistoryState { CURRENT, CHANGED, MISSING, UNAVAILABLE }

internal data class WorkspaceHistoryPreview(
    val revisionId: String,
    val path: String,
    val point: WorkspaceHistoryPoint,
    val headId: String,
    val expected: WorkspaceFileSnapshot?,
    val state: WorkspaceHistoryState,
    val diff: UnifiedDiffSummary,
    val hasChange: Boolean,
    val writable: Boolean,
) {
    val canRestore: Boolean get() = writable && state == WorkspaceHistoryState.CURRENT && hasChange
    val canSaveCopy: Boolean get() = writable && expected != null && state != WorkspaceHistoryState.CURRENT
}

internal fun previewHistoryPoint(
    revision: WorkspaceTextRevision,
    head: WorkspaceTextRevision,
    point: WorkspaceHistoryPoint,
    current: PreviewSnapshotResult,
    writable: Boolean = true,
): WorkspaceHistoryPreview? {
    val desired = revision.content(point) ?: return null
    val captured = current as? PreviewSnapshotResult.Captured
    val expected = captured?.snapshot
    val original = captured?.contentBytes?.let(::historyText)
    val state = when {
        expected == null -> WorkspaceHistoryState.UNAVAILABLE
        !expected.exists -> WorkspaceHistoryState.MISSING
        original == null -> WorkspaceHistoryState.UNAVAILABLE
        head.owner == revision.owner && head.written.matchesExpectedState(expected) -> WorkspaceHistoryState.CURRENT
        else -> WorkspaceHistoryState.CHANGED
    }
    val impact = UnifiedLineDiff.compute(
        if (state == WorkspaceHistoryState.MISSING) "" else original, desired, revision.written.path,
    )
    return WorkspaceHistoryPreview(
        revision.id, revision.written.path, point, head.id,
        expected?.takeIf { state != WorkspaceHistoryState.UNAVAILABLE },
        state, impact, original != desired, writable,
    )
}

internal fun WorkspaceHistoryPreview.matchesCurrent(current: WorkspaceHistoryPreview): Boolean =
    revisionId == current.revisionId && path == current.path && point == current.point &&
        headId == current.headId && state == current.state && writable == current.writable && expected != null &&
        current.expected?.let { expected.resourceId == it.resourceId && expected.matchesExpectedState(it) } == true

internal class WorkspaceFileHistory(private val file: File) {
    fun list(resourceId: String, path: String, rootIdentity: String = resourceId): List<WorkspaceTextRevision> = synchronized(lock) {
        readOrEmpty().filter {
            it.written.resourceId == resourceId && it.written.path == path && it.rootIdentity == rootIdentity
        }
    }

    fun find(id: String, path: String): WorkspaceTextRevision? = synchronized(lock) {
        readOrEmpty().firstOrNull { it.id == id && it.written.path == path }
    }

    fun record(
        revision: FileEditRevision, verified: WorkspaceFileSnapshot, owner: WorkspaceHistoryOwner,
        rootIdentity: String = verified.resourceId,
    ) {
        if (!verified.exists || verified.sourceDevice != "local" || verified.resourceId != revision.resourceId ||
            verified.path != revision.path || verified.contentSha256 != revision.afterSha256 ||
            verified.sizeBytes != revision.afterBytes.size.toLong() || revision.beforeSha256 == revision.afterSha256
        ) return
        val after = historyText(revision.afterBytes) ?: return
        val beforeBytes = revision.beforeBytes
        val before = if (beforeBytes != null) historyText(beforeBytes) ?: return else null
        val item = WorkspaceTextRevision(
            id = revision.revisionId,
            owner = owner,
            rootIdentity = rootIdentity,
            written = verified.copy(ownerAssistantId = owner.assistantId),
            atEpochMs = revision.recordedAtEpochMs,
            before = before,
            beforeDigest = revision.beforeSha256,
            after = after,
            restoredFrom = revision.restoredFromRevisionId,
        )
        synchronized(lock) {
            historyIo {
                val previous = load()
                if (previous.any { it.id == item.id }) return@historyIo
                val perFile = mutableMapOf<Triple<String, String, String>, Int>()
                var total = 0L
                val retained = (listOf(item) + previous).filter { entry ->
                    val key = Triple(entry.written.resourceId, entry.written.path, entry.rootIdentity)
                    val count = perFile.getOrDefault(key, 0)
                    val size = (entry.after.length.toLong() + (entry.before?.length ?: 0)) * 3
                    if (count >= MAX_REVISIONS_PER_FILE || total + size > MAX_TEXT_BUDGET) {
                        false
                    } else {
                        total += size
                        perFile[key] = count + 1
                        true
                    }
                }.take(MAX_ENTRIES)
                save(retained)
            }
        }
    }

    fun clear(
        resourceId: String, path: String, owners: Set<WorkspaceHistoryOwner>, rootIdentity: String = resourceId,
    ): Boolean = synchronized(lock) {
        historyIo {
            val kept = load().filterNot {
                it.written.resourceId == resourceId && it.written.path == path &&
                    it.rootIdentity == rootIdentity && it.owner in owners
            }
            save(kept)
            true
        } ?: false
    }

    private fun load(): List<WorkspaceTextRevision> {
        if (!file.exists()) return emptyList()
        check(file.length() in 1..MAX_FILE_BYTES) { "Invalid history file size" }
        val state = AppJson.decodeFromString(HistoryState.serializer(), file.readText())
        check(state.entries.size <= MAX_ENTRIES)
        return state.entries.filter(::intact)
    }

    private fun intact(entry: WorkspaceTextRevision): Boolean {
        val after = entry.after.toByteArray(Charsets.UTF_8)
        val before = entry.before?.toByteArray(Charsets.UTF_8)
        return entry.written.exists && entry.written.sourceDevice == "local" &&
            entry.written.ownerAssistantId == entry.owner.assistantId &&
            historyText(after) != null && after.size.toLong() == entry.written.sizeBytes &&
            computeWorkspaceSha256Hex(after) == entry.written.contentSha256 &&
            (before == null || historyText(before) != null) &&
            before?.let(::computeWorkspaceSha256Hex) == entry.beforeDigest
    }

    private fun save(entries: List<WorkspaceTextRevision>) {
        val encoded = AppJson.encodeToString(HistoryState.serializer(), HistoryState(entries))
        check(encoded.toByteArray(Charsets.UTF_8).size.toLong() <= MAX_FILE_BYTES)
        AtomicFileStore.writeText(file, encoded)
    }

    private fun readOrEmpty(): List<WorkspaceTextRevision> = historyIo(::load).orEmpty()

    private fun <T> historyIo(block: () -> T): T? = try {
        block()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("WorkspaceFileHistory", "无法访问文件版本历史", error)
        null
    }

    @Serializable
    private data class HistoryState(val entries: List<WorkspaceTextRevision>)

    private companion object {
        val lock = Any()
        const val MAX_REVISIONS_PER_FILE = 8
        const val MAX_ENTRIES = 48
        const val MAX_TEXT_BUDGET = 4L * 1024 * 1024
        const val MAX_FILE_BYTES = 10L * 1024 * 1024
    }
}

internal const val MAX_WORKSPACE_HISTORY_TEXT = 256 * 1024

private fun historyText(bytes: ByteArray): String? {
    if (bytes.size > MAX_WORKSPACE_HISTORY_TEXT || 0.toByte() in bytes) return null
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        // 可预览的二进制或非 UTF-8 内容不具备逐字恢复的条件。
        null
    }
}
