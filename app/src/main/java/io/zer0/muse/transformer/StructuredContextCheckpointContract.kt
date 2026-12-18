package io.zer0.muse.transformer

/**
 * Lifecycle state of a structured task-context checkpoint.
 *
 * A checkpoint only replaces earlier turns when [ACTIVE]. When summarization fails or is
 * invalidated, [FAILED_FALLBACK_TO_RAW] forces callers back to the original raw history so
 * earlier user messages remain inspectable.
 */
enum class CheckpointStatus {
    ACTIVE,
    FAILED_FALLBACK_TO_RAW,
}

/**
 * A single structured fact retained inside a checkpoint with explicit provenance so UI and
 * diagnostics can jump back to the original messages or drop entries upon permission revocation.
 */
data class CheckpointFact(
    val id: String,
    val text: String,
    val sourceMessageIds: List<String> = emptyList(),
    val sourceFiles: Set<String> = emptySet(),
) {
    init {
        require(id.isNotBlank()) { "CheckpointFact.id must not be blank" }
        require(text.isNotBlank()) { "CheckpointFact.text must not be blank" }
    }
}

/**
 * Record of a tool or workflow step whose output has already been verified on the active branch.
 *
 * Retaining [stepId] and [outputDigest] allows subsequent turns to skip redundant re-execution
 * unless a referenced source file is revoked or modified.
 */
data class VerifiedStepOutput(
    val stepId: String,
    val summary: String,
    val outputDigest: String,
    val sourceMessageId: String,
    val sourceFiles: Set<String> = emptySet(),
) {
    init {
        require(stepId.isNotBlank()) { "VerifiedStepOutput.stepId must not be blank" }
        require(outputDigest.isNotBlank()) { "VerifiedStepOutput.outputDigest must not be blank" }
        require(sourceMessageId.isNotBlank()) { "VerifiedStepOutput.sourceMessageId must not be blank" }
    }
}

/**
 * Structured task-context checkpoint bounded to a specific session and branch path.
 *
 * Keeping explicit [branchPathIds], [fileVersions], and [revokedSources] ensures branch switches
 * never inherit facts from sibling retry trees and revoked file permissions disappear immediately.
 */
data class TaskContextCheckpoint(
    val checkpointId: String,
    val sessionId: String,
    val branchPathIds: List<String>,
    val coveredFromSeq: Long,
    val coveredToSeq: Long,
    val goals: List<CheckpointFact> = emptyList(),
    val decisions: List<CheckpointFact> = emptyList(),
    val unfinishedItems: List<CheckpointFact> = emptyList(),
    val verifiedOutputs: List<VerifiedStepOutput> = emptyList(),
    val fileVersions: Map<String, String> = emptyMap(),
    val revokedSources: Set<String> = emptySet(),
    val status: CheckpointStatus = CheckpointStatus.ACTIVE,
    val failureReason: String? = null,
    val updatedAtMs: Long = 0L,
) {
    init {
        require(checkpointId.isNotBlank()) { "checkpointId must not be blank" }
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        require(coveredFromSeq >= 0L) { "coveredFromSeq must be non-negative" }
        require(coveredToSeq >= coveredFromSeq) { "coveredToSeq must be >= coveredFromSeq" }
    }

    /** Returns true when [seq] is covered by this active checkpoint. */
    fun coversSequence(seq: Long): Boolean =
        status == CheckpointStatus.ACTIVE && seq in coveredFromSeq..coveredToSeq

    /** Collects all traceable source message identifiers for jumping back to raw history. */
    fun traceableSourceMessageIds(): Set<String> {
        val ids = LinkedHashSet<String>()
        goals.forEach { ids.addAll(it.sourceMessageIds) }
        decisions.forEach { ids.addAll(it.sourceMessageIds) }
        unfinishedItems.forEach { ids.addAll(it.sourceMessageIds) }
        verifiedOutputs.forEach { ids.add(it.sourceMessageId) }
        return ids
    }
}

/** Explains why raw messages are used instead of a structured checkpoint. */
enum class CheckpointFallbackReason {
    SESSION_MISMATCH,
    NO_MATCHING_BRANCH_CHECKPOINT,
    CHECKPOINT_FAILED,
}

