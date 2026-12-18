package io.zer0.muse.ui.chat

import io.zer0.common.Hashing
import io.zer0.muse.R

/**
 * 稳定消息与选段锚点。
 *
 * 仅依赖会话与消息的不可变标识以及变体下标，不依赖文件夹路径或列表位置，
 * 以便会话在文件夹间移动或分页重排后，仍可精确定位到当时引用的原文与版本。
 */
data class MessageSelectionAnchor(
    val sessionId: String,
    val messageId: String,
    val variantGroupId: String?,
    val variantIndex: Int,
    val startOffset: Int,
    val endOffset: Int,
    val excerptHash: String,
) {
    init {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        require(messageId.isNotBlank()) { "messageId must not be blank" }
        require(variantIndex >= 0) { "variantIndex must not be negative" }
        require(startOffset >= 0) { "startOffset must not be negative" }
        require(endOffset >= startOffset) { "endOffset must not be less than startOffset" }
        require(excerptHash.isNotBlank()) { "excerptHash must not be blank" }
    }
}

/** 从选段发起继续对话时的目标形态。 */
enum class BranchTargetMode {
    IN_SESSION_BRANCH,
    NEW_SESSION_FORK,
}

/** 分支规划的用户确认状态。 */
enum class BranchDecision {
    CONFIRM,
    CANCEL,
}

/** 分支后附件的归属语义。 */
enum class AttachmentOwnershipMode {
    SHARED_READ_ONLY_REF,
    COPIED_INDEPENDENT_REF,
    EXCLUDED_BY_USER,
    EXCLUDED_REVOKED,
}

/** 消息上挂载的附件快照，用于分支规划阶段确定复制或共享策略。 */
data class MessageAttachmentRef(
    val attachmentId: String,
    val sourceMessageId: String,
    val readable: Boolean = true,
)

/** 参与分支计算的消息快照（按时间升序排列）。 */
data class BranchableMessage(
    val messageId: String,
    val variantGroupId: String? = null,
    val variantIndex: Int = 0,
    val content: String,
    val attachments: List<MessageAttachmentRef> = emptyList(),
)

/** 发起选段分支时的父会话只读快照。 */
data class SessionBranchSnapshot(
    val sessionId: String,
    val title: String,
    val folderId: String? = null,
    val workspaceMountId: String? = null,
    val isDeleted: Boolean = false,
    val hasReadPermission: Boolean = true,
    val messages: List<BranchableMessage>,
)

/** 从选段发起分支的输入请求。 */
data class SelectionBranchRequest(
    val anchor: MessageSelectionAnchor,
    val mode: BranchTargetMode,
    val parentSession: SessionBranchSnapshot,
    val proposedNewSessionId: String? = null,
    val includeAttachments: Boolean = true,
    val decision: BranchDecision = BranchDecision.CONFIRM,
)

/** 分支复制的精确消息与选区范围。 */
data class BranchCopiedScope(
    val includedMessageIds: List<String>,
    val anchorMessageId: String,
    val anchorVariantGroupId: String?,
    val anchorVariantIndex: Int,
    val selectedExcerpt: String,
    val selectionStartOffset: Int,
    val selectionEndOffset: Int,
)

/** 单条附件在分支计划中的归属判定。 */
data class BranchAttachmentOwnership(
    val attachmentId: String,
    val sourceMessageId: String,
    val ownership: AttachmentOwnershipMode,
)

/** 分支会话指向原消息与原版本的回源链接。 */
data class BranchSourceBackLink(
    val sourceSessionId: String,
    val sourceMessageId: String,
    val sourceVariantGroupId: String?,
    val sourceVariantIndex: Int,
    val excerptHash: String,
    val copiedMessageCount: Int,
)

/**
 * 选段分支执行计划。
 *
 * 仅在确认执行时落盘，确保取消前不会产生幽灵会话，且父会话历史保持完整不变。
 */
data class SelectionBranchPlan(
    val mode: BranchTargetMode,
    val sourceAnchor: MessageSelectionAnchor,
    val parentSessionId: String,
    val targetSessionId: String,
    val inheritedFolderId: String?,
    val inheritedWorkspaceMountId: String?,
    val copiedScope: BranchCopiedScope,
    val attachmentOwnership: List<BranchAttachmentOwnership>,
    val backLink: BranchSourceBackLink,
    val parentHistoryPreserved: Boolean = true,
)

