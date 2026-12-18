package io.zer0.muse.computenode

import io.zer0.common.Logger
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.max
import kotlin.math.min

/**
 * File-level change classification inside a workspace diff summary.
 */
enum class CodeChangeKind {
    ADDED,
    MODIFIED,
    DELETED,
}

/**
 * Reason why unified text diff lines are intentionally withheld and replaced with
 * metadata-only summary output.
 */
enum class DiffSuppressionReason {
    UNAUTHORIZED_OR_REVOKED,
    BINARY_CONTENT,
    OVERSIZED_FILE,
}

/**
 * Raw before/after snapshot of one workspace file inspected by [CodeChangeDiffPreview].
 */
data class WorkspaceFileChangeInput(
    val workspaceId: String,
    val relativePath: String,
    val authorized: Boolean,
    val beforeBytes: ByteArray?,
    val afterBytes: ByteArray?,
    val hasUnsavedLocalEdits: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WorkspaceFileChangeInput) return false
        return workspaceId == other.workspaceId &&
            relativePath == other.relativePath &&
            authorized == other.authorized &&
            beforeBytes.contentEquals(other.beforeBytes) &&
            afterBytes.contentEquals(other.afterBytes) &&
            hasUnsavedLocalEdits == other.hasUnsavedLocalEdits
    }

    override fun hashCode(): Int {
        var result = workspaceId.hashCode()
        result = 31 * result + relativePath.hashCode()
        result = 31 * result + authorized.hashCode()
        result = 31 * result + (beforeBytes?.contentHashCode() ?: 0)
        result = 31 * result + (afterBytes?.contentHashCode() ?: 0)
        result = 31 * result + hasUnsavedLocalEdits.hashCode()
        return result
    }
}

/**
 * Single file entry inside a [WorkspaceChangeSummary].
 */
sealed interface FileDiffPreviewEntry {
    val workspaceId: String
    val relativePath: String
    val changeKind: CodeChangeKind
    val beforeBytesCount: Long
    val afterBytesCount: Long
    val hasUnsavedLocalEdits: Boolean

    data class UnifiedTextDiff(
        override val workspaceId: String,
        override val relativePath: String,
        override val changeKind: CodeChangeKind,
        override val beforeBytesCount: Long,
        override val afterBytesCount: Long,
        override val hasUnsavedLocalEdits: Boolean,
        val addedLines: Int,
        val removedLines: Int,
        val unifiedDiff: String,
    ) : FileDiffPreviewEntry

    data class SummaryOnly(
        override val workspaceId: String,
        override val relativePath: String,
        override val changeKind: CodeChangeKind,
        override val beforeBytesCount: Long,
        override val afterBytesCount: Long,
        override val hasUnsavedLocalEdits: Boolean,
        val suppressionReason: DiffSuppressionReason,
        val summaryText: String,
    ) : FileDiffPreviewEntry
}

/**
 * Scoped summary of added, modified, and deleted files for a single workspace.
 */
data class WorkspaceChangeSummary(
    val workspaceId: String,
    val entries: List<FileDiffPreviewEntry>,
    val addedCount: Int,
    val modifiedCount: Int,
    val deletedCount: Int,
    val suppressedCount: Int,
)

private const val TAG_PAIRED_DEVICE = "PairedDeviceAndDiff"

/**
 * Builds workspace-isolated code change summaries and unified UTF-8 text diffs.
 *
 * Security & resource guardrails:
 * 1. Unauthorized or revoked files are suppressed before reading or decoding content.
 * 2. Files exceeding [maxTextDiffBytes] return metadata-only summaries without decoding.
 * 3. Binary or invalid UTF-8 payloads return metadata-only summaries without leaking bytes.
 */
object CodeChangeDiffPreview {
    const val DEFAULT_MAX_TEXT_DIFF_BYTES: Int = 128 * 1024
    private const val MAX_LCS_DP_CELLS: Int = 250_000

