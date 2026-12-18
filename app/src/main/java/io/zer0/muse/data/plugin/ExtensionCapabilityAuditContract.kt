package io.zer0.muse.data.plugin

/**
 * 扩展总目录条目类别：统一承载插件、技能与 MCP 连接器三类扩展的状态视图。
 */
enum class ExtensionCatalogKind {
    PLUGIN,
    SKILL,
    MCP,
}

/**
 * 扩展来源类别：用于区分市场条目、本地安装包、工作区发现项与远端连接器，
 * 避免关闭市场来源时误伤已安装的本地包。
 */
enum class ExtensionSourceKind {
    BUILT_IN,
    MARKET,
    LOCAL_PACKAGE,
    PROJECT_WORKSPACE,
    REMOTE_CONNECTOR,
}

/**
 * 扩展列表对外展示的可用性档位，便于不同故障态对应独立修复动作。
 */
enum class ExtensionAvailabilityState {
    ENABLED,
    DISABLED,
    MISSING_DEPENDENCY,
    MISSING_PERMISSION,
    DISCONNECTED,
    ISOLATED,
}

/**
 * 五轴扩展状态模型：将安装态、连接态、助手可见性、授权态与最近成功时间拆开记录，
 * 避免单一布尔开关掩盖“已装未连”“已连未授权”或“助手未启用”等不同问题。
 */
data class ExtensionFiveAxisStatus(
    val installed: Boolean,
    val connected: Boolean,
    val visibleToAssistant: Boolean,
    val permitted: Boolean,
    val lastSucceededAt: Long?,
) {
    /** 仅当安装、连接、对助手可见且已获授权四项同时满足时才可执行。 */
    val isOperational: Boolean
        get() = installed && connected && visibleToAssistant && permitted

    /** 按优先级映射当前应展示的状态，确保停用、缺依赖、缺许可与隔离各对应明确语义。 */
    fun deriveAvailability(
        hasMissingDependency: Boolean = false,
        isolated: Boolean = false,
    ): ExtensionAvailabilityState = when {
        !installed -> ExtensionAvailabilityState.DISABLED
        isolated -> ExtensionAvailabilityState.ISOLATED
        hasMissingDependency -> ExtensionAvailabilityState.MISSING_DEPENDENCY
        !permitted -> ExtensionAvailabilityState.MISSING_PERMISSION
        !connected -> ExtensionAvailabilityState.DISCONNECTED
        !visibleToAssistant -> ExtensionAvailabilityState.DISABLED
        else -> ExtensionAvailabilityState.ENABLED
    }
}

/**
 * 统一扩展总目录条目，覆盖插件、技能与 MCP 三类扩展。
 *
 * [assistantScopes] 为空表示全局对所有助手可用；非空时仅对集合内助手生效，防止多助手可见性串台。
 */
data class ExtensionCatalogEntry(
    val entryId: String,
    val displayName: String,
    val kind: ExtensionCatalogKind,
    val sourceKind: ExtensionSourceKind,
    val sourceEnabled: Boolean,
    val status: ExtensionFiveAxisStatus,
    val missingDependencies: Set<String> = emptySet(),
    val assistantScopes: Set<String> = emptySet(),
) {
    /** 判断该条目在给定助手上下文下是否允许被看到。 */
    fun isVisibleForAssistant(assistantId: String): Boolean {
        if (!status.visibleToAssistant) return false
        return assistantScopes.isEmpty() || assistantId in assistantScopes
    }
}

/**
 * 按类别、助手与市场开关筛选扩展目录。
 *
 * 规则：
 * 1. 同名不同类别（如同名插件与技能）按 [ExtensionCatalogEntry.kind] 与 [ExtensionCatalogEntry.entryId] 独立保留；
 * 2. 关闭市场来源（[marketSourceEnabled] 为 false）仅隐藏未安装的远端市场目录项，不禁用本地安装包或已装扩展；
 * 3. 指定 [assistantId] 时按该助手独立过滤可见集合，确保不同助手互不串台。
 */
fun filterExtensionCatalog(
    entries: List<ExtensionCatalogEntry>,
    kind: ExtensionCatalogKind? = null,
    assistantId: String? = null,
    marketSourceEnabled: Boolean = true,
): List<ExtensionCatalogEntry> = entries
    .asSequence()
    .filter { entry -> kind == null || entry.kind == kind }
    .filter { entry ->
        if (marketSourceEnabled) {
            true
        } else {
            entry.sourceKind != ExtensionSourceKind.MARKET || entry.status.installed
        }
    }
    .filter { entry -> assistantId == null || entry.isVisibleForAssistant(assistantId) }
    .sortedWith(
        compareBy<ExtensionCatalogEntry>(
            { it.displayName.lowercase() },
            { it.kind.ordinal },
            { it.entryId },
        ),
    )
    .toList()