/** 分支规划被拒绝的原因分类。 */
enum class BranchRejectReason {
    PARENT_SESSION_MISMATCH,
    PARENT_SESSION_DELETED,
    PERMISSION_REVOKED,
    ANCHOR_MESSAGE_NOT_FOUND,
    VARIANT_MISMATCH,
    EMPTY_SELECTION,
    INVALID_SELECTION_RANGE,
    EXCERPT_HASH_MISMATCH,
    MISSING_NEW_SESSION_ID,
}

/** 选段分支规划结果。 */
sealed interface BranchPlanResult {
    data class Planned(val plan: SelectionBranchPlan) : BranchPlanResult

    data class Cancelled(
        val parentSessionId: String,
        val createdSessionId: String? = null,
        val parentHistoryPreserved: Boolean = true,
    ) : BranchPlanResult

    data class Rejected(
        val reason: BranchRejectReason,
        val detail: String,
    ) : BranchPlanResult
}

/** 回跳原消息时的可达性与权限复核结果。 */
enum class AnchorJumpStatus {
    REACHABLE,
    LOCATION_MOVED,
    SOURCE_DELETED,
    PERMISSION_REVOKED,
}

/** 经过校验后的消息真实位置。 */
data class AnchorLocation(
    val sessionId: String,
    val folderId: String?,
    val messageId: String,
    val variantIndex: Int,
    val pageIndex: Int = 0,
)

/** 回跳复核时目标对象在本地存储中的当前状态。 */
data class AnchorJumpTargetState(
    val sessionExists: Boolean,
    val sessionDeleted: Boolean = false,
    val messageExists: Boolean,
    val messageDeleted: Boolean = false,
    val hasReadPermission: Boolean = true,
    val expectedFolderId: String? = null,
    val currentFolderId: String? = null,
    val availableVariantIndices: Set<Int> = emptySet(),
    val currentMessageText: String? = null,
    val currentPageIndex: Int = 0,
)

/** 回跳复核输出，严格区分移动、删除与撤权。 */
data class AnchorJumpResolution(
    val status: AnchorJumpStatus,
    val anchor: MessageSelectionAnchor,
    val resolvedLocation: AnchorLocation?,
    val excerptVerified: Boolean,
    val detail: String,
) {
    val canOpenTarget: Boolean
        get() = status == AnchorJumpStatus.REACHABLE || status == AnchorJumpStatus.LOCATION_MOVED
}

/** 会话文件夹及其可选关联的工作区目录。 */
data class SessionFolderConfig(
    val folderId: String,
    val name: String,
    val boundWorkspaceId: String? = null,
    val boundWorkspaceLabel: String? = null,
)

/** 文件夹内会话继承工作区目录后的解析结果。 */
data class WorkspaceInheritanceSummary(
    val effectiveWorkspaceId: String?,
    val inheritedFromFolderId: String?,
    val isInherited: Boolean,
    val scopeLabel: String,
)

/** 会话移动文件夹时工作区绑定变化类型。 */
enum class FolderWorkspaceChangeKind {
    UNCHANGED,
    INHERITED_TARGET_WORKSPACE,
    DETACHED_SOURCE_WORKSPACE,
    KEPT_EXPLICIT_SESSION_WORKSPACE,
}

/** 移动文件夹操作的可撤销快照。 */
data class FolderMoveUndoSnapshot(
    val sessionId: String,
    val originalFolderId: String?,
    val originalWorkspaceId: String?,
    val wasInheritedFromFolder: Boolean,
)

/** 会话文件夹移动预览计划（含回滚凭据与引用保留统计）。 */
data class FolderMovePlan(
    val sessionId: String,
    val sourceFolderId: String?,
    val targetFolderId: String?,
    val previousWorkspaceId: String?,
    val resultingWorkspaceId: String?,
    val workspaceChangeKind: FolderWorkspaceChangeKind,
    val preservedReferenceCount: Int,
    val undoSnapshot: FolderMoveUndoSnapshot,
)

/** 撤销文件夹移动后的还原状态。 */
data class FolderMoveRevertResult(
    val sessionId: String,
    val restoredFolderId: String?,
    val restoredWorkspaceId: String?,
    val restoredInheritedFlag: Boolean,
)

/** 全局搜索的来源维度。 */
enum class SearchSourceKind {
    CONVERSATION_TITLE,
    CONVERSATION_BODY,
    WORKSPACE_FILES,
    KNOWLEDGE_BASE,
}