/** Result of resolving the active checkpoint for a given session and branch lineage. */
sealed interface BranchCheckpointSelection {
    data class Selected(
        val checkpoint: TaskContextCheckpoint,
        val skippedVerifiedStepIds: Set<String>,
        val invalidatedVerifiedStepIds: Set<String>,
        val strippedRevokedSources: Set<String>,
    ) : BranchCheckpointSelection

    data class FallbackToRaw(
        val reason: CheckpointFallbackReason,
        val failureDetail: String? = null,
    ) : BranchCheckpointSelection
}

/** Operational state of the context window reported to the conversation UI. */
enum class ContextWindowStage {
    NORMAL,
    COMPRESSED_ACTIVE,
    FALLBACK_TO_RAW,
    WINDOW_TOO_SMALL,
}

/**
 * Honest status snapshot of context compression and remaining model budget.
 *
 * Raw history always remains inspectable ([canViewRawHistory] is always true) and copy never
 * promises unbounded or infinite context.
 */
data class ContextCompressionStatus(
    val stage: ContextWindowStage,
    val contextWindowTokens: Int,
    val usedTokens: Int,
    val remainingTokens: Int,
    val coveredFromSeq: Long?,
    val coveredToSeq: Long?,
    val activeCheckpointId: String?,
    val canViewRawHistory: Boolean,
    val failureReason: String?,
    val headline: String,
    val detail: String,
)

/** Advice submitted by an optional pre-compression extension under a strict budget gate. */
data class PreCompressionExtensionAdvice(
    val extensionId: String,
    val keepMessageIds: Set<String>,
    val extraNotes: List<String>,
    val estimatedTokens: Int,
    val authorized: Boolean,
)

/** Reason why a pre-compression extension suggestion was rejected without blocking compression. */
enum class CompressionHookRejectionReason {
    UNAUTHORIZED,
    TIMED_OUT,
    EXCEEDS_HARD_BUDGET,
}

/** Outcome of evaluating a controlled pre-compression extension suggestion. */
data class ControlledCompressionHookResult(
    val acceptedKeepMessageIds: Set<String>,
    val acceptedNotes: List<String>,
    val rejectedReason: CompressionHookRejectionReason?,
    val mainPathContinues: Boolean = true,
)

/** Key constraint categories that every compression summary must retain. */
enum class KeyConstraintKind(val label: String) {
    GOAL("用户目标"),
    PROHIBITION("禁止项"),
    UNRESOLVED("未解决问题"),
    VERSION("交付版本"),
    REFERENCE("引用"),
}

/** A deterministically extracted key constraint with traceable source message ids. */
data class KeyConstraintItem(
    val kind: KeyConstraintKind,
    val text: String,
    val sourceMessageIds: List<String>,
)

/** Stages of a compression attempt whose interruption must never overwrite a saved summary. */
enum class CompressionCommitStage {
    MEMORY_UPDATE,
    SUMMARY_GENERATION,
    CHECKPOINT_SAVE,
}

/** Result of resolving what remains committed after an interruption at any compression stage. */
data class CompressionCommitSnapshot(
    val retainedSummary: String?,
    val committedSummary: String?,
    val interruptedStage: CompressionCommitStage?,
    val rawHistoryVisible: Boolean = true,
)

/**
 * Pure domain contract for structured task-context checkpoints, branch isolation, revocation
 * scrubbing, verified-step deduplication, and honest context-window reporting.
 */
object StructuredContextCheckpointContract {

    private val misleadingPromiseTerms: List<String> = listOf(
        "无限上下文",
        "永不遗忘",
        "infinite context",
        "unlimited context",
        "endless context",
    )

