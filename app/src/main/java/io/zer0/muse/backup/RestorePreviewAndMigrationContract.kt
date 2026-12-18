package io.zer0.muse.backup

import io.zer0.common.Hashing

/** 备份与迁移条目所属类别，用于展示包含范围与未包含范围。 */
enum class RestoreItemCategory {
    CONVERSATIONS,
    MEMORY_FACTS,
    ASSISTANTS,
    SKILLS,
    AUTOMATIONS,
    KNOWLEDGE_BASE,
    SETTINGS,
}

/** 备份与本机发生同 ID 冲突时的处理策略。 */
enum class RestoreConflictPolicy {
    KEEP_CURRENT,
    REPLACE_EXISTING,
}

/** 单条恢复项的分类类型。 */
enum class RestoreDecisionKind {
    ADD,
    KEEP_CURRENT,
    REPLACE,
    DISABLE_FIRST,
    UNIMPORTABLE,
}

/** 需要先以停用状态导入的原因分类。 */
enum class DisableFirstReason {
    MISSING_SKILL_DEPENDENCY,
    REVOKED_FILE_PERMISSION,
}

/** 无法导入的原因分类。 */
enum class UnimportableReason {
    INVALID_IDENTIFIER,
    CORRUPTED_PAYLOAD,
    UNSUPPORTED_SCHEMA_VERSION,
    TARGET_ASSISTANT_MISMATCH,
}

/**
 * 单条备份项在预览阶段的强类型判定结果。
 */
sealed interface RestoreItemDecision {
    val kind: RestoreDecisionKind

    data object Add : RestoreItemDecision {
        override val kind: RestoreDecisionKind = RestoreDecisionKind.ADD
    }

    data object KeepCurrent : RestoreItemDecision {
        override val kind: RestoreDecisionKind = RestoreDecisionKind.KEEP_CURRENT
    }

    data object Replace : RestoreItemDecision {
        override val kind: RestoreDecisionKind = RestoreDecisionKind.REPLACE
    }

    data class DisableFirst(
        val reason: DisableFirstReason,
        val detail: String,
    ) : RestoreItemDecision {
        override val kind: RestoreDecisionKind = RestoreDecisionKind.DISABLE_FIRST
    }

    data class Unimportable(
        val reason: UnimportableReason,
        val detail: String,
    ) : RestoreItemDecision {
        override val kind: RestoreDecisionKind = RestoreDecisionKind.UNIMPORTABLE
    }
}

/** 备份清单中的单条待评估记录。 */
data class BackupManifestItem(
    val itemId: String,
    val category: RestoreItemCategory,
    val displayName: String,
    val contentDigest: String,
    val schemaVersion: Int,
    val payloadValid: Boolean = true,
    val targetAssistantId: String? = null,
    val requiredSkillIds: Set<String> = emptySet(),
    val requiredFileScopeIds: Set<String> = emptySet(),
)

/** 待预览的备份清单快照。 */
data class BackupRestoreManifest(
    val archiveId: String,
    val archiveDigest: String,
    val schemaVersion: Int,
    val sourceDeviceId: String,
    val targetAssistantId: String? = null,
    val includedCategories: Set<RestoreItemCategory>,
    val excludedCategories: Set<RestoreItemCategory> = emptySet(),
    val items: List<BackupManifestItem>,
) {
    init {
        require(archiveId.isNotBlank()) { "archiveId 不能为空" }
        require(archiveDigest.isNotBlank()) { "archiveDigest 不能为空" }
    }
}

/** 本机已存在条目的最小比对信息。 */
data class LocalExistingItem(
    val itemId: String,
    val category: RestoreItemCategory,
    val contentDigest: String,
    val isEnabled: Boolean = true,
)

