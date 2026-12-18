package io.zer0.muse.runtime

import kotlinx.serialization.Serializable

@Serializable
enum class RuntimeInstallPhase {
    IDLE,
    SELECTING,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    EXTRACTING,
    SELF_CHECKING,
    READY_TO_SWITCH,
    SWITCHING,
    COMPLETED,
    FAILED_RETRYABLE,
    FAILED_PERMANENT,
    CANCELLED,

    ;

    val canResume: Boolean
        get() = when (this) {
            SELECTING, DOWNLOADING, PAUSED, VERIFYING, EXTRACTING, SELF_CHECKING,
            READY_TO_SWITCH, SWITCHING, FAILED_RETRYABLE, CANCELLED,
            -> true
            IDLE, COMPLETED, FAILED_PERMANENT -> false
        }

    internal val interruptedUpdate: Boolean
        get() = canResume && this != FAILED_RETRYABLE && this != CANCELLED
}

@Serializable
enum class RuntimeInstallKind { DOWNLOAD, REPAIR, LOCAL_ARCHIVE, UPDATE }

@Serializable
data class RuntimeInstallOperation(
    val operationId: String,
    val runtimeId: String,
    val abi: String,
    val revision: String,
    val phase: RuntimeInstallPhase,
    val sourceTrust: RuntimeSourceTrust = RuntimeSourceTrust.CHECKSUM_PINNED,
    val expectedSha256: String? = null,
    val sourceUrl: String = "",
    val sourceIndex: Int = 0,
    val archivePath: String = "",
    val partPath: String = "",
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val attemptCount: Int = 0,
    val lastError: String? = null,
    val cancelReason: String? = null,
    val updatedAt: Long,
    val etag: String? = null,
    val lastModified: String? = null,
    val kind: RuntimeInstallKind = RuntimeInstallKind.DOWNLOAD,
    val manifest: RuntimeManifest? = null,
    val manifestCandidates: List<ManifestCandidate> = emptyList(),
    val directoryRevision: String? = null,
    val serviceRequestId: String? = null,
    internal val updateFrom: RuntimeGeneration? = null,
    internal val origin: RuntimeInstallOrigin? = null,
) {
    internal val isLocalArchive: Boolean get() = kind == RuntimeInstallKind.LOCAL_ARCHIVE || sourceUrl == "local-file"
}
