package io.zer0.muse.workspace

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.util.UUID

/**
 * 预览阶段采集的工作区文件快照，用于写前冲突检测与来源追踪。
 *
 * 将资源标识、路径、版本令牌、内容摘要、字节数、归属助手与来源设备打包在一起，
 * 避免写回阶段只凭文件名覆盖已被外部修改、替换或跨设备同步的新版本。
 */
@Serializable
data class WorkspaceFileSnapshot(
    val resourceId: String,
    val path: String,
    val versionToken: String,
    val contentSha256: String,
    val sizeBytes: Long,
    val ownerAssistantId: String?,
    val sourceDevice: String,
    val exists: Boolean = true,
    val capturedAtEpochMs: Long = 0L,
) {
    /** 校验另一份快照是否与当前预期处于同一版本与内容状态。 */
    fun matchesExpectedState(actual: WorkspaceFileSnapshot): Boolean {
        if (!exists && !actual.exists) return true
        if (exists != actual.exists) return false
        return versionToken == actual.versionToken &&
            contentSha256 == actual.contentSha256 &&
            sizeBytes == actual.sizeBytes
    }

    companion object {
        /** 构造表示目标当前不存在的快照，用于新建文件预期或外部删除冲突回执。 */
        fun missing(
            resourceId: String,
            path: String,
            ownerAssistantId: String?,
            sourceDevice: String,
            capturedAtEpochMs: Long = 0L,
        ): WorkspaceFileSnapshot = WorkspaceFileSnapshot(
            resourceId = resourceId,
            path = path,
            versionToken = "",
            contentSha256 = "",
            sizeBytes = 0L,
            ownerAssistantId = ownerAssistantId,
            sourceDevice = sourceDevice,
            exists = false,
            capturedAtEpochMs = capturedAtEpochMs,
        )
    }
}

/** 写前检测到外部变更时提供给用户的显式处理选项。 */
enum class ConflictResolutionOption {
    COMPARE,
    SAVE_COPY,
    CANCEL,
}

/**
 * 统一的工作区保存提交回执。
 *
 * 所有分支由密封接口穷尽表达：
 * - [Saved] 仅在写后回读摘要校验通过后返回；
 * - [Conflict] 在写前复检发现外部变更或删除时阻止覆盖；
 * - [UnknownStatus] 强制仅核对模式，防止调用方在结果未知时盲目重试或静默覆盖；
 * - [PermissionRevoked] 表示授权已撤销或不可访问；
 * - [Cancelled] 表示用户或上下文已取消本次保存。
 */
sealed interface SaveCommitOutcome {
    data class Saved(
        val verifiedDigest: String,
        val revisionId: String,
        val resultingSnapshot: WorkspaceFileSnapshot,
        val diffSummary: UnifiedDiffSummary,
    ) : SaveCommitOutcome

    data class Conflict(
        val expectedSnapshot: WorkspaceFileSnapshot,
        val actualSnapshot: WorkspaceFileSnapshot,
        val options: List<ConflictResolutionOption> = DEFAULT_CONFLICT_OPTIONS,
    ) : SaveCommitOutcome

    data class UnknownStatus(
        val reason: String,
        val checkOnlyRequired: Boolean = true,
    ) : SaveCommitOutcome

    data class PermissionRevoked(
        val reason: String = "目标目录或文件访问授权已撤销",
    ) : SaveCommitOutcome

    data class Refused(val reason: String, val canSaveCopy: Boolean = false) : SaveCommitOutcome

    data class Cancelled(
        val reason: String = "保存操作已取消",
    ) : SaveCommitOutcome

    companion object {
        val DEFAULT_CONFLICT_OPTIONS: List<ConflictResolutionOption> = listOf(
            ConflictResolutionOption.COMPARE,
            ConflictResolutionOption.SAVE_COPY,
            ConflictResolutionOption.CANCEL,
        )
    }
}

/** 写前与写后读取探测结果。 */
sealed interface WorkspaceReadProbe {
    class Present(
        val snapshot: WorkspaceFileSnapshot,
        val contentBytes: ByteArray,
    ) : WorkspaceReadProbe

    data class Missing(
        val resourceId: String,
        val path: String,
    ) : WorkspaceReadProbe

    data class PermissionRevoked(
        val reason: String,
    ) : WorkspaceReadProbe

    data class Unknown(
        val reason: String,
        val cause: Throwable? = null,
    ) : WorkspaceReadProbe
}

/** 底层存储写入探测结果。 */
sealed interface WorkspaceWriteProbe {
    data class Conflict(val actual: WorkspaceFileSnapshot) : WorkspaceWriteProbe

    data class Refused(val reason: String, val canSaveCopy: Boolean = false) : WorkspaceWriteProbe

    data class Written(
        val versionToken: String,
        val bytesWritten: Long,
    ) : WorkspaceWriteProbe

    data class PermissionRevoked(
        val reason: String,
    ) : WorkspaceWriteProbe

    data class Cancelled(
        val reason: String,
    ) : WorkspaceWriteProbe

    data class Unknown(
        val reason: String,
        val cause: Throwable? = null,
    ) : WorkspaceWriteProbe
}

/**
 * 冲突协调层依赖的最小存储接口。
 *
 * 将底层 SAF / 本地文件系统 / 远端节点差异隔离在探测接口后，使状态机可脱离 Android 框架做确定性验证。
 */
interface WorkspaceConflictStorage {
    fun readCurrent(resourceId: String, path: String): WorkspaceReadProbe
    fun writeBytes(resourceId: String, path: String, content: ByteArray): WorkspaceWriteProbe

    fun writeExpectedBytes(expected: WorkspaceFileSnapshot, content: ByteArray): WorkspaceWriteProbe =
        writeBytes(expected.resourceId, expected.path, content)
}

/** 写后处于未知状态时的只读核对结论。 */
sealed interface PostUnknownCheckResult {
    data class ConfirmedApplied(
        val actualSnapshot: WorkspaceFileSnapshot,
        val verifiedDigest: String,
    ) : PostUnknownCheckResult

    data class ConfirmedUnchanged(
        val actualSnapshot: WorkspaceFileSnapshot,
    ) : PostUnknownCheckResult