    fun buildSummary(
        workspaceId: String,
        inputs: List<WorkspaceFileChangeInput>,
        maxTextDiffBytes: Int = DEFAULT_MAX_TEXT_DIFF_BYTES,
    ): WorkspaceChangeSummary {
        require(maxTextDiffBytes >= 1) { "maxTextDiffBytes must be >= 1, got $maxTextDiffBytes" }
        val entries = mutableListOf<FileDiffPreviewEntry>()
        var addedCount = 0
        var modifiedCount = 0
        var deletedCount = 0
        var suppressedCount = 0

        for (input in inputs) {
            if (input.workspaceId != workspaceId) continue
            val before = input.beforeBytes
            val after = input.afterBytes
            if (before == null && after == null) continue
            if (before != null && after != null && before.contentEquals(after)) continue

            val changeKind = when {
                before == null && after != null -> CodeChangeKind.ADDED
                before != null && after == null -> CodeChangeKind.DELETED
                else -> CodeChangeKind.MODIFIED
            }

            val entry = buildEntry(
                input = input,
                changeKind = changeKind,
                maxTextDiffBytes = maxTextDiffBytes,
            )
            entries += entry
            when (changeKind) {
                CodeChangeKind.ADDED -> addedCount += 1
                CodeChangeKind.MODIFIED -> modifiedCount += 1
                CodeChangeKind.DELETED -> deletedCount += 1
            }
            if (entry is FileDiffPreviewEntry.SummaryOnly) {
                suppressedCount += 1
            }
        }

        return WorkspaceChangeSummary(
            workspaceId = workspaceId,
            entries = entries,
            addedCount = addedCount,
            modifiedCount = modifiedCount,
            deletedCount = deletedCount,
            suppressedCount = suppressedCount,
        )
    }

    private fun buildEntry(
        input: WorkspaceFileChangeInput,
        changeKind: CodeChangeKind,
        maxTextDiffBytes: Int,
    ): FileDiffPreviewEntry {
        val beforeCount = input.beforeBytes?.size?.toLong() ?: 0L
        val afterCount = input.afterBytes?.size?.toLong() ?: 0L

        if (!input.authorized) {
            return FileDiffPreviewEntry.SummaryOnly(
                workspaceId = input.workspaceId,
                relativePath = input.relativePath,
                changeKind = changeKind,
                beforeBytesCount = beforeCount,
                afterBytesCount = afterCount,
                hasUnsavedLocalEdits = input.hasUnsavedLocalEdits,
                suppressionReason = DiffSuppressionReason.UNAUTHORIZED_OR_REVOKED,
                summaryText = "${changeKind.name} ${input.relativePath} (diff withheld: file access not authorized)",
            )
        }

        val maxSideBytes = max(beforeCount, afterCount)
        if (maxSideBytes > maxTextDiffBytes.toLong()) {
            return FileDiffPreviewEntry.SummaryOnly(
                workspaceId = input.workspaceId,
                relativePath = input.relativePath,
                changeKind = changeKind,
                beforeBytesCount = beforeCount,
                afterBytesCount = afterCount,
                hasUnsavedLocalEdits = input.hasUnsavedLocalEdits,
                suppressionReason = DiffSuppressionReason.OVERSIZED_FILE,
                summaryText = "${changeKind.name} ${input.relativePath} (${beforeCount}B -> ${afterCount}B, exceeds ${maxTextDiffBytes}B text diff limit)",
            )
        }

        val beforeText = decodeStrictUtf8Text(input.beforeBytes)
        val afterText = decodeStrictUtf8Text(input.afterBytes)
        if ((input.beforeBytes != null && beforeText == null) ||
            (input.afterBytes != null && afterText == null)
        ) {
            return FileDiffPreviewEntry.SummaryOnly(
                workspaceId = input.workspaceId,
                relativePath = input.relativePath,
                changeKind = changeKind,
                beforeBytesCount = beforeCount,
                afterBytesCount = afterCount,
                hasUnsavedLocalEdits = input.hasUnsavedLocalEdits,
                suppressionReason = DiffSuppressionReason.BINARY_CONTENT,
                summaryText = "${changeKind.name} ${input.relativePath} (${beforeCount}B -> ${afterCount}B, binary or non-UTF-8 content)",
            )
        }

        val oldLines = splitLines(beforeText)
        val newLines = splitLines(afterText)
        val rendered = renderUnifiedDiff(
            relativePath = input.relativePath,
            changeKind = changeKind,
            oldLines = oldLines,
            newLines = newLines,
        )
        return FileDiffPreviewEntry.UnifiedTextDiff(
            workspaceId = input.workspaceId,
            relativePath = input.relativePath,
            changeKind = changeKind,
            beforeBytesCount = beforeCount,
            afterBytesCount = afterCount,
            hasUnsavedLocalEdits = input.hasUnsavedLocalEdits,
            addedLines = rendered.addedLines,
            removedLines = rendered.removedLines,
            unifiedDiff = rendered.diffText,
        )
    }

