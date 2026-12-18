package io.zer0.muse.diagnostic

/**
 * 快捷入口（桌面长按快捷方式、桌面小组件、系统分享）启动请求。
 */
data class QuickEntryLaunchRequest(
    val targetAssistantId: String,
    val targetSessionId: String?,
    val availableAssistantIds: Set<String>,
    val disabledAssistantIds: Set<String> = emptySet(),
    val isDeviceLocked: Boolean = false,
    val pendingDraftText: String = "",
    val draftSavedAtMs: Long? = null,
    val nowMs: Long = 0L,
    val draftTtlMs: Long = DEFAULT_QUICK_ASK_DRAFT_TTL_MS,
    val targetSessionIsGenerating: Boolean = false,
) {
    companion object {
        const val DEFAULT_QUICK_ASK_DRAFT_TTL_MS: Long = 30L * 60L * 1000L
    }
}

/**
 * 快聊草稿恢复状态：过期默认保留可恢复文本，不静默清空也不自动发送。
 */
sealed interface QuickAskDraftState {
    data object Empty : QuickAskDraftState

    data class ActiveRestorable(
        val text: String,
        val targetSessionId: String?,
    ) : QuickAskDraftState

    data class ExpiredRecoverable(
        val recoverableText: String,
        val targetSessionId: String?,
        val expiredByMs: Long,
    ) : QuickAskDraftState

    /** 目标会话正在生成中：暂存草稿供继续编辑，不覆盖或打断生成。 */
    data class HeldWhileGenerating(
        val recoverableText: String,
        val targetSessionId: String?,
    ) : QuickAskDraftState
}

enum class QuickEntryTargetStatus {
    READY,
    ASSISTANT_MISSING,
    ASSISTANT_DISABLED,
}

data class QuickEntryLaunchDecision(
    val targetStatus: QuickEntryTargetStatus,
    val canOpenTargetSession: Boolean,
    val resolvedAssistantId: String?,
    val resolvedSessionId: String?,
    val showPrivateContent: Boolean,
    val requireUnlockForHistory: Boolean,
    val draftState: QuickAskDraftState,
    val shouldOfferRebuildShortcut: Boolean,
)

enum class QuickEntryUserAction {
    SEND,
    CANCEL_KEEP_DRAFT,
    CANCEL_DISCARD_DRAFT,
}

data class QuickEntryActionOutcome(
    val autoSent: Boolean,
    val sentMessage: String?,
    val preservedRecoverableDraft: String?,
    val returnToSessionId: String?,
)

/**
 * 快捷入口与快聊小窗启动校验：
 * 1. 验证目标助手存在且启用，异常时不误打开其他无关会话，并提示重建入口。
 * 2. 锁屏状态下隐藏私密历史与草稿正文，防止锁屏信息泄露。
 * 3. 草稿在期限内直接续接，过期后作为可恢复文本保留而非静默丢弃或自动发送。
 */
object QuickEntryLaunchContract {
    fun evaluateLaunch(request: QuickEntryLaunchRequest): QuickEntryLaunchDecision {
        val targetStatus = when {
            request.targetAssistantId.isBlank() || request.targetAssistantId !in request.availableAssistantIds ->
                QuickEntryTargetStatus.ASSISTANT_MISSING
            request.targetAssistantId in request.disabledAssistantIds ->
                QuickEntryTargetStatus.ASSISTANT_DISABLED
            else -> QuickEntryTargetStatus.READY
        }

        val canOpen = targetStatus == QuickEntryTargetStatus.READY
        val showPrivate = !request.isDeviceLocked && canOpen
        val draftState = resolveQuickAskDraft(
            draftText = request.pendingDraftText,
            draftSavedAtMs = request.draftSavedAtMs,
            nowMs = request.nowMs,
            draftTtlMs = request.draftTtlMs,
            targetSessionId = if (canOpen) request.targetSessionId else null,
            sessionIsGenerating = request.targetSessionIsGenerating,
        )

        return QuickEntryLaunchDecision(
            targetStatus = targetStatus,
            canOpenTargetSession = canOpen,
            resolvedAssistantId = if (canOpen) request.targetAssistantId else null,
            resolvedSessionId = if (canOpen) request.targetSessionId else null,
            showPrivateContent = showPrivate,
            requireUnlockForHistory = request.isDeviceLocked,
            draftState = draftState,
            shouldOfferRebuildShortcut = !canOpen,
        )
    }