    data class Diverged(
        val actualSnapshot: WorkspaceFileSnapshot,
        val reason: String,
    ) : PostUnknownCheckResult

    data class Missing(
        val resourceId: String,
        val path: String,
    ) : PostUnknownCheckResult

    data class PermissionRevoked(
        val reason: String,
    ) : PostUnknownCheckResult

    data class StillUnknown(
        val reason: String,
    ) : PostUnknownCheckResult
}

/** 统一差异块中的单行变更记录。 */
enum class DiffLineKind {
    CONTEXT,
    REMOVED,
    ADDED,
}

data class DiffLine(
    val kind: DiffLineKind,
    val content: String,
)

data class DiffHunk(
    val oldStartLine: Int,
    val oldLineCount: Int,
    val newStartLine: Int,
    val newLineCount: Int,
    val lines: List<DiffLine>,
)

/** 文件级行差异摘要，用于在保存回执与恢复确认前展示精确变化。 */
data class UnifiedDiffSummary(
    val path: String,
    val addedLines: Int,
    val removedLines: Int,
    val unchangedLines: Int,
    val hunks: List<DiffHunk>,
    val unifiedText: String,
    val snapshotMissingWarning: String? = null,
) {
    val hasChanges: Boolean get() = addedLines > 0 || removedLines > 0
}

/** 基于行级 LCS 的统一差异计算器，在超大文本时退化为首尾公共段裁剪以控制内存占用。 */
object UnifiedLineDiff {
    private const val MAX_LCS_MATRIX_CELLS = 250_000

    fun compute(
        beforeText: String?,
        afterText: String,
        path: String,
        snapshotMissingWarning: String? = null,
    ): UnifiedDiffSummary {
        val afterLines = if (afterText.isEmpty()) emptyList() else afterText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val hunks: List<DiffHunk>
        var added = 0
        var removed = 0
        var unchanged = 0
        var warning = snapshotMissingWarning

        if (beforeText == null) {
            val lines = afterLines.map { DiffLine(DiffLineKind.ADDED, it) }
            added = afterLines.size
            warning = snapshotMissingWarning ?: "缺少修改前快照，仅能展示当前完整内容"
            hunks = if (lines.isEmpty()) {
                emptyList()
            } else {
                listOf(DiffHunk(oldStartLine = 0, oldLineCount = 0, newStartLine = 1, newLineCount = afterLines.size, lines = lines))
            }
        } else {
            val oldLines = if (beforeText.isEmpty()) emptyList() else beforeText.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            val ops = computeLineOps(oldLines, afterLines)
            for (line in ops) {
                when (line.kind) {
                    DiffLineKind.ADDED -> added += 1
                    DiffLineKind.REMOVED -> removed += 1
                    DiffLineKind.CONTEXT -> unchanged += 1
                }
            }
            hunks = if (added == 0 && removed == 0) {
                emptyList()
            } else {
                listOf(
                    DiffHunk(
                        oldStartLine = if (oldLines.isEmpty()) 0 else 1,
                        oldLineCount = oldLines.size,
                        newStartLine = if (afterLines.isEmpty()) 0 else 1,
                        newLineCount = afterLines.size,
                        lines = ops,
                    ),
                )
            }
        }

        val unifiedText = if (hunks.isEmpty()) {
            ""
        } else {
            buildString {
                append("--- a/").append(path).append('\n')
                append("+++ b/").append(path).append('\n')
                for (hunk in hunks) {
                    append("@@ -")
                        .append(hunk.oldStartLine).append(',').append(hunk.oldLineCount)
                        .append(" +")
                        .append(hunk.newStartLine).append(',').append(hunk.newLineCount)
                        .append(" @@\n")
                    for (line in hunk.lines) {
                        val prefix = when (line.kind) {
                            DiffLineKind.CONTEXT -> ' '
                            DiffLineKind.REMOVED -> '-'
                            DiffLineKind.ADDED -> '+'
                        }
                        append(prefix).append(line.content).append('\n')
                    }
                }
            }.trimEnd('\n')
        }

        return UnifiedDiffSummary(
            path = path,
            addedLines = added,
            removedLines = removed,
            unchangedLines = unchanged,
            hunks = hunks,
            unifiedText = unifiedText,
            snapshotMissingWarning = warning,
        )
    }

    private fun computeLineOps(oldLines: List<String>, newLines: List<String>): List<DiffLine> {
        var prefix = 0
        val minLen = minOf(oldLines.size, newLines.size)
        while (prefix < minLen && oldLines[prefix] == newLines[prefix]) {
            prefix += 1
        }
        var suffix = 0
        while (suffix < minLen - prefix &&
            oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
        ) {
            suffix += 1
        }

        val oldMid = oldLines.subList(prefix, oldLines.size - suffix)
        val newMid = newLines.subList(prefix, newLines.size - suffix)
        val result = ArrayList<DiffLine>(oldLines.size + newLines.size)
        for (i in 0 until prefix) {
            result.add(DiffLine(DiffLineKind.CONTEXT, oldLines[i]))
        }

        val cellCount = oldMid.size.toLong() * newMid.size.toLong()
        if (cellCount <= MAX_LCS_MATRIX_CELLS) {
            val m = oldMid.size
            val n = newMid.size
            val dp = Array(m + 1) { IntArray(n + 1) }
            for (i in m - 1 downTo 0) {
                for (j in n - 1 downTo 0) {
                    dp[i][j] = if (oldMid[i] == newMid[j]) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
                }
            }
            var i = 0
            var j = 0
            while (i < m && j < n) {
                when {
                    oldMid[i] == newMid[j] -> {
                        result.add(DiffLine(DiffLineKind.CONTEXT, oldMid[i]))
                        i += 1
                        j += 1
                    }

                    dp[i + 1][j] >= dp[i][j + 1] -> {
                        result.add(DiffLine(DiffLineKind.REMOVED, oldMid[i]))
                        i += 1
                    }

                    else -> {
                        result.add(DiffLine(DiffLineKind.ADDED, newMid[j]))
                        j += 1
                    }
                }
            }
            while (i < m) {
                result.add(DiffLine(DiffLineKind.REMOVED, oldMid[i]))
                i += 1
            }
            while (j < n) {
                result.add(DiffLine(DiffLineKind.ADDED, newMid[j]))
                j += 1
            }
        } else {
            for (line in oldMid) {
                result.add(DiffLine(DiffLineKind.REMOVED, line))
            }
            for (line in newMid) {
                result.add(DiffLine(DiffLineKind.ADDED, line))
            }
        }

        for (i in oldLines.size - suffix until oldLines.size) {
            result.add(DiffLine(DiffLineKind.CONTEXT, oldLines[i]))
        }
        return result
    }
}

