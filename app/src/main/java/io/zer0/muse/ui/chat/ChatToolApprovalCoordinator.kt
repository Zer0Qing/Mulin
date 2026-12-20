package io.zer0.muse.ui.chat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.automation.core.AutonomousAccessibilityApproval
import io.zer0.muse.automation.core.AutonomousAccessibilityAuthorization
import io.zer0.muse.automation.core.AutonomousAccessibilityRuntimeSnapshot
import io.zer0.muse.automation.core.PersistentAutonomousAccessibilityRuntime
import io.zer0.muse.chat.PendingToolCallStore
import io.zer0.muse.data.plugin.market.ApprovedPluginInstall
import io.zer0.muse.data.plugin.market.PluginMarketToolGateway
import io.zer0.muse.data.agentbot.ApprovalAnswerDevice
import io.zer0.muse.notification.ApprovalNotificationIdentity
import io.zer0.muse.notification.ApprovalNotificationPostOutcome
import io.zer0.muse.notification.ApprovalNotificationPublisher
import io.zer0.muse.notification.ApprovalNotificationState
import io.zer0.muse.notification.ApprovalNotificationStateSource
import io.zer0.muse.notification.ChatApprovalNotificationStateSource
import io.zer0.muse.notification.recordChatApprovalDecision
import io.zer0.muse.notification.readChatApprovalDecision
import io.zer0.muse.tools.WorkflowJournal
import io.zer0.muse.tools.AssistantManageTools
import io.zer0.muse.tools.DenySource
import io.zer0.muse.tools.denialAuditNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import io.zer0.muse.tools.MemoryConfigTool
import io.zer0.muse.tools.PluginMarketToolsRegistrar.Companion.TOOL_MARKET_INSTALL
import io.zer0.muse.tools.AssistantToolPolicy
import io.zer0.muse.tools.applyTo
import io.zer0.muse.tools.ToolApprovalScope
import io.zer0.muse.tools.ToolApprovalScopeFactory
import io.zer0.muse.tools.ToolApprovalState
import io.zer0.muse.tools.ToolPermissionResolver
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v2.x 重构 S4: 从 ChatViewModel 提取的工具审批编排。
 *
 * 原位置:ChatViewModel.requestToolApprovalForSession(4218-4331)。
 *
 * 迁移性质:**纯抽取**——代码原样搬入,不改动任何逻辑/顺序/异常语义。
 * ChatViewModel 原位置保留委托调用。
 */