/** 预览与提交复核时使用的本机状态快照。 */
data class LocalRestoreSnapshot(
    val localItemsById: Map<String, LocalExistingItem>,
    val availableSkillIds: Set<String> = emptySet(),
    val grantedFileScopeIds: Set<String> = emptySet(),
    val minSupportedSchemaVersion: Int = 1,
    val maxSupportedSchemaVersion: Int = 10,
    val activeTargetAssistantId: String? = null,
    val previouslyImportedArchiveDigests: Set<String> = emptySet(),
    val rulesRevision: String = "v1",
)

/** 预览清单中的单条结果项。 */
data class RestorePreviewEntry(
    val item: BackupManifestItem,
    val decision: RestoreItemDecision,
    val localContentDigest: String?,
    val willOverwriteLocal: Boolean,
) {
    val requiresWrite: Boolean
        get() = when (decision) {
            is RestoreItemDecision.Add,
            is RestoreItemDecision.Replace,
            is RestoreItemDecision.DisableFirst,
            -> true
            is RestoreItemDecision.KeepCurrent,
            is RestoreItemDecision.Unimportable,
            -> false
        }
}

/** 预览结果的逐类计数汇总。 */
data class RestorePreviewCounts(
    val addCount: Int,
    val keepCurrentCount: Int,
    val replaceCount: Int,
    val disableFirstCount: Int,
    val unimportableCount: Int,
    val totalCount: Int,
)

/** 恢复前干跑预览计划。 */
data class RestorePreviewPlan(
    val archiveId: String,
    val archiveDigest: String,
    val targetRuleFingerprint: String,
    val conflictPolicy: RestoreConflictPolicy,
    val isDuplicateSourceImport: Boolean,
    val includedCategories: Set<RestoreItemCategory>,
    val excludedCategories: Set<RestoreItemCategory>,
    val entries: List<RestorePreviewEntry>,
    val counts: RestorePreviewCounts,
) {
    val requiresDuplicateConfirmation: Boolean
        get() = isDuplicateSourceImport

    val hasImportableItems: Boolean
        get() = counts.addCount + counts.replaceCount + counts.disableFirstCount > 0
}

/** 提交前用户做出的确认动作。 */
enum class RestoreCommitUserDecision {
    CONFIRM,
    CONFIRM_DUPLICATE_REIMPORT,
    CANCEL,
}

/** 提交前复核拦截原因。 */
enum class RestorePreconditionFailure {
    ARCHIVE_DIGEST_MISMATCH,
    TARGET_RULE_DRIFT,
    NO_IMPORTABLE_ITEMS,
}

/** 提交前复核结果：取消保证零写入，同源重复导入要求显式二次确认。 */
sealed interface RestorePreconditionResult {
    data class Cancelled(val writesPerformed: Int = 0) : RestorePreconditionResult

    data class RequiresDuplicateConfirmation(
        val archiveDigest: String,
        val detail: String,
    ) : RestorePreconditionResult

    data class Blocked(
        val reason: RestorePreconditionFailure,
        val detail: String,
    ) : RestorePreconditionResult

    data class ReadyToCommit(
        val archiveId: String,
        val archiveDigest: String,
        val targetRuleFingerprint: String,
        val plannedWriteItemIds: List<String>,
    ) : RestorePreconditionResult
}

/** 本机恢复前保护副本的保留策略。 */
sealed interface SafetyArchiveRetentionPolicy {
    data class KeepForDays(val days: Int) : SafetyArchiveRetentionPolicy {
        init {
            require(days >= 1) { "保留天数必须至少为 1 天" }
        }
    }

    data class KeepLatestCount(val maxSnapshots: Int) : SafetyArchiveRetentionPolicy {
        init {
            require(maxSnapshots >= 1) { "保留份数必须至少为 1 份" }
        }
    }

    data object KeepUntilManualDelete : SafetyArchiveRetentionPolicy
}

/** 恢复前落盘的本机保护副本回执。 */
data class LocalSafetyArchiveReceipt(
    val archivePath: String,
    val createdAtMillis: Long,
    val retentionPolicy: SafetyArchiveRetentionPolicy,
    val archiveDigest: String,
    val verifiedReadable: Boolean,
) {
    init {
        require(archivePath.isNotBlank()) { "archivePath 不能为空" }
        require(createdAtMillis > 0L) { "createdAtMillis 必须大于 0" }
        require(archiveDigest.isNotBlank()) { "archiveDigest 不能为空" }
    }
}

