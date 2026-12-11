package io.zer0.muse.data.agentbot

import io.zer0.common.Logger
import kotlinx.coroutines.CancellationException

/**
 * 审批服务 —— 把"要不要允许这一步"变成一次可核验、只结算一次的决定。
 *
 * ## 三类错误它专门防着
 *
 * 1. **重复执行**：用户双击"批准"，工具跑两遍。用 CAS 只结算一次。
 * 2. **过期当拒绝**：用户没看见不等于用户拒绝。`EXPIRED` 与 `DENIED` 分开，
 *    主 Bot 汇报时不能说"你拒绝了"——那是假的。
 * 3. **参数漂移后仍执行**：审批卡展示的是 A，实际执行的是 B。
 *    参数哈希与资源版本都绑进审批，任何一项变了旧批准立即失效。
 *
 * ## 期限从哪算
 *
 * 从 `readyAt`（卡片可被读取的时刻）算，不是从 `createdAt`。
 * 否则主 Bot 一卡顿，用户的思考时间就被悄悄吃掉。
 */
class ApprovalService(
    private val repository: AgentBotRepository,
    private val now: () -> Long = { System.currentTimeMillis() },
    /**
     * 审批结算后把任务拉回队列。
     *
     * 缺了这一步，任务会永远停在 WAITING_APPROVAL —— 用户点了"允许"，
     * 卡片消失，但什么都没发生。那是最容易让人失去信任的失败方式。
     *
     * 为 null 时跳过（纯 JVM 测试）。
     */
    private val onSettled: (suspend (taskId: String, approvalId: String, status: String) -> Unit)? = null,
    private val selfApprovalPolicy: () -> Boolean = { false },
) {

    /**
     * 结算结果。
     *
     * [Outcome.AlreadySettled] 与 [Outcome.Stale] 必须分开：前者是"你已经决定过了"，
     * 后者是"这次不算数"。合并成一个布尔会让界面无法给出正确提示。
     */
    sealed interface Outcome {
        /** 本次结算成功，附带最终状态。 */
        data class Settled(val status: String) : Outcome

        /** 已被结算过（重复点击 / 并发）。返回既有状态供界面回显。 */
        data class AlreadySettled(val status: String) : Outcome

        /** 参数或版本已变，旧批准失效。 */
        data class Stale(val reason: String) : Outcome

        /** 已过期，且**不视为用户授权**。 */
        data class Expired(val status: String) : Outcome
    }

    /** The displayed arguments and resource version must still match before approval. */
    suspend fun approve(
        approvalId: String,
        currentArgumentsHash: String,
        currentResourceVersion: String = "",
        actor: String = ACTOR_USER,
        canDecide: (ApprovalRequestEntity) -> Boolean = { true },
    ): Outcome = decide(approvalId, ApprovalStatus.APPROVED, actor, "", canDecide) { approval ->
        when {
            approval.argumentsHash.isNotBlank() && approval.argumentsHash != currentArgumentsHash -> "arguments_changed"
            approval.resourceVersion.isNotBlank() && currentResourceVersion.isNotBlank() &&
                approval.resourceVersion != currentResourceVersion -> "resource_changed"
            else -> ""
        }
    }

    /** Denial does not authorize the displayed arguments or require matching them. */
    suspend fun deny(
        approvalId: String,
        reason: String = "",
        actor: String = ACTOR_USER,
        canDecide: (ApprovalRequestEntity) -> Boolean = { true },
    ): Outcome = decide(approvalId, ApprovalStatus.DENIED, actor, reason, canDecide) { "" }

    private suspend fun decide(
        approvalId: String,
        target: String,
        actor: String,
        reason: String,
        canDecide: (ApprovalRequestEntity) -> Boolean,
        staleReason: (ApprovalRequestEntity) -> String,
    ): Outcome {
        val approval = repository.getApproval(approvalId) ?: return Outcome.Stale("missing")
        if (!canDecide(approval)) return Outcome.Stale("scope_changed")
        if (ApprovalStatus.isSettled(approval.status)) return existingOutcome(approval)

        val invalidationReason = staleReason(approval)
        if (!approval.isOverdue(now())) {
            val status = if (invalidationReason.isEmpty()) target else ApprovalStatus.INVALIDATED
            val decisionActor = if (invalidationReason.isEmpty()) actor else ACTOR_SYSTEM
            if (repository.settleApproval(approvalId, status, decisionActor, invalidationReason.ifEmpty { reason })) {
                settleAndNotify(approval.taskId, approvalId, status)
                return if (invalidationReason.isEmpty()) Outcome.Settled(target) else Outcome.Stale(invalidationReason)
            }
        }

        // The decision can cross the deadline between reading the request and writing it.
        if (!canDecide(approval)) return Outcome.Stale("scope_changed")
        if (expire(approval)) return Outcome.Expired(ApprovalStatus.EXPIRED)
        val latest = repository.getApproval(approvalId) ?: return Outcome.Stale("missing")
        check(ApprovalStatus.isSettled(latest.status)) { "Approval changed before the decision could be saved" }
        return existingOutcome(latest)
    }

    /** Cancellation settles requests when the task is stopped. */
    suspend fun cancel(approvalId: String, reason: String = "task_cancelled"): Outcome {
        val current = repository.getApproval(approvalId) ?: return Outcome.Stale("missing")
        if (ApprovalStatus.isSettled(current.status)) return existingOutcome(current)
        if (repository.settleApproval(approvalId, ApprovalStatus.CANCELLED, ACTOR_SYSTEM, reason)) {
            return Outcome.Settled(ApprovalStatus.CANCELLED)
        }
        return repository.getApproval(approvalId)?.let(::existingOutcome) ?: Outcome.Stale("missing")
    }

    /** Expire pending requests even when their cards are off-screen. */
    suspend fun sweepExpired(): Int {
        val currentTime = now()
        var count = 0
        for (approval in repository.pendingApprovals()) {
            if (approval.isOverdue(currentTime) && expire(approval)) count++
        }
        if (count > 0) Logger.i("ApprovalService", "Expired approvals: $count")
        return count
    }

    private fun existingOutcome(approval: ApprovalRequestEntity): Outcome =
        if (approval.status == ApprovalStatus.EXPIRED) {
            Outcome.Expired(ApprovalStatus.EXPIRED)
        } else {
            Outcome.AlreadySettled(approval.status)
        }

    private fun ApprovalRequestEntity.isOverdue(at: Long): Boolean = expiresAt > 0 && expiresAt <= at

    private suspend fun expire(approval: ApprovalRequestEntity): Boolean {
        val settled = repository.settleApproval(approval.approvalId, ApprovalStatus.EXPIRED, ACTOR_SYSTEM, "timeout")
        if (settled) settleAndNotify(approval.taskId, approval.approvalId, ApprovalStatus.EXPIRED)
        return settled
    }

    /**
     * 主 Bot 能不能替用户批准？不能。
     *
     * 这个方法存在的意义是让调用方**显式**表达"我知道这里有个边界"，
     * 而不是在某处写一句 `settleApproval(APPROVED)` 就绕过去了。
     */
    fun canBotSelfApprove(): Boolean = selfApprovalPolicy()

    /**
     * 结算已发生但不会进入正常路径时的统一收尾。
     *
     * ## 为什么早退分支也要回调
     *
     * 过期、参数漂移、资源漂移 —— 这三种情况下审批卡已经结算（用户看不到它了），
     * 但任务还停在 WAITING_APPROVAL。不回调的话它永远出不来：
     *
     *   - `expireApprovals` 只扫 PENDING，卡已结算，扫不到；
     *   - 状态机里 WAITING_APPROVAL 没有别的出口。
     *
     * 用户看到"参数已变更"，然后这个任务只能取消。
     */
    private suspend fun settleAndNotify(taskId: String, approvalId: String, status: String) {
        try {
            onSettled?.invoke(taskId, approvalId, status)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w("ApprovalService", "审批已结算但任务复位失败: $taskId", e)
        }
    }
    companion object {
        const val ACTOR_USER = "user"
        const val ACTOR_SYSTEM = "system"
    }
}