    private fun decodeStrictUtf8Text(bytes: ByteArray?): String? {
        if (bytes == null) return null
        if (bytes.isEmpty()) return ""
        for (b in bytes) {
            if (b == 0.toByte()) return null
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded = try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (error: CharacterCodingException) {
            Logger.w(TAG_PAIRED_DEVICE, "Non-UTF-8 file payload suppressed from text diff preview", error)
            return null
        }
        var controlChars = 0
        for (ch in decoded) {
            if (ch.code < 0x20 && ch != '\n' && ch != '\r' && ch != '\t') {
                controlChars += 1
            }
        }
        // Treat payloads with suspicious control characters as binary to avoid garbled previews.
        return if (controlChars > 0) null else decoded
    }

    private fun splitLines(text: String?): List<String> {
        if (text.isNullOrEmpty()) return emptyList()
        return text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    }

    private data class RenderedDiff(
        val diffText: String,
        val addedLines: Int,
        val removedLines: Int,
    )

    private enum class DiffOpKind { CONTEXT, REMOVE, ADD }

    private data class DiffLineOp(
        val kind: DiffOpKind,
        val text: String,
    )

    private fun renderUnifiedDiff(
        relativePath: String,
        changeKind: CodeChangeKind,
        oldLines: List<String>,
        newLines: List<String>,
    ): RenderedDiff {
        val oldHeader = if (changeKind == CodeChangeKind.ADDED) "/dev/null" else "a/$relativePath"
        val newHeader = if (changeKind == CodeChangeKind.DELETED) "/dev/null" else "b/$relativePath"

        val ops = computeLineOps(oldLines, newLines)
        var added = 0
        var removed = 0
        val body = buildString {
            append("--- ").append(oldHeader).append('\n')
            append("+++ ").append(newHeader).append('\n')
            val oldStart = if (oldLines.isEmpty()) 0 else 1
            val newStart = if (newLines.isEmpty()) 0 else 1
            append("@@ -").append(oldStart).append(',').append(oldLines.size)
                .append(" +").append(newStart).append(',').append(newLines.size).append(" @@\n")
            for (op in ops) {
                when (op.kind) {
                    DiffOpKind.CONTEXT -> append(' ').append(op.text).append('\n')
                    DiffOpKind.REMOVE -> {
                        removed += 1
                        append('-').append(op.text).append('\n')
                    }
                    DiffOpKind.ADD -> {
                        added += 1
                        append('+').append(op.text).append('\n')
                    }
                }
            }
        }
        return RenderedDiff(diffText = body.trimEnd('\n'), addedLines = added, removedLines = removed)
    }

    private fun computeLineOps(
        oldLines: List<String>,
        newLines: List<String>,
    ): List<DiffLineOp> {
        var prefix = 0
        val minLen = min(oldLines.size, newLines.size)
        while (prefix < minLen && oldLines[prefix] == newLines[prefix]) {
            prefix += 1
        }
        var suffix = 0
        while (suffix < (minLen - prefix) &&
            oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
        ) {
            suffix += 1
        }

        val midOld = oldLines.subList(prefix, oldLines.size - suffix)
        val midNew = newLines.subList(prefix, newLines.size - suffix)
        val ops = mutableListOf<DiffLineOp>()
        for (i in 0 until prefix) {
            ops += DiffLineOp(DiffOpKind.CONTEXT, oldLines[i])
        }

        if (midOld.isNotEmpty() || midNew.isNotEmpty()) {
            val cells = midOld.size.toLong() * midNew.size.toLong()
            if (cells <= MAX_LCS_DP_CELLS.toLong()) {
                ops += lcsDiffOps(midOld, midNew)
            } else {
                // Bound memory on pathological inputs while still producing a valid unified diff.
                midOld.forEach { ops += DiffLineOp(DiffOpKind.REMOVE, it) }
                midNew.forEach { ops += DiffLineOp(DiffOpKind.ADD, it) }
            }
        }

        for (i in (oldLines.size - suffix) until oldLines.size) {
            ops += DiffLineOp(DiffOpKind.CONTEXT, oldLines[i])
        }
        return ops
    }

    private fun lcsDiffOps(
        oldSlice: List<String>,
        newSlice: List<String>,
    ): List<DiffLineOp> {
        val m = oldSlice.size
        val n = newSlice.size
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in m - 1 downTo 0) {
            for (j in n - 1 downTo 0) {
                dp[i][j] = if (oldSlice[i] == newSlice[j]) {
                    dp[i + 1][j + 1] + 1
                } else {
                    max(dp[i + 1][j], dp[i][j + 1])
                }
            }
        }
        val result = mutableListOf<DiffLineOp>()
        var i = 0
        var j = 0
        while (i < m && j < n) {
            when {
                oldSlice[i] == newSlice[j] -> {
                    result += DiffLineOp(DiffOpKind.CONTEXT, oldSlice[i])
                    i += 1
                    j += 1
                }
                dp[i + 1][j] >= dp[i][j + 1] -> {
                    result += DiffLineOp(DiffOpKind.REMOVE, oldSlice[i])
                    i += 1
                }
                else -> {
                    result += DiffLineOp(DiffOpKind.ADD, newSlice[j])
                    j += 1
                }
            }
        }
        while (i < m) {
            result += DiffLineOp(DiffOpKind.REMOVE, oldSlice[i])
            i += 1
        }
        while (j < n) {
            result += DiffLineOp(DiffOpKind.ADD, newSlice[j])
            j += 1
        }
        return result
    }
}

