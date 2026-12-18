package io.zer0.muse.computenode

import io.zer0.muse.data.computenode.ComputeNodeStatus
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity

/** 配对电脑连接失败时卡在哪一步，用于分别给出下一步而不是统一重连。 */
enum class ConnectionFailureStep {
    NONE,
    WAIT_COMPUTER_ONLINE,
    ENABLE_ON_COMPUTER,
    UPDATE_OLD_NODE,
    REAUTHORIZE_ON_COMPUTER,
    HOST_MISMATCH,
    UNKNOWN,
}

/** 设备状态条展示的离线可用性摘要。 */
data class PairedDeviceOfflineSummary(
    val sourceDevice: String,
    val canSendRemote: Boolean,
    val canUsePhoneSession: Boolean,
    val lastSyncAt: Long,
    val step: ConnectionFailureStep,
)

/**
 * 配对电脑的状态说明。
 *
 * 只读当前节点目录与最近心跳快照，不发起连接，也不改变已固定的执行位置；
 * 离线时明确说明还能在本机做什么，并指出下一步应在哪一端处理。
 */
object PairedDeviceOfflineGuide {

    fun classify(error: MuseNodeError): ConnectionFailureStep = when (error) {
        MuseNodeError.NETWORK, MuseNodeError.TUNNEL_UNAVAILABLE -> ConnectionFailureStep.WAIT_COMPUTER_ONLINE
        MuseNodeError.AUTH_REQUIRED, MuseNodeError.APPROVAL_REQUIRED -> ConnectionFailureStep.REAUTHORIZE_ON_COMPUTER
        MuseNodeError.TLS_FINGERPRINT_MISMATCH -> ConnectionFailureStep.HOST_MISMATCH
        MuseNodeError.NODE_NOT_CONFIGURED -> ConnectionFailureStep.ENABLE_ON_COMPUTER
        MuseNodeError.BAD_REQUEST, MuseNodeError.NOT_FOUND, MuseNodeError.CONFLICT, MuseNodeError.FILE_TOO_LARGE,
        MuseNodeError.INTERNAL_ERROR, MuseNodeError.INVALID_RESPONSE -> ConnectionFailureStep.UNKNOWN
    }

    /** 节点版本落后时归为「更新旧端」，优先于网络类原因。 */
    fun classify(
        error: MuseNodeError?,
        appVersion: SemanticVersion?,
        nodeVersion: SemanticVersion?,
    ): ConnectionFailureStep {
        if (appVersion != null && nodeVersion != null) {
            val report = PairedDeviceVersionCompatibility.evaluate(appVersion, nodeVersion)
            if (report.entries.any { it.status == CapabilityCompatStatus.NODE_UPGRADE_REQUIRED }) {
                return ConnectionFailureStep.UPDATE_OLD_NODE
            }
        }
        return error?.let(::classify) ?: ConnectionFailureStep.UNKNOWN
    }

    fun fromReadiness(readiness: ExecutionReadiness): ConnectionFailureStep = when (readiness) {
        ExecutionReadiness.READY -> ConnectionFailureStep.NONE
        ExecutionReadiness.OFFLINE -> ConnectionFailureStep.WAIT_COMPUTER_ONLINE
        ExecutionReadiness.AUTHORIZATION_REQUIRED -> ConnectionFailureStep.REAUTHORIZE_ON_COMPUTER
        ExecutionReadiness.BROWSER_ONLY -> ConnectionFailureStep.ENABLE_ON_COMPUTER
        ExecutionReadiness.MISSING -> ConnectionFailureStep.HOST_MISMATCH
        ExecutionReadiness.UNKNOWN -> ConnectionFailureStep.UNKNOWN
    }

    fun summarize(
        view: ExecutionDeviceView,
        node: RemoteComputeNodeEntity?,
        snapshot: ComputeNodeSnapshot?,
    ): PairedDeviceOfflineSummary {
        val readiness = view.readiness
        val lastSyncAt = listOfNotNull(
            node?.lastSeenAt?.takeIf { it > 0L },
            node?.updatedAt?.takeIf { it > 0L },
        ).maxOrNull() ?: 0L
        val step = if (readiness == ExecutionReadiness.OFFLINE && snapshot != null && snapshot.status == ComputeNodeStatus.OFFLINE) {
            ConnectionFailureStep.WAIT_COMPUTER_ONLINE
        } else {
            fromReadiness(readiness)
        }
        return PairedDeviceOfflineSummary(
            sourceDevice = view.displayName,
            canSendRemote = readiness == ExecutionReadiness.READY,
            canUsePhoneSession = true,
            lastSyncAt = lastSyncAt,
            step = step,
        )
    }
}