/** 版本记录的内容快照，将改前改后摘要与字节成组保存。 */
data class RevisionContentSnapshot(
    val beforeSha256: String?,
    val afterSha256: String,
    val beforeBytes: ByteArray?,
    val afterBytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RevisionContentSnapshot) return false
        val beforeMatches = (beforeBytes == null && other.beforeBytes == null) ||
            (beforeBytes != null && other.beforeBytes != null && beforeBytes.contentEquals(other.beforeBytes))
        return beforeSha256 == other.beforeSha256 &&
            afterSha256 == other.afterSha256 &&
            beforeMatches &&
            afterBytes.contentEquals(other.afterBytes)
    }

    override fun hashCode(): Int {
        var result = beforeSha256?.hashCode() ?: 0
        result = 31 * result + afterSha256.hashCode()
        result = 31 * result + (beforeBytes?.contentHashCode() ?: 0)
        result = 31 * result + afterBytes.contentHashCode()
        return result
    }
}

/** 版本记录的来源归属与时间戳。 */
data class RevisionOrigin(
    val ownerAssistantId: String?,
    val sourceDevice: String,
    val recordedAtEpochMs: Long,
)

/** 单次经应用编辑产生的文件版本记录。 */
data class FileEditRevision(
    val revisionId: String,
    val resourceId: String,
    val path: String,
    val parentRevisionId: String?,
    val content: RevisionContentSnapshot,
    val origin: RevisionOrigin,
    val diffSummary: UnifiedDiffSummary,
    val restoredFromRevisionId: String? = null,
) {
    val beforeSha256: String? get() = content.beforeSha256
    val afterSha256: String get() = content.afterSha256
    val beforeBytes: ByteArray? get() = content.beforeBytes
    val afterBytes: ByteArray get() = content.afterBytes
    val ownerAssistantId: String? get() = origin.ownerAssistantId
    val sourceDevice: String get() = origin.sourceDevice
    val recordedAtEpochMs: Long get() = origin.recordedAtEpochMs
}

/** 恢复历史版本时的状态结果。 */
sealed interface RestoreRevisionOutcome {
    data class Restored(
        val restoredFromRevisionId: String,
        val newRevisionId: String,
        val verifiedDigest: String,
        val impactSummary: UnifiedDiffSummary,
        val ownerAssistantId: String?,
    ) : RestoreRevisionOutcome

    data class ConfirmationRequired(
        val reason: String,
        val externallyDeleted: Boolean,
        val currentDigest: String?,
        val lastAppRecordedDigest: String,
        val targetRevision: FileEditRevision,
        val impactSummary: UnifiedDiffSummary,
        val ownerAssistantId: String?,
    ) : RestoreRevisionOutcome

    data class NotAppEdited(
        val resourceId: String,
        val reason: String = "仅支持对经本应用编辑过的文件查看历史与恢复",
    ) : RestoreRevisionOutcome

    data class RevisionNotFound(
        val resourceId: String,
        val revisionId: String,
    ) : RestoreRevisionOutcome

    data class UnknownStatus(
        val reason: String,
        val checkOnlyRequired: Boolean = true,
    ) : RestoreRevisionOutcome

    data class PermissionRevoked(
        val reason: String,
    ) : RestoreRevisionOutcome

    data class Cancelled(
        val reason: String,
    ) : RestoreRevisionOutcome
}

/**
 * 仅面向经本应用编辑的文件的变更历史与恢复点管理器。
 *
 * 未经应用编辑的外部文件不会出现在历史账本中；若在应用最后一次保存后文件在外部被修改或删除，
 * 恢复前必须显式确认并展示预计行级变化与归属助手信息。
 */
class WorkspaceEditRevisionManager(
    private val maxRevisionsPerFile: Int = 50,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val revisionIdGenerator: () -> String = { "rev-${UUID.randomUUID()}" },
) {
    private val lock = Any()
    private val historyByResource = LinkedHashMap<String, MutableList<FileEditRevision>>()

    fun isAppEdited(resourceId: String): Boolean = synchronized(lock) {
        !historyByResource[resourceId].isNullOrEmpty()
    }

    fun revisionsFor(resourceId: String): List<FileEditRevision> = synchronized(lock) {
        historyByResource[resourceId]?.toList() ?: emptyList()
    }

    fun latestRevision(resourceId: String): FileEditRevision? = synchronized(lock) {
        historyByResource[resourceId]?.lastOrNull()
    }

    fun recordEdit(
        resourceId: String,
        path: String,
        beforeBytes: ByteArray?,
        afterBytes: ByteArray,
        ownerAssistantId: String?,
        sourceDevice: String,
        restoredFromRevisionId: String? = null,
    ): FileEditRevision = synchronized(lock) {
        val list = historyByResource.getOrPut(resourceId) { mutableListOf() }
        val parent = list.lastOrNull()
        val beforeText = beforeBytes?.toString(Charsets.UTF_8)
        val afterText = afterBytes.toString(Charsets.UTF_8)
        val diff = UnifiedLineDiff.compute(
            beforeText = beforeText,
            afterText = afterText,
            path = path,
            snapshotMissingWarning = if (beforeBytes == null) "本次变更缺少写入前快照，仅保留写入后内容" else null,
        )
        val revision = FileEditRevision(
            revisionId = revisionIdGenerator(),
            resourceId = resourceId,
            path = path,
            parentRevisionId = parent?.revisionId,
            content = RevisionContentSnapshot(
                beforeSha256 = beforeBytes?.let(::computeWorkspaceSha256Hex),
                afterSha256 = computeWorkspaceSha256Hex(afterBytes),
                beforeBytes = beforeBytes?.copyOf(),
                afterBytes = afterBytes.copyOf(),
            ),
            origin = RevisionOrigin(
                ownerAssistantId = ownerAssistantId,
                sourceDevice = sourceDevice,
                recordedAtEpochMs = clock(),
            ),
            diffSummary = diff,
            restoredFromRevisionId = restoredFromRevisionId,
        )
        list.add(revision)
        if (list.size > maxRevisionsPerFile) {
            list.removeAt(0)
        }
        revision
    }

    fun findRevision(resourceId: String, revisionId: String): FileEditRevision? = synchronized(lock) {
        historyByResource[resourceId]?.firstOrNull { it.revisionId == revisionId }
    }
}