/**
 * Connectivity state for the active paired computer node.
 */
enum class PairedNodeLinkState {
    ONLINE,
    OFFLINE,
    UNPAIRED,
}

/**
 * Sync item mutation type exchanged during reconnect delta sync.
 */
enum class SyncItemOperation {
    UPSERT,
    TOMBSTONE,
}

/**
 * Versioned remote item replicated between a paired computer and the phone.
 */
data class RemoteSyncItem(
    val itemId: String,
    val sequence: Long,
    val digest: String,
    val operation: SyncItemOperation = SyncItemOperation.UPSERT,
    val summary: String = "",
)

/**
 * Snapshot of the last confirmed remote state preserved while the paired computer is offline.
 */
data class LastConfirmedRemoteState(
    val nodeId: String,
    val lastConfirmedSequence: Long,
    val confirmedAtEpochMs: Long,
    val cachedItemIds: Set<String>,
    val staleOfflineNotice: Boolean,
)

/**
 * Feature availability matrix proving phone-local workflows remain usable offline.
 */
data class LocalFeatureAvailability(
    val phoneLocalChatAvailable: Boolean,
    val phoneLocalFilesAvailable: Boolean,
    val remoteExecutionAvailable: Boolean,
    val remotePauseReason: String?,
)

/**
 * Reconnect synchronization plan containing only missing or newer items.
 */
data class DeltaSyncPlan(
    val nodeId: String,
    val accepted: Boolean,
    val itemsToApply: List<RemoteSyncItem>,
    val skippedAlreadyPresentIds: List<String>,
    val ignoredStaleIds: List<String>,
    val clearedRevokedCacheIds: List<String>,
)

/**
 * Result of checking whether an incoming receipt from a paired node may enter the current session.
 */
sealed interface NodeReceiptDecision {
    val nodeId: String
    val receiptId: String

    data class Accepted(
        override val nodeId: String,
        override val receiptId: String,
    ) : NodeReceiptDecision

    data class RejectedRevokedNode(
        override val nodeId: String,
        override val receiptId: String,
        val activeNodeId: String?,
    ) : NodeReceiptDecision
}

/**
 * Coordinates phone-first offline degradation, reconnect delta sync, and node receipt revocation.
 *
 * Guarantees:
 * - Phone-local chat and files stay available regardless of paired computer offline/unpaired state.
 * - Offline transitions preserve the last confirmed remote state with a stale-offline marker.
 * - Reconnect applies only missing or strictly newer items and ignores duplicate or stale replays.
 * - Unpairing or switching nodes revokes old node receipts so stale callbacks cannot write into
 *   the current session.
 */
class PairedDeviceSyncCoordinator {
    private val lock = ReentrantLock()
    private var activeNodeId: String? = null
    private var linkState: PairedNodeLinkState = PairedNodeLinkState.UNPAIRED
    private val revokedNodeIds = HashSet<String>()
    private val appliedItems = LinkedHashMap<String, RemoteSyncItem>()
    private val cachedRemoteIds = LinkedHashSet<String>()
    private var lastConfirmed: LastConfirmedRemoteState? = null

    fun activeNodeId(): String? = lock.withLock { activeNodeId }

    fun linkState(): PairedNodeLinkState = lock.withLock { linkState }

    fun lastConfirmedRemoteState(): LastConfirmedRemoteState? = lock.withLock { lastConfirmed }

    fun cachedRemoteItemIds(): Set<String> = lock.withLock { cachedRemoteIds.toSet() }

    /**
     * Pairs [nodeId] as the active node. Switching from another node automatically
     * revokes the previous node's receipt authority and clears its remote cache.
     */
    fun pairNode(nodeId: String, nowEpochMs: Long) {
        require(nodeId.isNotBlank()) { "nodeId must not be blank" }
        lock.withLock {
            val previous = activeNodeId
            if (previous != null && previous != nodeId) {
                revokedNodeIds += previous
                appliedItems.clear()
                cachedRemoteIds.clear()
            }
            revokedNodeIds.remove(nodeId)
            activeNodeId = nodeId
            linkState = PairedNodeLinkState.ONLINE
            lastConfirmed = LastConfirmedRemoteState(
                nodeId = nodeId,
                lastConfirmedSequence = lastConfirmed?.takeIf { it.nodeId == nodeId }?.lastConfirmedSequence ?: 0L,
                confirmedAtEpochMs = nowEpochMs,
                cachedItemIds = cachedRemoteIds.toSet(),
                staleOfflineNotice = false,
            )
        }
    }

