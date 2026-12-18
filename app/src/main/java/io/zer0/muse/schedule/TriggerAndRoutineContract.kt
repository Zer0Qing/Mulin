package io.zer0.muse.schedule

/**
 * 统一计划与例程运行状态：
 * 显式区分准点启动、错过执行窗口、试运行测试、正常完成、失败、取消，
 * 以及进程被系统终止后无法确认副作用落地的未知态。
 */
enum class RoutineRunStatus {
    ON_TIME,
    MISSED_PAST_WINDOW,
    DRY_RUN_TEST,
    COMPLETED,
    FAILED,
    CANCELLED,
    UNKNOWN_AFTER_PROCESS_KILL,
    ;

    /** 是否已落入终态；处于终态的记录不会再被进程中止判定覆写为未知。 */
    val isTerminal: Boolean
        get() = when (this) {
            COMPLETED, FAILED, CANCELLED, DRY_RUN_TEST, UNKNOWN_AFTER_PROCESS_KILL -> true
            ON_TIME, MISSED_PAST_WINDOW -> false
        }
}

/**
 * 统一运行时间线记录：同时保留计划时间、实际开始时间与通知触达时间，
 * 以便休眠或关屏错过窗口时如实留痕，不伪装为准点成功。
 */
data class UnifiedRunTimelineRecord(
    val runId: String,
    val ruleId: String,
    val assistantId: String,
    val scheduledAtMs: Long,
    val actualStartedAtMs: Long?,
    val notifiedAtMs: Long?,
    val status: RoutineRunStatus,
    val hasExternalSideEffects: Boolean = false,
    val detail: String = "",
)

/**
 * 根据计划时间、实际开始时间与容差窗口判定启动时机状态；试运行始终独立标注为 [RoutineRunStatus.DRY_RUN_TEST]。
 */
fun classifyRunTiming(
    scheduledAtMs: Long,
    actualStartedAtMs: Long?,
    toleranceWindowMs: Long,
    isDryRun: Boolean = false,
): RoutineRunStatus {
    require(toleranceWindowMs >= 0L) { "toleranceWindowMs must be non-negative" }
    return when {
        isDryRun -> RoutineRunStatus.DRY_RUN_TEST
        actualStartedAtMs == null -> RoutineRunStatus.MISSED_PAST_WINDOW
        actualStartedAtMs - scheduledAtMs > toleranceWindowMs -> RoutineRunStatus.MISSED_PAST_WINDOW
        else -> RoutineRunStatus.ON_TIME
    }
}

/**
 * 进程被系统终止后的运行记录对账：
 * 未落终态的记录标记为 [RoutineRunStatus.UNKNOWN_AFTER_PROCESS_KILL]，
 * 已经明确完成、失败、取消或试运行的记录保持原状不被抹掉。
 */
fun reconcileInterruptedRun(
    record: UnifiedRunTimelineRecord,
    processKilledBeforeCommit: Boolean,
): UnifiedRunTimelineRecord {
    if (!processKilledBeforeCommit || record.status.isTerminal) {
        return record
    }
    return record.copy(status = RoutineRunStatus.UNKNOWN_AFTER_PROCESS_KILL)
}

/**
 * 判断一条历史运行记录是否允许自动补发副作用。
 *
 * 进程被系统终止后的未知态（[RoutineRunStatus.UNKNOWN_AFTER_PROCESS_KILL]）与携带外部副作用的失败任务
 * 一律禁止盲目自动补发，必须交由用户核验后再决定是否重跑。
 */
fun canAutoReplaySideEffects(record: UnifiedRunTimelineRecord): Boolean = when (record.status) {
    RoutineRunStatus.UNKNOWN_AFTER_PROCESS_KILL -> false
    RoutineRunStatus.COMPLETED -> false
    RoutineRunStatus.CANCELLED -> false
    RoutineRunStatus.DRY_RUN_TEST -> false
    RoutineRunStatus.ON_TIME -> false
    RoutineRunStatus.MISSED_PAST_WINDOW -> false
    RoutineRunStatus.FAILED -> !record.hasExternalSideEffects
}

