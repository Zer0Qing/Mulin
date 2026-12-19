package io.zer0.muse.ui.chat

import io.zer0.common.Logger
import io.zer0.muse.R
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.taskcard.TaskCardData
import io.zer0.muse.ui.taskcard.TaskCardPhase
import io.zer0.muse.ui.taskcard.TaskStep
import io.zer0.muse.ui.taskcard.TaskStepStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v1.134 P1-5: 任务卡 Coordinator — 从 ChatViewModel 抽离的任务卡状态与重试逻辑。
 *
 * 职责:
 *  - [updateTaskCardPhase]: 更新任务卡阶段(PLANNING / EXECUTING / DONE)
 *  - [updateTaskCardStep]: 精准更新单个 TaskStep,避免全表重建
 *  - [toggleTaskCardExpand]: 切换任务卡展开 / 折叠
 *  - [toggleTaskStepPause]: 暂停 / 恢复一个尚未开始的工具步骤
 *  - [toggleTaskCardPause]: 暂停 / 恢复任务卡中所有尚未开始的工具步骤
 *  - [retryFailedStep]: 重试任务卡中失败的步骤(用户主动触发)
 *  - [isToolResultSuccess]: 工具执行结果成功 / 失败判定
 *
 * 设计说明:
 *  - 与 ChatStreamCoordinator / ChatMiscCoordinator 同源,均通过 [ChatStateAccessor] 读写 state,
 *    不反向依赖 ChatViewModel。
 *  - launchStream 主体仍保留在 ChatViewModel(因捕获大量闭包变量,完全抽离回归风险高,
 *    按 project_memory Lessons Learned),其内部对 updateTaskCardPhase / updateTaskCardStep 的调用
 *    通过 ChatViewModel 转发到本 Coordinator。
 */