    /**
     * Marks the active paired computer offline while preserving the last confirmed remote state.
     */
    fun markOffline() {
        lock.withLock {
            if (activeNodeId == null) return
            linkState = PairedNodeLinkState.OFFLINE
            lastConfirmed = lastConfirmed?.copy(staleOfflineNotice = true)
        }
    }

    /**
     * Unpairs [nodeId], revokes all future receipts from it, and clears its cached remote items.
     */
    fun unpair(nodeId: String) {
        lock.withLock {
            revokedNodeIds += nodeId
            if (activeNodeId == nodeId) {
                activeNodeId = null
                linkState = PairedNodeLinkState.UNPAIRED
                appliedItems.clear()
                cachedRemoteIds.clear()
                lastConfirmed = null
            }
        }
    }

    /**
     * Reports phone-local and remote availability. Phone-local features never degrade
     * when a paired computer goes offline or is unpaired.
     */
    fun localAvailability(): LocalFeatureAvailability = lock.withLock {
        when (linkState) {
            PairedNodeLinkState.ONLINE -> LocalFeatureAvailability(
                phoneLocalChatAvailable = true,
                phoneLocalFilesAvailable = true,
                remoteExecutionAvailable = activeNodeId != null,
                remotePauseReason = null,
            )
            PairedNodeLinkState.OFFLINE -> LocalFeatureAvailability(
                phoneLocalChatAvailable = true,
                phoneLocalFilesAvailable = true,
                remoteExecutionAvailable = false,
                remotePauseReason = "Paired computer ${activeNodeId.orEmpty()} is offline; phone-local actions remain available",
            )
            PairedNodeLinkState.UNPAIRED -> LocalFeatureAvailability(
                phoneLocalChatAvailable = true,
                phoneLocalFilesAvailable = true,
                remoteExecutionAvailable = false,
                remotePauseReason = "No paired computer is connected; phone-local actions remain available",
            )
        }
    }

    /**
     * Validates whether a receipt from [nodeId] is authorized to enter the current session.
     */
    fun acceptReceipt(nodeId: String, receiptId: String): NodeReceiptDecision = lock.withLock {
        if (nodeId == activeNodeId && nodeId !in revokedNodeIds && linkState != PairedNodeLinkState.UNPAIRED) {
            NodeReceiptDecision.Accepted(nodeId = nodeId, receiptId = receiptId)
        } else {
            NodeReceiptDecision.RejectedRevokedNode(
                nodeId = nodeId,
                receiptId = receiptId,
                activeNodeId = activeNodeId,
            )
        }
    }

    /**
     * Computes and applies an idempotent delta sync upon reconnect for [nodeId].
     * Only missing or newer-sequence items are applied; already-present and stale replays
     * (including stale tombstones) are skipped.
     */
    fun reconnectAndSyncDelta(
        nodeId: String,
        remoteCatalog: List<RemoteSyncItem>,
        nowEpochMs: Long,
    ): DeltaSyncPlan = lock.withLock {
        if (nodeId != activeNodeId || nodeId in revokedNodeIds || linkState == PairedNodeLinkState.UNPAIRED) {
            return@withLock DeltaSyncPlan(
                nodeId = nodeId,
                accepted = false,
                itemsToApply = emptyList(),
                skippedAlreadyPresentIds = emptyList(),
                ignoredStaleIds = emptyList(),
                clearedRevokedCacheIds = emptyList(),
            )
        }

        linkState = PairedNodeLinkState.ONLINE
        val itemsToApply = mutableListOf<RemoteSyncItem>()
        val skippedAlreadyPresent = mutableListOf<String>()
        val ignoredStale = mutableListOf<String>()
        val clearedCache = mutableListOf<String>()
        var maxSeq = lastConfirmed?.lastConfirmedSequence ?: 0L

        for (candidate in remoteCatalog.sortedBy { it.sequence }) {
            val existing = appliedItems[candidate.itemId]
            when {
                existing != null && candidate.sequence < existing.sequence -> {
                    ignoredStale += candidate.itemId
                }
                existing != null &&
                    candidate.sequence == existing.sequence &&
                    candidate.digest == existing.digest &&
                    candidate.operation == existing.operation -> {
                    skippedAlreadyPresent += candidate.itemId
                }
                else -> {
                    itemsToApply += candidate
                    appliedItems[candidate.itemId] = candidate
                    when (candidate.operation) {
                        SyncItemOperation.UPSERT -> cachedRemoteIds += candidate.itemId
                        SyncItemOperation.TOMBSTONE -> {
                            if (cachedRemoteIds.remove(candidate.itemId)) {
                                clearedCache += candidate.itemId
                            }
                        }
                    }
                    maxSeq = max(maxSeq, candidate.sequence)
                }
            }
        }

        lastConfirmed = LastConfirmedRemoteState(
            nodeId = nodeId,
            lastConfirmedSequence = maxSeq,
            confirmedAtEpochMs = nowEpochMs,
            cachedItemIds = cachedRemoteIds.toSet(),
            staleOfflineNotice = false,
        )

        DeltaSyncPlan(
            nodeId = nodeId,
            accepted = true,
            itemsToApply = itemsToApply,
            skippedAlreadyPresentIds = skippedAlreadyPresent,
            ignoredStaleIds = ignoredStale,
            clearedRevokedCacheIds = clearedCache,
        )
    }
}