/**
 * 扩展升级评估后的落点阶段。
 */
enum class ExtensionUpgradeStage {
    /** 无新增敏感权限或新增权限已获用户确认，且自检通过，可原子切换至候选版本。 */
    READY_AUTO_APPLY,

    /** 候选版本新增了此前未批准的权限，必须保持旧已批准版本生效直到用户显式确认。 */
    REQUIRES_PERMISSION_APPROVAL,

    /** 校验、解包或自检失败，原子回滚并继续保持旧已批准版本指针。 */
    ROLLED_BACK_TO_PREVIOUS,
}

/**
 * 升级包安装与自检结果。
 */
enum class UpgradeSelfCheckStatus {
    PASSED,
    DIGEST_MISMATCH,
    UNPACK_INTERRUPTED,
    SELF_CHECK_FAILED,
}

/**
 * 扩展升级权限差异与原子切换评估输入。
 */
data class ExtensionUpgradeRequest(
    val extensionId: String,
    val activeVersion: String,
    val candidateVersion: String,
    val currentlyApprovedPermissions: Set<String>,
    val candidateRequestedPermissions: Set<String>,
    val userApprovedNewPermissions: Boolean = false,
    val selfCheckStatus: UpgradeSelfCheckStatus = UpgradeSelfCheckStatus.PASSED,
)

/**
 * 扩展升级权限差异与回滚计划。
 */
data class ExtensionUpgradePlan(
    val extensionId: String,
    val activeVersionAfterEval: String,
    val pendingCandidateVersion: String?,
    val newlyRequestedPermissions: Set<String>,
    val retainedPermissions: Set<String>,
    val droppedPermissions: Set<String>,
    val stage: ExtensionUpgradeStage,
    val rollbackReason: UpgradeSelfCheckStatus?,
)

/**
 * 计算扩展升级的权限差异，并在新增权限未确认或自检失败时保证旧已批准版本继续保持活跃。
 */
fun analyzeExtensionUpgrade(request: ExtensionUpgradeRequest): ExtensionUpgradePlan {
    val newlyRequested = request.candidateRequestedPermissions - request.currentlyApprovedPermissions
    val retained = request.candidateRequestedPermissions intersect request.currentlyApprovedPermissions
    val dropped = request.currentlyApprovedPermissions - request.candidateRequestedPermissions

    return when {
        request.selfCheckStatus != UpgradeSelfCheckStatus.PASSED -> ExtensionUpgradePlan(
            extensionId = request.extensionId,
            activeVersionAfterEval = request.activeVersion,
            pendingCandidateVersion = null,
            newlyRequestedPermissions = newlyRequested,
            retainedPermissions = retained,
            droppedPermissions = dropped,
            stage = ExtensionUpgradeStage.ROLLED_BACK_TO_PREVIOUS,
            rollbackReason = request.selfCheckStatus,
        )

        newlyRequested.isNotEmpty() && !request.userApprovedNewPermissions -> ExtensionUpgradePlan(
            extensionId = request.extensionId,
            activeVersionAfterEval = request.activeVersion,
            pendingCandidateVersion = request.candidateVersion,
            newlyRequestedPermissions = newlyRequested,
            retainedPermissions = retained,
            droppedPermissions = dropped,
            stage = ExtensionUpgradeStage.REQUIRES_PERMISSION_APPROVAL,
            rollbackReason = null,
        )

        else -> ExtensionUpgradePlan(
            extensionId = request.extensionId,
            activeVersionAfterEval = request.candidateVersion,
            pendingCandidateVersion = null,
            newlyRequestedPermissions = newlyRequested,
            retainedPermissions = retained,
            droppedPermissions = dropped,
            stage = ExtensionUpgradeStage.READY_AUTO_APPLY,
            rollbackReason = null,
        )
    }
}

/**
 * 扩展运行期故障类型。
 */
enum class ExtensionFaultKind {
    CRASH,
    TIMEOUT,
}

/**
 * 运行票据失效原因，用于区分主动停用、卸载、撤权与运行期熔断。
 */
enum class TicketInvalidationReason {
    NONE,
    DISABLED,
    UNLOADED,
    REVOKED,
    CIRCUIT_OPEN,
}

/**
 * 单次扩展执行所持有的隔离运行票据，绑定扩展标识、来源会话与代际编号。
 */
data class ExtensionRunTicket(
    val ticketId: String,
    val extensionId: String,
    val sessionId: String,
    val generation: Long,
    val issuedAtMs: Long,
)