/**
 * 工作区保存冲突与写后核对协调器。
 *
 * 完整执行三段协议：
 * 1. 写前复检当前文档版本与摘要是否与预览快照一致；
 * 2. 执行实际写入并区分已写入、撤销授权、取消、结果未知；
 * 3. 写后回读目标内容校验摘要一致后，才签发 [SaveCommitOutcome.Saved] 并登记版本历史。
 */
class WorkspaceSaveConflictCoordinator(
    private val storage: WorkspaceConflictStorage,
    val revisionManager: WorkspaceEditRevisionManager = WorkspaceEditRevisionManager(),
    private val isCancelled: () -> Boolean = { false },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** 采集预览时刻的文件快照，作为后续提交保存的预期版本依据。 */
    fun capturePreviewSnapshot(
        resourceId: String,
        path: String,
        ownerAssistantId: String?,
        sourceDevice: String,
    ): PreviewSnapshotResult {
        return when (val probe = storage.readCurrent(resourceId, path)) {
            is WorkspaceReadProbe.Present -> PreviewSnapshotResult.Captured(
                snapshot = probe.snapshot.copy(
                    ownerAssistantId = ownerAssistantId ?: probe.snapshot.ownerAssistantId,
                    sourceDevice = sourceDevice.ifBlank { probe.snapshot.sourceDevice },
                    capturedAtEpochMs = clock(),
                ),
                contentBytes = probe.contentBytes.copyOf(),
            )

            is WorkspaceReadProbe.Missing -> PreviewSnapshotResult.Captured(
                snapshot = WorkspaceFileSnapshot.missing(
                    resourceId = resourceId,
                    path = path,
                    ownerAssistantId = ownerAssistantId,
                    sourceDevice = sourceDevice,
                    capturedAtEpochMs = clock(),
                ),
                contentBytes = null,
            )

            is WorkspaceReadProbe.PermissionRevoked -> PreviewSnapshotResult.PermissionRevoked(probe.reason)
            is WorkspaceReadProbe.Unknown -> PreviewSnapshotResult.Unknown(probe.reason)
        }
    }

    private sealed interface PreCommitCheck {
        data class Ready(val beforeBytes: ByteArray?) : PreCommitCheck
        data class Aborted(val outcome: SaveCommitOutcome) : PreCommitCheck
    }

    private sealed interface RestorePrecheck {
        data class Ready(val currentBytes: ByteArray?) : RestorePrecheck
        data class Aborted(val outcome: RestoreRevisionOutcome) : RestorePrecheck
    }

    /** 提交保存：写前复检 -> 写入 -> 写后回读校验 -> 登记版本。 */
    fun commitSave(
        expectedSnapshot: WorkspaceFileSnapshot,
        newContent: ByteArray,
        restoredFromRevisionId: String? = null,
        onVerified: ((FileEditRevision, WorkspaceFileSnapshot) -> Unit)? = null,
    ): SaveCommitOutcome {
        if (isCancelled()) return SaveCommitOutcome.Cancelled()
        return when (val preCheck = verifyBeforeCommit(expectedSnapshot)) {
            is PreCommitCheck.Aborted -> preCheck.outcome
            is PreCommitCheck.Ready -> {
                if (isCancelled()) {
                    SaveCommitOutcome.Cancelled()
                } else {
                    writeAndVerify(
                        resourceId = expectedSnapshot.resourceId,
                        path = expectedSnapshot.path,
                        beforeBytes = preCheck.beforeBytes,
                        newContent = newContent,
                        ownerAssistantId = expectedSnapshot.ownerAssistantId,
                        sourceDevice = expectedSnapshot.sourceDevice,
                        restoredFromRevisionId = restoredFromRevisionId,
                        expectedSnapshot = expectedSnapshot,
                        onVerified = onVerified,
                    )
                }
            }
        }
    }

    private fun verifyBeforeCommit(expectedSnapshot: WorkspaceFileSnapshot): PreCommitCheck =
        when (val preCheck = storage.readCurrent(expectedSnapshot.resourceId, expectedSnapshot.path)) {
            is WorkspaceReadProbe.PermissionRevoked -> PreCommitCheck.Aborted(
                SaveCommitOutcome.PermissionRevoked(preCheck.reason),
            )

            is WorkspaceReadProbe.Unknown -> PreCommitCheck.Aborted(
                SaveCommitOutcome.UnknownStatus(
                    reason = "写前核对状态未知，禁止盲目覆盖: ${preCheck.reason}",
                    checkOnlyRequired = true,
                ),
            )

            is WorkspaceReadProbe.Missing -> if (expectedSnapshot.exists) {
                val missingActual = WorkspaceFileSnapshot.missing(
                    resourceId = expectedSnapshot.resourceId,
                    path = expectedSnapshot.path,
                    ownerAssistantId = expectedSnapshot.ownerAssistantId,
                    sourceDevice = expectedSnapshot.sourceDevice,
                    capturedAtEpochMs = clock(),
                )
                PreCommitCheck.Aborted(
                    SaveCommitOutcome.Conflict(
                        expectedSnapshot = expectedSnapshot,
                        actualSnapshot = missingActual,
                        options = SaveCommitOutcome.DEFAULT_CONFLICT_OPTIONS,
                    ),
                )
            } else {
                PreCommitCheck.Ready(beforeBytes = null)
            }

            is WorkspaceReadProbe.Present -> if (!expectedSnapshot.matchesExpectedState(preCheck.snapshot)) {
                PreCommitCheck.Aborted(
                    SaveCommitOutcome.Conflict(
                        expectedSnapshot = expectedSnapshot,
                        actualSnapshot = preCheck.snapshot,
                        options = SaveCommitOutcome.DEFAULT_CONFLICT_OPTIONS,
                    ),
                )
            } else {
                PreCommitCheck.Ready(beforeBytes = preCheck.contentBytes)
            }
        }

    /** 冲突选择「另存副本」时写入新路径并执行同样的写后回读校验，绝不改写冲突原件。 */
    fun saveConflictCopy(
        copyResourceId: String,
        copyPath: String,
        newContent: ByteArray,
        ownerAssistantId: String?,
        sourceDevice: String,
    ): SaveCommitOutcome {
        if (isCancelled()) return SaveCommitOutcome.Cancelled()
        val expectedNew = WorkspaceFileSnapshot.missing(
            resourceId = copyResourceId,
            path = copyPath,
            ownerAssistantId = ownerAssistantId,
            sourceDevice = sourceDevice,
            capturedAtEpochMs = clock(),
        )
        return commitSave(expectedNew, newContent)
    }

    /**
     * 写结果未知后的只读核对入口。
     *
     * 绝不触发写入，仅读取当前实际状态与预期新旧摘要比对，由调用方或用户决定下一步。
     */
    fun checkOnlyAfterUnknown(
        expectedSnapshot: WorkspaceFileSnapshot,
        attemptedContent: ByteArray,
    ): PostUnknownCheckResult {
        val attemptedDigest = computeWorkspaceSha256Hex(attemptedContent)
        return when (val probe = storage.readCurrent(expectedSnapshot.resourceId, expectedSnapshot.path)) {
            is WorkspaceReadProbe.PermissionRevoked -> PostUnknownCheckResult.PermissionRevoked(probe.reason)
            is WorkspaceReadProbe.Unknown -> PostUnknownCheckResult.StillUnknown(probe.reason)
            is WorkspaceReadProbe.Missing -> PostUnknownCheckResult.Missing(
                resourceId = expectedSnapshot.resourceId,
                path = expectedSnapshot.path,
            )

            is WorkspaceReadProbe.Present -> {
                val actualDigest = computeWorkspaceSha256Hex(probe.contentBytes)
                when {
                    actualDigest == attemptedDigest && probe.contentBytes.size == attemptedContent.size -> {
                        PostUnknownCheckResult.ConfirmedApplied(probe.snapshot, actualDigest)
                    }

                    expectedSnapshot.exists && actualDigest == expectedSnapshot.contentSha256 -> {
                        PostUnknownCheckResult.ConfirmedUnchanged(probe.snapshot)
                    }

                    else -> PostUnknownCheckResult.Diverged(
                        actualSnapshot = probe.snapshot,
                        reason = "当前文件摘要（$actualDigest）既不等于原版本也不等于本次拟写内容",
                    )
                }
            }
        }
    }

    /**
     * 恢复到指定的应用编辑历史版本。
     *
     * 若文件从未由应用编辑，拒绝恢复；若在应用最后一次编辑之后文件在外部被修改或删除，
     * 在 [confirmedExternalOverwrite] 为 false 时返回 [RestoreRevisionOutcome.ConfirmationRequired]。
     */
    fun restoreRevision(
        resourceId: String,
        targetRevisionId: String,
        confirmedExternalOverwrite: Boolean = false,
    ): RestoreRevisionOutcome {
        if (isCancelled()) return RestoreRevisionOutcome.Cancelled("恢复操作已取消")
        val latest = revisionManager.latestRevision(resourceId)
            ?: return RestoreRevisionOutcome.NotAppEdited(resourceId)
        val target = revisionManager.findRevision(resourceId, targetRevisionId)
            ?: return RestoreRevisionOutcome.RevisionNotFound(resourceId, targetRevisionId)

        return when (val precheck = evaluateRestorePrecheck(resourceId, latest, target, confirmedExternalOverwrite)) {
            is RestorePrecheck.Aborted -> precheck.outcome
            is RestorePrecheck.Ready -> {
                when (
                    val outcome = writeAndVerify(
                        resourceId = resourceId,
                        path = target.path,
                        beforeBytes = precheck.currentBytes,
                        newContent = target.afterBytes,
                        ownerAssistantId = target.ownerAssistantId,
                        sourceDevice = target.sourceDevice,
                        restoredFromRevisionId = target.revisionId,
                    )
                ) {
                    is SaveCommitOutcome.Saved -> RestoreRevisionOutcome.Restored(
                        restoredFromRevisionId = target.revisionId,
                        newRevisionId = outcome.revisionId,
                        verifiedDigest = outcome.verifiedDigest,
                        impactSummary = outcome.diffSummary,
                        ownerAssistantId = target.ownerAssistantId,
                    )

                    is SaveCommitOutcome.UnknownStatus -> RestoreRevisionOutcome.UnknownStatus(
                        reason = outcome.reason,
                        checkOnlyRequired = outcome.checkOnlyRequired,
                    )

                    is SaveCommitOutcome.PermissionRevoked -> RestoreRevisionOutcome.PermissionRevoked(outcome.reason)
                    is SaveCommitOutcome.Cancelled -> RestoreRevisionOutcome.Cancelled(outcome.reason)
                    is SaveCommitOutcome.Refused -> RestoreRevisionOutcome.Cancelled(outcome.reason)
                    is SaveCommitOutcome.Conflict -> RestoreRevisionOutcome.UnknownStatus(
                        reason = "恢复写入阶段检测到版本偏移，请重新核对后再试",
                        checkOnlyRequired = true,
                    )
                }
            }
        }
    }

    private fun evaluateRestorePrecheck(
        resourceId: String,
        latest: FileEditRevision,
        target: FileEditRevision,
        confirmedExternalOverwrite: Boolean,
    ): RestorePrecheck = when (val currentProbe = storage.readCurrent(resourceId, target.path)) {
        is WorkspaceReadProbe.PermissionRevoked -> RestorePrecheck.Aborted(
            RestoreRevisionOutcome.PermissionRevoked(currentProbe.reason),
        )

        is WorkspaceReadProbe.Unknown -> RestorePrecheck.Aborted(
            RestoreRevisionOutcome.UnknownStatus(
                reason = "恢复前核对文件状态未知，请先核实当前文件: ${currentProbe.reason}",
                checkOnlyRequired = true,
            ),
        )

        is WorkspaceReadProbe.Missing -> {
            val impact = UnifiedLineDiff.compute(
                beforeText = "",
                afterText = target.afterBytes.toString(Charsets.UTF_8),
                path = target.path,
            )
            if (!confirmedExternalOverwrite) {
                RestorePrecheck.Aborted(
                    RestoreRevisionOutcome.ConfirmationRequired(
                        reason = "目标文件在外部已被删除，确认恢复将按历史版本重新创建文件",
                        externallyDeleted = true,
                        currentDigest = null,
                        lastAppRecordedDigest = latest.afterSha256,
                        targetRevision = target,
                        impactSummary = impact,
                        ownerAssistantId = latest.ownerAssistantId,
                    ),
                )
            } else {
                RestorePrecheck.Ready(currentBytes = null)
            }
        }

        is WorkspaceReadProbe.Present -> {
            val actualDigest = computeWorkspaceSha256Hex(currentProbe.contentBytes)
            val externallyModified = actualDigest != latest.afterSha256
            if (externallyModified && !confirmedExternalOverwrite) {
                val impact = UnifiedLineDiff.compute(
                    beforeText = currentProbe.contentBytes.toString(Charsets.UTF_8),
                    afterText = target.afterBytes.toString(Charsets.UTF_8),
                    path = target.path,
                )
                RestorePrecheck.Aborted(
                    RestoreRevisionOutcome.ConfirmationRequired(
                        reason = "目标文件在应用外已被修改，恢复将覆盖外部改动",
                        externallyDeleted = false,
                        currentDigest = actualDigest,
                        lastAppRecordedDigest = latest.afterSha256,
                        targetRevision = target,
                        impactSummary = impact,
                        ownerAssistantId = latest.ownerAssistantId,
                    ),
                )
            } else {
                RestorePrecheck.Ready(currentBytes = currentProbe.contentBytes)
            }
        }
    }

    private fun writeAndVerify(
        resourceId: String,
        path: String,
        beforeBytes: ByteArray?,
        newContent: ByteArray,
        ownerAssistantId: String?,
        sourceDevice: String,
        restoredFromRevisionId: String?,
        expectedSnapshot: WorkspaceFileSnapshot? = null,
        onVerified: ((FileEditRevision, WorkspaceFileSnapshot) -> Unit)? = null,
    ): SaveCommitOutcome = when (
        val writeResult = if (expectedSnapshot == null) {
            storage.writeBytes(resourceId, path, newContent)
        } else {
            storage.writeExpectedBytes(expectedSnapshot, newContent)
        }
    ) {
        is WorkspaceWriteProbe.Conflict -> if (expectedSnapshot != null) {
            SaveCommitOutcome.Conflict(expectedSnapshot, writeResult.actual)
        } else {
            SaveCommitOutcome.UnknownStatus("文件已变化，请重新核对")
        }
        is WorkspaceWriteProbe.Refused -> SaveCommitOutcome.Refused(writeResult.reason, writeResult.canSaveCopy)
        is WorkspaceWriteProbe.PermissionRevoked -> SaveCommitOutcome.PermissionRevoked(writeResult.reason)
        is WorkspaceWriteProbe.Cancelled -> SaveCommitOutcome.Cancelled(writeResult.reason)
        is WorkspaceWriteProbe.Unknown -> SaveCommitOutcome.UnknownStatus(
            reason = "写入返回未知状态，禁止自动重试覆盖: ${writeResult.reason}",
            checkOnlyRequired = true,
        )

        is WorkspaceWriteProbe.Written -> if (writeResult.bytesWritten != newContent.size.toLong()) {
            SaveCommitOutcome.UnknownStatus(
                reason = "写入字节数与预期不一致（写入=${writeResult.bytesWritten}，预期=${newContent.size}），需人工核对",
                checkOnlyRequired = true,
            )
        } else {
            val expectedDigest = computeWorkspaceSha256Hex(newContent)
            when (val verifyProbe = storage.readCurrent(resourceId, path)) {
                is WorkspaceReadProbe.PermissionRevoked -> SaveCommitOutcome.UnknownStatus(verifyProbe.reason)
                is WorkspaceReadProbe.Unknown -> SaveCommitOutcome.UnknownStatus(
                    reason = "写后回读校验失败，当前落盘状态未知: ${verifyProbe.reason}",
                    checkOnlyRequired = true,
                )

                is WorkspaceReadProbe.Missing -> SaveCommitOutcome.UnknownStatus(
                    reason = "写后回读未找到目标文件，禁止自动重试",
                    checkOnlyRequired = true,
                )

                is WorkspaceReadProbe.Present -> {
                    val readBackDigest = computeWorkspaceSha256Hex(verifyProbe.contentBytes)
                    val digestMatches = readBackDigest == expectedDigest &&
                        verifyProbe.snapshot.contentSha256 == expectedDigest &&
                        verifyProbe.contentBytes.size == newContent.size
                    if (!digestMatches) {
                        SaveCommitOutcome.UnknownStatus(
                            reason = "写后回读摘要校验不一致（预期=$expectedDigest，实际=$readBackDigest），需核对后再决定",
                            checkOnlyRequired = true,
                        )
                    } else {
                        val revision = revisionManager.recordEdit(
                            resourceId = resourceId,
                            path = path,
                            beforeBytes = beforeBytes,
                            afterBytes = newContent,
                            ownerAssistantId = ownerAssistantId,
                            sourceDevice = sourceDevice,
                            restoredFromRevisionId = restoredFromRevisionId,
                        )
                        val written = verifyProbe.snapshot.copy(
                            ownerAssistantId = ownerAssistantId,
                            sourceDevice = sourceDevice,
                        )
                        onVerified?.invoke(revision, written)
                        SaveCommitOutcome.Saved(
                            verifiedDigest = readBackDigest,
                            revisionId = revision.revisionId,
                            resultingSnapshot = written,
                            diffSummary = revision.diffSummary,
                        )
                    }
                }
            }
        }
    }
}