/**
 * 外部事件触发去重复合键：按来源连接器、外部事件标识与目标规则三元组唯一标识一次投递。
 */
data class EventTriggerKey(
    val sourceConnectorId: String,
    val externalEventId: String,
    val targetRuleId: String,
)

/**
 * 外部连接器送入的触发事件样本。
 */
data class ExternalTriggerEvent(
    val sourceConnectorId: String,
    val externalEventId: String,
    val targetRuleId: String,
    val receivedAtMs: Long,
    val isDryRunPreview: Boolean = false,
    val filterScopeSummary: String = "",
)

/**
 * 外部事件去重与预览拦截判定结果。
 */
sealed interface EventTriggerDecision {
    /** 首次收到的正式事件，允许入队并执行生产动作。 */
    data class Enqueued(
        val key: EventTriggerKey,
        val allowsProductionWrite: Boolean,
    ) : EventTriggerDecision

    /** 断线重连或重复推送导致的重复事件，仅保留首次入队，本次静默去重。 */
    data class DuplicateSuppressed(
        val key: EventTriggerKey,
        val firstSeenAtMs: Long,
    ) : EventTriggerDecision

    /** 预览或试运行事件，仅用于检查过滤范围，绝不触发生产写入也不污染正式去重账本。 */
    data class PreviewOnlyNoWrite(
        val key: EventTriggerKey,
        val filterScopeSummary: String,
    ) : EventTriggerDecision
}

/**
 * 外部事件触发去重账本。
 *
 * 使用 `(sourceConnectorId, externalEventId, targetRuleId)` 作为幂等键，
 * 保证断线重连重放同一事件时只入队一次，且试运行预览样本永远不触发生产写入。
 */
class EventTriggerLedger(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    init {
        require(maxEntries >= 1) { "maxEntries must be at least 1" }
    }

    private val seenProductionEvents = LinkedHashMap<EventTriggerKey, Long>()

    /** 评估并登记一次外部触发事件。 */
    fun evaluateAndRecord(event: ExternalTriggerEvent): EventTriggerDecision {
        val key = EventTriggerKey(
            sourceConnectorId = event.sourceConnectorId,
            externalEventId = event.externalEventId,
            targetRuleId = event.targetRuleId,
        )
        if (event.isDryRunPreview) {
            return EventTriggerDecision.PreviewOnlyNoWrite(
                key = key,
                filterScopeSummary = event.filterScopeSummary,
            )
        }
        return synchronized(seenProductionEvents) {
            val firstSeenAt = seenProductionEvents[key]
            if (firstSeenAt != null) {
                EventTriggerDecision.DuplicateSuppressed(key = key, firstSeenAtMs = firstSeenAt)
            } else {
                seenProductionEvents[key] = event.receivedAtMs
                trimOverflowLocked()
                EventTriggerDecision.Enqueued(key = key, allowsProductionWrite = true)
            }
        }
    }

    /** 查询某个复合键是否已在正式账本中入队。 */
    fun hasProcessed(key: EventTriggerKey): Boolean = synchronized(seenProductionEvents) {
        key in seenProductionEvents
    }

    /** 当前正式去重账本内记录的条目数。 */
    fun recordedCount(): Int = synchronized(seenProductionEvents) {
        seenProductionEvents.size
    }

    /** 清理指定连接器的历史去重记录，返回清理条数。 */
    fun clearForConnector(sourceConnectorId: String): Int = synchronized(seenProductionEvents) {
        val before = seenProductionEvents.size
        val iterator = seenProductionEvents.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().key.sourceConnectorId == sourceConnectorId) {
                iterator.remove()
            }
        }
        before - seenProductionEvents.size
    }

    private fun trimOverflowLocked() {
        val iterator = seenProductionEvents.entries.iterator()
        while (seenProductionEvents.size > maxEntries && iterator.hasNext()) {
            iterator.next()
            iterator.remove()
        }
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 1_024
    }
}