    fun resolveQuickAskDraft(
        draftText: String,
        draftSavedAtMs: Long?,
        nowMs: Long,
        draftTtlMs: Long,
        targetSessionId: String?,
        sessionIsGenerating: Boolean,
    ): QuickAskDraftState {
        val cleaned = draftText.trim()
        if (cleaned.isEmpty()) return QuickAskDraftState.Empty
        if (sessionIsGenerating) {
            return QuickAskDraftState.HeldWhileGenerating(
                recoverableText = draftText,
                targetSessionId = targetSessionId,
            )
        }
        if (draftSavedAtMs == null || draftTtlMs <= 0L) {
            return QuickAskDraftState.ActiveRestorable(
                text = draftText,
                targetSessionId = targetSessionId,
            )
        }
        val ageMs = (nowMs - draftSavedAtMs).coerceAtLeast(0L)
        return if (ageMs <= draftTtlMs) {
            QuickAskDraftState.ActiveRestorable(
                text = draftText,
                targetSessionId = targetSessionId,
            )
        } else {
            QuickAskDraftState.ExpiredRecoverable(
                recoverableText = draftText,
                targetSessionId = targetSessionId,
                expiredByMs = ageMs - draftTtlMs,
            )
        }
    }

    /** 取消快捷提问时严禁自动发送，默认保留草稿可恢复文本。 */
    fun handleUserAction(
        action: QuickEntryUserAction,
        draftText: String,
        targetSessionId: String?,
    ): QuickEntryActionOutcome {
        return when (action) {
            QuickEntryUserAction.SEND -> {
                val cleaned = draftText.trim()
                if (cleaned.isEmpty()) {
                    QuickEntryActionOutcome(
                        autoSent = false,
                        sentMessage = null,
                        preservedRecoverableDraft = null,
                        returnToSessionId = targetSessionId,
                    )
                } else {
                    QuickEntryActionOutcome(
                        autoSent = true,
                        sentMessage = cleaned,
                        preservedRecoverableDraft = null,
                        returnToSessionId = targetSessionId,
                    )
                }
            }
            QuickEntryUserAction.CANCEL_KEEP_DRAFT -> QuickEntryActionOutcome(
                autoSent = false,
                sentMessage = null,
                preservedRecoverableDraft = draftText.takeIf { it.isNotBlank() },
                returnToSessionId = targetSessionId,
            )
            QuickEntryUserAction.CANCEL_DISCARD_DRAFT -> QuickEntryActionOutcome(
                autoSent = false,
                sentMessage = null,
                preservedRecoverableDraft = null,
                returnToSessionId = targetSessionId,
            )
        }
    }
}

/**
 * 应用更新通道与安装包兼容性判定。
 */
enum class UpdateReleaseChannel {
    STABLE,
    BETA,
}

data class AppUpdateCandidate(
    val installedVersionCode: Long,
    val candidateVersionCode: Long,
    val candidateAbi: String,
    val supportedDeviceAbis: List<String>,
    val channel: UpdateReleaseChannel,
    val userOptedInBeta: Boolean,
)

sealed interface AppUpdateValidationResult {
    data class Eligible(val targetVersionCode: Long, val abi: String) : AppUpdateValidationResult
    data object AlreadyUpToDate : AppUpdateValidationResult
    data class BlockedDowngrade(val installedVersionCode: Long, val candidateVersionCode: Long) : AppUpdateValidationResult
    data class BlockedAbiMismatch(val candidateAbi: String, val supportedAbis: List<String>) : AppUpdateValidationResult
    data object BlockedBetaNotOptedIn : AppUpdateValidationResult
}

/**
 * 独立运行时（proot / 根文件系统）安装阶段与原子指针状态。
 */
enum class RuntimeInstallFailureStage {
    ABI_CHECK,
    VERSION_CHECK,
    CHECKSUM_VERIFY,
    SELF_CHECK,
}

data class RuntimePointerState(
    val activeVersion: String?,
    val activeVersionCode: Long,
    val activeAbi: String?,
    val previousHealthyVersion: String?,
    val previousHealthyVersionCode: Long,
)

data class RuntimeCandidateInstall(
    val version: String,
    val versionCode: Long,
    val abi: String,
    val supportedDeviceAbis: List<String>,
    val checksumVerified: Boolean,
    val selfCheckPassed: Boolean,
)