/** 分阶段提交中单条项目的执行状态。 */
enum class StagedItemStatus {
    PENDING,
    COMMITTED,
    COMMITTED_DISABLED,
    SKIPPED_KEEP_CURRENT,
    SKIPPED_UNIMPORTABLE,
    FAILED,
}

/** 分阶段提交会话的总体阶段。 */
enum class StagedRestorePhase {
    READY,
    IN_PROGRESS,
    PAUSED_PARTIAL_FAILURE,
    COMPLETED,
    ROLLED_BACK,
    CANCELLED,
}

/** 分阶段提交的精确进度与原数据保护摘要。 */
data class StagedRestoreProgressSummary(
    val phase: StagedRestorePhase,
    val committedCount: Int,
    val disabledCount: Int,
    val pendingCount: Int,
    val skippedCount: Int,
    val failedCount: Int,
    val originalDataPreserved: Boolean,
    val safetyArchiveReceipt: LocalSafetyArchiveReceipt,
    val failureReason: String?,
)

/** 启动分阶段提交时的拒绝原因。 */
enum class StagedRestoreStartRejectReason {
    SAFETY_ARCHIVE_UNVERIFIED,
    ARCHIVE_DIGEST_MISMATCH,
}

/** 启动分阶段提交会话的结果。 */
sealed interface StagedRestoreStartResult {
    data class Started(val session: StagedRestoreSession) : StagedRestoreStartResult

    data class Rejected(
        val reason: StagedRestoreStartRejectReason,
        val detail: String,
    ) : StagedRestoreStartResult
}

/**
 * 可中断、可续跑、可回滚的分阶段恢复提交会话。
 *
 * 强制绑定已校验可读的恢复前本机保护副本回执 [safetyArchiveReceipt]，
 * 保证任一阶段发生部分失败时原始数据完好可恢复，且可精确统计已提交、已停用与待处理数量。
 */