@Suppress(
    "LongParameterList",
    "LongMethod",
    "ComplexMethod",
    "TooGenericExceptionCaught",
    "ReturnCount",
    "CyclomaticComplexMethod",
    "NestedBlockDepth",
    "UnusedPrivateMember",
)
internal class ChatToolApprovalCoordinator(
    private val host: ChatToolApprovalHostBridge,
    private val assistantPolicy: suspend (String, String) -> AssistantToolPolicy = { _, _ -> AssistantToolPolicy.INHERIT },
    private val resourceVersionProvider: suspend (String, String, Map<String, Any?>) -> String? =
        { sessionId, toolName, args -> ToolApprovalScopeFactory.resourceVersion(sessionId, toolName, args) },
    private val terminalJournal: WorkflowJournal? = null,
    private val pluginMarket: () -> PluginMarketToolGateway? = { null },
) {

    /** 从 ChatViewModel 随迁的常量(原审批链直接引用)。 */
    companion object {
        /** 审批超时。界面倒计时必须从这里派生, 不得另存一份数字。 */
        const val TOOL_APPROVAL_TIMEOUT_MS = 30_000L
        const val PLUGIN_INSTALL_APPROVAL_TIMEOUT_MS = 120_000L

        /**
         * 失焦 / 退后台期间的累计冻结上限。
         *
         * 用户看不到审批卡时冻结倒计时,让切走 / 离开应用再回来仍能批准;但冻结不能无限,
         * 否则用户不再回来时协程与该会话的工具轮次会永久挂住。超过此值仍按超时收尾。
         */
        const val APPROVAL_UNFOCUSED_PAUSE_MAX_MS = 10 * 60_000L
    }

    suspend fun requestToolApprovalForScope(
        scope: ToolApprovalScope,
        toolName: String,
        toolCallId: String,
        argsPreview: String,
        args: Map<String, Any?>,
        allowAutonomous: Boolean = false,
        confirmRetry: Boolean = false,
        onWaitingForUser: suspend () -> Unit = {},
    ): ToolApprovalState {
        if (!approvalScopeCurrent(scope, toolName, args)) {
            return ToolApprovalState.Denied(host.appContext.getString(R.string.chat_approval_scope_changed), source = DenySource.POLICY)
        }
        return requestToolApprovalForSessionUnchecked(
            sessionId = scope.sessionId,
            toolName = toolName,
            toolCallId = toolCallId,
            argsPreview = argsPreview,
            args = args,
            allowAutonomous = allowAutonomous,
            confirmRetry = confirmRetry,
            onWaitingForUser = onWaitingForUser,
            validateDecision = { approval -> revalidateDecision(scope, toolName, args, approval) },
        )
    }

    private suspend fun revalidateDecision(
        scope: ToolApprovalScope,
        toolName: String,
        args: Map<String, Any?>,
        approval: ToolApprovalState,
    ): ToolApprovalState {
        if (!approval.isExecutable) return approval
        if (!approvalScopeCurrent(scope, toolName, args)) {
            return ToolApprovalState.Denied(host.appContext.getString(R.string.chat_approval_scope_changed_after_confirm), source = DenySource.POLICY)
        }
        val localPolicy = assistantPolicy(scope.sessionId, toolName)
        val currentPolicy = resolveCurrentPolicy(scope.sessionId, toolName, args, localPolicy)
        val stillAllowed = when (approval) {
            is ToolApprovalState.Approved ->
                currentPolicy !is ToolApprovalState.Denied && currentPolicy !is ToolApprovalState.Answered
            is ToolApprovalState.Auto ->
                currentPolicy is ToolApprovalState.Auto || currentPolicy is ToolApprovalState.Approved
            else -> false
        }
        return if (stillAllowed) {
            approval
        } else {
            ToolApprovalState.Denied(host.appContext.getString(R.string.chat_approval_permission_changed), source = DenySource.POLICY)
        }
    }

    suspend fun approvalScopeIdentityCurrent(scope: ToolApprovalScope, toolName: String): Boolean {
        if (!scope.hasRequiredBinding() || scope.permissionRevision != ToolApprovalScope.LIVE_POLICY) return false
        val currentSessionId = host.currentSessionIdForApproval() ?: return false
        if (currentSessionId != scope.sessionId) return false
        val state = host.stateStore.state.value
        if (state.isSwitchingSession) return false
        val currentAssistantId = state.currentAssistant?.id?.takeIf(String::isNotBlank) ?: "default"
        if (currentAssistantId != scope.assistantId) return false
        host.sessionRepository.getSessionById(scope.sessionId)?.let { session ->
            if (session.deletedAt != null || session.archived ||
                session.isMiniPhone || session.externalA2aSession
            ) return false
            if (session.assistantId.ifBlank { "default" } != scope.assistantId) return false
        }
        return ToolApprovalScopeFactory.deviceId(toolName) == scope.deviceId
    }

    suspend fun approvalScopeCurrent(
        scope: ToolApprovalScope,
        toolName: String,
        args: Map<String, Any?>,
    ): Boolean {
        if (!approvalScopeIdentityCurrent(scope, toolName)) return false
        if (ToolApprovalScopeFactory.argumentsHash(args) != scope.argumentsHash) return false
        val currentResourceVersion = resourceVersionProvider(scope.sessionId, toolName, args) ?: return false
        return currentResourceVersion == scope.resourceVersion
    }

    suspend fun requestToolApprovalForSession(
        sessionId: String,
        toolName: String,
        toolCallId: String,
        argsPreview: String,
        args: Map<String, Any?>,
        allowAutonomous: Boolean = false,
        confirmRetry: Boolean = false,
        onWaitingForUser: suspend () -> Unit = {},
    ): ToolApprovalState {
        val session = host.sessionRepository.getSessionById(sessionId)
        if (session?.deletedAt != null || session?.archived == true ||
            session?.isMiniPhone == true || session?.externalA2aSession == true
        ) {
            return ToolApprovalState.Denied(host.appContext.getString(R.string.chat_approval_target_unavailable), source = DenySource.POLICY)
        }
        val assistantId = session?.assistantId?.takeIf(String::isNotBlank)
            ?: host.stateStore.state.value.currentAssistant?.id?.takeIf(String::isNotBlank)
            ?: "default"
        val scope = ToolApprovalScopeFactory.create(
            assistantId = assistantId,
            sessionId = sessionId,
            toolName = toolName,
            args = args,
            resourceVersionResolver = resourceVersionProvider,
        ) ?: return ToolApprovalState.Denied(
            host.appContext.getString(R.string.chat_approval_target_unconfirmed),
            source = DenySource.POLICY,
        )
        return requestToolApprovalForScope(
            scope = scope,
            toolName = toolName,
            toolCallId = toolCallId,
            argsPreview = argsPreview,
            args = args,
            allowAutonomous = allowAutonomous,
            confirmRetry = confirmRetry,
            onWaitingForUser = onWaitingForUser,
        )
    }

    private suspend fun requestToolApprovalForSessionUnchecked(
        sessionId: String,
        toolName: String,
        toolCallId: String,
        argsPreview: String,
        args: Map<String, Any?>,
        allowAutonomous: Boolean = false,
        confirmRetry: Boolean = false,
        onWaitingForUser: suspend () -> Unit,
        validateDecision: suspend (ToolApprovalState) -> ToolApprovalState,
    ): ToolApprovalState {
        host.toolRegistry.screenAutomationBlock(toolName)?.let {
            return ToolApprovalState.Denied(it.message, source = DenySource.POLICY)
        }
        if (host.toolRegistry.requiresFreshMcpApproval(toolName) &&
            (!io.zer0.muse.data.plugin.PluginScheduleVisibility.isVisible() || host.currentSessionIdForApproval() != sessionId)
        ) {
            return ToolApprovalState.Denied(
                host.appContext.getString(R.string.chat_approval_target_unavailable),
                source = DenySource.POLICY,
            )
        }
        val localPolicy = assistantPolicy(sessionId, toolName)
        val resolved = resolveCurrentPolicy(sessionId, toolName, args, localPolicy)
        val isPluginInstall = toolName == TOOL_MARKET_INSTALL
        val needsUiConfirmation =
            io.zer0.muse.tools.TaskActionPolicy.requiresApproval(toolName) ||
            io.zer0.muse.tools.AppUiVisibilityTool.isWrite(toolName, args["action"] as? String) ||
                toolName == MemoryConfigTool.NAME_SET ||
                toolName in io.zer0.muse.tools.MemoryActions.confirm ||
                toolName == AssistantManageTools.NAME_UPDATE_PERSONA
        val autonomous = if ((isPluginInstall || confirmRetry || needsUiConfirmation) && resolved !is ToolApprovalState.Denied) {
            ToolApprovalState.Pending
        } else if (allowAutonomous && localPolicy != AssistantToolPolicy.ASK && host.currentSessionIdForApproval() == sessionId &&
            (toolName != "screen_tap_text" || args["max_swipes"]?.toString()?.toIntOrNull()?.let { it <= 0 } != false)
        ) {
            applyAutonomousAccessibilityGate(sessionId, toolName, resolved)
        } else {
            resolved
        }
        // 状态机闭环:显式列出所有终态分支,确保 ToolApprovalState.Answered 有处理路径
        when (autonomous) {
            is ToolApprovalState.Pending -> { /* 待审批,继续走下方用户审批流程 */ }
            is ToolApprovalState.Answered -> {
                // 用户已提供自定义答案(替代工具执行),直接返回该答案
                return autonomous
            }
            is ToolApprovalState.Approved, is ToolApprovalState.Auto,
            is ToolApprovalState.Denied,
            -> return validateDecision(autonomous)
        }

        val market = if (isPluginInstall) {
            pluginMarket() ?: return ToolApprovalState.Denied(
                host.appContext.getString(R.string.plugin_market_approval_unavailable),
                source = DenySource.SYSTEM,
            )
        } else {
            null
        }
        val installPlan = market?.let { service ->
            val id = (args["plugin_id"] as? String)?.trim().orEmpty()
            val checkpoint = PendingToolCallStore.getForChat(sessionId).firstOrNull { it.toolCallId == toolCallId }
            // The installer binds the catalogue entry to a waiting checkpoint before publishing the card.
            if (!PendingToolCallStore.updateState(toolCallId, PendingToolCallStore.APPROVAL_PENDING, chatId = sessionId)) {
                return ToolApprovalState.Denied(
                    host.appContext.getString(R.string.plugin_market_plan_invalidated),
                    source = DenySource.SYSTEM,
                )
            }
            val plan = service.prepareInstall(id).getOrElse { error ->
                return ToolApprovalState.Denied(
                    error.message ?: host.appContext.getString(R.string.plugin_market_approval_prepare_failed),
                    source = DenySource.SYSTEM,
                )
            }
            val originalEntry = checkpoint?.pluginEntry
            val valid = try {
                (originalEntry == null || plan.matchesCatalogEntry(originalEntry)) &&
                    PendingToolCallStore.bindPluginApproval(sessionId, toolCallId, originalEntry ?: plan.entry)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                service.discardInstall(plan)
                throw cancelled
            } catch (error: Exception) {
                Logger.w("ToolApproval", "保存安装审批失败", error)
                false
            }
            if (!valid) {
                service.discardInstall(plan)
                return ToolApprovalState.Denied(
                    host.appContext.getString(R.string.plugin_market_plan_invalidated),
                    source = DenySource.SYSTEM,
                )
            }
            plan
        }
        var publishedApproval: ApprovedPluginInstall? = null

        // 需要用户审批:添加到待审批列表并等待结果
        val deferred = CompletableDeferred<ToolApprovalState>()
        val requestId = java.util.UUID.randomUUID().toString()
        val timeout = if (isPluginInstall) PLUGIN_INSTALL_APPROVAL_TIMEOUT_MS else TOOL_APPROVAL_TIMEOUT_MS
        val secondsLeft = kotlinx.coroutines.flow.MutableStateFlow((timeout / 1_000L).toInt())
        val assistantId = try {
            host.sessionRepository.getSessionById(sessionId)
                ?.takeIf { it.deletedAt == null && !it.archived }
                ?.assistantId.orEmpty()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("ToolApproval", "Could not resolve the approval notification assistant", error)
            ""
        }
        val pending =
            PendingToolApproval(
                sessionId = sessionId,
                requestId = requestId,
                assistantId = assistantId.takeIf(String::isNotBlank),
                secondsLeft = secondsLeft,
                toolCallId = toolCallId,
                toolName = toolName,
                argumentsPreview = argsPreview,
                // 预览只有前 200 字符,完整参数一并交给卡片,让它能告诉用户还差多少、
                // 并在展开后展示全量。判定用的也是这份 args,两者同源。
                argumentsFull = args,
                pluginInstallPreview = installPlan?.preview,
                delegation = if (toolName == "delegate_agent") {
                    host.stateStore.state.value.delegationDraft(
                        (args["assistantId"] as? String).orEmpty(),
                        (args["task"] as? String).orEmpty(),
                    )
                } else {
                    null
                },
            )
        val registered = synchronized(host.toolApprovalResults) {
            if (host.pendingToolApprovalRecords.values.any { it.sessionId == sessionId && it.toolCallId == toolCallId }) {
                false
            } else {
                host.toolApprovalResults[requestId] = deferred
                host.toolApprovalSessions[requestId] = sessionId
                host.pendingToolApprovalRecords[requestId] = pending
                true
            }
        }
        if (!registered) {
            if (market != null && installPlan != null) market.discardInstall(installPlan)
            return ToolApprovalState.Denied("This tool call is already awaiting approval", source = DenySource.SYSTEM)
        }
        val approvalIdentity = if (assistantId.isBlank()) {
            null
        } else {
            try {
                ApprovalNotificationIdentity(
                    assistantId = assistantId,
                    sessionId = sessionId,
                    approvalId = requestId,
                    actionId = toolCallId,
                )
            } catch (error: IllegalArgumentException) {
                Logger.w("ToolApproval", "Approval notification identity is unavailable", error)
                null
            }
        }
        val notificationPublisher = approvalIdentity?.let {
            ApprovalNotificationPublisher(
                context = host.appContext,
                notifications = host.notificationManager,
                states = approvalNotificationStateSource(),
            )
        }
        var notificationJob: Job? = null
        var observedDecision: ToolApprovalState? = null
        var finalizationStarted = false
        return try {
            onWaitingForUser()
            val bound = approvalIdentity != null && try {
                PendingToolCallStore.bindChatApproval(sessionId, toolCallId, requestId, approvalIdentity.assistantId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.w("ToolApproval", "Could not bind the approval recovery record", error)
                false
            }
            synchronized(host.toolApprovalResults) {
                if (deferred.isActive) host.stateStore.state.update { it.publishApproval(pending) }
            }
            if (bound && approvalIdentity != null && notificationPublisher != null) {
                notificationJob = watchApprovalNotification(notificationPublisher, approvalIdentity, deferred)
            }
            host.sessionManager.runtime(sessionId)?.markWaitingApproval()
            // CHAT-08: 审批超时可暂停 — 倒计时按段等待,暂停期间不扣时长,恢复后从剩余时长继续;
            // 任何时刻用户批准/拒绝都立即返回,语义与原 30s 一致。
            // 第二条冻结路径:用户已经看不到这张审批卡时不扣时(切去别的会话、应用退到后台)。
            // 否则用户出去几分钟再回来,只会看到一条早已 Denied 的记录,模型还会把这次超时
            // 当成用户拒绝而改道。判据见 [shouldPauseApprovalTimeout]。
            // 冻结有上限(APPROVAL_UNFOCUSED_PAUSE_MAX_MS):用户不再回来时仍按时收尾,
            // 不让协程与会话轮次永久挂住。折叠阅读属用户主动行为,不受此上限约束。
            val outcome =
                awaitApprovalOutcome(
                    timeoutMs = timeout,
                    onRemaining = { secondsLeft.value = ((it + 999L) / 1_000L).toInt() },
                    pauseBudgetMs = APPROVAL_UNFOCUSED_PAUSE_MAX_MS,
                    pauseSignals = {
                        val folded = host.approvalTimeoutPaused && host.currentSessionIdForApproval() == sessionId && host.appInForeground
                        ApprovalPause(
                            folded = folded,
                            paused =
                            shouldPauseApprovalTimeout(
                                foldedPaused = folded,
                                displayedSessionId = host.currentSessionIdForApproval(),
                                sessionId = sessionId,
                                appInForeground = host.appInForeground,
                            ),
                        )
                    },
                    isStillRegistered = { host.toolApprovalResults[requestId] === deferred },
                    awaitOutcome = { sliceMs -> withTimeoutOrNull(sliceMs) { deferred.await() } },
                )
            val decision = when (outcome) {
                is ApprovalWaitOutcome.Resolved -> outcome.state
                ApprovalWaitOutcome.Abandoned -> ToolApprovalState.Denied("Generation stopped", source = DenySource.CANCELLED)
                ApprovalWaitOutcome.TimedOut -> {
                    val expired = ToolApprovalState.Denied("Approval timed out", source = DenySource.TIMEOUT)
                    if (synchronized(host.toolApprovalResults) { deferred.complete(expired) }) {
                        if (host.currentSessionIdForApproval() == sessionId) {
                            MuseToast.show(host.appContext.getString(R.string.tool_approval_timeout_hint, toolName))
                        }
                        expired
                    } else {
                        deferred.await()
                    }
                }
            }
            observedDecision = decision
            val checked = if (decision is ToolApprovalState.Approved &&
                (host.currentSessionIdForApproval() != sessionId || host.stateStore.state.value.isSwitchingSession)
            ) {
                ToolApprovalState.Denied("The conversation changed", source = DenySource.CANCELLED)
            } else {
                validateDecision(decision)
            }
            val finalDecision = if (checked is ToolApprovalState.Approved && market != null && installPlan != null) {
                if (host.currentSessionIdForApproval() != sessionId || !PendingToolCallStore.claimPluginApproval(sessionId, toolCallId)) {
                    ToolApprovalState.Denied(
                        host.appContext.getString(R.string.plugin_market_plan_invalidated),
                        source = DenySource.SYSTEM,
                    )
                } else {
                    val authorized = ApprovedPluginInstall(sessionId, installPlan)
                    host.coroutineScope.launch(Dispatchers.IO) {
                        delay((installPlan.expiresAtEpochMs - System.currentTimeMillis()).coerceAtLeast(0))
                        authorized.discard(market)
                    }
                    publishedApproval = authorized
                    checked.copy(pluginInstall = authorized)
                }
            } else {
                checked
            }
            finalizationStarted = true
            recordFinalApproval(pending, approvalIdentity, finalDecision)
            currentCoroutineContext().ensureActive()
            finalDecision
        } catch (cancelled: CancellationException) {
            try {
                withContext(NonCancellable) {
                    if (!finalizationStarted) {
                        val first = observedDecision ?: if (deferred.isCompleted && !deferred.isCancelled) {
                            deferred.await()
                        } else {
                            null
                        }
                        val closing = when (first) {
                            is ToolApprovalState.Denied, is ToolApprovalState.Answered -> first
                            is ToolApprovalState.Approved, ToolApprovalState.Pending, ToolApprovalState.Auto, null ->
                                ToolApprovalState.Denied("Generation stopped", source = DenySource.CANCELLED)
                        }
                        recordFinalApproval(pending, approvalIdentity, closing)
                    }
                    if (market != null) publishedApproval?.discard(market)
                }
            } catch (cleanupError: Exception) {
                if (cleanupError !== cancelled) cancelled.addSuppressed(cleanupError)
            }
            throw cancelled
        } finally {
            notificationJob?.cancel()
            synchronized(host.toolApprovalResults) {
                host.toolApprovalResults.remove(requestId)
                host.toolApprovalSessions.remove(requestId)
                host.pendingToolApprovalRecords.remove(requestId)
                host.stateStore.state.update { state ->
                    state.copy(pendingToolApprovals = state.pendingToolApprovals.filterNot { it.requestId == requestId })
                }
            }
            if (approvalIdentity != null && notificationPublisher != null) {
                withContext(NonCancellable) { notificationPublisher.cancel(approvalIdentity) }
            }
            host.sessionManager.runtime(sessionId)?.markResumed()
            if (market != null && installPlan != null && publishedApproval == null) {
                withContext(Dispatchers.IO + NonCancellable) { market.discardInstall(installPlan) }
            }
        }
    }

    private suspend fun recordFinalApproval(
        pending: PendingToolApproval,
        identity: ApprovalNotificationIdentity?,
        decision: ToolApprovalState,
    ) {
        val sessionId = pending.sessionId ?: return
        // 最终终态若不是用户本人答复（复核驳回、超时、取消、系统拒绝），
        // 先前点卡时登记的本机设备不再成立，撤销登记，避免通知回读冒充用户答复。
        if (!decision.isUserAnswer()) ApprovalAnswerDevice.forget(pending.requestId)
        val result = when (decision) {
            is ToolApprovalState.Approved, ToolApprovalState.Auto -> PendingToolCallStore.APPROVAL_GRANTED
            is ToolApprovalState.Denied -> denialAuditNote(decision.source)
            is ToolApprovalState.Answered -> "user_answered"
            ToolApprovalState.Pending -> return
        }
        try {
            withContext(NonCancellable) {
                PendingToolCallStore.resolveChatApproval(
                    sessionId, pending.toolCallId, pending.requestId, pending.assistantId, result,
                ) { proposed ->
                    if (identity == null || terminalJournal == null) {
                        proposed
                    } else {
                        try {
                            terminalJournal.recordChatApprovalDecision(identity, proposed)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Logger.w("ToolApproval", "Could not append the final approval receipt", error)
                            proposed
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.w("ToolApproval", "Could not persist the final approval decision", error)
        }
        val receipt = ResolvedToolApproval(
            sessionId = sessionId,
            requestId = pending.requestId,
            toolCallId = pending.toolCallId,
            toolName = pending.toolName,
            state = decision.toResolvedCardState(),
            resolvedAtEpochMs = System.currentTimeMillis(),
            assistantId = pending.assistantId,
        )
        host.stateStore.state.update { state ->
            if (state.isSwitchingSession || effectiveChatSessionId(state) != sessionId ||
                (pending.assistantId != null && (state.currentAssistant?.id ?: "default") != pending.assistantId) ||
                state.resolvedToolApprovals.any { it.requestId == pending.requestId }
            ) {
                state
            } else {
                state.copy(resolvedToolApprovals = (state.resolvedToolApprovals.filterNot { it.sessionId == sessionId } + receipt).takeLast(8))
            }
        }
    }

    internal suspend fun isClosedForRecovery(sessionId: String, pending: PendingToolCallStore.PendingToolCall): Boolean {
        if (pending.chatId != sessionId || pending.approvalDecision != null) return true
        val requestId = pending.approvalRequestId ?: return false
        val assistantId = pending.approvalAssistantId ?: return true
        val session = host.sessionRepository.getSessionById(sessionId) ?: return true
        if (session.deletedAt != null || session.archived || assistantId != session.assistantId) return true
        val identity = ApprovalNotificationIdentity(
            assistantId = assistantId,
            sessionId = sessionId,
            approvalId = requestId,
            actionId = pending.toolCallId,
        )
        return terminalJournal?.readChatApprovalDecision(identity) != null
    }

    private fun watchApprovalNotification(
        publisher: ApprovalNotificationPublisher,
        target: ApprovalNotificationIdentity,
        deferred: CompletableDeferred<ToolApprovalState>,
    ): Job = host.coroutineScope.launch(Dispatchers.Main.immediate) {
        val lifecycle = ProcessLifecycleOwner.get().lifecycle
        var posted = false
        lifecycle.currentStateFlow.combine(chatApprovalVisibility.visibleSessions) { state, _ -> state }.collect {
            posted = reconcileApprovalNotification(
                publisher = publisher,
                target = target,
                deferred = deferred,
                appForeground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED),
                posted = posted,
            )
        }
    }

    internal suspend fun reconcileApprovalNotification(
        publisher: ApprovalNotificationPublisher,
        target: ApprovalNotificationIdentity,
        deferred: CompletableDeferred<ToolApprovalState>,
        appForeground: Boolean,
        posted: Boolean,
    ): Boolean {
        // 锁内只决定动作；发布器会挂起，必须释放审批锁后再调用。
        val action = synchronized(host.toolApprovalResults) {
            val requestId = target.approvalId
            val pending = host.pendingToolApprovalRecords[requestId]
            val ownsRequest = host.toolApprovalResults[requestId] === deferred && deferred.isActive &&
                host.toolApprovalSessions[requestId] == target.sessionId &&
                pending != null && pending.sessionId == target.sessionId && pending.toolCallId == target.actionId
            if (ownsRequest) {
                chatApprovalVisibility.notificationAction(target.sessionId, appForeground)
            } else {
                ChatApprovalNoticeAction.REMOVE
            }
        }
        return when (action) {
            ChatApprovalNoticeAction.POST ->
                if (posted) true else publisher.publish(target) == ApprovalNotificationPostOutcome.POSTED
            ChatApprovalNoticeAction.REMOVE -> {
                publisher.cancel(target)
                false
            }
            ChatApprovalNoticeAction.KEEP -> posted
        }
    }

    internal fun approvalNotificationStateSource(): ApprovalNotificationStateSource {
        val delegate = ChatApprovalNotificationStateSource(
            sessions = host.sessionRepository,
            liveApproval = { identity ->
                synchronized(host.toolApprovalResults) {
                    val pending = host.pendingToolApprovalRecords[identity.approvalId]
                    val deferred = host.toolApprovalResults[identity.approvalId]
                    pending?.sessionId == identity.sessionId &&
                        pending.toolCallId == identity.actionId &&
                        host.toolApprovalSessions[identity.approvalId] == identity.sessionId &&
                        deferred?.isActive == true
                }
            },
            canDecide = { identity, record ->
                val pending = synchronized(host.toolApprovalResults) {
                    host.pendingToolApprovalRecords[identity.approvalId]
                }
                if (pending == null) {
                    false
                } else {
                    val localPolicy = assistantPolicy(identity.sessionId, record.toolName)
                    val current = resolveCurrentPolicy(
                        identity.sessionId,
                        record.toolName,
                        pending.argumentsFull,
                        localPolicy,
                    )
                    when (current) {
                        ToolApprovalState.Pending,
                        ToolApprovalState.Auto,
                        is ToolApprovalState.Approved -> true
                        is ToolApprovalState.Denied,
                        is ToolApprovalState.Answered -> false
                    }
                }
            },
            requireRequestBinding = true,
            terminalJournal = terminalJournal,
            expiresAt = { identity ->
                val remainingSeconds = synchronized(host.toolApprovalResults) {
                    host.pendingToolApprovalRecords[identity.approvalId]?.secondsLeft?.value
                }
                if (remainingSeconds == null) {
                    0L
                } else {
                    System.currentTimeMillis() + remainingSeconds.toLong() * 1_000L
                }
            },
        )
        return ApprovalNotificationStateSource { identity ->
            if (identity.taskId.isNotEmpty() || identity.actionId.isEmpty()) {
                ApprovalNotificationState.ScopeChanged
            } else {
                try {
                    delegate.read(identity)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Logger.w("ToolApproval", "Could not read the approval recovery record", error)
                    ApprovalNotificationState.Missing
                }
            }
        }
    }

    suspend fun mayDispatchDeviceTool(sessionId: String, toolName: String, args: Map<String, Any?>, approval: ToolApprovalState): Boolean {
        if (host.settings.chatPreferencesFlow.first().pauseToolExecution) return false
        if (host.toolRegistry.screenAutomationBlock(toolName) != null) return false
        if (host.toolRegistry.requiresFreshMcpApproval(toolName) &&
            (!io.zer0.muse.data.plugin.PluginScheduleVisibility.isVisible() || host.currentSessionIdForApproval() != sessionId)
        ) {
            return false
        }
        val local = assistantPolicy(sessionId, toolName)
        return when (resolveCurrentPolicy(sessionId, toolName, args, local)) {
            is ToolApprovalState.Denied, is ToolApprovalState.Answered -> false
            ToolApprovalState.Pending -> approval is ToolApprovalState.Approved &&
                (local != AssistantToolPolicy.ASK || approval.autonomousAccessibility == null)
            is ToolApprovalState.Approved, ToolApprovalState.Auto -> true
        }
    }

    private suspend fun resolveCurrentPolicy(
        sessionId: String,
        toolName: String,
        args: Map<String, Any?>,
        localPolicy: AssistantToolPolicy,
    ): ToolApprovalState {
        // 本会话临时允许只应跳过确认，仍需经过统一解析器的参数硬拒绝。
        // 显式持久化策略优先，避免临时 allow 绕过用户的 ALWAYS_DENY。
        // toolConfigStore 可能未注入(声明为可空,默认 null);未注入时退化为
        // 会话模式+风险等级的默认判定(ASK 下 NORMAL/HIGH 仍会审批),避免首条
        // 需审批工具调用直接 NPE 崩溃。
        // 只取**用户显式配置**的策略:未配置必须是 null,否则会被判定器当成
        // "用户已放行",ASK/STRICT 模式下按风险等级应有的审批会被整段跳过。
        val configuredPolicy = host.toolConfigStore?.getConfiguredPolicy(toolName)
        // 先校验授权归属，再读取临时允许。切换目录或助手会使旧授权失效。
        val checkedMode = host.sessionPermissionStore.getMode(
            sessionId,
            host.settings.defaultSessionPermissionModeFlow.first(),
        )
        val allowedThisSession = host.sessionPermissionStore.isAllowedThisSession(sessionId, toolName)
        val perToolPolicy = io.zer0.muse.tools.effectivePerToolPolicy(configuredPolicy, allowedThisSession)
        // AUD-20261011-A2A-ALLOWALL: 全局"本次开启期间批准全部"位只在用户正看着该会话时
        // 升级为 TRUSTED。A2A 远程请求(经 chatViewModel.send() 走同一条审批链、端点只有
        // JWT 无焦点校验)跑到非焦点会话时回落该会话自身模式 —— HIGH 风险设备工具
        // (device_shell / app_clear_data / ui_agent 等)仍走审批卡或 30s 超时拒绝,
        // 不会在无人在屏幕前静默执行。判定口径见 [resolveApprovalMode]。
        val displayed = host.stateStore.state.value
        val mode = resolveApprovalMode(
            allowAllToolsThisRun = displayed.appRunAllowAllTools,
            displayedSessionId = effectiveChatSessionId(displayed).takeUnless { displayed.isSwitchingSession },
            sessionId = sessionId,
            focusedMode = checkedMode,
            persistedModeProvider = { checkedMode },
        )
        val risk = host.toolRegistry.getToolRiskLevel(toolName)
        // v1.x: 审批决策调试日志 — 排查"完全放权不生效/始终允许无效"类问题
        Logger.d(
            "ToolApproval",
            "resolve | tool=$toolName | mode=$mode | risk=$risk | policy=$perToolPolicy" +
                " | allowAllRun=${host.stateStore.state.value.appRunAllowAllTools}",
        )
        // v1.0.53: 传完整 args,参数化策略(open_url/execute_javascript)生效
        val resolved = localPolicy.applyTo(
            ToolPermissionResolver.resolveRegistered(
                toolName,
                risk,
                mode,
                perToolPolicy,
                args,
                host.toolRegistry.requiresFreshMcpApproval(toolName),
            ),
        )
        Logger.d(
            "ToolApproval",
            "resolved | tool=$toolName | state=$resolved",
        )
        return resolved
    }

    private suspend fun applyAutonomousAccessibilityGate(
        sessionId: String,
        toolName: String,
        resolved: ToolApprovalState,
    ): ToolApprovalState {
        if (resolved !== ToolApprovalState.Pending) return resolved
        if (!AutonomousAccessibilityGate.canPromote(host.toolConfigStore?.getConfiguredPolicy(toolName))) {
            return resolved
        }
        if (AutonomousAccessibilityApproval.actionFor(toolName) == null) return resolved
        val runtime = host.autonomousAccessibilityRuntime as? PersistentAutonomousAccessibilityRuntime ?: return resolved
        val snapshot = runCatching { runtime.snapshot(sessionId) }.getOrElse { error ->
            if (error is kotlinx.coroutines.CancellationException) throw error
            Logger.w("ToolApproval", "autonomous accessibility snapshot failed: ${error.message}")
            AutonomousAccessibilityRuntimeSnapshot()
        }
        val decision =
            AutonomousAccessibilityGate.resolve(
                sessionId = sessionId,
                toolName = toolName,
                pending = resolved,
                snapshot = snapshot,
            )
        if (decision.approval === ToolApprovalState.Auto) {
            Logger.i(
                "ToolApproval",
                "autonomous accessibility auto-approved | tool=$toolName | " +
                    "package=${snapshot.currentPackage} | runs=${snapshot.runCountToday}/" +
                    snapshot.window.maxRunsPerDay,
            )
            return ToolApprovalState.Approved(
                autonomousAccessibility = AutonomousAccessibilityAuthorization(
                    isCurrent = {
                        val latest = runtime.snapshot(sessionId)
                        host.currentSessionIdForApproval() == sessionId &&
                            latest.dateKey == snapshot.dateKey &&
                            latest.grant == snapshot.grant &&
                            assistantPolicy(sessionId, toolName) == AssistantToolPolicy.INHERIT &&
                            AutonomousAccessibilityGate.canPromote(host.toolConfigStore?.getConfiguredPolicy(toolName)) &&
                            AutonomousAccessibilityGate.resolve(sessionId, toolName, resolved, latest).approval === ToolApprovalState.Auto
                    },
                    recordSuccess = { runtime.recordSuccessfulRun(snapshot) },
                ),
            )
        } else if (AutonomousAccessibilityApproval.actionFor(toolName) != null) {
            Logger.d(
                "ToolApproval",
                "autonomous accessibility kept pending | tool=$toolName | reason=${decision.reason}",
            )
        }
        return decision.approval
    }
}

/**
 * 审批倒计时是否应在当前这一步冻结。
 *
 * 两条独立路径:用户主动折叠阅读([foldedPaused]),或用户已经看不到这张审批卡 ——
 * 应用不在前台([appInForeground] 为 false),或审批所属会话不再是前台会话。
 * 焦点未知([displayedSessionId] 为 null)时不判失焦,维持原有计时行为。
 */
internal fun shouldPauseApprovalTimeout(
    foldedPaused: Boolean,
    displayedSessionId: String?,
    sessionId: String,
    appInForeground: Boolean = true,
): Boolean = foldedPaused || !appInForeground || (displayedSessionId != null && displayedSessionId != sessionId)

/** 倒计时单段步长:暂停期间的探活间隔,也是扣时的粒度。 */
private const val APPROVAL_WAIT_STEP_MS = 200L

/** 单步冻结信号。[folded] 是用户折叠阅读(不受暂停预算约束),[paused] 是当前是否冻结计时。 */
internal data class ApprovalPause(val folded: Boolean, val paused: Boolean)

/** [awaitApprovalOutcome] 的终局。 */
internal sealed interface ApprovalWaitOutcome {
    /** 用户或外部路径给出了结论。 */
    data class Resolved(val state: ToolApprovalState) : ApprovalWaitOutcome

    /** 倒计时用尽(含暂停预算用尽)。 */
    data object TimedOut : ApprovalWaitOutcome

    /** 审批已从等待注册表注销,不会再有结论回来。 */
    data object Abandoned : ApprovalWaitOutcome
}

/**
 * 可暂停的审批倒计时等待。
 *
 * 每一段先等 [awaitOutcome] 给出结论,再结算时长:未冻结的段从 [timeoutMs] 里扣,
 * 冻结的段不扣。因此暂停 5 分钟回来仍剩原本的剩余时长,而不是重新计满。
 * 冻结段照样按 [APPROVAL_WAIT_STEP_MS] 探活,外部批准/拒绝不必等恢复就能返回。
 *
 * @param timeoutMs 未冻结状态下的总时长
 * @param pauseBudgetMs 非折叠冻结的累计上限;用尽后按超时收尾,避免永久挂住
 * @param pauseSignals 每步的冻结信号
 * @param isStillRegistered 审批是否仍在等待注册表里;false 表示不会再有结论
 * @param awaitOutcome 等待给定毫秒数,有结论返回结论,本段超时返回 null
 */
@Suppress("ReturnCount")
internal suspend fun awaitApprovalOutcome(
    timeoutMs: Long,
    pauseBudgetMs: Long,
    pauseSignals: () -> ApprovalPause,
    isStillRegistered: () -> Boolean,
    onRemaining: (Long) -> Unit = {},
    awaitOutcome: suspend (Long) -> ToolApprovalState?,
): ApprovalWaitOutcome {
    var remainingMs = timeoutMs
    var pauseElapsedMs = 0L
    while (true) {
        val pause = pauseSignals()
        val sliceMs = if (pause.paused) APPROVAL_WAIT_STEP_MS else minOf(APPROVAL_WAIT_STEP_MS, remainingMs)
        awaitOutcome(sliceMs)?.let { return ApprovalWaitOutcome.Resolved(it) }
        // 与并发取消路径(cancelPendingApprovalsForSession 先 remove 再 complete)之间有一个极小的
        // 窗口:探活若恰好落在两步中间,这里会返回 Abandoned 而没拿到那次 complete 的结论。
        // 两条路径的终局都是 Denied,只是原因字符串取自哪一边,不需要为此加锁或重排。
        if (!isStillRegistered()) return ApprovalWaitOutcome.Abandoned
        if (!pause.paused) {
            remainingMs -= sliceMs
            onRemaining(remainingMs)
            if (remainingMs <= 0L) return ApprovalWaitOutcome.TimedOut
        } else if (!pause.folded) {
            // 折叠阅读是用户主动行为,不计入暂停预算;失焦/退后台的冻结必须有上限。
            pauseElapsedMs += sliceMs
            if (pauseElapsedMs >= pauseBudgetMs) return ApprovalWaitOutcome.TimedOut
        }
    }
}

internal fun ChatUiState.publishApproval(pending: PendingToolApproval): ChatUiState {
    if (effectiveChatSessionId(this) != pending.sessionId || pendingToolApprovals.any { it.requestId == pending.requestId }) return this
    return copy(pendingToolApprovals = pendingToolApprovals + pending)
}

internal suspend fun discardChatToolRecords(
    accessor: ChatStateAccessor,
    sessionId: String,
    clearAndCount: suspend () -> Int,
    onFailure: () -> Unit,
) {
    val count = try {
        clearAndCount()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.w("ChatVM", "Unable to discard pending calls", error)
        if (effectiveChatSessionId(accessor.snapshot) == sessionId) onFailure()
        return
    }
    accessor.update { if (effectiveChatSessionId(it) == sessionId) it.copy(pendingToolCallCount = count) else it }
}