/**
 * 设备或操作系统施加的后台运行限制状态。
 */
enum class DeviceRestrictionState {
    UNRESTRICTED,
    BATTERY_OPTIMIZED,
    BACKGROUND_RESTRICTED,
    DOZE_OR_STANDBY,
    NETWORK_UNAVAILABLE,
}

/**
 * 自主循环唤醒后的调度动作。
 */
enum class WakeupLoopAction {
    CONTINUE,
    STOPPED_NO_PROGRESS_LIMIT,
    DEFERRED_DEVICE_RESTRICTED,
}

/**
 * 单条自主循环规则的熔断与设备受限状态快照。
 */
data class WakeupGuardState(
    val ruleId: String,
    val consecutiveNoProgressCount: Int,
    val stoppedByCircuitBreaker: Boolean,
    val deviceRestriction: DeviceRestrictionState,
    val lastEvaluatedAtMs: Long?,
    val action: WakeupLoopAction,
)

/**
 * 自主循环唤醒熔断器：
 * 连续 [maxConsecutiveNoProgress] 次（默认 3 次）唤醒无进展时自动停止循环，
 * 并在设备或系统处于受限状态时直接上报受限原因，避免静默空转。
 */
class RoutineWakeupGuard(
    private val maxConsecutiveNoProgress: Int = DEFAULT_MAX_NO_PROGRESS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxConsecutiveNoProgress >= 1) { "maxConsecutiveNoProgress must be at least 1" }
    }

    private val states = LinkedHashMap<String, WakeupGuardState>()

    /** 记录一次唤醒结果并返回最新控制状态。 */
    fun recordWakeup(
        ruleId: String,
        madeProgress: Boolean,
        deviceRestriction: DeviceRestrictionState = DeviceRestrictionState.UNRESTRICTED,
    ): WakeupGuardState = synchronized(states) {
        val now = nowMs()
        val previous = states[ruleId] ?: initialState(ruleId)
        val updated = when {
            deviceRestriction != DeviceRestrictionState.UNRESTRICTED -> previous.copy(
                deviceRestriction = deviceRestriction,
                lastEvaluatedAtMs = now,
                action = WakeupLoopAction.DEFERRED_DEVICE_RESTRICTED,
            )

            madeProgress -> WakeupGuardState(
                ruleId = ruleId,
                consecutiveNoProgressCount = 0,
                stoppedByCircuitBreaker = false,
                deviceRestriction = DeviceRestrictionState.UNRESTRICTED,
                lastEvaluatedAtMs = now,
                action = WakeupLoopAction.CONTINUE,
            )

            else -> {
                val nextNoProgress = previous.consecutiveNoProgressCount + 1
                val shouldStop = nextNoProgress >= maxConsecutiveNoProgress
                WakeupGuardState(
                    ruleId = ruleId,
                    consecutiveNoProgressCount = nextNoProgress,
                    stoppedByCircuitBreaker = shouldStop,
                    deviceRestriction = DeviceRestrictionState.UNRESTRICTED,
                    lastEvaluatedAtMs = now,
                    action = if (shouldStop) {
                        WakeupLoopAction.STOPPED_NO_PROGRESS_LIMIT
                    } else {
                        WakeupLoopAction.CONTINUE
                    },
                )
            }
        }
        states[ruleId] = updated
        updated
    }

    /** 用户手动恢复或重置指定规则的无进展计数与熔断标记。 */
    fun reset(ruleId: String): WakeupGuardState = synchronized(states) {
        val fresh = initialState(ruleId).copy(lastEvaluatedAtMs = nowMs())
        states[ruleId] = fresh
        fresh
    }

    /** 查询指定规则当前的唤醒保护状态。 */
    fun stateOf(ruleId: String): WakeupGuardState = synchronized(states) {
        states[ruleId] ?: initialState(ruleId)
    }

    private fun initialState(ruleId: String): WakeupGuardState = WakeupGuardState(
        ruleId = ruleId,
        consecutiveNoProgressCount = 0,
        stoppedByCircuitBreaker = false,
        deviceRestriction = DeviceRestrictionState.UNRESTRICTED,
        lastEvaluatedAtMs = null,
        action = WakeupLoopAction.CONTINUE,
    )

    companion object {
        const val DEFAULT_MAX_NO_PROGRESS = 3
    }
}