    private val prohibitionPattern = Regex(
        "(?i)(不要|别|禁止|不得|不能|不允许|避免|勿|never|don't|do not|must not|forbid|avoid)",
    )
    private val unresolvedPattern = Regex(
        "(?i)(未解决|待办|还没|尚未|未完成|待确认|待验证|待定|todo|unresolved|open question|pending|[?？])",
    )
    private val versionPattern = Regex(
        "(?i)(\\bv?\\d+\\.\\d+(?:\\.\\d+)*(?:[-+][0-9a-z._-]+)?\\b|版本|version)",
    )
    private val referencePattern = Regex(
        "(?i)(https?://\\S+|\\[\\d+]|来源[:：]\\S*|引用[:：]\\S*|[0-9a-z_./\\\\-]+\\.(?:kt|kts|java|md|json|xml|gradle|ts|js|py|txt|png|jpg|jpeg|webp|pdf))",
    )
    private val goalPattern = Regex(
        "(?i)(目标|我要|想要|需要|帮我|要求|实现|修复|完成|交付|goal|need to|want to|please|make sure)",
    )

    private const val MAX_CONSTRAINT_ITEMS_PER_KIND = 8
    private const val MAX_CONSTRAINT_CHARS = 240
    private const val MAX_CONSTRAINT_SECTION_CHARS = 1_200

    /**
     * Deterministically extracts key constraints (goals, prohibitions, unresolved items, delivery
     * versions, references) from non-system messages so a summary can never silently drop them.
     */
    fun extractKeyConstraints(messages: List<io.zer0.ai.core.UIMessage>): List<KeyConstraintItem> {
        val result = ArrayList<KeyConstraintItem>()
        val seen = HashSet<String>()
        for (message in messages) {
            if (message.role == io.zer0.ai.core.MessageRole.SYSTEM) continue
            val messageId = message.id.toString()
            for (rawLine in message.content.lineSequence()) {
                val line = rawLine.trim().trimStart('-', '*', '•').trim()
                if (line.isEmpty()) continue
                val text = if (line.length > MAX_CONSTRAINT_CHARS) {
                    line.take(MAX_CONSTRAINT_CHARS) + "…"
                } else {
                    line
                }
                val kinds = ArrayList<KeyConstraintKind>()
                if (prohibitionPattern.containsMatchIn(text)) kinds += KeyConstraintKind.PROHIBITION
                if (unresolvedPattern.containsMatchIn(text)) kinds += KeyConstraintKind.UNRESOLVED
                if (versionPattern.containsMatchIn(text)) kinds += KeyConstraintKind.VERSION
                if (referencePattern.containsMatchIn(text)) kinds += KeyConstraintKind.REFERENCE
                if (message.role == io.zer0.ai.core.MessageRole.USER && goalPattern.containsMatchIn(text)) {
                    kinds += KeyConstraintKind.GOAL
                }
                for (kind in kinds) {
                    if (result.count { it.kind == kind } >= MAX_CONSTRAINT_ITEMS_PER_KIND) continue
                    val key = "${kind.name}|${text.lowercase()}"
                    if (seen.add(key)) {
                        result += KeyConstraintItem(kind = kind, text = text, sourceMessageIds = listOf(messageId))
                    }
                }
            }
        }
        return result
    }

    /** Renders a fixed key-constraints section, skipping items already present in [existingText]. */
    fun renderKeyConstraintsSection(
        constraints: List<KeyConstraintItem>,
        existingText: String = "",
    ): String {
        val missing = constraints.filterNot { existingText.contains(it.text) }
        if (missing.isEmpty()) return ""
        val builder = StringBuilder("\n\n### 关键约束（固定保留）")
        for (kind in KeyConstraintKind.entries) {
            val items = missing.filter { it.kind == kind }.map { it.text }.distinct()
            if (items.isNotEmpty()) {
                builder.append('\n').append("- ").append(kind.label).append(": ")
                builder.append(items.joinToString("；"))
            }
        }
        val rendered = builder.toString()
        return if (rendered.length <= MAX_CONSTRAINT_SECTION_CHARS) {
            rendered
        } else {
            rendered.take(MAX_CONSTRAINT_SECTION_CHARS - 1) + "…"
        }
    }

    /** Extracts and renders any key constraints from [messages] missing from [existingSummary]. */
    fun buildKeyConstraintsSection(
        messages: List<io.zer0.ai.core.UIMessage>,
        existingSummary: String = "",
    ): String = renderKeyConstraintsSection(extractKeyConstraints(messages), existingSummary)