/**
 * Semantic version triple used for app-to-node capability compatibility checks.
 */
data class SemanticVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<SemanticVersion> {
    init {
        require(major >= 0 && minor >= 0 && patch >= 0) {
            "Version numbers must be non-negative: $major.$minor.$patch"
        }
    }

    override fun compareTo(other: SemanticVersion): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        fun parse(raw: String): SemanticVersion? {
            val normalized = raw.trim().removePrefix("v").substringBefore('-').substringBefore('+')
            val parts = normalized.split('.')
            if (parts.size != 3) return null
            val major = parts[0].toIntOrNull() ?: return null
            val minor = parts[1].toIntOrNull() ?: return null
            val patch = parts[2].toIntOrNull() ?: return null
            if (major < 0 || minor < 0 || patch < 0) return null
            return SemanticVersion(major = major, minor = minor, patch = patch)
        }
    }
}

/**
 * Capabilities negotiated between the mobile app and a paired computer node.
 */
enum class PairedCapability {
    MATERIAL_SYNC,
    TERMINAL_EXEC,
    REMOTE_FILE_DIFF,
    WORKSPACE_GIT,
    ACP_EXTERNAL_AGENT,
    WINDOW_AUTOMATION,
}

data class CapabilityVersionRequirement(
    val capability: PairedCapability,
    val minAppVersion: SemanticVersion,
    val minNodeVersion: SemanticVersion,
)

enum class CapabilityCompatStatus {
    COMPATIBLE,
    NODE_UPGRADE_REQUIRED,
    APP_UPGRADE_REQUIRED,
    INCOMPATIBLE_BOTH,
}

data class CapabilityCompatibilityEntry(
    val capability: PairedCapability,
    val status: CapabilityCompatStatus,
    val usable: Boolean,
    val detail: String,
)

data class DeviceCompatibilityReport(
    val appVersion: SemanticVersion,
    val nodeVersion: SemanticVersion,
    val entries: List<CapabilityCompatibilityEntry>,
    val usableCapabilities: Set<PairedCapability>,
    val affectedCapabilities: Set<PairedCapability>,
)

/**
 * Evaluates capability-level version compatibility between the phone app and paired node.
 * Incompatible capabilities are explicitly surfaced while compatible capabilities remain usable.
 */
object PairedDeviceVersionCompatibility {

    fun defaultRequirements(): List<CapabilityVersionRequirement> = listOf(
        CapabilityVersionRequirement(
            capability = PairedCapability.MATERIAL_SYNC,
            minAppVersion = SemanticVersion(2, 6, 0),
            minNodeVersion = SemanticVersion(1, 0, 0),
        ),
        CapabilityVersionRequirement(
            capability = PairedCapability.TERMINAL_EXEC,
            minAppVersion = SemanticVersion(2, 6, 0),
            minNodeVersion = SemanticVersion(1, 1, 0),
        ),
        CapabilityVersionRequirement(
            capability = PairedCapability.REMOTE_FILE_DIFF,
            minAppVersion = SemanticVersion(2, 7, 0),
            minNodeVersion = SemanticVersion(1, 2, 0),
        ),
        CapabilityVersionRequirement(
            capability = PairedCapability.WORKSPACE_GIT,
            minAppVersion = SemanticVersion(2, 7, 0),
            minNodeVersion = SemanticVersion(1, 2, 0),
        ),
        CapabilityVersionRequirement(
            capability = PairedCapability.ACP_EXTERNAL_AGENT,
            minAppVersion = SemanticVersion(2, 7, 0),
            minNodeVersion = SemanticVersion(1, 3, 0),
        ),
        CapabilityVersionRequirement(
            capability = PairedCapability.WINDOW_AUTOMATION,
            minAppVersion = SemanticVersion(2, 8, 0),
            minNodeVersion = SemanticVersion(1, 4, 0),
        ),
    )