data class StagedRestoreSession(
    val restoreId: String,
    val archiveId: String,
    val archiveDigest: String,
    val safetyArchiveReceipt: LocalSafetyArchiveReceipt,
    val phase: StagedRestorePhase,
    val itemStates: Map<String, StagedItemStatus>,
    val itemDecisions: Map<String, RestoreDecisionKind>,
    val failureReason: String? = null,
) {
    init {
        require(restoreId.isNotBlank()) { "restoreId 不能为空" }
        require(safetyArchiveReceipt.verifiedReadable) { "启动分阶段提交前必须先校验本机保护副本可读" }
    }

    /** 按原有顺序返回尚未提交的条目 ID 列表，供首次执行或故障后续跑使用。 */
    fun pendingItemIds(): List<String> = itemStates.entries
        .filter { it.value == StagedItemStatus.PENDING }
        .map { it.key }

    /** 返回在部分失败时出错的条目 ID 列表。 */
    fun failedItemIds(): List<String> = itemStates.entries
        .filter { it.value == StagedItemStatus.FAILED }
        .map { it.key }

    /**
     * 标记单个待处理条目提交成功。
     *
     * 对已提交项保持幂等（续跑不重复计数）；[RestoreDecisionKind.DISABLE_FIRST] 项落入停用态。
     */
    fun markItemCommitted(itemId: String): StagedRestoreSession {
        val current = itemStates[itemId]
            ?: throw IllegalArgumentException("未知恢复条目: $itemId")
        if (current == StagedItemStatus.COMMITTED || current == StagedItemStatus.COMMITTED_DISABLED) {
            return this
        }
        check(current == StagedItemStatus.PENDING) {
            "仅 PENDING 状态条目可提交，当前状态: $current ($itemId)"
        }
        val decision = itemDecisions[itemId]
            ?: throw IllegalStateException("缺少条目分类决策: $itemId")
        val nextStatus = when (decision) {
            RestoreDecisionKind.ADD,
            RestoreDecisionKind.REPLACE,
            -> StagedItemStatus.COMMITTED
            RestoreDecisionKind.DISABLE_FIRST -> StagedItemStatus.COMMITTED_DISABLED
            RestoreDecisionKind.KEEP_CURRENT,
            RestoreDecisionKind.UNIMPORTABLE,
            -> throw IllegalStateException("跳过项不应触发写入提交: $itemId ($decision)")
        }
        val updatedStates = itemStates.toMutableMap().apply { put(itemId, nextStatus) }
        val hasRemaining = updatedStates.values.any {
            it == StagedItemStatus.PENDING || it == StagedItemStatus.FAILED
        }
        val nextPhase = if (hasRemaining) StagedRestorePhase.IN_PROGRESS else StagedRestorePhase.COMPLETED
        return copy(
            phase = nextPhase,
            itemStates = updatedStates,
            failureReason = null,
        )
    }

    /** 记录部分失败并暂停会话：保留已完成项与剩余待处理项，同时通过保护副本保证原数据可恢复。 */
    fun recordPartialFailure(itemId: String, reason: String): StagedRestoreSession {
        require(itemId in itemStates) { "未知恢复条目: $itemId" }
        val updatedStates = itemStates.toMutableMap().apply { put(itemId, StagedItemStatus.FAILED) }
        return copy(
            phase = StagedRestorePhase.PAUSED_PARTIAL_FAILURE,
            itemStates = updatedStates,
            failureReason = reason.ifBlank { "未知写入故障" },
        )
    }

    /**
     * 从部分失败态准备续跑：仅将 [StagedItemStatus.FAILED] 条目重置为 [StagedItemStatus.PENDING]，
     * 已提交和已停用条目保持不动，避免重复写入。
     */
    fun prepareResume(): StagedRestoreSession {
        check(phase == StagedRestorePhase.PAUSED_PARTIAL_FAILURE || phase == StagedRestorePhase.IN_PROGRESS) {
            "当前阶段不支持续跑: $phase"
        }
        val updatedStates = LinkedHashMap<String, StagedItemStatus>(itemStates.size)
        for ((id, status) in itemStates) {
            updatedStates[id] = if (status == StagedItemStatus.FAILED) StagedItemStatus.PENDING else status
        }
        return copy(
            phase = StagedRestorePhase.IN_PROGRESS,
            itemStates = updatedStates,
            failureReason = null,
        )
    }

    /** 基于已校验的保护副本执行回滚，标记原始数据已完整还原。 */
    fun rollbackToSafetyArchive(): StagedRestoreSession {
        check(safetyArchiveReceipt.verifiedReadable) { "保护副本不可读，无法回滚" }
        return copy(
            phase = StagedRestorePhase.ROLLED_BACK,
            failureReason = null,
        )
    }

    /** 仅在尚未发生任何实际写入前允许直接取消。 */
    fun cancelBeforeCommit(): StagedRestoreSession {
        val currentSummary = summary()
        check(currentSummary.committedCount == 0 && currentSummary.disabledCount == 0) {
            "已有条目提交，不能直接取消，请使用回滚恢复保护副本"
        }
        return copy(
            phase = StagedRestorePhase.CANCELLED,
            failureReason = null,
        )
    }

    /** 输出精确的已提交、已停用、待处理、已跳过、失败计数与原数据保护状态。 */
    fun summary(): StagedRestoreProgressSummary {
        var committed = 0
        var disabled = 0
        var pending = 0
        var skipped = 0
        var failed = 0
        for (status in itemStates.values) {
            when (status) {
                StagedItemStatus.COMMITTED -> committed += 1
                StagedItemStatus.COMMITTED_DISABLED -> disabled += 1
                StagedItemStatus.PENDING -> pending += 1
                StagedItemStatus.SKIPPED_KEEP_CURRENT,
                StagedItemStatus.SKIPPED_UNIMPORTABLE,
                -> skipped += 1
                StagedItemStatus.FAILED -> failed += 1
            }
        }
        return StagedRestoreProgressSummary(
            phase = phase,
            committedCount = committed,
            disabledCount = disabled,
            pendingCount = pending,
            skippedCount = skipped,
            failedCount = failed,
            originalDataPreserved = safetyArchiveReceipt.verifiedReadable || (committed == 0 && disabled == 0),
            safetyArchiveReceipt = safetyArchiveReceipt,
            failureReason = failureReason,
        )
    }
}