/** 命中字段类型，便于列表区分标题命中与正文命中。 */
enum class SearchMatchedField {
    TITLE,
    BODY,
    FILE_PATH,
    FILE_CONTENT,
}

/** 单个搜索来源不可用的原因分类。 */
enum class SearchSourceFailureReason {
    OFFLINE,
    PERMISSION_REVOKED,
    MOUNT_UNAVAILABLE,
    INDEX_CORRUPTED,
    TIMEOUT,
}

/** 单条全局搜索命中记录。 */
data class SearchHit(
    val sourceId: String,
    val sourceKind: SearchSourceKind,
    val itemId: String,
    val title: String,
    val snippet: String,
    val matchedField: SearchMatchedField,
    val anchor: MessageSelectionAnchor? = null,
    val locationPath: String? = null,
)

/** 单个搜索来源的执行输出。 */
sealed interface SearchSourceOutcome {
    data class Succeeded(
        val sourceId: String,
        val sourceKind: SearchSourceKind,
        val label: String,
        val hits: List<SearchHit>,
        val truncated: Boolean = false,
        val continuationCursor: String? = null,
    ) : SearchSourceOutcome

    data class Failed(
        val sourceId: String,
        val sourceKind: SearchSourceKind,
        val label: String,
        val reason: SearchSourceFailureReason,
        val message: String,
    ) : SearchSourceOutcome
}

/** 已成功来源的摘要项。 */
data class SearchSourceSucceededInfo(
    val sourceId: String,
    val sourceKind: SearchSourceKind,
    val label: String,
    val hitCount: Int,
    val truncated: Boolean,
    val continuationCursor: String?,
)

/** 失败来源的摘要项。 */
data class SearchSourceFailureInfo(
    val sourceId: String,
    val sourceKind: SearchSourceKind,
    val label: String,
    val reason: SearchSourceFailureReason,
    val message: String,
)

/**
 * 全局多源搜索汇总结果。
 *
 * 任一来源失败时仅记录在 [failedSources] 中并呈现局部失败状态，绝不隐藏已成功来源的命中结果。
 */
data class GlobalSearchSummary(
    val query: String,
    val hits: List<SearchHit>,
    val succeededSources: List<SearchSourceSucceededInfo>,
    val failedSources: List<SearchSourceFailureInfo>,
) {
    val isPartialFailure: Boolean
        get() = succeededSources.isNotEmpty() && failedSources.isNotEmpty()

    val allFailed: Boolean
        get() = succeededSources.isEmpty() && failedSources.isNotEmpty()

    val hasTruncatedSources: Boolean
        get() = succeededSources.any { it.truncated }
}

/** 会话编号不可复制的原因。 */
enum class SessionIdUnavailableReason {
    UNSAVED_DRAFT,
    BLANK_ID,
    SESSION_DELETED,
    INVALID_FORMAT,
}

/** 复制会话编号时的纯载荷结果。 */
sealed interface SessionIdCopyResult {
    data class Ready(val clipboardPayload: String) : SessionIdCopyResult

    data class Unavailable(
        val reason: SessionIdUnavailableReason,
        val detail: String,
    ) : SessionIdCopyResult
}

/**
 * 选段分支、回源定位、文件夹移动预览与多源搜索的纯规则契约。
 */
object SelectionBranchAndLocatorContract {

    /** 计算选段正文的稳定 SHA-256 摘要。 */
    fun computeExcerptHash(excerpt: String): String = Hashing.sha256Hex(excerpt)

    /** 基于完整消息正文与选区范围构造稳定的 [MessageSelectionAnchor]。 */
    fun createSelectionAnchor(
        sessionId: String,
        messageId: String,
        variantGroupId: String?,
        variantIndex: Int,
        fullMessageText: String,
        startOffset: Int,
        endOffset: Int,
    ): MessageSelectionAnchor {
        require(startOffset in 0..fullMessageText.length) { "startOffset out of bounds: $startOffset" }
        require(endOffset in startOffset..fullMessageText.length) { "endOffset out of bounds: $endOffset" }
        val excerpt = fullMessageText.substring(startOffset, endOffset)
        return MessageSelectionAnchor(
            sessionId = sessionId,
            messageId = messageId,
            variantGroupId = variantGroupId,
            variantIndex = variantIndex,
            startOffset = startOffset,
            endOffset = endOffset,
            excerptHash = computeExcerptHash(excerpt),
        )
    }