/**
 * 扩展向宿主记忆域贡献的派生条目，支持按扩展标识独立检索并在撤权时整体清除。
 */
data class ExtensionMemoryDerivation(
    val derivationId: String,
    val extensionId: String,
    val summary: String,
    val createdAtMs: Long,
)

/**
 * 单个扩展的隔离与熔断只读快照。
 */
data class ExtensionIsolationSnapshot(
    val extensionId: String,
    val consecutiveFaults: Int,
    val isolated: Boolean,
    val isolatedUntilMs: Long?,
    val lastFaultKind: ExtensionFaultKind?,
    val activeGeneration: Long,
    val lastInvalidationReason: TicketInvalidationReason,
)

/**
 * 运行票据校验结果。
 */
sealed interface TicketValidationResult {
    data object Valid : TicketValidationResult
    data class Rejected(val reason: TicketInvalidationReason) : TicketValidationResult
}

/**
 * 插件运行期隔离与熔断守卫。
 *
 * 职责：
 * 1. 按扩展独立统计连续崩溃或超时，达到阈值后仅隔离故障扩展，不影响其余健康扩展；
 * 2. 在停用、卸载、撤权或熔断触发时递增代际编号，立即令旧运行票据失效；
 * 3. 在撤权或卸载时清空该扩展产生的历史记忆派生项，并拒绝后续记忆写入。
 */