    /**
     * Resolves what stays committed after a compression attempt, including an interruption at any
     * of its three stages. An already-successful summary is never replaced or cleared, and raw
     * history always remains visible.
     */
    fun resolveCompressionCommit(
        existingValidSummary: String?,
        generatedSummary: String?,
        interruptedAt: CompressionCommitStage? = null,
    ): CompressionCommitSnapshot {
        val existing = existingValidSummary?.takeIf { it.isNotBlank() }
        if (interruptedAt != null) {
            return CompressionCommitSnapshot(
                retainedSummary = existing,
                committedSummary = null,
                interruptedStage = interruptedAt,
                rawHistoryVisible = true,
            )
        }
        val generated = generatedSummary?.takeIf { it.isNotBlank() }
        return if (generated == null) {
            CompressionCommitSnapshot(
                retainedSummary = existing,
                committedSummary = null,
                interruptedStage = CompressionCommitStage.SUMMARY_GENERATION,
                rawHistoryVisible = true,
            )
        } else {
            CompressionCommitSnapshot(
                retainedSummary = existing,
                committedSummary = generated,
                interruptedStage = null,
                rawHistoryVisible = true,
            )
        }
    }

    /**
     * Selects the latest valid checkpoint matching [sessionId] and [activeBranchPathIds],
     * strips any revoked sources immediately, and identifies verified steps that should not
     * be re-executed.
     *
     * Branch isolation rule: a checkpoint is eligible only when its [TaskContextCheckpoint.branchPathIds]
     * is a non-empty prefix of [activeBranchPathIds]. Sibling or diverged retry branches never match.
     */
    fun selectCheckpointForBranch(
        sessionId: String,
        activeBranchPathIds: List<String>,
        candidates: List<TaskContextCheckpoint>,
        activeRevokedSources: Set<String> = emptySet(),
        currentFileVersions: Map<String, String> = emptyMap(),
    ): BranchCheckpointSelection {
        if (sessionId.isBlank() || activeBranchPathIds.isEmpty()) {
            return BranchCheckpointSelection.FallbackToRaw(
                reason = CheckpointFallbackReason.NO_MATCHING_BRANCH_CHECKPOINT,
            )
        }

        val sameSession = candidates.filter { it.sessionId == sessionId }
        if (sameSession.isEmpty()) {
            val reason = if (candidates.isEmpty()) {
                CheckpointFallbackReason.NO_MATCHING_BRANCH_CHECKPOINT
            } else {
                CheckpointFallbackReason.SESSION_MISMATCH
            }
            return BranchCheckpointSelection.FallbackToRaw(reason = reason)
        }

        val matchingBranch = sameSession.filter { checkpoint ->
            isBranchPrefix(
                checkpointPath = checkpoint.branchPathIds,
                activePath = activeBranchPathIds,
            )
        }
        if (matchingBranch.isEmpty()) {
            return BranchCheckpointSelection.FallbackToRaw(
                reason = CheckpointFallbackReason.NO_MATCHING_BRANCH_CHECKPOINT,
            )
        }

        val latest = matchingBranch.maxWith(
            compareBy<TaskContextCheckpoint>(
                { it.coveredToSeq },
                { it.updatedAtMs },
                { it.branchPathIds.size },
                { it.checkpointId },
            ),
        )

        return when (latest.status) {
            CheckpointStatus.FAILED_FALLBACK_TO_RAW -> BranchCheckpointSelection.FallbackToRaw(
                reason = CheckpointFallbackReason.CHECKPOINT_FAILED,
                failureDetail = latest.failureReason,
            )

            CheckpointStatus.ACTIVE -> sanitizeSelectedCheckpoint(
                checkpoint = latest,
                activeRevokedSources = activeRevokedSources,
                currentFileVersions = currentFileVersions,
            )
        }
    }

    /** Returns true when [stepId] is already verified on the active branch and safe to skip. */
    fun shouldSkipVerifiedStep(
        selection: BranchCheckpointSelection,
        stepId: String,
    ): Boolean = when (selection) {
        is BranchCheckpointSelection.Selected -> stepId in selection.skippedVerifiedStepIds
        is BranchCheckpointSelection.FallbackToRaw -> false
    }