    /**
     * 规划「从这条继续」分支。
     *
     * 取消时不产生目标会话 ID（杜绝幽灵会话）并完整保留父会话历史；
     * 确认时根据模式计算精确的复制消息范围与附件归属。
     */
    fun planBranchFromSelection(request: SelectionBranchRequest, strings: ChatStrings): BranchPlanResult {
        if (request.decision == BranchDecision.CANCEL) {
            return BranchPlanResult.Cancelled(
                parentSessionId = request.parentSession.sessionId,
                createdSessionId = null,
                parentHistoryPreserved = true,
            )
        }
        val rejection = validateBranchRequest(request, strings)
        if (rejection != null) return rejection

        val targetIndex = request.parentSession.messages.indexOfFirst { it.messageId == request.anchor.messageId }
        val targetMessage = request.parentSession.messages[targetIndex]
        val includedMessages = request.parentSession.messages.subList(0, targetIndex + 1)
        val selectedExcerpt = targetMessage.content.substring(request.anchor.startOffset, request.anchor.endOffset)
        val targetSessionId = resolveTargetSessionId(request)
        val ownership = buildAttachmentOwnership(includedMessages, request.mode, request.includeAttachments)
        val copiedScope = BranchCopiedScope(
            includedMessageIds = includedMessages.map { it.messageId },
            anchorMessageId = targetMessage.messageId,
            anchorVariantGroupId = targetMessage.variantGroupId,
            anchorVariantIndex = targetMessage.variantIndex,
            selectedExcerpt = selectedExcerpt,
            selectionStartOffset = request.anchor.startOffset,
            selectionEndOffset = request.anchor.endOffset,
        )
        val backLink = BranchSourceBackLink(
            sourceSessionId = request.parentSession.sessionId,
            sourceMessageId = targetMessage.messageId,
            sourceVariantGroupId = targetMessage.variantGroupId,
            sourceVariantIndex = targetMessage.variantIndex,
            excerptHash = request.anchor.excerptHash,
            copiedMessageCount = includedMessages.size,
        )
        return BranchPlanResult.Planned(
            SelectionBranchPlan(
                mode = request.mode,
                sourceAnchor = request.anchor,
                parentSessionId = request.parentSession.sessionId,
                targetSessionId = targetSessionId,
                inheritedFolderId = request.parentSession.folderId,
                inheritedWorkspaceMountId = request.parentSession.workspaceMountId,
                copiedScope = copiedScope,
                attachmentOwnership = ownership,
                backLink = backLink,
                parentHistoryPreserved = true,
            ),
        )
    }

    /** 显式取消已生成但未提交的分支计划，保证零幽灵会话且父历史完好。 */
    fun cancelBranchPlan(plan: SelectionBranchPlan): BranchPlanResult.Cancelled = BranchPlanResult.Cancelled(
        parentSessionId = plan.parentSessionId,
        createdSessionId = null,
        parentHistoryPreserved = true,
    )