/** 采集预览快照的结果。 */
sealed interface PreviewSnapshotResult {
    class Captured(
        val snapshot: WorkspaceFileSnapshot,
        val contentBytes: ByteArray?,
    ) : PreviewSnapshotResult

    data class PermissionRevoked(val reason: String) : PreviewSnapshotResult
    data class Unknown(val reason: String) : PreviewSnapshotResult
}

/**
 * 按 `(assistantId, sessionId)` 绑定的临时文件租约。
 *
 * 将外部资源物化到本地临时文件后记录归属与生命周期，防止跨助手读取或会话退出后残留可访问句柄。
 */
data class SessionTempFileLease(
    val leaseId: String,
    val assistantId: String,
    val sessionId: String,
    val resourceId: String,
    val tempPath: String,
    val createdAtEpochMs: Long,
    val released: Boolean = false,
)

/** 打开会话临时文件时的权限校验结果。 */
sealed interface TempFileAccessResult {
    data class Granted(val lease: SessionTempFileLease) : TempFileAccessResult
    data class DeniedCrossAssistant(
        val leaseId: String,
        val ownerAssistantId: String,
        val callerAssistantId: String,
    ) : TempFileAccessResult

    data class DeniedSessionMismatch(
        val leaseId: String,
        val ownerSessionId: String,
        val callerSessionId: String,
    ) : TempFileAccessResult

