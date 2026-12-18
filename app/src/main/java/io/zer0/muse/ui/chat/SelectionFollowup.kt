package io.zer0.muse.ui.chat

import io.zer0.muse.R

/**
 * H32：选一句追问。
 *
 * 从消息长按菜单进入的原文选择对话框里，用户划出要单独聊的那一句；这里把选区和预填草稿
 * 一起准备好。没有真正选中文字时返回 null，绝不把整条消息或整个对话当成选区。
 */
internal object SelectionFollowup {
    data class Prepared(
        val anchor: MessageSelectionAnchor,
        val excerpt: String,
        val draftText: String,
    )

    data class Check(val allowed: Boolean, val reason: BranchRejectReason? = null, val detail: String? = null)

    /** H32：带结论回原文时，只写回选择的结论，不覆盖已有草稿。 */
    sealed interface ConclusionReturn {
        data class Ready(val draftText: String) : ConclusionReturn
        data class KeepExistingDraft(val existing: String) : ConclusionReturn
        data class Rejected(val reason: BranchRejectReason, val detail: String?) : ConclusionReturn
    }

    /** 用选段当时的节选构造锚点；上游之后编辑原文也不改变原有节选摘要。 */
    fun anchorForExcerpt(
        sessionId: String,
        messageId: String,
        variantGroupId: String?,
        variantIndex: Int,
        startOffset: Int,
        endOffset: Int,
        excerpt: String,
    ): MessageSelectionAnchor? {
        if (sessionId.isBlank() || messageId.isBlank() || excerpt.isBlank()) return null
        if (variantIndex < 0 || startOffset < 0 || endOffset <= startOffset) return null
        return MessageSelectionAnchor(
            sessionId = sessionId,
            messageId = messageId,
            variantGroupId = variantGroupId,
            variantIndex = variantIndex,
            startOffset = startOffset,
            endOffset = endOffset,
            excerptHash = SelectionBranchAndLocatorContract.computeExcerptHash(excerpt),
        )
    }

    /**
     * 在原文里附上选择的结论：已有草稿原样保留，空白结论不写入。
     */
    fun buildConclusionReturn(
        existingDraft: String,
        excerpt: String,
        conclusion: String,
        strings: ChatStrings,
    ): ConclusionReturn {
        if (conclusion.isBlank()) {
            return ConclusionReturn.Rejected(BranchRejectReason.EMPTY_SELECTION, strings.get(R.string.audit05_finish_g_conclusion_empty))
        }
        if (existingDraft.isNotBlank()) return ConclusionReturn.KeepExistingDraft(existingDraft)
        return ConclusionReturn.Ready(buildQuotedContent(excerpt, conclusion))
    }

    /** 子对话里记住的来源：原会话、消息、选段范围与当时的节选。 */
    data class Origin(
        val anchor: MessageSelectionAnchor,
        val excerpt: String,
    )

    /** 编码为单行文本，写入子会话旁的专用旁路文件。 */
    fun encodeOrigin(anchor: MessageSelectionAnchor, excerpt: String): String = listOf(
        "v1",
        anchor.sessionId,
        anchor.messageId,
        anchor.variantGroupId.orEmpty(),
        anchor.variantIndex.toString(),
        anchor.startOffset.toString(),
        anchor.endOffset.toString(),
        anchor.excerptHash,
        excerpt,
    ).joinToString("\u001f")

    fun decodeOrigin(encoded: String?): Origin? {
        if (encoded.isNullOrBlank()) return null
        val parts = encoded.split("\u001f", limit = 9)
        if (parts.size != 9 || parts[0] != "v1") return null
        val excerpt = parts[8]
        val variantIndex = parts[4].toIntOrNull() ?: return null
        val start = parts[5].toIntOrNull() ?: return null
        val end = parts[6].toIntOrNull() ?: return null
        val anchor = anchorForExcerpt(parts[1], parts[2], parts[3].ifEmpty { null }, variantIndex, start, end, excerpt) ?: return null
        if (anchor.excerptHash != parts[7]) return null
        return Origin(anchor, excerpt)
    }

    /** 子对话来源旁路文件：只按会话 id 存一个文件，不改变会话与消息表结构。 */
    fun originFile(dir: java.io.File, childSessionId: String): java.io.File =
        java.io.File(dir, "followup-" + io.zer0.common.Hashing.sha256Hex(childSessionId) + ".txt")

    fun saveOrigin(dir: java.io.File, childSessionId: String, anchor: MessageSelectionAnchor, excerpt: String): Boolean =
        runCatching {
            dir.mkdirs()
            originFile(dir, childSessionId).writeText(encodeOrigin(anchor, excerpt))
        }.isSuccess

    fun readOrigin(dir: java.io.File, childSessionId: String): Origin? =
        runCatching { originFile(dir, childSessionId).takeIf { it.isFile }?.readText() }.getOrNull().let(::decodeOrigin)

    fun prepare(
        sessionId: String,
        messageId: String,
        variantGroupId: String?,
        variantIndex: Int,
        fullText: String,
        startOffset: Int,
        endOffset: Int,
    ): Prepared? {
        if (sessionId.isBlank() || messageId.isBlank()) return null
        if (startOffset < 0 || endOffset > fullText.length || endOffset <= startOffset) return null
        val excerpt = fullText.substring(startOffset, endOffset)
        if (excerpt.isBlank()) return null
        val anchor = SelectionBranchAndLocatorContract.createSelectionAnchor(
            sessionId = sessionId,
            messageId = messageId,
            variantGroupId = variantGroupId,
            variantIndex = variantIndex,
            fullMessageText = fullText,
            startOffset = startOffset,
            endOffset = endOffset,
        )
        return Prepared(anchor = anchor, excerpt = excerpt, draftText = buildQuotedContent(excerpt, ""))
    }

    /**
     * 发起子对话前重新核对会话、消息、权限与回复版本。
     *
     * 上游正文之后被编辑不算失败：子对话沿用选段当时的原文，只认消息是否还在、能否读取、
     * 回复版本是否仍是当时那一版。
     */
    fun revalidate(
        anchor: MessageSelectionAnchor,
        state: AnchorJumpTargetState,
        strings: ChatStrings,
    ): Check {
        if (!state.sessionExists || state.sessionDeleted) {
            return Check(
                false,
                BranchRejectReason.PARENT_SESSION_DELETED,
                strings.get(R.string.chat_branch_reject_parent_deleted),
            )
        }
        if (!state.messageExists || state.messageDeleted) {
            return Check(
                false,
                BranchRejectReason.ANCHOR_MESSAGE_NOT_FOUND,
                strings.get(R.string.chat_branch_reject_anchor_not_found, anchor.messageId),
            )
        }
        val resolution = SelectionBranchAndLocatorContract.verifyAnchorJumpTarget(anchor, state, strings)
        if (!resolution.canOpenTarget) {
            val reason = when (resolution.status) {
                AnchorJumpStatus.PERMISSION_REVOKED -> BranchRejectReason.PERMISSION_REVOKED
                AnchorJumpStatus.SOURCE_DELETED -> BranchRejectReason.ANCHOR_MESSAGE_NOT_FOUND
                else -> BranchRejectReason.PARENT_SESSION_DELETED
            }
            return Check(false, reason, resolution.detail)
        }
        val variantAvailable = state.availableVariantIndices.isEmpty() ||
            anchor.variantIndex in state.availableVariantIndices
        if (!variantAvailable) {
            return Check(
                false,
                BranchRejectReason.VARIANT_MISMATCH,
                strings.get(R.string.chat_branch_reject_variant_mismatch),
            )
        }
        return Check(true)
    }
}
