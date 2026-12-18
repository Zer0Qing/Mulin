package io.zer0.muse.ui.chat
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.notification.MuseNotificationManager
import io.zer0.muse.session.ConversationSessionManager
import io.zer0.muse.tools.SessionPermissionStore
import io.zer0.muse.tools.ToolApprovalState

/**
 * v2.x 重构 S4/S5: [ChatToolApprovalCoordinator] 与 [ChatToolResumeCoordinator]
 * 访问 ChatViewModel 的窄桥接口(审批与恢复同域,共用一个桥)。
 *
 * 迁移性质:纯抽取。VM 侧以匿名对象实现,全部为**直接转发**,无逻辑。
 */
internal interface ChatToolApprovalHostBridge {

    // ── 依赖 ───────────────────────────────────────────────────────────

    val stateStore: ChatStateStore

    /** Shared CAS accessor for message-list updates that may race streaming writes. */
    val stateAccessor: ChatStateAccessor
    val appContext: android.content.Context
    val settings: SettingsRepository
    val sessionPermissionStore: SessionPermissionStore
    val toolConfigStore: io.zer0.muse.tools.ToolConfigStore?
    val toolRegistry: io.zer0.muse.tools.ToolRegistry
    val autonomousAccessibilityRuntime: io.zer0.muse.automation.core.AutonomousAccessibilityRuntime?
    val notificationManager: MuseNotificationManager
    val sessionManager: ConversationSessionManager
    val coroutineScope: kotlinx.coroutines.CoroutineScope

    // ── 审批状态容器(原 VM 的可变 Map,状态归属本次不动)──────────────

    val toolApprovalResults: MutableMap<String, kotlinx.coroutines.CompletableDeferred<ToolApprovalState>>
    val toolApprovalSessions: MutableMap<String, String>
    val pendingToolApprovalRecords: MutableMap<String, PendingToolApproval>

    /** 原 `approvalTimeoutPaused`(读)。 */
    val approvalTimeoutPaused: Boolean

    /** 应用是否在前台(ProcessLifecycleOwner 的 ON_START/ON_STOP 驱动)。 */
    val appInForeground: Boolean

    // ── 方法转发 ───────────────────────────────────────────────────────

    fun addError(type: ChatErrorType, message: String, isRecoverable: Boolean = true)
    val routeGuard: io.zer0.muse.tools.ToolRouteExecutionGuard
    suspend fun recheckApprovalForResume(chatId: String, pending: PendingToolCallStore.PendingToolCall): ToolApprovalState?
    val sessionRepository: io.zer0.muse.data.session.SessionRepository
    fun launchRecoveredToolReply(message: io.zer0.ai.core.UIMessage, sessionId: String, recovery: RecoveredChatTools): Boolean
    fun currentSessionIdForApproval(): String?
}