    data class DeniedReleased(val leaseId: String) : TempFileAccessResult
    data class NotFound(val leaseId: String) : TempFileAccessResult
}

/** 退出会话批量释放临时文件后的清理回执。 */
data class SessionTempReleaseReport(
    val assistantId: String,
    val sessionId: String,
    val releasedLeaseIds: List<String>,
    val failedCleanupPaths: List<String>,
)

/** 会话级临时文件物化与释放注册表。 */
class SessionTempFileMaterializer(
    private val deletePhysicalFile: (String) -> Boolean = { true },
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val leaseIdGenerator: () -> String = { "lease-${UUID.randomUUID()}" },
) {
    private val lock = Any()
    private val leasesById = LinkedHashMap<String, SessionTempFileLease>()
    private val leaseIdByPath = LinkedHashMap<String, String>()
    private val readers = mutableMapOf<String, Int>()

    fun materialize(
        assistantId: String,
        sessionId: String,
        resourceId: String,
        tempPath: String,
    ): SessionTempFileLease = synchronized(lock) {
        val lease = SessionTempFileLease(
            leaseId = leaseIdGenerator(),
            assistantId = assistantId,
            sessionId = sessionId,
            resourceId = resourceId,
            tempPath = tempPath,
            createdAtEpochMs = clock(),
            released = false,
        )
        require(lease.leaseId !in leasesById && tempPath !in leaseIdByPath)
        leasesById[lease.leaseId] = lease
        leaseIdByPath[tempPath] = lease.leaseId
        lease
    }

    fun openLease(
        leaseId: String,
        callerAssistantId: String,
        callerSessionId: String,
    ): TempFileAccessResult = synchronized(lock) {
        val lease = leasesById[leaseId] ?: return@synchronized TempFileAccessResult.NotFound(leaseId)
        when {
            lease.released -> TempFileAccessResult.DeniedReleased(leaseId)
            lease.assistantId != callerAssistantId -> TempFileAccessResult.DeniedCrossAssistant(
                leaseId = leaseId,
                ownerAssistantId = lease.assistantId,
                callerAssistantId = callerAssistantId,
            )

            lease.sessionId != callerSessionId -> TempFileAccessResult.DeniedSessionMismatch(
                leaseId = leaseId,
                ownerSessionId = lease.sessionId,
                callerSessionId = callerSessionId,
            )

            else -> TempFileAccessResult.Granted(lease)
        }
    }

    fun openByPath(
        tempPath: String,
        callerAssistantId: String,
        callerSessionId: String,
    ): TempFileAccessResult {
        val leaseId = synchronized(lock) { leaseIdByPath[tempPath] }
            ?: return TempFileAccessResult.NotFound(tempPath)
        return openLease(leaseId, callerAssistantId, callerSessionId)
    }

    fun activeLeases(assistantId: String, sessionId: String): List<SessionTempFileLease> = synchronized(lock) {
        leasesById.values.filter { !it.released && it.assistantId == assistantId && it.sessionId == sessionId }
    }

    internal suspend fun <T> withLease(
        leaseId: String, assistantId: String, sessionId: String, block: suspend (SessionTempFileLease) -> T,
    ): T? {
        val lease = synchronized(lock) {
            val granted = openLease(leaseId, assistantId, sessionId) as? TempFileAccessResult.Granted
                ?: return null
            readers[leaseId] = readers.getOrDefault(leaseId, 0) + 1
            granted.lease
        }
        try {
            return block(lease)
        } finally {
            val cleanup = synchronized(lock) {
                val remaining = readers.getValue(leaseId) - 1
                if (remaining == 0) readers.remove(leaseId) else readers[leaseId] = remaining
                remaining == 0 && leasesById[leaseId]?.released == true
            }
            if (cleanup) deleteLease(lease)
        }
    }

    internal fun releaseLease(leaseId: String) {
        retire { it.leaseId == leaseId }
    }

    internal fun releaseSession(sessionId: String) {
        retire { it.sessionId == sessionId }
    }

    /** 撤销后立即拒绝新读取，已有引用退出后再删除副本。 */
    fun releaseSession(assistantId: String, sessionId: String): SessionTempReleaseReport {
        val (targets, failed) = retire { it.assistantId == assistantId && it.sessionId == sessionId }
        return SessionTempReleaseReport(assistantId, sessionId, targets.map { it.leaseId }, failed)
    }

    private fun retire(matches: (SessionTempFileLease) -> Boolean): Pair<List<SessionTempFileLease>, List<String>> {
        val (targets, ready) = synchronized(lock) {
            val retired = leasesById.values.filter { !it.released && matches(it) }
            retired.forEach { leasesById[it.leaseId] = it.copy(released = true) }
            retired to retired.filter { it.leaseId !in readers }
        }
        return targets to ready.filterNot(::deleteLease).map { it.tempPath }
    }

    private fun deleteLease(lease: SessionTempFileLease): Boolean {
        val deleted = try {
            deletePhysicalFile(lease.tempPath)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w(TAG, "清理会话临时文件失败", error)
            false
        }
        synchronized(lock) {
            val prunable = leasesById.values.filter { it.released && it.leaseId !in readers }
            prunable.take((prunable.size - 256).coerceAtLeast(0)).forEach {
                leasesById.remove(it.leaseId)
                leaseIdByPath.remove(it.tempPath, it.leaseId)
            }
        }
        return deleted
    }

    companion object {
        private const val TAG = "SessionTempMaterializer"
    }
}