    fun evaluate(
        appVersion: SemanticVersion,
        nodeVersion: SemanticVersion,
        requirements: List<CapabilityVersionRequirement> = defaultRequirements(),
    ): DeviceCompatibilityReport {
        val entries = mutableListOf<CapabilityCompatibilityEntry>()
        val usable = LinkedHashSet<PairedCapability>()
        val affected = LinkedHashSet<PairedCapability>()

        for (req in requirements) {
            val appOk = appVersion >= req.minAppVersion
            val nodeOk = nodeVersion >= req.minNodeVersion
            val status = when {
                appOk && nodeOk -> CapabilityCompatStatus.COMPATIBLE
                appOk && !nodeOk -> CapabilityCompatStatus.NODE_UPGRADE_REQUIRED
                !appOk && nodeOk -> CapabilityCompatStatus.APP_UPGRADE_REQUIRED
                else -> CapabilityCompatStatus.INCOMPATIBLE_BOTH
            }
            val detail = when (status) {
                CapabilityCompatStatus.COMPATIBLE ->
                    "${req.capability.name} is compatible (app $appVersion, node $nodeVersion)"
                CapabilityCompatStatus.NODE_UPGRADE_REQUIRED ->
                    "${req.capability.name} requires node >= ${req.minNodeVersion} (current $nodeVersion)"
                CapabilityCompatStatus.APP_UPGRADE_REQUIRED ->
                    "${req.capability.name} requires app >= ${req.minAppVersion} (current $appVersion)"
                CapabilityCompatStatus.INCOMPATIBLE_BOTH ->
                    "${req.capability.name} requires app >= ${req.minAppVersion} and node >= ${req.minNodeVersion}"
            }
            val isUsable = status == CapabilityCompatStatus.COMPATIBLE
            if (isUsable) {
                usable += req.capability
            } else {
                affected += req.capability
            }
            entries += CapabilityCompatibilityEntry(
                capability = req.capability,
                status = status,
                usable = isUsable,
                detail = detail,
            )
        }

        return DeviceCompatibilityReport(
            appVersion = appVersion,
            nodeVersion = nodeVersion,
            entries = entries,
            usableCapabilities = usable,
            affectedCapabilities = affected,
        )
    }
}

/**
 * Ownership boundary separating user manual terminals from assistant-managed terminals.
 */
enum class TerminalOwnerKind {
    USER_MANUAL,
    ASSISTANT_MANAGED,
}

/**
 * Provenance recorded on every pending command proposal.
 */
enum class CommandProposalSource {
    ASSISTANT_SUGGESTION,
    USER_QUICK_ACTION,
    WORKFLOW_STEP,
}

enum class CommandProposalStatus {
    PENDING_USER_CONFIRMATION,
    EXECUTED_BY_USER,
    DISMISSED,
}

/**
 * Registered terminal instance uniquely addressed by [terminalId] even when multiple
 * terminals share the same [displayName].
 */
data class TerminalInstance(
    val terminalId: String,
    val displayName: String,
    val ownerKind: TerminalOwnerKind,
)

/**
 * Command proposal waiting for explicit user confirmation on a specific terminal.
 */
data class TerminalCommandProposal(
    val proposalId: String,
    val targetTerminalId: String,
    val command: String,
    val source: CommandProposalSource,
    val status: CommandProposalStatus = CommandProposalStatus.PENDING_USER_CONFIRMATION,
    val autoExecuted: Boolean = false,
)

/**
 * Outcome of proposing or attempting direct assistant execution against a terminal.
 */
sealed interface TerminalProposalOutcome {
    data class QueuedForConfirmation(
        val proposal: TerminalCommandProposal,
    ) : TerminalProposalOutcome

    data class AssistantCommandExecuted(
        val terminalId: String,
        val command: String,
    ) : TerminalProposalOutcome

    data class RejectedCrossBoundary(
        val targetTerminalId: String,
        val reason: String,
    ) : TerminalProposalOutcome

    data class RejectedUnknownTerminal(
        val targetTerminalId: String,
    ) : TerminalProposalOutcome
}

/**
 * Isolates user manual terminals from assistant-managed terminals.
 *
 * - Proposals routed to a selected [TerminalOwnerKind.USER_MANUAL] terminal are queued
 *   strictly on its exact [TerminalInstance.terminalId] (even when duplicate display names
 *   coexist) and never auto-execute.
 * - Direct assistant execution is permitted only on [TerminalOwnerKind.ASSISTANT_MANAGED]
 *   terminals and rejected across the manual-terminal boundary.
 */