sealed interface RuntimeCommitResult {
    /** 校验与自检全部通过后，原子切换活动指针并保留上一可用版本用于回滚。 */
    data class Committed(
        val updatedPointer: RuntimePointerState,
    ) : RuntimeCommitResult

    /** 校验或自检失败、版本降级或架构不符：保持原健康活动指针不变。 */
    data class RejectedKeptPreviousPointer(
        val preservedPointer: RuntimePointerState,
        val failureStage: RuntimeInstallFailureStage,
        val reason: String,
    ) : RuntimeCommitResult
}

/**
 * 更新包与独立运行环境原子指针守卫：
 * - 阻止降级、ABI 不符及未加入测试渠道的包；
 * - 运行时校验和或自检未通过前绝不切换 `current.json` 活动指针，保留上一健康版本。
 */
object RuntimeRollbackGuard {
    fun validateAppUpdate(candidate: AppUpdateCandidate): AppUpdateValidationResult {
        if (candidate.channel == UpdateReleaseChannel.BETA && !candidate.userOptedInBeta) {
            return AppUpdateValidationResult.BlockedBetaNotOptedIn
        }
        if (candidate.candidateAbi !in candidate.supportedDeviceAbis) {
            return AppUpdateValidationResult.BlockedAbiMismatch(
                candidateAbi = candidate.candidateAbi,
                supportedAbis = candidate.supportedDeviceAbis,
            )
        }
        return when {
            candidate.candidateVersionCode < candidate.installedVersionCode ->
                AppUpdateValidationResult.BlockedDowngrade(
                    installedVersionCode = candidate.installedVersionCode,
                    candidateVersionCode = candidate.candidateVersionCode,
                )
            candidate.candidateVersionCode == candidate.installedVersionCode ->
                AppUpdateValidationResult.AlreadyUpToDate
            else -> AppUpdateValidationResult.Eligible(
                targetVersionCode = candidate.candidateVersionCode,
                abi = candidate.candidateAbi,
            )
        }
    }

    fun commitRuntimeInstall(
        current: RuntimePointerState,
        candidate: RuntimeCandidateInstall,
    ): RuntimeCommitResult {
        if (candidate.abi !in candidate.supportedDeviceAbis) {
            return RuntimeCommitResult.RejectedKeptPreviousPointer(
                preservedPointer = current,
                failureStage = RuntimeInstallFailureStage.ABI_CHECK,
                reason = "ABI_MISMATCH:${candidate.abi}",
            )
        }
        if (current.activeVersion != null && candidate.versionCode < current.activeVersionCode) {
            return RuntimeCommitResult.RejectedKeptPreviousPointer(
                preservedPointer = current,
                failureStage = RuntimeInstallFailureStage.VERSION_CHECK,
                reason = "RUNTIME_DOWNGRADE_BLOCKED",
            )
        }
        if (!candidate.checksumVerified) {
            return RuntimeCommitResult.RejectedKeptPreviousPointer(
                preservedPointer = current,
                failureStage = RuntimeInstallFailureStage.CHECKSUM_VERIFY,
                reason = "CHECKSUM_VERIFICATION_FAILED",
            )
        }
        if (!candidate.selfCheckPassed) {
            return RuntimeCommitResult.RejectedKeptPreviousPointer(
                preservedPointer = current,
                failureStage = RuntimeInstallFailureStage.SELF_CHECK,
                reason = "SELF_CHECK_FAILED",
            )
        }

        val updated = RuntimePointerState(
            activeVersion = candidate.version,
            activeVersionCode = candidate.versionCode,
            activeAbi = candidate.abi,
            previousHealthyVersion = current.activeVersion ?: current.previousHealthyVersion,
            previousHealthyVersionCode = if (current.activeVersion != null) {
                current.activeVersionCode
            } else {
                current.previousHealthyVersionCode
            },
        )
        return RuntimeCommitResult.Committed(updatedPointer = updated)
    }

    /** 显式回滚到上一已知健康版本。 */
    fun rollbackToPreviousHealthy(current: RuntimePointerState): RuntimePointerState? {
        val prevVersion = current.previousHealthyVersion ?: return null
        return current.copy(
            activeVersion = prevVersion,
            activeVersionCode = current.previousHealthyVersionCode,
        )
    }
}