/** 文件对外输出的明确保存状态。 */
enum class FileOutputSaveState {
    PENDING_SAVE,
    DOWNLOAD_IN_PROGRESS,
    SAVED_VERIFIED,
}

/** 文件仍停留在待保存态的具体原因。 */
enum class PendingSaveReason {
    PROVIDER_CANCELLED,
    PROVIDER_UNKNOWN_RESULT,
    VERIFICATION_MISMATCH,
    PERMISSION_REVOKED,
}

/**
 * 浏览器下载与 App 落盘写入的统一输出回执。
 *
 * 严格区分「下载已开始」与「已校验写入」：前者尚未确认内容完整落盘，
 * 当提供方取消选择或返回未知状态时，文件保持 [PendingSave] 而不被误报为已保存。
 */
sealed interface FileOutputReceipt {
    val transferId: String
    val displayName: String
    val saveState: FileOutputSaveState
    val isVerifiedSaved: Boolean get() = saveState == FileOutputSaveState.SAVED_VERIFIED

    data class DownloadStarted(
        override val transferId: String,
        override val displayName: String,
        val startedAtEpochMs: Long,
        val sourceDevice: String,
    ) : FileOutputReceipt {
        override val saveState: FileOutputSaveState = FileOutputSaveState.DOWNLOAD_IN_PROGRESS
    }