class ExtensionIsolationGuard(
    private val faultThreshold: Int = DEFAULT_FAULT_THRESHOLD,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    init {
        require(faultThreshold >= 1) { "faultThreshold must be at least 1" }
        require(cooldownMs > 0L) { "cooldownMs must be positive" }
    }

    private data class MutableIsolationState(
        var consecutiveFaults: Int = 0,
        var isolatedUntilMs: Long? = null,
        var lastFaultKind: ExtensionFaultKind? = null,
        var generation: Long = 1L,
        var blockedByLifecycle: TicketInvalidationReason = TicketInvalidationReason.NONE,
        var lastInvalidationReason: TicketInvalidationReason = TicketInvalidationReason.NONE,
    )

    private val states = LinkedHashMap<String, MutableIsolationState>()
    private val memoryDerivations = mutableListOf<ExtensionMemoryDerivation>()
    private var ticketSequence: Long = 0L

    /** 为指定扩展和会话签发运行票据；若扩展已停用、撤权或处于隔离冷却期，则返回 null 表示拒绝启动。 */
    fun issueRunTicket(extensionId: String, sessionId: String): ExtensionRunTicket? = synchronized(states) {
        val state = stateForLocked(extensionId)
        val now = nowMs()
        if (state.blockedByLifecycle != TicketInvalidationReason.NONE || isIsolatedAt(state, now)) {
            return@synchronized null
        }
        ticketSequence += 1L
        ExtensionRunTicket(
            ticketId = "$extensionId#${state.generation}#$ticketSequence",
            extensionId = extensionId,
            sessionId = sessionId,
            generation = state.generation,
            issuedAtMs = now,
        )
    }

    /** 校验在途票据是否仍有效；代际不匹配、生命周期受阻或隔离中均返回具体拒绝原因。 */
    fun validateTicket(ticket: ExtensionRunTicket): TicketValidationResult = synchronized(states) {
        val state = stateForLocked(ticket.extensionId)
        val now = nowMs()
        when {
            state.blockedByLifecycle != TicketInvalidationReason.NONE ->
                TicketValidationResult.Rejected(state.blockedByLifecycle)

            isIsolatedAt(state, now) ->
                TicketValidationResult.Rejected(TicketInvalidationReason.CIRCUIT_OPEN)

            ticket.generation != state.generation -> {
                val reason = if (state.lastInvalidationReason != TicketInvalidationReason.NONE) {
                    state.lastInvalidationReason
                } else {
                    TicketInvalidationReason.REVOKED
                }
                TicketValidationResult.Rejected(reason)
            }

            else -> TicketValidationResult.Valid
        }
    }

    /** 记录一次崩溃或超时故障；连续达到阈值后仅隔离该扩展并令其旧票据失效。 */
    fun recordFault(extensionId: String, kind: ExtensionFaultKind): ExtensionIsolationSnapshot = synchronized(states) {
        val state = stateForLocked(extensionId)
        val now = nowMs()
        state.consecutiveFaults += 1
        state.lastFaultKind = kind
        if (state.consecutiveFaults >= faultThreshold) {
            state.isolatedUntilMs = now + cooldownMs
            state.generation += 1L
            state.lastInvalidationReason = TicketInvalidationReason.CIRCUIT_OPEN
        }
        toSnapshotLocked(extensionId, state, now)
    }

    /** 记录一次正常完成，清零连续故障计数并解除冷却隔离。 */
    fun recordSuccess(extensionId: String): ExtensionIsolationSnapshot = synchronized(states) {
        val state = stateForLocked(extensionId)
        val now = nowMs()
        state.consecutiveFaults = 0
        state.isolatedUntilMs = null
        state.lastFaultKind = null
        toSnapshotLocked(extensionId, state, now)
    }

    /**
     * 响应停用、卸载或撤权事件：递增代际令旧运行票据立即失效，
     * 并在撤权或卸载时清空该扩展贡献的历史记忆派生项。
     *
     * @return 本次被清理的历史记忆派生条数。
     */
    fun invalidateOnLifecycleChange(extensionId: String, reason: TicketInvalidationReason): Int = synchronized(states) {
        require(reason != TicketInvalidationReason.NONE) { "Lifecycle invalidation requires a concrete reason" }
        val state = stateForLocked(extensionId)
        state.generation += 1L
        state.lastInvalidationReason = reason
        if (reason != TicketInvalidationReason.CIRCUIT_OPEN) {
            state.blockedByLifecycle = reason
        }
        val shouldPurgeMemory = reason == TicketInvalidationReason.REVOKED ||
            reason == TicketInvalidationReason.UNLOADED
        if (!shouldPurgeMemory) {
            0
        } else {
            val before = memoryDerivations.size
            memoryDerivations.removeAll { it.extensionId == extensionId }
            before - memoryDerivations.size
        }
    }

    /** 重新启用或重新授权后恢复运行能力，同时递增代际以防止旧票据死灰复燃。 */
    fun restoreExtension(extensionId: String): ExtensionIsolationSnapshot = synchronized(states) {
        val state = stateForLocked(extensionId)
        val now = nowMs()
        state.blockedByLifecycle = TicketInvalidationReason.NONE
        state.consecutiveFaults = 0
        state.isolatedUntilMs = null
        state.lastFaultKind = null
        state.generation += 1L
        toSnapshotLocked(extensionId, state, now)
    }

    /** 写入扩展提供的记忆派生项；若扩展已被停用、撤权、卸载或处于隔离态则拒绝写入。 */
    fun registerMemoryDerivation(derivation: ExtensionMemoryDerivation): Boolean = synchronized(states) {
        val state = stateForLocked(derivation.extensionId)
        val now = nowMs()
        if (state.blockedByLifecycle != TicketInvalidationReason.NONE || isIsolatedAt(state, now)) {
            return@synchronized false
        }
        memoryDerivations += derivation
        true
    }

    /** 查询扩展贡献的记忆派生项；传 null 返回全部扩展的只读副本。 */
    fun listMemoryDerivations(extensionId: String? = null): List<ExtensionMemoryDerivation> = synchronized(states) {
        if (extensionId == null) {
            memoryDerivations.toList()
        } else {
            memoryDerivations.filter { it.extensionId == extensionId }
        }
    }

    /** 读取指定扩展的隔离状态快照（纯读，不修改内部状态）。 */
    fun snapshot(extensionId: String): ExtensionIsolationSnapshot = synchronized(states) {
        val state = stateForLocked(extensionId)
        toSnapshotLocked(extensionId, state, nowMs())
    }

    private fun stateForLocked(extensionId: String): MutableIsolationState =
        states.getOrPut(extensionId) { MutableIsolationState() }

    private fun isIsolatedAt(state: MutableIsolationState, now: Long): Boolean {
        val until = state.isolatedUntilMs ?: return false
        return now < until
    }

    private fun toSnapshotLocked(
        extensionId: String,
        state: MutableIsolationState,
        now: Long,
    ): ExtensionIsolationSnapshot {
        val currentlyIsolated = isIsolatedAt(state, now)
        return ExtensionIsolationSnapshot(
            extensionId = extensionId,
            consecutiveFaults = state.consecutiveFaults,
            isolated = currentlyIsolated,
            isolatedUntilMs = if (currentlyIsolated) state.isolatedUntilMs else null,
            lastFaultKind = state.lastFaultKind,
            activeGeneration = state.generation,
            lastInvalidationReason = state.lastInvalidationReason,
        )
    }

    companion object {
        const val DEFAULT_FAULT_THRESHOLD = 3
        const val DEFAULT_COOLDOWN_MS = 60_000L
    }
}

/**
 * 扩展声明的斜杠命令绑定条目。
 */