    /**
     * 回跳源消息前复核目标可见性。
     *
     * 优先级：记录是否存在（区分删除） -> 权限是否有效（撤权时不暴露新位置） ->
     * 目录或变体位置是否变化（已移动但仍可打开） -> 完全可达。
     */
    fun verifyAnchorJumpTarget(
        anchor: MessageSelectionAnchor,
        state: AnchorJumpTargetState,
        strings: ChatStrings,
    ): AnchorJumpResolution {
        if (!state.sessionExists || state.sessionDeleted || !state.messageExists || state.messageDeleted) {
            return AnchorJumpResolution(
                status = AnchorJumpStatus.SOURCE_DELETED,
                anchor = anchor,
                resolvedLocation = null,
                excerptVerified = false,
                detail = strings.get(R.string.chat_anchor_jump_detail_deleted),
            )
        }
        if (!state.hasReadPermission) {
            return AnchorJumpResolution(
                status = AnchorJumpStatus.PERMISSION_REVOKED,
                anchor = anchor,
                resolvedLocation = null,
                excerptVerified = false,
                detail = strings.get(R.string.chat_anchor_jump_detail_permission_revoked),
            )
        }
        val variantPresent = state.availableVariantIndices.isEmpty() || anchor.variantIndex in state.availableVariantIndices
        val resolvedVariant = if (variantPresent) {
            anchor.variantIndex
        } else {
            state.availableVariantIndices.minOrNull() ?: anchor.variantIndex
        }
        val excerptVerified = verifyExcerptAgainstText(anchor, state.currentMessageText)
        val folderChanged = state.expectedFolderId != null && state.expectedFolderId != state.currentFolderId
        val location = AnchorLocation(
            sessionId = anchor.sessionId,
            folderId = state.currentFolderId,
            messageId = anchor.messageId,
            variantIndex = resolvedVariant,
            pageIndex = state.currentPageIndex,
        )
        return if (folderChanged || !variantPresent) {
            val detail = if (!variantPresent) {
                strings.get(R.string.chat_anchor_jump_detail_variant_changed)
            } else {
                strings.get(R.string.chat_anchor_jump_detail_moved)
            }
            AnchorJumpResolution(
                status = AnchorJumpStatus.LOCATION_MOVED,
                anchor = anchor,
                resolvedLocation = location,
                excerptVerified = excerptVerified && variantPresent,
                detail = detail,
            )
        } else {
            AnchorJumpResolution(
                status = AnchorJumpStatus.REACHABLE,
                anchor = anchor,
                resolvedLocation = location,
                excerptVerified = excerptVerified,
                detail = strings.get(R.string.chat_anchor_jump_detail_reachable),
            )
        }
    }

    /** 解析新建或打开会话在文件夹内的有效工作区继承范围。 */
    fun resolveFolderWorkspaceInheritance(
        folder: SessionFolderConfig,
        explicitSessionWorkspaceId: String?,
        strings: ChatStrings,
    ): WorkspaceInheritanceSummary {
        val explicit = explicitSessionWorkspaceId?.takeIf { it.isNotBlank() }
        return if (explicit != null) {
            WorkspaceInheritanceSummary(
                effectiveWorkspaceId = explicit,
                inheritedFromFolderId = null,
                isInherited = false,
                scopeLabel = strings.get(R.string.chat_workspace_scope_session),
            )
        } else if (!folder.boundWorkspaceId.isNullOrBlank()) {
            val label = folder.boundWorkspaceLabel?.takeIf { it.isNotBlank() } ?: folder.name
            WorkspaceInheritanceSummary(
                effectiveWorkspaceId = folder.boundWorkspaceId,
                inheritedFromFolderId = folder.folderId,
                isInherited = true,
                scopeLabel = strings.get(R.string.chat_workspace_scope_inherited, label),
            )
        } else {
            WorkspaceInheritanceSummary(
                effectiveWorkspaceId = null,
                inheritedFromFolderId = null,
                isInherited = false,
                scopeLabel = strings.get(R.string.chat_workspace_scope_none),
            )
        }
    }

    /**
     * 生成可撤销的会话文件夹移动预览计划。
     *
     * 移动不会破坏已有的消息引用（引用绑定稳定会话 ID），同时明确工作区归属变化。
     */
    fun planFolderMove(
        sessionId: String,
        fromFolder: SessionFolderConfig?,
        toFolder: SessionFolderConfig?,
        currentSessionWorkspaceId: String?,
        inheritedFromSourceFolder: Boolean,
        activeReferences: List<MessageSelectionAnchor> = emptyList(),
    ): FolderMovePlan {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val targetWorkspace = toFolder?.boundWorkspaceId?.takeIf { it.isNotBlank() }
        val currentWorkspace = currentSessionWorkspaceId?.takeIf { it.isNotBlank() }
        val (resultingWorkspace, changeKind) = when {
            !inheritedFromSourceFolder && currentWorkspace != null ->
                currentWorkspace to FolderWorkspaceChangeKind.KEPT_EXPLICIT_SESSION_WORKSPACE
            targetWorkspace != null && targetWorkspace != currentWorkspace ->
                targetWorkspace to FolderWorkspaceChangeKind.INHERITED_TARGET_WORKSPACE
            inheritedFromSourceFolder && targetWorkspace == null && currentWorkspace != null ->
                null to FolderWorkspaceChangeKind.DETACHED_SOURCE_WORKSPACE
            else ->
                currentWorkspace to FolderWorkspaceChangeKind.UNCHANGED
        }
        val preservedRefs = activeReferences.count { it.sessionId == sessionId }
        return FolderMovePlan(
            sessionId = sessionId,
            sourceFolderId = fromFolder?.folderId,
            targetFolderId = toFolder?.folderId,
            previousWorkspaceId = currentWorkspace,
            resultingWorkspaceId = resultingWorkspace,
            workspaceChangeKind = changeKind,
            preservedReferenceCount = preservedRefs,
            undoSnapshot = FolderMoveUndoSnapshot(
                sessionId = sessionId,
                originalFolderId = fromFolder?.folderId,
                originalWorkspaceId = currentWorkspace,
                wasInheritedFromFolder = inheritedFromSourceFolder,
            ),
        )
    }