/**
 * 恢复前干跑预览、提交前一致性复核与可续跑分阶段提交契约。
 */
object RestorePreviewAndMigrationContract {

    /** 计算目标规则指纹，用于提交前检测目标助手、冲突策略或本机规则是否发生漂移。 */
    fun computeTargetRuleFingerprint(
        localState: LocalRestoreSnapshot,
        conflictPolicy: RestoreConflictPolicy,
    ): String {
        val parts = listOf(
            "assistant=${localState.activeTargetAssistantId.orEmpty()}",
            "policy=${conflictPolicy.name}",
            "rev=${localState.rulesRevision}",
            "schema=${localState.minSupportedSchemaVersion}..${localState.maxSupportedSchemaVersion}",
            "skills=${localState.availableSkillIds.sorted().joinToString(",")}",
            "scopes=${localState.grantedFileScopeIds.sorted().joinToString(",")}",
        )
        return Hashing.sha256Hex(parts.joinToString("|"))
    }

    /**
     * 执行恢复前干跑对比，将备份清单中的每一项分类为
     * ADD / KEEP_CURRENT / REPLACE / DISABLE_FIRST / UNIMPORTABLE。
     */
    fun buildRestorePreview(
        manifest: BackupRestoreManifest,
        localState: LocalRestoreSnapshot,
        conflictPolicy: RestoreConflictPolicy,
    ): RestorePreviewPlan {
        var addCount = 0
        var keepCurrentCount = 0
        var replaceCount = 0
        var disableFirstCount = 0
        var unimportableCount = 0
        val entries = buildList(manifest.items.size) {
            for (item in manifest.items) {
                val local = localState.localItemsById[item.itemId]
                val decision = classifyItem(manifest, item, local, localState, conflictPolicy)
                val willOverwrite = local != null && (
                    decision is RestoreItemDecision.Replace || decision is RestoreItemDecision.DisableFirst
                )
                when (decision) {
                    is RestoreItemDecision.Add -> addCount += 1
                    is RestoreItemDecision.KeepCurrent -> keepCurrentCount += 1
                    is RestoreItemDecision.Replace -> replaceCount += 1
                    is RestoreItemDecision.DisableFirst -> disableFirstCount += 1
                    is RestoreItemDecision.Unimportable -> unimportableCount += 1
                }
                add(
                    RestorePreviewEntry(
                        item = item,
                        decision = decision,
                        localContentDigest = local?.contentDigest,
                        willOverwriteLocal = willOverwrite,
                    ),
                )
            }
        }
        val counts = RestorePreviewCounts(
            addCount = addCount,
            keepCurrentCount = keepCurrentCount,
            replaceCount = replaceCount,
            disableFirstCount = disableFirstCount,
            unimportableCount = unimportableCount,
            totalCount = entries.size,
        )
        return RestorePreviewPlan(
            archiveId = manifest.archiveId,
            archiveDigest = manifest.archiveDigest,
            targetRuleFingerprint = computeTargetRuleFingerprint(localState, conflictPolicy),
            conflictPolicy = conflictPolicy,
            isDuplicateSourceImport = manifest.archiveDigest in localState.previouslyImportedArchiveDigests,
            includedCategories = manifest.includedCategories,
            excludedCategories = manifest.excludedCategories,
            entries = entries,
            counts = counts,
        )
    }