    /** Filters out already-verified steps so resumed runs only execute remaining work. */
    fun filterPendingSteps(
        selection: BranchCheckpointSelection,
        plannedStepIds: List<String>,
    ): List<String> = when (selection) {
        is BranchCheckpointSelection.Selected ->
            plannedStepIds.filterNot { it in selection.skippedVerifiedStepIds }
        is BranchCheckpointSelection.FallbackToRaw -> plannedStepIds
    }

    /**
     * Filters recalled memory citations so the explanation layer only displays snippets that were
     * actually injected into the prompt and have not been revoked.
     */
    fun filterVisibleMemoryCitations(
        injectedMemoryIds: Set<String>,
        candidateMemoryIds: List<String>,
        revokedMemoryIds: Set<String>,
    ): List<String> {
        val normalizedRevoked = revokedMemoryIds.mapTo(mutableSetOf(), ::normalizeSourceKey)
        return candidateMemoryIds.filter { id ->
            val key = normalizeSourceKey(id)
            id in injectedMemoryIds && key !in normalizedRevoked
        }
    }

    /**
     * Evaluates an optional pre-compression extension request under authorization, timeout, and
     * hard token budget limits. Any violation rejects the extension while keeping the main path intact.
     */
    fun evaluatePreCompressionHook(
        advice: PreCompressionExtensionAdvice,
        hardTokenBudget: Int,
        timedOut: Boolean = false,
    ): ControlledCompressionHookResult {
        if (!advice.authorized) {
            return ControlledCompressionHookResult(
                acceptedKeepMessageIds = emptySet(),
                acceptedNotes = emptyList(),
                rejectedReason = CompressionHookRejectionReason.UNAUTHORIZED,
                mainPathContinues = true,
            )
        }
        if (timedOut) {
            return ControlledCompressionHookResult(
                acceptedKeepMessageIds = emptySet(),
                acceptedNotes = emptyList(),
                rejectedReason = CompressionHookRejectionReason.TIMED_OUT,
                mainPathContinues = true,
            )
        }
        if (hardTokenBudget <= 0 || advice.estimatedTokens > hardTokenBudget) {
            return ControlledCompressionHookResult(
                acceptedKeepMessageIds = emptySet(),
                acceptedNotes = emptyList(),
                rejectedReason = CompressionHookRejectionReason.EXCEEDS_HARD_BUDGET,
                mainPathContinues = true,
            )
        }
        return ControlledCompressionHookResult(
            acceptedKeepMessageIds = advice.keepMessageIds,
            acceptedNotes = advice.extraNotes.filter { it.isNotBlank() },
            rejectedReason = null,
            mainPathContinues = true,
        )
    }