/**
 * 内部循环卡顿与主线程诊断分类：
 * 严格区分系统后台冻结、主线程真正卡死与日志不可用，绝不把系统后台冻结误判为主线程 ANR。
 */
enum class DiagnosticHangClassification {
    OS_BACKGROUND_FROZEN,
    MAIN_THREAD_STALLED,
    LOGS_UNAVAILABLE,
    HEALTHY,
}

data class DiagnosticHangSample(
    val logsAvailable: Boolean,
    val isAppForeground: Boolean,
    val osBackgroundFrozenDetected: Boolean,
    val wallClockJumpMs: Long,
    val cpuElapsedMs: Long,
    val mainThreadHeartbeatLagMs: Long,
    val anrThresholdMs: Long = 5_000L,
)

fun classifyDiagnosticHang(sample: DiagnosticHangSample): DiagnosticHangClassification {
    if (!sample.logsAvailable) {
        return DiagnosticHangClassification.LOGS_UNAVAILABLE
    }
    val wallJumpWithoutCpuProgress = !sample.isAppForeground &&
        sample.wallClockJumpMs >= sample.anrThresholdMs &&
        sample.cpuElapsedMs < 200L
    if (sample.osBackgroundFrozenDetected || !sample.isAppForeground || wallJumpWithoutCpuProgress) {
        return if (sample.osBackgroundFrozenDetected ||
            wallJumpWithoutCpuProgress ||
            sample.mainThreadHeartbeatLagMs >= sample.anrThresholdMs
        ) {
            DiagnosticHangClassification.OS_BACKGROUND_FROZEN
        } else {
            DiagnosticHangClassification.HEALTHY
        }
    }
    return if (sample.mainThreadHeartbeatLagMs >= sample.anrThresholdMs) {
        DiagnosticHangClassification.MAIN_THREAD_STALLED
    } else {
        DiagnosticHangClassification.HEALTHY
    }
}

/**
 * 条件式单项只读设备环境来源：每项独立授权、带过期时间与撤权即清。
 */
enum class DeviceContextSourceKind {
    CITY_WEATHER,
    HEALTH_SUMMARY,
}

/**
 * 明确暂缓并被策略阻断的持续整机活动轨迹采集能力。
 */
enum class DeferredActivityTrackingKind {
    CONTINUOUS_DEVICE_ACTIVITY_TRAJECTORY,
    LOCAL_USAGE_TIMELINE,
    DESKTOP_ACTIVITY_HISTORY,
    DESKTOP_APP_WATCH_TRIGGER,
}

data class DeviceContextSnapshot(
    val source: DeviceContextSourceKind,
    val summaryText: String,
    val capturedAtMs: Long,
    val ttlMs: Long,
)

sealed interface DeviceContextReadResult {
    data class Available(
        val snapshot: DeviceContextSnapshot,
        val ageMs: Long,
    ) : DeviceContextReadResult

    data class DeniedNotOptedIn(val source: DeviceContextSourceKind) : DeviceContextReadResult
    data class DeniedAssistantNotAuthorized(
        val source: DeviceContextSourceKind,
        val assistantId: String,
    ) : DeviceContextReadResult

    data class Expired(
        val source: DeviceContextSourceKind,
        val expiredByMs: Long,
    ) : DeviceContextReadResult

    data class NoSnapshotStored(val source: DeviceContextSourceKind) : DeviceContextReadResult
}

data class DeferredTrackingPolicyDecision(
    val kind: DeferredActivityTrackingKind,
    val allowed: Boolean,
    val reason: String,
)

/**
 * 单项只读设备环境快照守卫：
 * 1. 按来源逐项授权，并可限定授权给特定助手，关闭或撤回一项绝不影响另一项；
 * 2. 超过 TTL 的陈旧快照不注入请求；
 * 3. 撤销来源授权时立即清空内存中的已存快照，确保后续请求不包含任何已撤回数据；
 * 4. 对持续整机活动轨迹采集一律由策略显式阻断。
 */
class DeviceContextSnapshotGuard {
    private val optedInSources = linkedSetOf<DeviceContextSourceKind>()
    private val allowedAssistantsBySource = LinkedHashMap<DeviceContextSourceKind, MutableSet<String>>()
    private val snapshotsBySource = LinkedHashMap<DeviceContextSourceKind, DeviceContextSnapshot>()