class ChatTaskCardCoordinator(
    private val accessor: ChatStateAccessor,
    private val toolRegistry: ToolRegistry,
    /** Phase 3: 单步重试执行超时(默认 2 分钟,与工具执行超时对齐);测试可注入更短值。 */
    private val retryTimeoutMs: Long? = DEFAULT_RETRY_TIMEOUT_MS,
    private val localizeString: ((Int, Array<out Any>) -> String)? = null,
    private val retry: (suspend (TaskCardData, TaskStep, ChatTaskCardCoordinator) -> Unit)? = null,
) {
    private val retries = java.util.concurrent.ConcurrentHashMap<String, Job>()

    /** 更新任务卡阶段(PLANNING / EXECUTING / DONE)。 */
    fun updateTaskCardPhase(taskCardId: String?, phase: TaskCardPhase) {
        // v1.0.53: send_sticker-only 场景不建卡,可空 taskCardId 直接跳过
        if (taskCardId == null) return
        accessor.update { state ->
            val card = state.taskCards[taskCardId] ?: return@update state
            state.copy(taskCards = state.taskCards + (taskCardId to card.copy(phase = phase)))
        }
    }

    /**
     * v1.98 (P-TOOL): 精准更新单个 TaskStep,避免 mapValues + mapIndexed 全表重建。
     *
     * 旧实现每次工具步骤状态变更都遍历整个 taskCards map + 每个 card 的 steps 列表,
     * 高频 onProgress 回调下导致 Compose 重组风暴。新实现直接按 key 定位 + 按 index 更新。
     */
    fun updateTaskCardStep(taskCardId: String?, stepIndex: Int, transform: (TaskStep) -> TaskStep) {
        // v1.0.53: send_sticker-only 场景不建卡,可空 taskCardId 直接跳过
        if (taskCardId == null) return
        accessor.update { state ->
            val card = state.taskCards[taskCardId] ?: return@update state
            if (stepIndex !in card.steps.indices) return@update state
            val newSteps = card.steps.toMutableList()
            newSteps[stepIndex] = transform(newSteps[stepIndex])
            // v1.0.47 P8-3: 工具失败时自动展开 TaskCard,让用户立即看到错误详情
            val shouldAutoExpand = newSteps[stepIndex].status == TaskStepStatus.FAILED
            state.copy(
                taskCards = state.taskCards + (
                    taskCardId to card.copy(
                        steps = newSteps,
                        isExpanded = if (shouldAutoExpand) true else card.isExpanded,
                    )
                    ),
            )
        }
    }

    /** 按稳定 tool_call id 更新步骤,避免静默工具过滤后原始索引发生偏移。 */
    fun updateTaskCardStepForCall(taskCardId: String?, toolCallId: String, fallbackIndex: Int, transform: (TaskStep) -> TaskStep) {
        if (taskCardId == null || toolCallId.isBlank()) return
        accessor.update { state ->
            val card = state.taskCards[taskCardId] ?: return@update state
            val target = card.steps.forCall(toolCallId, fallbackIndex) ?: return@update state
            val updated = transform(target)
            val steps = card.steps.replaceStep(target, updated)
            state.copy(
                taskCards = state.taskCards + (
                    taskCardId to card.copy(
                        steps = steps,
                        isExpanded = card.isExpanded || updated.status.isRetryable,
                    )
                    ),
            )
        }
    }

    private fun List<TaskStep>.flattenSteps(): List<TaskStep> =
        flatMap { if (it.subSteps.isEmpty()) listOf(it) else listOf(it) + it.subSteps.flattenSteps() }

    private fun List<TaskStep>.forCall(callId: String, index: Int): TaskStep? = if (callId.isBlank()) {
        getOrNull(index)
    } else {
        flattenSteps().singleOrNull { it.toolCallId == callId }
            ?: getOrNull(index)?.takeIf { it.toolCallId.isEmpty() }
    }

    private fun List<TaskStep>.replaceStep(target: TaskStep, replacement: TaskStep): List<TaskStep> = map {
        when {
            it === target -> replacement
            it.subSteps.isEmpty() -> it
            else -> it.copy(subSteps = it.subSteps.replaceStep(target, replacement))
        }
    }

    /** 读取当前步骤的暂停意图,供工具执行前的动态安全闸门使用。 */
    fun isTaskStepPauseRequested(taskCardId: String?, toolCallId: String, fallbackIndex: Int = -1): Boolean {
        val steps = taskCardId?.let { accessor.snapshot.taskCards[it]?.steps }
        return steps?.forCall(toolCallId, fallbackIndex)?.pauseRequested == true
    }

    /**
     * 原子地认领一个待执行步骤并写入 RUNNING。
     *
     * 暂停按钮可能与执行线程在同一时间到达;不能只先读 pauseRequested 再单独写 RUNNING,
     * 否则存在“用户刚点暂停但工具仍被放行”的窗口。返回 false 表示该步骤已被暂停。
     */
    fun markTaskStepRunningIfNotPaused(
        taskCardId: String?,
        toolCallId: String,
        fallbackIndex: Int,
        transform: (TaskStep) -> TaskStep,
    ): Boolean {
        if (taskCardId == null) return true
        var marked = false
        accessor.update { state ->
            marked = false
            val card = state.taskCards[taskCardId]
            val step = card?.steps?.forCall(toolCallId, fallbackIndex)
            if (card == null || step == null) {
                marked = !toolCallId.startsWith(RETRY_PREFIX)
                return@update state
            }
            if (step.pauseRequested || step.status != TaskStepStatus.PENDING) return@update state
            val newSteps = card.steps.replaceStep(step, transform(step))
            marked = true
            state.copy(taskCards = state.taskCards + (taskCardId to card.copy(steps = newSteps)))
        }
        return marked
    }

    /** 切换任务卡展开 / 折叠状态。 */
    fun toggleTaskCardExpand(taskCardId: String) {
        accessor.update { state ->
            val card = state.taskCards[taskCardId] ?: return@update state
            state.copy(taskCards = state.taskCards + (taskCardId to card.copy(isExpanded = !card.isExpanded)))
        }
    }

    /**
     * 切换一个尚未开始的工具步骤。
     *
     * 运行中的工具不支持强制中止:未知副作用工具可能已越过不可逆边界,
     * 因此这里只允许 PENDING 步骤设置暂停意图,由 [ToolOrchestrator] 在执行前再次读取。
     */
    fun toggleTaskStepPause(taskCardId: String, stepId: String) {
        accessor.update { state ->
            val card = state.taskCards[taskCardId] ?: return@update state
            val target = card.steps.flattenSteps().singleOrNull { it.id == stepId } ?: return@update state
            if (target.status != TaskStepStatus.PENDING) return@update state
            val newSteps = card.steps.replaceStep(target, target.copy(pauseRequested = !target.pauseRequested))
            state.copy(taskCards = state.taskCards + (taskCardId to card.copy(steps = newSteps)))
        }
    }

    /**
     * 切换任务卡中所有尚未开始步骤的暂停意图。
     *
     * 已 RUNNING / 已完成步骤保持原状态,防止"整卡暂停"被误解为强杀正在执行的外部副作用。
     */
    fun toggleTaskCardPause(taskCardId: String) {
        accessor.update { state ->
            val card = state.taskCards[taskCardId] ?: return@update state
            val pending = card.steps.filter { it.status == TaskStepStatus.PENDING }
            if (pending.isEmpty()) return@update state
            val pause = pending.any { !it.pauseRequested }
            val newSteps = card.steps.map { step ->
                if (step.status == TaskStepStatus.PENDING) {
                    step.copy(pauseRequested = pause)
                } else {
                    step
                }
            }
            state.copy(taskCards = state.taskCards + (taskCardId to card.copy(steps = newSteps)))
        }
    }

    fun cancelRetry(cardId: String): Boolean {
        val job = retries[cardId] ?: return false
        job.cancel()
        return true
    }

    fun cancelRetries() = retries.values.forEach { it.cancel() }

    /** 一次只认领当前步骤。停止时，尚未派发的步骤保留原回执和重试资格。 */
    fun retryFailedStep(taskCardId: String, stepId: String) {
        val card = accessor.snapshot.taskCards[taskCardId] ?: return
        if (card.phase != TaskCardPhase.DONE) return
        val targets = card.steps.flattenSteps().filter {
            it.status.isRetryable && (it.id == stepId || stepId == "ALL_FAILED")
        }
        if (targets.isEmpty()) return
        val job = accessor.coroutineScope.launch(start = CoroutineStart.LAZY) {
            try {
                for (target in targets) {
                    currentCoroutineContext().ensureActive()
                    val callId = RETRY_PREFIX + java.util.UUID.randomUUID()
                    val attempt = target.copy(
                        toolCallId = callId, status = TaskStepStatus.PENDING, startedAt = null, finishedAt = null,
                        progressText = null, result = "",
                        traceCallId = target.traceCallId.ifBlank { target.toolCallId },
                        traceAttempts = target.traceAttempts + 1,
                        traceDispatchedAt = null,
                        traceFinishedAt = null,
                    )
                    accessor.update { state ->
                        val current = state.taskCards[taskCardId] ?: return@update state
                        val step = current.steps.flattenSteps().singleOrNull { it.id == target.id } ?: return@update state
                        if (current.retryOrigin !== card.retryOrigin || step != target) return@update state
                        val updated = current.copy(
                            phase = TaskCardPhase.EXECUTING,
                            steps = current.steps.replaceStep(step, attempt),
                        )
                        state.copy(taskCards = state.taskCards + (taskCardId to updated))
                    }
                    if (accessor.snapshot.taskCards[taskCardId]?.steps?.forCall(callId, -1) == null) break
                    if (!runAttempt(card, attempt)) break
                }
            } finally {
                accessor.update { state ->
                    val current = state.taskCards[taskCardId] ?: return@update state
                    if (current.retryOrigin !== card.retryOrigin) return@update state
                    state.copy(taskCards = state.taskCards + (taskCardId to current.copy(phase = TaskCardPhase.DONE)))
                }
            }
        }
        if (retries.putIfAbsent(taskCardId, job) == null) {
            job.invokeOnCompletion { retries.remove(taskCardId, job) }
            job.start()
        } else {
            job.cancel()
        }
    }

    private suspend fun runAttempt(card: TaskCardData, step: TaskStep): Boolean {
        val name = step.toolName.ifBlank { step.title }
        fun finish(status: TaskStepStatus, message: String) {
            updateTaskCardStepForCall(card.id, step.toolCallId, -1) {
                if (it.status.isTerminal) {
                    it
                } else {
                    it.copy(
                        status = status,
                        result = message,
                        progressText = null,
                        finishedAt = System.currentTimeMillis(),
                    )
                }
            }
        }
        if (retry == null) {
            val high = toolRegistry.getToolRiskLevel(name) == io.zer0.muse.tools.ToolRiskLevel.HIGH ||
                io.zer0.muse.tools.ToolPermissionResolver.riskLevelFor(name) == io.zer0.muse.tools.ToolRiskLevel.HIGH
            finish(
                TaskStepStatus.FAILED,
                if (high) {
                    auditStateString(localizeString, R.string.audit_retry_manual_required, "高危工具 %1\$s 不自动重试，请重新发起以再次确认", name)
                } else {
                    auditStateString(localizeString, R.string.tools_retry_missing, "没有原始调用记录，请重新发起请求。")
                },
            )
            return false
        }
        return try {
            // 生产分派的超时从真正执行时开始，审批折叠与退后台不占用执行额度。
            val timeout = retryTimeoutMs
            if (timeout == null) {
                retry.invoke(card, step, this)
                return true
            }
            val completed = withTimeoutOrNull(timeout) { retry.invoke(card, step, this@ChatTaskCardCoordinator) }
            if (completed == null) {
                finish(
                    TaskStepStatus.TIMED_OUT,
                    (localizeString?.invoke(R.string.audit_retry_timeout_prefix, emptyArray()) ?: "[Timed out]") + " " + auditStateString(
                        localizeString, R.string.audit_retry_timeout, "重试 %1\$s 超过 %2\$d 秒未响应", name, timeout / 1000,
                    ),
                )
            }
            completed != null
        } catch (cancelled: CancellationException) {
            finish(
                TaskStepStatus.CANCELLED,
                (localizeString?.invoke(R.string.audit_retry_cancelled_prefix, emptyArray()) ?: "[Cancelled]") + " " + auditStateString(localizeString, R.string.audit_retry_cancelled, "重试 %1\$s 已取消", name),
            )
            throw cancelled
        } catch (error: Exception) {
            Logger.w("TaskCard", "Unable to retry tool", error)
            finish(TaskStepStatus.FAILED, auditStateString(localizeString, R.string.tools_retry_context_changed, "工具或会话设置已变更，请重新发起请求。"))
            false
        }
    }

    /**
     * 判定工具执行结果是否成功(P2-22:委托共享判定器 [io.zer0.muse.tools.ToolResultJudge],
     * 与子代理/定时任务/测试共用同一实现,消除中文子串判定漂移)。
     */
    fun isToolResultSuccess(result: String): Boolean = io.zer0.muse.tools.ToolResultJudge.isSuccess(result)

    private companion object {
        /** Phase 3: 单步重试执行超时(2 分钟,与 ToolOrchestrator 的工具超时对齐)。 */
        const val RETRY_PREFIX = "retry_"
        const val DEFAULT_RETRY_TIMEOUT_MS = 120_000L
    }
}