data class SlashCommandBinding(
    val commandName: String,
    val extensionId: String,
    val extensionDisplayName: String,
    val handler: String,
    val installed: Boolean = true,
    val enabled: Boolean = true,
)

/**
 * 斜杠命令解析与冲突裁决结果。
 */
sealed interface SlashCommandResolution {
    data class Resolved(val binding: SlashCommandBinding) : SlashCommandResolution
    data class Ambiguous(val commandName: String, val candidates: List<SlashCommandBinding>) : SlashCommandResolution
    data class NotFound(val commandName: String) : SlashCommandResolution
}

/**
 * 解析插件斜杠命令：
 * - 卸载或停用的扩展会自动释放命令名，不再参与匹配；
 * - 多个已启用扩展声明同名命令时返回 [SlashCommandResolution.Ambiguous] 并按来源扩展排序供用户选择；
 * - 指定 [preferredExtensionId] 时仅匹配该来源扩展，防止显式目标卸载后被其他同名扩展静默顶替。
 */
fun resolvePluginSlashCommand(
    rawCommand: String,
    bindings: List<SlashCommandBinding>,
    preferredExtensionId: String? = null,
): SlashCommandResolution {
    val normalized = rawCommand.trim().removePrefix("/").lowercase()
    val activeCandidates = bindings
        .asSequence()
        .filter { it.installed && it.enabled && it.commandName.trim().removePrefix("/").lowercase() == normalized }
        .sortedBy { it.extensionId }
        .toList()

    return when {
        normalized.isEmpty() || activeCandidates.isEmpty() ->
            SlashCommandResolution.NotFound(normalized)

        preferredExtensionId != null -> {
            val matched = activeCandidates.firstOrNull { it.extensionId == preferredExtensionId }
            if (matched != null) {
                SlashCommandResolution.Resolved(matched)
            } else {
                SlashCommandResolution.NotFound(normalized)
            }
        }

        activeCandidates.size == 1 ->
            SlashCommandResolution.Resolved(activeCandidates.first())

        else ->
            SlashCommandResolution.Ambiguous(normalized, activeCandidates)
    }
}

/**
 * 互动卡片身份校验失败原因。
 */
enum class CardRejectionReason {
    CARD_ID_MISMATCH,
    SOURCE_EXTENSION_MISMATCH,
    CROSS_SESSION_REBIND_DENIED,
    STALE_REVISION,
    EXTENSION_REVOKED,
}

/**
 * 互动卡片的原始身份锚点：记录卡片标识、来源扩展、归属会话与修订号。
 */
data class InteractiveCardIdentity(
    val cardId: String,
    val sourceExtensionId: String,
    val originSessionId: String,
    val revision: Long,
    val extensionRevoked: Boolean = false,
)

/**
 * 互动卡片更新请求。
 */
data class InteractiveCardUpdateRequest(
    val cardId: String,
    val sourceExtensionId: String,
    val targetSessionId: String,
    val expectedRevision: Long,
)

/**
 * 互动卡片更新校验结果。
 */
sealed interface CardIdentityValidationResult {
    data object Accepted : CardIdentityValidationResult
    data class Rejected(
        val reason: CardRejectionReason,
        val preserveReadOnlyContent: Boolean,
    ) : CardIdentityValidationResult
}

/**
 * 校验互动卡片更新身份，防止撤权后继续执行、伪造来源或跨会话重绑，同时保留既有正文的只读可见性。
 */
fun validateInteractiveCardUpdate(
    existing: InteractiveCardIdentity,
    update: InteractiveCardUpdateRequest,
): CardIdentityValidationResult = when {
    existing.extensionRevoked -> CardIdentityValidationResult.Rejected(
        reason = CardRejectionReason.EXTENSION_REVOKED,
        preserveReadOnlyContent = true,
    )

    existing.cardId != update.cardId -> CardIdentityValidationResult.Rejected(
        reason = CardRejectionReason.CARD_ID_MISMATCH,
        preserveReadOnlyContent = true,
    )

    existing.sourceExtensionId != update.sourceExtensionId -> CardIdentityValidationResult.Rejected(
        reason = CardRejectionReason.SOURCE_EXTENSION_MISMATCH,
        preserveReadOnlyContent = true,
    )

    existing.originSessionId != update.targetSessionId -> CardIdentityValidationResult.Rejected(
        reason = CardRejectionReason.CROSS_SESSION_REBIND_DENIED,
        preserveReadOnlyContent = true,
    )

    existing.revision != update.expectedRevision -> CardIdentityValidationResult.Rejected(
        reason = CardRejectionReason.STALE_REVISION,
        preserveReadOnlyContent = true,
    )

    else -> CardIdentityValidationResult.Accepted
}