    /**
     * Builds an honest context-window status summary covering compressed turn range, remaining
     * budget, and raw-history fallback copy.
     */
    fun buildCompressionStatus(
        selection: BranchCheckpointSelection,
        contextWindowTokens: Int,
        usedTokens: Int,
    ): ContextCompressionStatus {
        val safeWindow = contextWindowTokens.coerceAtLeast(0)
        val safeUsed = usedTokens.coerceAtLeast(0)
        val remaining = (safeWindow - safeUsed).coerceAtLeast(0)

        return when (selection) {
            is BranchCheckpointSelection.Selected -> {
                val cp = selection.checkpoint
                if (safeWindow == 0 || safeUsed > safeWindow) {
                    ContextCompressionStatus(
                        stage = ContextWindowStage.WINDOW_TOO_SMALL,
                        contextWindowTokens = safeWindow,
                        usedTokens = safeUsed,
                        remainingTokens = 0,
                        coveredFromSeq = cp.coveredFromSeq,
                        coveredToSeq = cp.coveredToSeq,
                        activeCheckpointId = cp.checkpointId,
                        canViewRawHistory = true,
                        failureReason = "当前模型上下文窗口不足，无法容纳当前请求。",
                        headline = "当前模型窗口偏小，建议精简输入或切换更大窗口模型",
                        detail = "已整理第 ${cp.coveredFromSeq}–${cp.coveredToSeq} 轮早期内容，但当前输入（$safeUsed tokens）仍超出窗口上限（$safeWindow tokens）。原始对话记录完整保留，可随时回看。",
                    )
                } else {
                    ContextCompressionStatus(
                        stage = ContextWindowStage.COMPRESSED_ACTIVE,
                        contextWindowTokens = safeWindow,
                        usedTokens = safeUsed,
                        remainingTokens = remaining,
                        coveredFromSeq = cp.coveredFromSeq,
                        coveredToSeq = cp.coveredToSeq,
                        activeCheckpointId = cp.checkpointId,
                        canViewRawHistory = true,
                        failureReason = null,
                        headline = "长对话已整理早期内容（第 ${cp.coveredFromSeq}–${cp.coveredToSeq} 轮）",
                        detail = "上下文整理仅保留关键目标、决定、未完成事项与已核验文件版本，当前剩余可用约 $remaining / $safeWindow tokens。历史原文未被删除，可随时查看原文。",
                    )
                }
            }

            is BranchCheckpointSelection.FallbackToRaw -> {
                when (selection.reason) {
                    CheckpointFallbackReason.CHECKPOINT_FAILED -> {
                        val reasonText = selection.failureDetail?.takeIf { it.isNotBlank() }
                            ?: "摘要生成未完成"
                        ContextCompressionStatus(
                            stage = ContextWindowStage.FALLBACK_TO_RAW,
                            contextWindowTokens = safeWindow,
                            usedTokens = safeUsed,
                            remainingTokens = remaining,
                            coveredFromSeq = null,
                            coveredToSeq = null,
                            activeCheckpointId = null,
                            canViewRawHistory = true,
                            failureReason = reasonText,
                            headline = "整理未生效，已自动回退到原始消息",
                            detail = "原因：$reasonText。本次请求直接使用可容纳的原始消息（剩余约 $remaining / $safeWindow tokens），所有原始对话记录均可正常查看。",
                        )
                    }

                    CheckpointFallbackReason.NO_MATCHING_BRANCH_CHECKPOINT,
                    CheckpointFallbackReason.SESSION_MISMATCH,
                    -> {
                        if (safeWindow == 0 || safeUsed > safeWindow) {
                            ContextCompressionStatus(
                                stage = ContextWindowStage.WINDOW_TOO_SMALL,
                                contextWindowTokens = safeWindow,
                                usedTokens = safeUsed,
                                remainingTokens = 0,
                                coveredFromSeq = null,
                                coveredToSeq = null,
                                activeCheckpointId = null,
                                canViewRawHistory = true,
                                failureReason = "输入超出当前模型上下文窗口。",
                                headline = "上下文窗口不足，已保留原始历史",
                                detail = "当前请求约 $safeUsed tokens，超出模型窗口（$safeWindow tokens）。原始消息完整保留，可切换到更大窗口模型后继续。",
                            )
                        } else {
                            ContextCompressionStatus(
                                stage = ContextWindowStage.NORMAL,
                                contextWindowTokens = safeWindow,
                                usedTokens = safeUsed,
                                remainingTokens = remaining,
                                coveredFromSeq = null,
                                coveredToSeq = null,
                                activeCheckpointId = null,
                                canViewRawHistory = true,
                                failureReason = null,
                                headline = "当前使用原始上下文（未触发整理）",
                                detail = "已用约 $safeUsed / $safeWindow tokens，剩余约 $remaining tokens。长对话接近窗口上限时会自动整理早期内容，原文仍可回查。",
                            )
                        }
                    }
                }
            }
        }
    }

    /** Guard helper confirming boundary copy never makes misleading unbounded-context claims. */
    fun containsMisleadingContextPromise(text: String): Boolean {
        val lowered = text.lowercase()
        return misleadingPromiseTerms.any { term -> lowered.contains(term) }
    }