/**
 * 后台任务权限继承来源。
 */
enum class PermissionInheritanceSource {
    GLOBAL_AUTOMATION_POLICY,
    ASSISTANT_PROFILE,
    TASK_OVERRIDE,
}

/**
 * 后台任务发起能力请求时的审批状态。
 */
enum class BackgroundPermissionDecision {
    GRANTED,
    PENDING_APPROVAL,
    DENIED,
}

/**
 * 计划任务详情展示的继承权限摘要，明确权限来源、待处理项、拒绝项及跳转设置入口。
 */
data class InheritedPermissionSummary(
    val ruleId: String,
    val source: PermissionInheritanceSource,
    val inheritedCapabilities: Set<String>,
    val pendingCapabilities: Set<String>,
    val deniedCapabilities: Set<String>,
    val settingsRouteId: String,
)

/**
 * 判定后台任务对指定能力的权限结果：拒绝优先于待审，待审优先于已继承，未声明项默认进入待审。
 */
fun resolveBackgroundPermissionDecision(
    summary: InheritedPermissionSummary,
    capability: String,
): BackgroundPermissionDecision = when (capability) {
    in summary.deniedCapabilities -> BackgroundPermissionDecision.DENIED
    in summary.pendingCapabilities -> BackgroundPermissionDecision.PENDING_APPROVAL
    in summary.inheritedCapabilities -> BackgroundPermissionDecision.GRANTED
    else -> BackgroundPermissionDecision.PENDING_APPROVAL
}

/**
 * “从某次历史运行继续”引用锚点：严格绑定所选历史运行的助手、规则、运行编号、当次时间与结果，
 * 不与计划的下一次未来执行混淆。
 */
data class RunContinuationRef(
    val assistantId: String,
    val ruleId: String,
    val runId: String,
    val runTimestampMs: Long,
    val outcome: RoutineRunStatus,
)

/**
 * 从选中的历史运行记录构造续办锚点，时间戳优先取实际开始时间，未开始时退回该次原计划时间。
 */
fun buildRunContinuationRef(selectedRun: UnifiedRunTimelineRecord): RunContinuationRef = RunContinuationRef(
    assistantId = selectedRun.assistantId,
    ruleId = selectedRun.ruleId,
    runId = selectedRun.runId,
    runTimestampMs = selectedRun.actualStartedAtMs ?: selectedRun.scheduledAtMs,
    outcome = selectedRun.status,
)

/**
 * 在同一规则的多次历史执行中精确定位用户选中的那一次（无论成功或失败）并生成续办引用，
 * 始终锚定该历史运行的时间戳而非计划的下一次执行。
 *
 * 若历史列表中不存在 [targetRunId] 则返回 null，表明无法定位到有效历史记录。
 */
fun selectRunForContinuation(
    runs: List<UnifiedRunTimelineRecord>,
    targetRunId: String,
): RunContinuationRef? {
    val selected = runs.firstOrNull { it.runId == targetRunId } ?: return null
    return buildRunContinuationRef(selected)
}

/**
 * 面向计划任务确认页的实际运行设备名：优先「厂商 型号」，型号已含厂商时只显示型号，
 * 两者都缺失时退回调用方提供的兜底文案，避免显示空字符串或占位符。
 */
fun deviceDisplayName(manufacturer: String?, model: String?, fallback: String): String {
    val maker = manufacturer?.trim().orEmpty()
    val name = model?.trim().orEmpty()
    return when {
        name.isNotEmpty() && maker.isNotEmpty() && !name.startsWith(maker, ignoreCase = true) -> "$maker $name"
        name.isNotEmpty() -> name
        maker.isNotEmpty() -> maker
        else -> fallback
    }
}