    /** 按移动前记录的快照撤销会话文件夹移动，恢复原文件夹与工作区归属。 */
    fun undoFolderMove(plan: FolderMovePlan): FolderMoveRevertResult = FolderMoveRevertResult(
        sessionId = plan.undoSnapshot.sessionId,
        restoredFolderId = plan.undoSnapshot.originalFolderId,
        restoredWorkspaceId = plan.undoSnapshot.originalWorkspaceId,
        restoredInheritedFlag = plan.undoSnapshot.wasInheritedFromFolder,
    )

    /** 汇总全局多源搜索结果，保证局部来源失败时仍完整保留已成功来源的命中项。 */
    fun summarizeGlobalSearch(
        query: String,
        outcomes: List<SearchSourceOutcome>,
    ): GlobalSearchSummary {
        val hits = mutableListOf<SearchHit>()
        val succeeded = mutableListOf<SearchSourceSucceededInfo>()
        val failed = mutableListOf<SearchSourceFailureInfo>()
        for (outcome in outcomes) {
            when (outcome) {
                is SearchSourceOutcome.Succeeded -> {
                    hits.addAll(outcome.hits)
                    succeeded.add(
                        SearchSourceSucceededInfo(
                            sourceId = outcome.sourceId,
                            sourceKind = outcome.sourceKind,
                            label = outcome.label,
                            hitCount = outcome.hits.size,
                            truncated = outcome.truncated,
                            continuationCursor = outcome.continuationCursor,
                        ),
                    )
                }
                is SearchSourceOutcome.Failed -> {
                    failed.add(
                        SearchSourceFailureInfo(
                            sourceId = outcome.sourceId,
                            sourceKind = outcome.sourceKind,
                            label = outcome.label,
                            reason = outcome.reason,
                            message = outcome.message,
                        ),
                    )
                }
            }
        }
        return GlobalSearchSummary(
            query = query,
            hits = hits,
            succeededSources = succeeded,
            failedSources = failed,
        )
    }

    /**
     * 构造纯净的「复制会话编号」剪贴板载荷。
     *
     * 离线状态不影响复制已落盘的本地会话编号；尚未创建草稿或已删除会话返回明确的不可用语义。
     */
    fun buildSessionIdCopyPayload(
        sessionId: String?,
        isPersisted: Boolean,
        isDeleted: Boolean = false,
        strings: ChatStrings,
    ): SessionIdCopyResult {
        val trimmed = sessionId?.trim().orEmpty()
        return when {
            isDeleted -> SessionIdCopyResult.Unavailable(
                reason = SessionIdUnavailableReason.SESSION_DELETED,
                detail = strings.get(R.string.chat_session_id_copy_deleted),
            )
            !isPersisted -> SessionIdCopyResult.Unavailable(
                reason = SessionIdUnavailableReason.UNSAVED_DRAFT,
                detail = strings.get(R.string.chat_session_id_copy_unsaved),
            )
            trimmed.isEmpty() -> SessionIdCopyResult.Unavailable(
                reason = SessionIdUnavailableReason.BLANK_ID,
                detail = strings.get(R.string.chat_session_id_copy_blank),
            )
            trimmed.any { it.isWhitespace() || it.isISOControl() } -> SessionIdCopyResult.Unavailable(
                reason = SessionIdUnavailableReason.INVALID_FORMAT,
                detail = strings.get(R.string.chat_session_id_copy_invalid),
            )
            else -> SessionIdCopyResult.Ready(clipboardPayload = trimmed)
        }
    }

