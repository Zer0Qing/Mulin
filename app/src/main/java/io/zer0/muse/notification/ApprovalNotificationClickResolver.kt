package io.zer0.muse.notification

import android.net.Uri

enum class ApprovalClosedStatus {
    APPROVED,
    DENIED,
    EXPIRED,
    INVALIDATED,
    CANCELLED,
    COMPLETED,
    ABORTED,
    WITHDRAWN,
    NO_LONGER_ACTIONABLE,
    UNKNOWN,
}

sealed interface ApprovalReceiptLocation {
    data class ChatMessage(val sessionId: String, val messageId: String) : ApprovalReceiptLocation
    data class ChatConversation(val sessionId: String) : ApprovalReceiptLocation
    data class AgentTask(val sessionId: String, val taskId: String) : ApprovalReceiptLocation
}

sealed interface ApprovalNotificationState {
    data class Pending(
        val expiresAtEpochMs: Long = 0L,
        val receipt: ApprovalReceiptLocation?,
    ) : ApprovalNotificationState

    data class Closed(
        val status: ApprovalClosedStatus,
        val receipt: ApprovalReceiptLocation? = null,
        /** 已确认的答复设备标识；空表示用户已答复但无法确认设备，或没有用户答复。 */
        val answeredDevice: String = "",
        /** 过期原因；只在 [ApprovalClosedStatus.EXPIRED] 时有意义。 */
        val expiredReason: String = "",
    ) : ApprovalNotificationState

    data object Missing : ApprovalNotificationState
    data object ScopeChanged : ApprovalNotificationState
}

fun interface ApprovalNotificationStateSource {
    suspend fun read(identity: ApprovalNotificationIdentity): ApprovalNotificationState
}

enum class ApprovalClickUnavailableReason {
    INVALID_TARGET,
    MISSING,
    SCOPE_CHANGED,
}

sealed interface ApprovalNotificationClick {
    data class OpenPending(
        val identity: ApprovalNotificationIdentity,
        val receipt: ApprovalReceiptLocation?,
    ) : ApprovalNotificationClick

    data class OpenClosed(
        val identity: ApprovalNotificationIdentity,
        val status: ApprovalClosedStatus,
        val receipt: ApprovalReceiptLocation?,
        val answeredDevice: String = "",
        val expiredReason: String = "",
    ) : ApprovalNotificationClick

    data class Unavailable(
        val reason: ApprovalClickUnavailableReason,
    ) : ApprovalNotificationClick
}

class ApprovalNotificationClickResolver(
    private val states: ApprovalNotificationStateSource,
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun resolve(uri: Uri): ApprovalNotificationClick {
        val identity = ApprovalNotificationIdentity.parse(uri)
            ?: return ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.INVALID_TARGET)
        return resolve(identity)
    }

    suspend fun resolve(identity: ApprovalNotificationIdentity): ApprovalNotificationClick {
        return when (val state = states.read(identity).effectiveAt(now())) {
            is ApprovalNotificationState.Pending -> ApprovalNotificationClick.OpenPending(identity, state.receipt)
            is ApprovalNotificationState.Closed ->
                ApprovalNotificationClick.OpenClosed(
                    identity = identity,
                    status = state.status,
                    receipt = state.receipt,
                    answeredDevice = state.answeredDevice,
                    expiredReason = state.expiredReason,
                )
            ApprovalNotificationState.Missing ->
                ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.MISSING)
            ApprovalNotificationState.ScopeChanged ->
                ApprovalNotificationClick.Unavailable(ApprovalClickUnavailableReason.SCOPE_CHANGED)
        }
    }
}

/** 倒计时到点自动失效的原因标记，与审批服务写入的 timeout 同口径。 */
internal const val EXPIRED_REASON_DEADLINE: String = "deadline"

/** 用户已答复但无法确认是哪台设备；不得当作本机。 */
internal const val ANSWERED_DEVICE_UNKNOWN: String = "unknown"

internal fun ApprovalNotificationState.effectiveAt(nowEpochMs: Long): ApprovalNotificationState =
    when (this) {
        is ApprovalNotificationState.Pending -> {
            if (expiresAtEpochMs > 0 && expiresAtEpochMs <= nowEpochMs) {
                ApprovalNotificationState.Closed(
                    status = ApprovalClosedStatus.EXPIRED,
                    receipt = receipt,
                    expiredReason = EXPIRED_REASON_DEADLINE,
                )
            } else {
                this
            }
        }
        is ApprovalNotificationState.Closed -> this
        ApprovalNotificationState.Missing -> this
        ApprovalNotificationState.ScopeChanged -> this
    }
