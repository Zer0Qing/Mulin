package io.zer0.muse.tools

import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsStoreVersion

/**
 * 单个白名单设置项的拟变更。
 *
 * [before]/[after] 存放用于复核的原始值，[beforeDisplay]/[afterDisplay] 存放展示值。
 * 审批摘要只展示变化项，不携带其他设置或凭据。
 */
internal data class SettingChange(
    val field: String,
    val label: String,
    val before: String,
    val after: String,
    val beforeDisplay: String = before,
    val afterDisplay: String = after,
) {
    val changed: Boolean get() = before != after
}

/**
 * 一次设置变更提案。
 *
 * [requested] 是审批时确认过的白名单字段目标值，用于在执行前核对参数未被替换；
 * [changes] 只保留真正发生变化的字段，供摘要与审批卡使用。
 */
internal data class SettingsChangeProposal(
    val toolName: String,
    val subject: String,
    val scope: String,
    val changes: List<SettingChange>,
    val requested: Map<String, String> = emptyMap(),
) {
    val changed: List<SettingChange> get() = changes.filter { it.changed }
    val hasChanges: Boolean get() = changed.isNotEmpty()

    /**
     * 供审批卡组使用的兼容数据：只包含变化字段的展示值，不含整份设置或凭据。
     */
    fun compatibilityRows(): List<Map<String, String>> = changed.map { change ->
        mapOf(
            "field" to change.field,
            "label" to change.label,
            "current" to change.beforeDisplay,
            "proposed" to change.afterDisplay,
        )
    }
}

/** 审批摘要生成结果：提案、拒绝原因或无需修改。 */
internal sealed interface SettingsProposalOutcome {
    data class Proposal(
        val proposal: SettingsChangeProposal,
        val summary: String,
        val approval: SettingsChangeApproval,
    ) : SettingsProposalOutcome

    data class Denied(val reason: String) : SettingsProposalOutcome

    data object NoChange : SettingsProposalOutcome
}

/** 执行前复核结论。 */
internal sealed interface SettingsChangeCheck {
    /** 当前值仍是提案时的值，可以写入。 */
    data object Apply : SettingsChangeCheck

    /** 目标值已经生效，不再重复写入。 */
    data object AlreadyAtTarget : SettingsChangeCheck

    /** 提案依据的当前值已变化，需要重新确认。 */
    data class Stale(val fields: List<String>) : SettingsChangeCheck
}

/**
 * 在执行前核对提案是否仍然有效。
 *
 * 包括预览时无需修改的请求字段，防止确认后将其他途径写入的值改回。
 */
internal fun SettingsChangeProposal.recheck(currentValues: Map<String, String>): SettingsChangeCheck {
    val stale = mutableListOf<String>()
    var needsApply = false
    for (change in changes) {
        val actual = currentValues[change.field]
        if (actual == change.after) {
            continue
        }
        if (actual == change.before) {
            needsApply = true
        } else {
            stale.add(change.field)
        }
    }
    return when {
        stale.isNotEmpty() -> SettingsChangeCheck.Stale(stale)
        needsApply -> SettingsChangeCheck.Apply
        else -> SettingsChangeCheck.AlreadyAtTarget
    }
}

/** 每份预览有独立凭据，由获得本次确认的宿主持有。 */
class SettingsChangeApproval internal constructor() {
    @Volatile
    internal var withdrawn = false
        private set

    internal fun withdraw() {
        withdrawn = true
    }
}

private data class SettingsApprovalOwner(
    val callId: String,
    val scope: String,
    val sessionId: String?,
    val assistantId: String?,
    val spaceId: String,
    val requestId: String?,
    val messageId: String?,
    val taskId: String?,
    val stepId: String?,
    val resourceScope: String?,
    val executionTarget: String?,
    val subagent: Boolean,
) {
    companion object {
        fun from(callId: String?, execution: ToolExecutionContext?): SettingsApprovalOwner? {
            if (callId.isNullOrBlank() || execution == null || execution.toolCallId != callId) return null
            return SettingsApprovalOwner(
                callId, execution.scope, execution.sessionId, execution.assistantId, execution.spaceId,
                execution.requestUserMessageId, execution.messageId, execution.taskId, execution.stepId,
                execution.resourceScope, execution.executionTarget, execution.isSubagentContext,
            )
        }
    }
}

internal sealed interface SettingsResourceVersion {
    data class Facts(val token: String) : SettingsResourceVersion
    data class Preferences(val version: SettingsStoreVersion) : SettingsResourceVersion
    data class Persona(
        val createdAt: Long,
        val updatedAt: Long,
        val name: String,
        val roleRevision: Long?,
    ) : SettingsResourceVersion
}

internal class SettingsChangeProposalLedger(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMs: Long = 15 * 60_000L,
    private val maxEntries: Int = 64,
) {
    internal class Claim(
        val proposal: SettingsChangeProposal,
        val version: SettingsResourceVersion,
        private val generation: Long,
        private val unexpired: () -> Boolean,
    ) {
        fun isCurrent(): Boolean =
            unexpired() && !ProcessWriteGate.restoring && ProcessWriteGate.generation == generation
    }

    private data class Entry(val owner: SettingsApprovalOwner, val claim: Claim)

    private val entries = LinkedHashMap<SettingsChangeApproval, Entry>()
    @Volatile
    private var epoch = 0L

    @Synchronized
    fun put(
        callId: String?,
        execution: ToolExecutionContext?,
        proposal: SettingsChangeProposal,
        version: SettingsResourceVersion,
        generation: Long,
    ): SettingsChangeApproval? {
        val owner = SettingsApprovalOwner.from(callId, execution) ?: return null
        val storedAt = nowMs()
        // 领取后仍可能等待写锁或事务。撤销和清空必须使正在等待的凭据失效。
        val approval = SettingsChangeApproval()
        val issued = epoch
        val claim = Claim(proposal, version, generation) {
            !approval.withdrawn && epoch == issued && nowMs() - storedAt in 0L until ttlMs
        }
        if (!claim.isCurrent()) return null
        entries.values.removeAll { !it.claim.isCurrent() }
        if (entries.size >= maxEntries) entries.remove(entries.keys.first())
        entries[approval] = Entry(owner, claim)
        return approval
    }

    @Synchronized
    fun take(toolName: String, execution: ToolExecutionContext?): Claim? {
        val approval = execution?.settingsChangeApproval ?: return null
        val entry = entries[approval] ?: return null
        val owner = SettingsApprovalOwner.from(execution.toolCallId, execution)
        if (entry.owner != owner || entry.claim.proposal.toolName != toolName) return null
        entries.remove(approval)
        return entry.claim.takeIf { it.isCurrent() }
    }

    @Synchronized
    fun discard(approval: SettingsChangeApproval) {
        approval.withdraw()
        entries.remove(approval)
    }

    @Synchronized
    fun clear() {
        epoch++
        entries.clear()
    }
}

internal val settingsChangeProposalLedger = SettingsChangeProposalLedger()

internal fun SettingsProposalOutcome.Proposal.discard() = settingsChangeProposalLedger.discard(approval)