class TerminalProposalCoordinator {
    private val lock = ReentrantLock()
    private val terminals = LinkedHashMap<String, TerminalInstance>()
    private val proposalsByTerminal = HashMap<String, MutableList<TerminalCommandProposal>>()
    private val executedLogByTerminal = HashMap<String, MutableList<String>>()

    fun registerTerminal(instance: TerminalInstance) {
        require(instance.terminalId.isNotBlank()) { "terminalId must not be blank" }
        lock.withLock {
            terminals[instance.terminalId] = instance
            proposalsByTerminal.getOrPut(instance.terminalId) { mutableListOf() }
            executedLogByTerminal.getOrPut(instance.terminalId) { mutableListOf() }
        }
    }

    /**
     * Queues a pending command proposal on the exact [targetTerminalId] without executing it.
     */
    fun proposeCommandForManualTerminal(
        proposalId: String,
        targetTerminalId: String,
        command: String,
        source: CommandProposalSource,
    ): TerminalProposalOutcome {
        require(proposalId.isNotBlank()) { "proposalId must not be blank" }
        require(command.isNotBlank()) { "command must not be blank" }
        return lock.withLock {
            val terminal = terminals[targetTerminalId]
                ?: return@withLock TerminalProposalOutcome.RejectedUnknownTerminal(targetTerminalId)
            if (terminal.ownerKind != TerminalOwnerKind.USER_MANUAL) {
                return@withLock TerminalProposalOutcome.RejectedCrossBoundary(
                    targetTerminalId = targetTerminalId,
                    reason = "Manual proposals must target a USER_MANUAL terminal, not ${terminal.ownerKind}",
                )
            }
            val proposal = TerminalCommandProposal(
                proposalId = proposalId,
                targetTerminalId = targetTerminalId,
                command = command,
                source = source,
                status = CommandProposalStatus.PENDING_USER_CONFIRMATION,
                autoExecuted = false,
            )
            proposalsByTerminal.getOrPut(targetTerminalId) { mutableListOf() }.add(proposal)
            TerminalProposalOutcome.QueuedForConfirmation(proposal)
        }
    }

    /**
     * Executes an assistant-driven command only when [targetTerminalId] is an
     * [TerminalOwnerKind.ASSISTANT_MANAGED] terminal.
     */
    fun executeAssistantCommand(
        targetTerminalId: String,
        command: String,
    ): TerminalProposalOutcome {
        require(command.isNotBlank()) { "command must not be blank" }
        return lock.withLock {
            val terminal = terminals[targetTerminalId]
                ?: return@withLock TerminalProposalOutcome.RejectedUnknownTerminal(targetTerminalId)
            if (terminal.ownerKind != TerminalOwnerKind.ASSISTANT_MANAGED) {
                return@withLock TerminalProposalOutcome.RejectedCrossBoundary(
                    targetTerminalId = targetTerminalId,
                    reason = "Assistant cannot directly execute commands inside USER_MANUAL terminal $targetTerminalId",
                )
            }
            executedLogByTerminal.getOrPut(targetTerminalId) { mutableListOf() }.add(command)
            TerminalProposalOutcome.AssistantCommandExecuted(
                terminalId = targetTerminalId,
                command = command,
            )
        }
    }

    /**
     * Confirms and executes one pending proposal explicitly selected by the user.
     */
    fun confirmAndExecuteProposal(
        terminalId: String,
        proposalId: String,
    ): TerminalCommandProposal? = lock.withLock {
        val list = proposalsByTerminal[terminalId] ?: return@withLock null
        val index = list.indexOfFirst { it.proposalId == proposalId }
        if (index < 0) return@withLock null
        val existing = list[index]
        if (existing.status != CommandProposalStatus.PENDING_USER_CONFIRMATION) return@withLock existing
        val confirmed = existing.copy(status = CommandProposalStatus.EXECUTED_BY_USER)
        list[index] = confirmed
        executedLogByTerminal.getOrPut(terminalId) { mutableListOf() }.add(confirmed.command)
        confirmed
    }

    fun dismissProposal(
        terminalId: String,
        proposalId: String,
    ): TerminalCommandProposal? = lock.withLock {
        val list = proposalsByTerminal[terminalId] ?: return@withLock null
        val index = list.indexOfFirst { it.proposalId == proposalId }
        if (index < 0) return@withLock null
        val dismissed = list[index].copy(status = CommandProposalStatus.DISMISSED)
        list[index] = dismissed
        dismissed
    }

    fun proposalsFor(terminalId: String): List<TerminalCommandProposal> = lock.withLock {
        proposalsByTerminal[terminalId]?.toList().orEmpty()
    }

    fun executedCommandsFor(terminalId: String): List<String> = lock.withLock {
        executedLogByTerminal[terminalId]?.toList().orEmpty()
    }
}