    data class WriteVerified(
        override val transferId: String,
        override val displayName: String,
        val targetUriOrPath: String,
        val verifiedSha256: String,
        val verifiedSizeBytes: Long,
        val verifiedAtEpochMs: Long,
        val sourceDevice: String,
    ) : FileOutputReceipt {
        override val saveState: FileOutputSaveState = FileOutputSaveState.SAVED_VERIFIED
    }

    data class PendingSave(
        override val transferId: String,
        override val displayName: String,
        val reason: PendingSaveReason,
        val detail: String,
    ) : FileOutputReceipt {
        override val saveState: FileOutputSaveState = FileOutputSaveState.PENDING_SAVE
    }
}

/** 提供方返回的原始输出事件，经 [FileOutputReceiptResolver] 规范化为可展示回执。 */
sealed interface FileOutputProviderEvent {
    data class DownloadInitiated(
        val startedAtEpochMs: Long,
        val sourceDevice: String,
    ) : FileOutputProviderEvent

    class WriteReadBackCompleted(
        val targetUriOrPath: String,
        val expectedSha256: String,
        val actualBytes: ByteArray,
        val verifiedAtEpochMs: Long,
        val sourceDevice: String,
    ) : FileOutputProviderEvent

    data class ProviderCancelled(val detail: String = "用户取消了保存位置选择") : FileOutputProviderEvent
    data class ProviderUnknownResult(val detail: String = "文档提供方未返回明确写入结果") : FileOutputProviderEvent
    data class PermissionRevoked(val detail: String = "目标位置写入权限已失效") : FileOutputProviderEvent
}

/** 将不同输出通道的原始事件收敛为统一回执，杜绝将开始下载或未知结果误记为已保存。 */
object FileOutputReceiptResolver {
    fun resolve(
        transferId: String,
        displayName: String,
        event: FileOutputProviderEvent,
    ): FileOutputReceipt = when (event) {
        is FileOutputProviderEvent.DownloadInitiated -> FileOutputReceipt.DownloadStarted(
            transferId = transferId,
            displayName = displayName,
            startedAtEpochMs = event.startedAtEpochMs,
            sourceDevice = event.sourceDevice,
        )

        is FileOutputProviderEvent.WriteReadBackCompleted -> {
            val actualSha = computeWorkspaceSha256Hex(event.actualBytes)
            if (actualSha == event.expectedSha256) {
                FileOutputReceipt.WriteVerified(
                    transferId = transferId,
                    displayName = displayName,
                    targetUriOrPath = event.targetUriOrPath,
                    verifiedSha256 = actualSha,
                    verifiedSizeBytes = event.actualBytes.size.toLong(),
                    verifiedAtEpochMs = event.verifiedAtEpochMs,
                    sourceDevice = event.sourceDevice,
                )
            } else {
                FileOutputReceipt.PendingSave(
                    transferId = transferId,
                    displayName = displayName,
                    reason = PendingSaveReason.VERIFICATION_MISMATCH,
                    detail = "回读内容摘要不一致，文件仍待保存核对",
                )
            }
        }

        is FileOutputProviderEvent.ProviderCancelled -> FileOutputReceipt.PendingSave(
            transferId = transferId,
            displayName = displayName,
            reason = PendingSaveReason.PROVIDER_CANCELLED,
            detail = event.detail,
        )

        is FileOutputProviderEvent.ProviderUnknownResult -> FileOutputReceipt.PendingSave(
            transferId = transferId,
            displayName = displayName,
            reason = PendingSaveReason.PROVIDER_UNKNOWN_RESULT,
            detail = event.detail,
        )

        is FileOutputProviderEvent.PermissionRevoked -> FileOutputReceipt.PendingSave(
            transferId = transferId,
            displayName = displayName,
            reason = PendingSaveReason.PERMISSION_REVOKED,
            detail = event.detail,
        )
    }
}

/** 计算字节数组的小写十六进制 SHA-256 摘要，用于版本对比与写后回读校验。 */
fun computeWorkspaceSha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val hex = CharArray(digest.size * 2)
    val digits = "0123456789abcdef"
    for (i in digest.indices) {
        val value = digest[i].toInt() and 0xFF
        hex[i * 2] = digits[value ushr 4]
        hex[i * 2 + 1] = digits[value and 0x0F]
    }
    return String(hex)
}