    /**
     * 提交前重新校验备份包摘要与目标规则指纹。
     *
     * 取消操作保证零写入；同源重复导入在未显式二次确认前不会放行提交。
     */
    fun verifyRestoreCommitPreconditions(
        preview: RestorePreviewPlan,
        currentArchiveDigest: String,
        currentTargetRuleFingerprint: String,
        userDecision: RestoreCommitUserDecision,
    ): RestorePreconditionResult {
        if (userDecision == RestoreCommitUserDecision.CANCEL) {
            return RestorePreconditionResult.Cancelled(writesPerformed = 0)
        }
        val blocked = when {
            currentArchiveDigest != preview.archiveDigest -> RestorePreconditionResult.Blocked(
                reason = RestorePreconditionFailure.ARCHIVE_DIGEST_MISMATCH,
                detail = "备份文件摘要已变化，请重新生成恢复预览",
            )
            currentTargetRuleFingerprint != preview.targetRuleFingerprint -> RestorePreconditionResult.Blocked(
                reason = RestorePreconditionFailure.TARGET_RULE_DRIFT,
                detail = "目标助手、冲突策略或权限状态已变化，请重新确认恢复预览",
            )
            !preview.hasImportableItems -> RestorePreconditionResult.Blocked(
                reason = RestorePreconditionFailure.NO_IMPORTABLE_ITEMS,
                detail = "当前预览没有可写入的条目",
            )
            else -> null
        }
        if (blocked != null) return blocked
        if (preview.requiresDuplicateConfirmation &&
            userDecision != RestoreCommitUserDecision.CONFIRM_DUPLICATE_REIMPORT
        ) {
            return RestorePreconditionResult.RequiresDuplicateConfirmation(
                archiveDigest = preview.archiveDigest,
                detail = "该备份包曾导入过本机，继续重复导入需要显式二次确认",
            )
        }
        val writeIds = buildList {
            for (entry in preview.entries) {
                if (entry.requiresWrite) add(entry.item.itemId)
            }
        }
        return RestorePreconditionResult.ReadyToCommit(
            archiveId = preview.archiveId,
            archiveDigest = preview.archiveDigest,
            targetRuleFingerprint = preview.targetRuleFingerprint,
            plannedWriteItemIds = writeIds,
        )
    }

    /**
     * 基于通过提交前复核的凭证与已校验可读的保护副本回执，创建可续跑分阶段提交会话。
     */
    fun startStagedRestore(
        restoreId: String,
        precondition: RestorePreconditionResult.ReadyToCommit,
        preview: RestorePreviewPlan,
        safetyArchiveReceipt: LocalSafetyArchiveReceipt,
    ): StagedRestoreStartResult {
        if (!safetyArchiveReceipt.verifiedReadable) {
            return StagedRestoreStartResult.Rejected(
                reason = StagedRestoreStartRejectReason.SAFETY_ARCHIVE_UNVERIFIED,
                detail = "本机恢复前保护副本尚未校验可读，禁止写入",
            )
        }
        if (precondition.archiveDigest != preview.archiveDigest) {
            return StagedRestoreStartResult.Rejected(
                reason = StagedRestoreStartRejectReason.ARCHIVE_DIGEST_MISMATCH,
                detail = "提交凭证与恢复预览的备份摘要不一致",
            )
        }
        val itemStates = LinkedHashMap<String, StagedItemStatus>(preview.entries.size)
        val itemDecisions = LinkedHashMap<String, RestoreDecisionKind>(preview.entries.size)
        for (entry in preview.entries) {
            val id = entry.item.itemId
            itemDecisions[id] = entry.decision.kind
            itemStates[id] = when (entry.decision) {
                is RestoreItemDecision.Add,
                is RestoreItemDecision.Replace,
                is RestoreItemDecision.DisableFirst,
                -> StagedItemStatus.PENDING
                is RestoreItemDecision.KeepCurrent -> StagedItemStatus.SKIPPED_KEEP_CURRENT
                is RestoreItemDecision.Unimportable -> StagedItemStatus.SKIPPED_UNIMPORTABLE
            }
        }
        val session = StagedRestoreSession(
            restoreId = restoreId,
            archiveId = preview.archiveId,
            archiveDigest = preview.archiveDigest,
            safetyArchiveReceipt = safetyArchiveReceipt,
            phase = StagedRestorePhase.READY,
            itemStates = itemStates,
            itemDecisions = itemDecisions,
        )
        return StagedRestoreStartResult.Started(session)
    }