    private fun validateBranchRequest(
        request: SelectionBranchRequest,
        strings: ChatStrings,
    ): BranchPlanResult.Rejected? {
        val parent = request.parentSession
        val anchor = request.anchor
        val basicError = when {
            parent.sessionId != anchor.sessionId ->
                BranchRejectReason.PARENT_SESSION_MISMATCH to strings.get(R.string.chat_branch_reject_parent_mismatch)
            parent.isDeleted ->
                BranchRejectReason.PARENT_SESSION_DELETED to strings.get(R.string.chat_branch_reject_parent_deleted)
            !parent.hasReadPermission ->
                BranchRejectReason.PERMISSION_REVOKED to strings.get(R.string.chat_branch_reject_permission_revoked)
            request.mode == BranchTargetMode.NEW_SESSION_FORK && request.proposedNewSessionId.isNullOrBlank() ->
                BranchRejectReason.MISSING_NEW_SESSION_ID to strings.get(R.string.chat_branch_reject_missing_new_session)
            else -> null
        }
        if (basicError != null) {
            return BranchPlanResult.Rejected(basicError.first, basicError.second)
        }
        val target = parent.messages.firstOrNull { it.messageId == anchor.messageId }
            ?: return BranchPlanResult.Rejected(
                BranchRejectReason.ANCHOR_MESSAGE_NOT_FOUND,
                strings.get(R.string.chat_branch_reject_anchor_not_found, anchor.messageId),
            )
        val contentError = validateAnchorAgainstMessage(anchor, target, strings)
        return contentError?.let { BranchPlanResult.Rejected(it.first, it.second) }
    }

    private fun validateAnchorAgainstMessage(
        anchor: MessageSelectionAnchor,
        target: BranchableMessage,
        strings: ChatStrings,
    ): Pair<BranchRejectReason, String>? {
        val groupMismatch = anchor.variantGroupId != null && target.variantGroupId != anchor.variantGroupId
        return when {
            groupMismatch || target.variantIndex != anchor.variantIndex ->
                BranchRejectReason.VARIANT_MISMATCH to strings.get(R.string.chat_branch_reject_variant_mismatch)
            // 没选内容就不能发起分支：不能把整条消息或整个对话带过去。
            anchor.endOffset <= anchor.startOffset ->
                BranchRejectReason.EMPTY_SELECTION to strings.get(R.string.chat_branch_reject_empty_selection)
            anchor.endOffset > target.content.length ->
                BranchRejectReason.INVALID_SELECTION_RANGE to strings.get(R.string.chat_branch_reject_invalid_range)
            computeExcerptHash(target.content.substring(anchor.startOffset, anchor.endOffset)) != anchor.excerptHash ->
                BranchRejectReason.EXCERPT_HASH_MISMATCH to strings.get(R.string.chat_branch_reject_excerpt_hash_mismatch)
            else -> null
        }
    }

    private fun resolveTargetSessionId(request: SelectionBranchRequest): String = when (request.mode) {
        BranchTargetMode.IN_SESSION_BRANCH -> request.parentSession.sessionId
        BranchTargetMode.NEW_SESSION_FORK -> request.proposedNewSessionId.orEmpty().trim()
    }

    private fun buildAttachmentOwnership(
        messages: List<BranchableMessage>,
        mode: BranchTargetMode,
        includeAttachments: Boolean,
    ): List<BranchAttachmentOwnership> = buildList {
        for (message in messages) {
            for (attachment in message.attachments) {
                val ownership = when {
                    !includeAttachments -> AttachmentOwnershipMode.EXCLUDED_BY_USER
                    !attachment.readable -> AttachmentOwnershipMode.EXCLUDED_REVOKED
                    else -> when (mode) {
                        BranchTargetMode.IN_SESSION_BRANCH -> AttachmentOwnershipMode.SHARED_READ_ONLY_REF
                        BranchTargetMode.NEW_SESSION_FORK -> AttachmentOwnershipMode.COPIED_INDEPENDENT_REF
                    }
                }
                add(
                    BranchAttachmentOwnership(
                        attachmentId = attachment.attachmentId,
                        sourceMessageId = attachment.sourceMessageId,
                        ownership = ownership,
                    ),
                )
            }
        }
    }

    private fun verifyExcerptAgainstText(anchor: MessageSelectionAnchor, currentText: String?): Boolean {
        if (currentText == null || anchor.endOffset > currentText.length) return false
        val currentExcerpt = currentText.substring(anchor.startOffset, anchor.endOffset)
        return computeExcerptHash(currentExcerpt) == anchor.excerptHash
    }
}