    private fun sanitizeSelectedCheckpoint(
        checkpoint: TaskContextCheckpoint,
        activeRevokedSources: Set<String>,
        currentFileVersions: Map<String, String>,
    ): BranchCheckpointSelection.Selected {
        val normalizedRevoked = LinkedHashSet<String>()
        checkpoint.revokedSources.forEach { normalizedRevoked.add(normalizeSourceKey(it)) }
        activeRevokedSources.forEach { normalizedRevoked.add(normalizeSourceKey(it)) }

        val strippedSources = LinkedHashSet<String>()

        val sanitizedFiles = LinkedHashMap<String, String>()
        checkpoint.fileVersions.forEach { (path, version) ->
            val key = normalizeSourceKey(path)
            if (key in normalizedRevoked) {
                strippedSources.add(path)
            } else {
                sanitizedFiles[path] = version
            }
        }

        val sanitizedGoals = filterFacts(checkpoint.goals, normalizedRevoked, strippedSources)
        val sanitizedDecisions = filterFacts(checkpoint.decisions, normalizedRevoked, strippedSources)
        val sanitizedUnfinished = filterFacts(checkpoint.unfinishedItems, normalizedRevoked, strippedSources)

        val normalizedCurrentVersions = currentFileVersions.entries.associate { (k, v) ->
            normalizeSourceKey(k) to v
        }
        val normalizedCheckpointVersions = sanitizedFiles.entries.associate { (k, v) ->
            normalizeSourceKey(k) to v
        }

        val retainedVerified = ArrayList<VerifiedStepOutput>()
        val skippedStepIds = LinkedHashSet<String>()
        val invalidatedStepIds = LinkedHashSet<String>()

        checkpoint.verifiedOutputs.forEach { output ->
            val revokedBySelf = normalizeSourceKey(output.stepId) in normalizedRevoked ||
                normalizeSourceKey(output.sourceMessageId) in normalizedRevoked
            val revokedFiles = output.sourceFiles.filter { normalizeSourceKey(it) in normalizedRevoked }
            if (revokedBySelf || revokedFiles.isNotEmpty()) {
                strippedSources.addAll(revokedFiles)
                if (revokedBySelf) strippedSources.add(output.stepId)
                invalidatedStepIds.add(output.stepId)
                return@forEach
            }

            val fileVersionDrifted = output.sourceFiles.any { filePath ->
                val normalized = normalizeSourceKey(filePath)
                val expectedVersion = normalizedCheckpointVersions[normalized]
                val currentVersion = normalizedCurrentVersions[normalized]
                expectedVersion != null && currentVersion != null && expectedVersion != currentVersion
            }

            if (fileVersionDrifted) {
                invalidatedStepIds.add(output.stepId)
            } else {
                retainedVerified.add(output)
                skippedStepIds.add(output.stepId)
            }
        }

        val sanitizedCheckpoint = checkpoint.copy(
            goals = sanitizedGoals,
            decisions = sanitizedDecisions,
            unfinishedItems = sanitizedUnfinished,
            verifiedOutputs = retainedVerified,
            fileVersions = sanitizedFiles,
            revokedSources = normalizedRevoked,
        )

        return BranchCheckpointSelection.Selected(
            checkpoint = sanitizedCheckpoint,
            skippedVerifiedStepIds = skippedStepIds,
            invalidatedVerifiedStepIds = invalidatedStepIds,
            strippedRevokedSources = strippedSources,
        )
    }

    private fun filterFacts(
        facts: List<CheckpointFact>,
        normalizedRevoked: Set<String>,
        strippedSources: MutableSet<String>,
    ): List<CheckpointFact> = facts.filter { fact ->
        val revokedId = normalizeSourceKey(fact.id) in normalizedRevoked
        val revokedMsgs = fact.sourceMessageIds.filter { normalizeSourceKey(it) in normalizedRevoked }
        val revokedFiles = fact.sourceFiles.filter { normalizeSourceKey(it) in normalizedRevoked }
        if (revokedId || revokedMsgs.isNotEmpty() || revokedFiles.isNotEmpty()) {
            if (revokedId) strippedSources.add(fact.id)
            strippedSources.addAll(revokedMsgs)
            strippedSources.addAll(revokedFiles)
            false
        } else {
            true
        }
    }

    private fun isBranchPrefix(
        checkpointPath: List<String>,
        activePath: List<String>,
    ): Boolean {
        if (checkpointPath.isEmpty() || checkpointPath.size > activePath.size) return false
        for (index in checkpointPath.indices) {
            if (checkpointPath[index] != activePath[index]) return false
        }
        return true
    }

    private fun normalizeSourceKey(raw: String): String =
        raw.trim().replace('\\', '/').lowercase()
}