    private fun classifyItem(
        manifest: BackupRestoreManifest,
        item: BackupManifestItem,
        local: LocalExistingItem?,
        localState: LocalRestoreSnapshot,
        conflictPolicy: RestoreConflictPolicy,
    ): RestoreItemDecision {
        val unimportable = checkUnimportable(manifest, item, localState)
        if (unimportable != null) return unimportable
        if (local != null) {
            val sameContent = local.contentDigest == item.contentDigest
            if (sameContent || conflictPolicy == RestoreConflictPolicy.KEEP_CURRENT) {
                return RestoreItemDecision.KeepCurrent
            }
            return checkDisableFirst(item, localState) ?: RestoreItemDecision.Replace
        }
        return checkDisableFirst(item, localState) ?: RestoreItemDecision.Add
    }

    private fun checkUnimportable(
        manifest: BackupRestoreManifest,
        item: BackupManifestItem,
        localState: LocalRestoreSnapshot,
    ): RestoreItemDecision.Unimportable? {
        val expectedAssistant = item.targetAssistantId ?: manifest.targetAssistantId
        val activeAssistant = localState.activeTargetAssistantId
        val assistantMismatch = expectedAssistant != null && activeAssistant != null &&
            expectedAssistant != activeAssistant
        val unsupportedVersion = item.schemaVersion < localState.minSupportedSchemaVersion ||
            item.schemaVersion > localState.maxSupportedSchemaVersion
        return when {
            item.itemId.isBlank() -> RestoreItemDecision.Unimportable(
                reason = UnimportableReason.INVALID_IDENTIFIER,
                detail = "条目缺少有效标识，无法导入",
            )
            !item.payloadValid -> RestoreItemDecision.Unimportable(
                reason = UnimportableReason.CORRUPTED_PAYLOAD,
                detail = "条目内容损坏或无法解析，已跳过",
            )
            unsupportedVersion -> RestoreItemDecision.Unimportable(
                reason = UnimportableReason.UNSUPPORTED_SCHEMA_VERSION,
                detail = "条目格式版本 v${item.schemaVersion} 不在支持范围 " +
                    "[v${localState.minSupportedSchemaVersion}..v${localState.maxSupportedSchemaVersion}] 内",
            )
            assistantMismatch -> RestoreItemDecision.Unimportable(
                reason = UnimportableReason.TARGET_ASSISTANT_MISMATCH,
                detail = "条目目标助手($expectedAssistant)与当前目标助手($activeAssistant)不一致",
            )
            else -> null
        }
    }

    private fun checkDisableFirst(
        item: BackupManifestItem,
        localState: LocalRestoreSnapshot,
    ): RestoreItemDecision.DisableFirst? {
        val missingSkills = item.requiredSkillIds - localState.availableSkillIds
        if (missingSkills.isNotEmpty()) {
            return RestoreItemDecision.DisableFirst(
                reason = DisableFirstReason.MISSING_SKILL_DEPENDENCY,
                detail = "缺少依赖技能(${missingSkills.sorted().joinToString(", ")})，将先以停用状态导入",
            )
        }
        val missingScopes = item.requiredFileScopeIds - localState.grantedFileScopeIds
        if (missingScopes.isNotEmpty()) {
            return RestoreItemDecision.DisableFirst(
                reason = DisableFirstReason.REVOKED_FILE_PERMISSION,
                detail = "文件目录授权已撤销或未授予(${missingScopes.sorted().joinToString(", ")})，将先以停用状态导入",
            )
        }
        return null
    }
}
