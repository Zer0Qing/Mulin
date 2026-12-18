package io.zer0.muse.ui.chat

import io.zer0.muse.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectionFollowupTest {
    private val strings = ChatStrings { id, args ->
        when (id) {
            R.string.chat_branch_reject_anchor_not_found -> "未在父会话中找到锚点消息: ${args.firstOrNull()}"
            R.string.chat_branch_reject_variant_mismatch -> "锚点指向的回复版本与当前消息版本不一致"
            R.string.chat_anchor_jump_detail_permission_revoked -> "权限已撤销"
            R.string.chat_anchor_jump_detail_deleted -> "已删除"
            R.string.chat_anchor_jump_detail_reachable -> "可达"
            R.string.chat_anchor_jump_detail_moved -> "已移动"
            R.string.chat_anchor_jump_detail_variant_changed -> "版本已变"
            R.string.audit05_finish_g_conclusion_empty -> "先写下结论"
            else -> id.toString()
        }
    }

    @Test
    fun `conclusion return quotes only the original excerpt and keeps an existing draft`() {
        val excerpt = "第一句话。"
        val ready = SelectionFollowup.buildConclusionReturn("", excerpt, "  结论  ", strings)
        assertTrue(ready is SelectionFollowup.ConclusionReturn.Ready)
        assertEquals("> 第一句话。\n\n结论", (ready as SelectionFollowup.ConclusionReturn.Ready).draftText)

        val kept = SelectionFollowup.buildConclusionReturn("用户正在写的草稿", excerpt, "结论", strings)
        assertEquals(SelectionFollowup.ConclusionReturn.KeepExistingDraft("用户正在写的草稿"), kept)

        val blank = SelectionFollowup.buildConclusionReturn("", excerpt, "   ", strings)
        assertTrue(blank is SelectionFollowup.ConclusionReturn.Rejected)
    }

    @Test
    fun `followup origin round trips and keeps the original excerpt after the source is edited`() {
        val original = "第一句话。\n第二句话。"
        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "s1", messageId = "m1", variantGroupId = "vg", variantIndex = 1,
            fullMessageText = original, startOffset = 0, endOffset = 5,
        )
        val encoded = SelectionFollowup.encodeOrigin(anchor, "第一句话。")
        val decoded = SelectionFollowup.decodeOrigin(encoded)
        requireNotNull(decoded)
        assertEquals(anchor, decoded.anchor)
        assertEquals("第一句话。", decoded.excerpt)
        assertNull(SelectionFollowup.decodeOrigin(null))
        assertNull(SelectionFollowup.decodeOrigin(encoded.replace("第一句话。", "改过的句子")))

        val edited = AnchorJumpTargetState(
            sessionExists = true, messageExists = true, hasReadPermission = true,
            currentMessageText = "完全换过的正文。",
        )
        assertTrue(SelectionFollowup.revalidate(decoded.anchor, edited, strings).allowed)
        assertEquals("第一句话。", decoded.excerpt)
    }

    @Test
    fun `empty selection never starts a follow-up`() {
        val text = "第一句话。第二句话。"
        assertNull(SelectionFollowup.prepare("s1", "m1", null, 0, text, 2, 2))
        assertNull(SelectionFollowup.prepare("s1", "m1", null, 0, text, 0, 0))
        assertNull(SelectionFollowup.prepare("s1", "m1", null, 0, text, 5, 99))
        assertNull(SelectionFollowup.prepare("", "m1", null, 0, text, 0, 3))
    }

    @Test
    fun `selected sentence carries its anchor and quoted draft`() {
        val text = "第一句话。第二句话。"
        val prepared = SelectionFollowup.prepare("s1", "m1", "vg", 1, text, 0, 5)
        requireNotNull(prepared)
        assertEquals("第一句话。", prepared.excerpt)
        assertEquals("> 第一句话。\n\n", prepared.draftText)
        assertEquals(SelectionBranchAndLocatorContract.computeExcerptHash("第一句话。"), prepared.anchor.excerptHash)
        assertEquals("vg", prepared.anchor.variantGroupId)
        assertEquals(1, prepared.anchor.variantIndex)
    }

    @Test
    fun `revalidation rejects deleted message revoked permission and changed variant`() {
        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "s1", messageId = "m1", variantGroupId = "vg", variantIndex = 1,
            fullMessageText = "第一句话。第二句话。", startOffset = 0, endOffset = 5,
        )
        val base = AnchorJumpTargetState(
            sessionExists = true, messageExists = true, hasReadPermission = true,
            availableVariantIndices = setOf(1), currentMessageText = "第一句话。第二句话。",
        )
        assertTrue(SelectionFollowup.revalidate(anchor, base, strings).allowed)

        assertFalse(
            SelectionFollowup.revalidate(anchor, base.copy(messageExists = false), strings).allowed,
        )
        val revoked = SelectionFollowup.revalidate(anchor, base.copy(hasReadPermission = false), strings)
        assertFalse(revoked.allowed)
        assertEquals(BranchRejectReason.PERMISSION_REVOKED, revoked.reason)

        val variantChanged = SelectionFollowup.revalidate(anchor, base.copy(availableVariantIndices = setOf(0)), strings)
        assertFalse(variantChanged.allowed)
        assertEquals(BranchRejectReason.VARIANT_MISMATCH, variantChanged.reason)
    }

    @Test
    fun `upstream edit keeps the original excerpt and anchor`() {
        val original = "第一句话。第二句话。"
        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "s1", messageId = "m1", variantGroupId = null, variantIndex = 0,
            fullMessageText = original, startOffset = 0, endOffset = 5,
        )
        val edited = AnchorJumpTargetState(
            sessionExists = true, messageExists = true, hasReadPermission = true,
            currentMessageText = "完全换过的正文。",
        )
        val check = SelectionFollowup.revalidate(anchor, edited, strings)
        assertTrue(check.allowed)
        // 锚点与节选仍指向当初选中的那一句，不因上游编辑而变。
        assertEquals(SelectionBranchAndLocatorContract.computeExcerptHash("第一句话。"), anchor.excerptHash)
        assertEquals("第一句话。", original.substring(anchor.startOffset, anchor.endOffset))
    }

    @Test
    fun `deleted session is rejected as parent deleted`() {
        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = "s1", messageId = "m1", variantGroupId = null, variantIndex = 0,
            fullMessageText = "第一句话。", startOffset = 0, endOffset = 5,
        )
        val state = AnchorJumpTargetState(
            sessionExists = false, messageExists = true, hasReadPermission = true,
            currentMessageText = "第一句话。",
        )
        val check = SelectionFollowup.revalidate(anchor, state, strings)
        assertFalse(check.allowed)
        assertEquals(BranchRejectReason.PARENT_SESSION_DELETED, check.reason)
    }
}