    fun grantSource(
        source: DeviceContextSourceKind,
        allowedAssistantIds: Set<String> = emptySet(),
    ) {
        optedInSources.add(source)
        if (allowedAssistantIds.isNotEmpty()) {
            allowedAssistantsBySource[source] = allowedAssistantIds.toMutableSet()
        } else {
            allowedAssistantsBySource.remove(source)
        }
    }

    /** 撤销单项授权并立即清除该来源的缓存快照。 */
    fun revokeSource(source: DeviceContextSourceKind): Boolean {
        val wasGranted = optedInSources.remove(source)
        allowedAssistantsBySource.remove(source)
        val hadSnapshot = snapshotsBySource.remove(source) != null
        return wasGranted || hadSnapshot
    }

    fun storeSnapshot(snapshot: DeviceContextSnapshot): Boolean {
        if (snapshot.source !in optedInSources) return false
        snapshotsBySource[snapshot.source] = snapshot
        return true
    }

    fun readSnapshot(
        source: DeviceContextSourceKind,
        assistantId: String,
        nowMs: Long,
    ): DeviceContextReadResult {
        if (source !in optedInSources) {
            return DeviceContextReadResult.DeniedNotOptedIn(source)
        }
        val scopedAssistants = allowedAssistantsBySource[source]
        if (scopedAssistants != null && assistantId !in scopedAssistants) {
            return DeviceContextReadResult.DeniedAssistantNotAuthorized(
                source = source,
                assistantId = assistantId,
            )
        }
        val snapshot = snapshotsBySource[source]
            ?: return DeviceContextReadResult.NoSnapshotStored(source)
        val ageMs = (nowMs - snapshot.capturedAtMs).coerceAtLeast(0L)
        if (ageMs > snapshot.ttlMs) {
            return DeviceContextReadResult.Expired(
                source = source,
                expiredByMs = ageMs - snapshot.ttlMs,
            )
        }
        return DeviceContextReadResult.Available(snapshot = snapshot, ageMs = ageMs)
    }

    fun buildAuthorizedPromptContext(
        assistantId: String,
        nowMs: Long,
    ): Map<DeviceContextSourceKind, DeviceContextSnapshot> {
        val result = LinkedHashMap<DeviceContextSourceKind, DeviceContextSnapshot>()
        for (source in DeviceContextSourceKind.entries) {
            val read = readSnapshot(source = source, assistantId = assistantId, nowMs = nowMs)
            if (read is DeviceContextReadResult.Available) {
                result[source] = read.snapshot
            }
        }
        return result
    }

    fun hasCachedSnapshot(source: DeviceContextSourceKind): Boolean =
        source in snapshotsBySource

    /** 明确阻断持续整机活动轨迹采集，要求使用用户主动选取的资料或单项只读快照。 */
    fun evaluateActivityTrackingRequest(
        kind: DeferredActivityTrackingKind,
    ): DeferredTrackingPolicyDecision {
        return DeferredTrackingPolicyDecision(
            kind = kind,
            allowed = false,
            reason = "DEFERRED_CONTINUOUS_TRACKING_BLOCKED_USE_SINGLE_SOURCE_SNAPSHOT",
        )
    }
}

/**
 * 配对计算节点版本兼容性检查：展示不兼容能力列表，同时保持兼容能力可用。
 */
data class PairedNodeCompatibilityReport(
    val localProtocolVersion: Int,
    val remoteProtocolVersion: Int,
    val compatibleCapabilities: List<String>,
    val incompatibleCapabilities: List<String>,
)

fun evaluatePairedNodeCompatibility(
    localProtocolVersion: Int,
    remoteProtocolVersion: Int,
    capabilityMinVersion: Map<String, Int>,
): PairedNodeCompatibilityReport {
    val effectiveVersion = minOf(localProtocolVersion, remoteProtocolVersion)
    val compatible = mutableListOf<String>()
    val incompatible = mutableListOf<String>()
    for ((capability, requiredVersion) in capabilityMinVersion.entries.sortedBy { it.key }) {
        if (effectiveVersion >= requiredVersion) {
            compatible.add(capability)
        } else {
            incompatible.add(capability)
        }
    }
    return PairedNodeCompatibilityReport(
        localProtocolVersion = localProtocolVersion,
        remoteProtocolVersion = remoteProtocolVersion,
        compatibleCapabilities = compatible,
        incompatibleCapabilities = incompatible,
    )
}
