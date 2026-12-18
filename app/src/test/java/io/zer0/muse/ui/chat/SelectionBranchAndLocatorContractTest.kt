package io.zer0.muse.ui.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SelectionBranchAndLocatorContractTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext<Context>()
    private val strings: ChatStrings get() = ChatStrings { id, args -> context.getString(id, *args) }

    private val sampleParentSession = SessionBranchSnapshot(
        sessionId = "sess_parent",
        title = "架构讨论",
        folderId = "folder_proj",
        workspaceMountId = "ws_repo",
        messages = listOf(
            BranchableMessage(
                messageId = "msg_1",
                variantGroupId = null,
                variantIndex = 0,
                content = "请先分析数据层索引设计。",
                attachments = listOf(
                    MessageAttachmentRef("att_spec", "msg_1", readable = true),
                    MessageAttachmentRef("att_revoked", "msg_1", readable = false),
                ),
            ),
            BranchableMessage(
                messageId = "msg_2",
                variantGroupId = "vg_2",
                variantIndex = 1,
                content = "第一段结论：原件与目录索引应当解耦，避免移动目录后引用失效。",
                attachments = listOf(
                    MessageAttachmentRef("att_diagram", "msg_2", readable = true),
                ),
            ),
            BranchableMessage(
                messageId = "msg_3",
                variantGroupId = null,
                variantIndex = 0,
                content = "后续消息不应被截断分支错误复制。",
            ),
        ),
    )

    @Test
    fun createSelectionAnchorComputesStableExcerptHashAndValidatesOffsets() {
        val text = sampleParentSession.messages[1].content
        val start = text.indexOf("原件与目录索引应当解耦")
        val end = start + "原件与目录索引应当解耦".length

        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "sess_parent",
            messageId = "msg_2",
            variantGroupId = "vg_2",
            variantIndex = 1,
            fullMessageText = text,
            startOffset = start,
            endOffset = end,
        )

        assertEquals("sess_parent", anchor.sessionId)
        assertEquals("msg_2", anchor.messageId)
        assertEquals("vg_2", anchor.variantGroupId)
        assertEquals(1, anchor.variantIndex)
        assertEquals(start, anchor.startOffset)
        assertEquals(end, anchor.endOffset)
        assertEquals(SelectionBranchAndLocatorContract.computeExcerptHash("原件与目录索引应当解耦"), anchor.excerptHash)
    }

    @Test(expected = IllegalArgumentException::class)
    fun createSelectionAnchorRejectsOutOfBoundsOffsets() {
        SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "sess_parent",
            messageId = "msg_1",
            variantGroupId = null,
            variantIndex = 0,
            fullMessageText = "短文本",
            startOffset = 0,
            endOffset = 99,
        )
    }

    @Test
    fun planBranchInSessionCopiesExactScopeAndSharesReadableAttachments() {
        val msg2 = sampleParentSession.messages[1]
        val start = msg2.content.indexOf("原件与目录索引")
        val end = start + "原件与目录索引".length
        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "sess_parent",
            messageId = "msg_2",
            variantGroupId = "vg_2",
            variantIndex = 1,
            fullMessageText = msg2.content,
            startOffset = start,
            endOffset = end,
        )

        val result = SelectionBranchAndLocatorContract.planBranchFromSelection(
            SelectionBranchRequest(
                anchor = anchor,
                mode = BranchTargetMode.IN_SESSION_BRANCH,
                parentSession = sampleParentSession,
                includeAttachments = true,
                decision = BranchDecision.CONFIRM,
            ),
            strings = strings,
        )

        check(result is BranchPlanResult.Planned) { "Expected Planned, got $result" }
        val plan = result.plan
        assertEquals(BranchTargetMode.IN_SESSION_BRANCH, plan.mode)
        assertEquals("sess_parent", plan.targetSessionId)
        assertEquals(listOf("msg_1", "msg_2"), plan.copiedScope.includedMessageIds)
        assertEquals("原件与目录索引", plan.copiedScope.selectedExcerpt)
        assertTrue(plan.parentHistoryPreserved)

        val ownershipById = plan.attachmentOwnership.associateBy { it.attachmentId }
        assertEquals(AttachmentOwnershipMode.SHARED_READ_ONLY_REF, ownershipById["att_spec"]?.ownership)
        assertEquals(AttachmentOwnershipMode.EXCLUDED_REVOKED, ownershipById["att_revoked"]?.ownership)
        assertEquals(AttachmentOwnershipMode.SHARED_READ_ONLY_REF, ownershipById["att_diagram"]?.ownership)
    }

    @Test
    fun planBranchNewSessionForkCopiesIndependentAttachmentsAndLinksBackToVariant() {
        val msg2 = sampleParentSession.messages[1]
        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "sess_parent",
            messageId = "msg_2",
            variantGroupId = "vg_2",
            variantIndex = 1,
            fullMessageText = msg2.content,
            startOffset = 0,
            endOffset = 5,
        )

        val result = SelectionBranchAndLocatorContract.planBranchFromSelection(
            SelectionBranchRequest(
                anchor = anchor,
                mode = BranchTargetMode.NEW_SESSION_FORK,
                parentSession = sampleParentSession,
                proposedNewSessionId = "sess_fork_42",
                includeAttachments = true,
                decision = BranchDecision.CONFIRM,
            ),
            strings = strings,
        )

        check(result is BranchPlanResult.Planned) { "Expected Planned, got $result" }
        val plan = result.plan
        assertEquals("sess_fork_42", plan.targetSessionId)
        assertEquals("folder_proj", plan.inheritedFolderId)
        assertEquals("ws_repo", plan.inheritedWorkspaceMountId)
        assertEquals("sess_parent", plan.backLink.sourceSessionId)
        assertEquals("msg_2", plan.backLink.sourceMessageId)
        assertEquals("vg_2", plan.backLink.sourceVariantGroupId)
        assertEquals(1, plan.backLink.sourceVariantIndex)
        assertEquals(2, plan.backLink.copiedMessageCount)

        val ownershipById = plan.attachmentOwnership.associateBy { it.attachmentId }
        assertEquals(AttachmentOwnershipMode.COPIED_INDEPENDENT_REF, ownershipById["att_spec"]?.ownership)
        assertEquals(AttachmentOwnershipMode.EXCLUDED_REVOKED, ownershipById["att_revoked"]?.ownership)
        assertEquals(AttachmentOwnershipMode.COPIED_INDEPENDENT_REF, ownershipById["att_diagram"]?.ownership)
    }

    @Test
    fun planBranchCancelProducesZeroGhostSessionsAndPreservesParent() {
        val msg2 = sampleParentSession.messages[1]
        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "sess_parent",
            messageId = "msg_2",
            variantGroupId = "vg_2",
            variantIndex = 1,
            fullMessageText = msg2.content,
            startOffset = 0,
            endOffset = 4,
        )

        val cancelled = SelectionBranchAndLocatorContract.planBranchFromSelection(
            SelectionBranchRequest(
                anchor = anchor,
                mode = BranchTargetMode.NEW_SESSION_FORK,
                parentSession = sampleParentSession,
                proposedNewSessionId = "sess_should_not_exist",
                decision = BranchDecision.CANCEL,
            ),
            strings = strings,
        )

        check(cancelled is BranchPlanResult.Cancelled) { "Expected Cancelled, got $cancelled" }
        assertEquals("sess_parent", cancelled.parentSessionId)
        assertNull(cancelled.createdSessionId)
        assertTrue(cancelled.parentHistoryPreserved)

        val planned = SelectionBranchAndLocatorContract.planBranchFromSelection(
            SelectionBranchRequest(
                anchor = anchor,
                mode = BranchTargetMode.NEW_SESSION_FORK,
                parentSession = sampleParentSession,
                proposedNewSessionId = "sess_draft",
                includeAttachments = false,
                decision = BranchDecision.CONFIRM,
            ),
            strings = strings,
        )
        check(planned is BranchPlanResult.Planned) { "Expected Planned, got $planned" }
        assertTrue(planned.plan.attachmentOwnership.all { it.ownership == AttachmentOwnershipMode.EXCLUDED_BY_USER })

        val draftCancelled = SelectionBranchAndLocatorContract.cancelBranchPlan(planned.plan)
        assertNull(draftCancelled.createdSessionId)
        assertTrue(draftCancelled.parentHistoryPreserved)
    }

    @Test
    fun planBranchRejectsVariantMismatchAndDeletedParentAndMissingNewId() {
        val msg2 = sampleParentSession.messages[1]
        val wrongVariantAnchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "sess_parent",
            messageId = "msg_2",
            variantGroupId = "vg_2",
            variantIndex = 0,
            fullMessageText = msg2.content,
            startOffset = 0,
            endOffset = 4,
        )

        val variantRejected = SelectionBranchAndLocatorContract.planBranchFromSelection(
            SelectionBranchRequest(
                anchor = wrongVariantAnchor,
                mode = BranchTargetMode.IN_SESSION_BRANCH,
                parentSession = sampleParentSession,
            ),
            strings = strings,
        )
        check(variantRejected is BranchPlanResult.Rejected) { "Expected Rejected, got $variantRejected" }
        assertEquals(BranchRejectReason.VARIANT_MISMATCH, variantRejected.reason)
        assertEquals(context.getString(R.string.chat_branch_reject_variant_mismatch), variantRejected.detail)

        val validAnchor = wrongVariantAnchor.copy(variantIndex = 1)
        val deletedRejected = SelectionBranchAndLocatorContract.planBranchFromSelection(
            SelectionBranchRequest(
                anchor = validAnchor,
                mode = BranchTargetMode.IN_SESSION_BRANCH,
                parentSession = sampleParentSession.copy(isDeleted = true),
            ),
            strings = strings,
        )
        check(deletedRejected is BranchPlanResult.Rejected) { "Expected Rejected, got $deletedRejected" }
        assertEquals(BranchRejectReason.PARENT_SESSION_DELETED, deletedRejected.reason)
        assertEquals(context.getString(R.string.chat_branch_reject_parent_deleted), deletedRejected.detail)

        val missingIdRejected = SelectionBranchAndLocatorContract.planBranchFromSelection(
            SelectionBranchRequest(
                anchor = validAnchor,
                mode = BranchTargetMode.NEW_SESSION_FORK,
                parentSession = sampleParentSession,
                proposedNewSessionId = "   ",
            ),
            strings = strings,
        )
        check(missingIdRejected is BranchPlanResult.Rejected) { "Expected Rejected, got $missingIdRejected" }
        assertEquals(BranchRejectReason.MISSING_NEW_SESSION_ID, missingIdRejected.reason)
        assertEquals(context.getString(R.string.chat_branch_reject_missing_new_session), missingIdRejected.detail)
    }

    @Test
    fun verifyAnchorJumpTargetDistinguishesReachableMovedDeletedAndRevoked() {
        val msg2 = sampleParentSession.messages[1]
        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "sess_parent",
            messageId = "msg_2",
            variantGroupId = "vg_2",
            variantIndex = 1,
            fullMessageText = msg2.content,
            startOffset = 0,
            endOffset = 6,
        )

        val reachable = SelectionBranchAndLocatorContract.verifyAnchorJumpTarget(
            anchor = anchor,
            state = AnchorJumpTargetState(
                sessionExists = true,
                messageExists = true,
                hasReadPermission = true,
                expectedFolderId = "folder_proj",
                currentFolderId = "folder_proj",
                availableVariantIndices = setOf(0, 1),
                currentMessageText = msg2.content,
                currentPageIndex = 2,
            ),
            strings = strings,
        )
        assertEquals(AnchorJumpStatus.REACHABLE, reachable.status)
        assertTrue(reachable.canOpenTarget)
        assertTrue(reachable.excerptVerified)
        assertEquals(2, reachable.resolvedLocation?.pageIndex)
        assertEquals(context.getString(R.string.chat_anchor_jump_detail_reachable), reachable.detail)

        val moved = SelectionBranchAndLocatorContract.verifyAnchorJumpTarget(
            anchor = anchor,
            state = AnchorJumpTargetState(
                sessionExists = true,
                messageExists = true,
                hasReadPermission = true,
                expectedFolderId = "folder_proj",
                currentFolderId = "folder_archive",
                availableVariantIndices = setOf(0, 1),
                currentMessageText = msg2.content,
            ),
            strings = strings,
        )
        assertEquals(AnchorJumpStatus.LOCATION_MOVED, moved.status)
        assertTrue(moved.canOpenTarget)
        assertEquals("folder_archive", moved.resolvedLocation?.folderId)
        assertEquals(context.getString(R.string.chat_anchor_jump_detail_moved), moved.detail)

        val deleted = SelectionBranchAndLocatorContract.verifyAnchorJumpTarget(
            anchor = anchor,
            state = AnchorJumpTargetState(
                sessionExists = true,
                messageExists = true,
                messageDeleted = true,
                hasReadPermission = false,
                expectedFolderId = "folder_proj",
                currentFolderId = "folder_archive",
            ),
            strings = strings,
        )
        assertEquals(AnchorJumpStatus.SOURCE_DELETED, deleted.status)
        assertFalse(deleted.canOpenTarget)
        assertNull(deleted.resolvedLocation)
        assertEquals(context.getString(R.string.chat_anchor_jump_detail_deleted), deleted.detail)

        val revoked = SelectionBranchAndLocatorContract.verifyAnchorJumpTarget(
            anchor = anchor,
            state = AnchorJumpTargetState(
                sessionExists = true,
                messageExists = true,
                hasReadPermission = false,
                expectedFolderId = "folder_proj",
                currentFolderId = "folder_secret",
            ),
            strings = strings,
        )
        assertEquals(AnchorJumpStatus.PERMISSION_REVOKED, revoked.status)
        assertFalse(revoked.canOpenTarget)
        assertNull(revoked.resolvedLocation)
        assertEquals(context.getString(R.string.chat_anchor_jump_detail_permission_revoked), revoked.detail)
    }

    @Test
    fun folderWorkspaceInheritanceAndUndoableFolderMovePlanWorkConsistently() {
        val folderA = SessionFolderConfig("f_a", "项目A", boundWorkspaceId = "ws_a", boundWorkspaceLabel = "工作区A")
        val folderB = SessionFolderConfig("f_b", "项目B", boundWorkspaceId = "ws_b", boundWorkspaceLabel = "工作区B")
        val folderUnbound = SessionFolderConfig("f_c", "随手记", boundWorkspaceId = null)

        val inherited = SelectionBranchAndLocatorContract.resolveFolderWorkspaceInheritance(folderA, null, strings)
        assertEquals("ws_a", inherited.effectiveWorkspaceId)
        assertTrue(inherited.isInherited)
        assertEquals("f_a", inherited.inheritedFromFolderId)
        assertEquals(context.getString(R.string.chat_workspace_scope_inherited, "工作区A"), inherited.scopeLabel)

        val explicitOverride = SelectionBranchAndLocatorContract.resolveFolderWorkspaceInheritance(folderA, "ws_custom", strings)
        assertEquals("ws_custom", explicitOverride.effectiveWorkspaceId)
        assertFalse(explicitOverride.isInherited)
        assertEquals(context.getString(R.string.chat_workspace_scope_session), explicitOverride.scopeLabel)

        val unbound = SelectionBranchAndLocatorContract.resolveFolderWorkspaceInheritance(folderUnbound, null, strings)
        assertEquals(context.getString(R.string.chat_workspace_scope_none), unbound.scopeLabel)

        val ref = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "sess_1",
            messageId = "m_1",
            variantGroupId = null,
            variantIndex = 0,
            fullMessageText = "测试正文",
            startOffset = 0,
            endOffset = 2,
        )

        val movePlan = SelectionBranchAndLocatorContract.planFolderMove(
            sessionId = "sess_1",
            fromFolder = folderA,
            toFolder = folderB,
            currentSessionWorkspaceId = "ws_a",
            inheritedFromSourceFolder = true,
            activeReferences = listOf(ref),
        )
        assertEquals("ws_b", movePlan.resultingWorkspaceId)
        assertEquals(FolderWorkspaceChangeKind.INHERITED_TARGET_WORKSPACE, movePlan.workspaceChangeKind)
        assertEquals(1, movePlan.preservedReferenceCount)

        val reverted = SelectionBranchAndLocatorContract.undoFolderMove(movePlan)
        assertEquals("f_a", reverted.restoredFolderId)
        assertEquals("ws_a", reverted.restoredWorkspaceId)
        assertTrue(reverted.restoredInheritedFlag)

        val detachPlan = SelectionBranchAndLocatorContract.planFolderMove(
            sessionId = "sess_1",
            fromFolder = folderA,
            toFolder = folderUnbound,
            currentSessionWorkspaceId = "ws_a",
            inheritedFromSourceFolder = true,
        )
        assertNull(detachPlan.resultingWorkspaceId)
        assertEquals(FolderWorkspaceChangeKind.DETACHED_SOURCE_WORKSPACE, detachPlan.workspaceChangeKind)

        val explicitKeptPlan = SelectionBranchAndLocatorContract.planFolderMove(
            sessionId = "sess_1",
            fromFolder = folderA,
            toFolder = folderB,
            currentSessionWorkspaceId = "ws_custom",
            inheritedFromSourceFolder = false,
        )
        assertEquals("ws_custom", explicitKeptPlan.resultingWorkspaceId)
        assertEquals(FolderWorkspaceChangeKind.KEPT_EXPLICIT_SESSION_WORKSPACE, explicitKeptPlan.workspaceChangeKind)
    }

    @Test
    fun summarizeGlobalSearchPreservesSucceededHitsOnPartialSourceFailure() {
        val titleHit = SearchHit(
            sourceId = "src_conv_title",
            sourceKind = SearchSourceKind.CONVERSATION_TITLE,
            itemId = "sess_1",
            title = "合同复核",
            snippet = "合同复核",
            matchedField = SearchMatchedField.TITLE,
        )
        val kbHit = SearchHit(
            sourceId = "src_kb",
            sourceKind = SearchSourceKind.KNOWLEDGE_BASE,
            itemId = "doc_9",
            title = "合同条款.pdf",
            snippet = "第 3 条：交付标准",
            matchedField = SearchMatchedField.FILE_CONTENT,
            locationPath = "kb://doc_9",
        )

        val summary = SelectionBranchAndLocatorContract.summarizeGlobalSearch(
            query = "合同",
            outcomes = listOf(
                SearchSourceOutcome.Succeeded(
                    sourceId = "src_conv_title",
                    sourceKind = SearchSourceKind.CONVERSATION_TITLE,
                    label = "对话标题",
                    hits = listOf(titleHit),
                ),
                SearchSourceOutcome.Succeeded(
                    sourceId = "src_kb",
                    sourceKind = SearchSourceKind.KNOWLEDGE_BASE,
                    label = "知识库",
                    hits = listOf(kbHit),
                    truncated = true,
                    continuationCursor = "cursor_page_2",
                ),
                SearchSourceOutcome.Failed(
                    sourceId = "src_ws",
                    sourceKind = SearchSourceKind.WORKSPACE_FILES,
                    label = "工作区目录",
                    reason = SearchSourceFailureReason.PERMISSION_REVOKED,
                    message = "目录授权已撤销，未纳入本次结果",
                ),
            ),
        )

        assertTrue(summary.isPartialFailure)
        assertFalse(summary.allFailed)
        assertTrue(summary.hasTruncatedSources)
        assertEquals(2, summary.hits.size)
        assertEquals(2, summary.succeededSources.size)
        assertEquals(1, summary.failedSources.size)
        assertEquals(SearchSourceFailureReason.PERMISSION_REVOKED, summary.failedSources[0].reason)
        assertNotNull(summary.succeededSources[1].continuationCursor)
    }

    @Test
    fun buildSessionIdCopyPayloadReturnsCleanIdOnlyAndHandlesUnavailableStates() {
        val ready = SelectionBranchAndLocatorContract.buildSessionIdCopyPayload(
            sessionId = "  sess_local_9981  ",
            isPersisted = true,
            isDeleted = false,
            strings = strings,
        )
        check(ready is SessionIdCopyResult.Ready) { "Expected Ready, got $ready" }
        assertEquals("sess_local_9981", ready.clipboardPayload)

        val unsaved = SelectionBranchAndLocatorContract.buildSessionIdCopyPayload(
            sessionId = "sess_temp",
            isPersisted = false,
            strings = strings,
        )
        check(unsaved is SessionIdCopyResult.Unavailable) { "Expected Unavailable, got $unsaved" }
        assertEquals(SessionIdUnavailableReason.UNSAVED_DRAFT, unsaved.reason)
        assertEquals(context.getString(R.string.chat_session_id_copy_unsaved), unsaved.detail)

        val deleted = SelectionBranchAndLocatorContract.buildSessionIdCopyPayload(
            sessionId = "sess_old",
            isPersisted = true,
            isDeleted = true,
            strings = strings,
        )
        check(deleted is SessionIdCopyResult.Unavailable) { "Expected Unavailable, got $deleted" }
        assertEquals(SessionIdUnavailableReason.SESSION_DELETED, deleted.reason)
        assertEquals(context.getString(R.string.chat_session_id_copy_deleted), deleted.detail)

        val malformed = SelectionBranchAndLocatorContract.buildSessionIdCopyPayload(
            sessionId = "sess_1\n附加文本",
            isPersisted = true,
            strings = strings,
        )
        check(malformed is SessionIdCopyResult.Unavailable) { "Expected Unavailable, got $malformed" }
        assertEquals(SessionIdUnavailableReason.INVALID_FORMAT, malformed.reason)
        assertEquals(context.getString(R.string.chat_session_id_copy_invalid), malformed.detail)
    }
}
