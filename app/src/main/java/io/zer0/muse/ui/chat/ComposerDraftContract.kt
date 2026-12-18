package io.zer0.muse.ui.chat

import androidx.annotation.StringRes
import io.zer0.ai.core.Model
import io.zer0.muse.R

/** 业务层无法直接访问 Context 时注入的字符串资源解析器。 */
class ChatStrings(private val resolve: (Int, Array<out Any>) -> String) {
    fun get(@StringRes resId: Int, vararg args: Any): String = resolve(resId, arrayOf(*args))
}

/**
 * 草稿隔离键：以 `(assistantId, sessionId)` 联合定位，避免同助手多会话或跨助手切换时发生草稿串话。
 */
data class ComposerDraftKey(
    val assistantId: String,
    val sessionId: String,
) {
    init {
        require(assistantId.isNotBlank()) { "assistantId must not be blank" }
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
    }
}

/**
 * 附件留存范围，用于隔离闲聊/短会话临时附件与可检索资料。
 *
 * 默认值为 [THIS_TURN_ONLY]，确保未显式授权后续使用的附件绝不进入记忆检索索引。
 */
enum class AttachmentRetentionScope {
    THIS_TURN_ONLY,
    SEARCHABLE_LATER,
    ;

    val isEligibleForMemoryIndexing: Boolean
        get() = this == SEARCHABLE_LATER
}

/** 输入区附件媒体类别。 */
enum class ComposerMediaKind {
    IMAGE,
    VIDEO,
    AUDIO,
    DOCUMENT,
}

/** 草稿中的单个有序附件条目。 */
data class DraftAttachmentEntry(
    val id: String,
    val displayName: String,
    val kind: ComposerMediaKind,
    val mimeType: String,
    val sizeBytes: Long,
    val orderIndex: Int,
    val retentionScope: AttachmentRetentionScope = AttachmentRetentionScope.THIS_TURN_ONLY,
    val editedCopyUri: String? = null,
    val corrupted: Boolean = false,
    /** 私密附件：禁外发，禁止交给辅助视觉模型处理。 */
    val privateOnly: Boolean = false,
)

/** 草稿引用的原消息摘要。 */
data class QuotedMessageDraft(
    val messageId: String,
    val previewText: String,
)

/** 语音草稿状态。 */
data class VoiceDraftState(
    val transcript: String,
    val durationMs: Long,
    val audioRef: String? = null,
) {
    val hasContent: Boolean
        get() = transcript.isNotBlank() || !audioRef.isNullOrBlank()
}

/** 通过系统目录授权选入的文件夹可读摘要。 */
data class FolderGrantSummary(
    val treeUri: String,
    val displayName: String,
    val readableFileCount: Int,
    val totalBytes: Long,
    val truncatedByLimit: Boolean = false,
)

/**
 * 单个会话的完整草稿快照，包含正文、引用消息、有序附件、语音草稿和目录授权摘要。
 */
data class ScopedComposerDraft(
    val key: ComposerDraftKey,
    val text: String = "",
    val quotedMessage: QuotedMessageDraft? = null,
    val attachments: List<DraftAttachmentEntry> = emptyList(),
    val voiceDraft: VoiceDraftState? = null,
    val folderGrants: List<FolderGrantSummary> = emptyList(),
) {
    val orderedAttachments: List<DraftAttachmentEntry>
        get() = attachments.sortedBy(DraftAttachmentEntry::orderIndex)

    val isEmpty: Boolean
        get() = text.isBlank() &&
            quotedMessage == null &&
            attachments.isEmpty() &&
            (voiceDraft == null || !voiceDraft.hasContent) &&
            folderGrants.isEmpty()

    /** 返回允许进入后续记忆检索的附件列表；未授权或损坏附件始终排除。 */
    fun memorySearchableAttachments(): List<DraftAttachmentEntry> = orderedAttachments.filter { attachment ->
        attachment.retentionScope.isEligibleForMemoryIndexing && !attachment.corrupted
    }

    /** 确认图片裁切/标注副本后替换草稿中的缩略图来源，不改动原图及其他附件顺序。 */
    fun withReplacedAttachmentCopy(attachmentId: String, copyUri: String): ScopedComposerDraft {
        if (copyUri.isBlank()) return this
        return copy(
            attachments = attachments.map { item ->
                if (item.id == attachmentId) item.copy(editedCopyUri = copyUri, corrupted = false) else item
            },
        )
    }

    /** 移除损坏或取消的附件并保持正文、引用与其他附件完好。 */
    fun withoutAttachment(attachmentId: String): ScopedComposerDraft = copy(
        attachments = attachments.filterNot { it.id == attachmentId },
    )

    /** 会话列表展示用的草稿摘要，明确区分文字草稿与待发送附件。 */
    fun summaryLabel(strings: ChatStrings): String {
        if (isEmpty) return ""
        val parts = mutableListOf<String>()
        if (text.isNotBlank()) {
            parts.add(text.trim())
        }
        if (attachments.isNotEmpty()) {
            parts.add(strings.get(R.string.chat_draft_summary_attachments, attachments.size))
        }
        if (folderGrants.isNotEmpty()) {
            val totalFiles = folderGrants.sumOf(FolderGrantSummary::readableFileCount)
            parts.add(strings.get(R.string.chat_draft_summary_folders, folderGrants.size, totalFiles))
        }
        if (voiceDraft != null && voiceDraft.hasContent) {
            parts.add(strings.get(R.string.chat_draft_summary_voice))
        }
        if (quotedMessage != null) {
            parts.add(strings.get(R.string.chat_draft_summary_quoted))
        }
        return parts.joinToString(" ")
    }
}

/**
 * 内存态隔离草稿仓库，严格按 `(assistantId, sessionId)` 分桶存取，杜绝跨会话或跨助手污染。
 */
class ScopedComposerDraftStore {
    private val drafts = LinkedHashMap<ComposerDraftKey, ScopedComposerDraft>()

    fun get(key: ComposerDraftKey): ScopedComposerDraft = drafts[key] ?: ScopedComposerDraft(key = key)

    fun save(draft: ScopedComposerDraft) {
        if (draft.isEmpty) {
            drafts.remove(draft.key)
        } else {
            drafts[draft.key] = draft.copy(
                attachments = draft.orderedAttachments,
                folderGrants = draft.folderGrants.toList(),
            )
        }
    }

    fun update(
        key: ComposerDraftKey,
        transform: (ScopedComposerDraft) -> ScopedComposerDraft,
    ): ScopedComposerDraft {
        val updated = transform(get(key)).copy(key = key)
        save(updated)
        return get(key)
    }

    fun clear(key: ComposerDraftKey) {
        drafts.remove(key)
    }

    fun listActiveDraftsForAssistant(assistantId: String): List<ScopedComposerDraft> =
        drafts.values.filter { it.key.assistantId == assistantId }

    fun allActiveDrafts(): Map<ComposerDraftKey, ScopedComposerDraft> = drafts.toMap()
}

/** 物理键盘回车判定上下文。 */
data class EnterKeyContext(
    val isComposingIme: Boolean,
    val isShiftPressed: Boolean,
    val isCtrlOrMetaPressed: Boolean = false,
    val enterSendsMessage: Boolean,
    val isStreaming: Boolean,
    val hasSendableContent: Boolean,
    val isPhysicalKeyboard: Boolean = true,
)

/** 回车键解析动作。 */
enum class EnterKeyAction {
    PASS_TO_IME,
    INSERT_NEWLINE,
    SEND_MESSAGE,
    BLOCKED_WHILE_STREAMING,
    NO_OP,
}

/**
 * 解析物理键盘 Enter 行为：
 * 1. 输入法处于候选合成态时始终放行给 IME，避免误拦截中文/日文/韩文候选确认。
 * 2. Shift+Enter 始终换行。
 * 3. 开启「回车发送」或按下 Ctrl/Meta+Enter 时触发发送；若正在流式生成则拦截，防止误重发。
 */
fun resolveEnterKeyAction(context: EnterKeyContext): EnterKeyAction {
    if (context.isComposingIme) {
        return EnterKeyAction.PASS_TO_IME
    }
    if (context.isShiftPressed) {
        return EnterKeyAction.INSERT_NEWLINE
    }
    val requestsSend = (context.isPhysicalKeyboard && context.enterSendsMessage) || context.isCtrlOrMetaPressed
    if (!requestsSend) {
        return EnterKeyAction.INSERT_NEWLINE
    }
    if (context.isStreaming) {
        return EnterKeyAction.BLOCKED_WHILE_STREAMING
    }
    if (!context.hasSendableContent) {
        return EnterKeyAction.NO_OP
    }
    return EnterKeyAction.SEND_MESSAGE
}

/** 当前模型的多模态输入能力摘要。 */
data class ModelMediaCapabilities(
    val supportsImageInput: Boolean,
    val supportsVideoInput: Boolean,
    val supportsAudioInput: Boolean,
    val supportsDocumentTextFallback: Boolean = true,
) {
    companion object {
        fun fromModel(model: Model): ModelMediaCapabilities = ModelMediaCapabilities(
            supportsImageInput = model.supportsVisionInput(),
            supportsVideoInput = "video" in model.inputModalities,
            supportsAudioInput = "audio" in model.inputModalities,
            supportsDocumentTextFallback = true,
        )
    }
}

/** 附件在本次发送中的实际投递方式。 */
enum class AttachmentDeliveryMode {
    DIRECT_MULTIMODAL,
    DOCUMENT_TEXT_EXTRACTED,
    TEXT_ONLY_OMITTED,
    BLOCKED_CORRUPTED,
}

/** 单条附件的发送前兼容性结果。 */
data class AttachmentCompatibilityItem(
    val attachmentId: String,
    val displayName: String,
    val kind: ComposerMediaKind,
    val supported: Boolean,
    val deliveryMode: AttachmentDeliveryMode,
    val retentionScope: AttachmentRetentionScope,
    val notice: String?,
)

/** 整体草稿附件兼容性报告。 */
data class AttachmentCompatibilityReport(
    val items: List<AttachmentCompatibilityItem>,
    val allSupported: Boolean,
    val preservesTextDraft: Boolean,
    val actualRequestModeLabel: String,
    val memoryIndexableAttachmentIds: List<String>,
)

/**
 * 发送前评估草稿附件与当前模型的多模态兼容性。
 *
 * 无论模型是否支持图片/视频/音频，文字草稿都保持完整；
 * 同时明确输出实际请求采用的输入模式与允许进入记忆检索的附件 ID 列表。
 */
fun checkAttachmentCompatibility(
    draft: ScopedComposerDraft,
    capabilities: ModelMediaCapabilities,
    strings: ChatStrings,
): AttachmentCompatibilityReport {
    val items = draft.orderedAttachments.map { attachment ->
        if (attachment.corrupted) {
            AttachmentCompatibilityItem(
                attachmentId = attachment.id,
                displayName = attachment.displayName,
                kind = attachment.kind,
                supported = false,
                deliveryMode = AttachmentDeliveryMode.BLOCKED_CORRUPTED,
                retentionScope = attachment.retentionScope,
                notice = strings.get(R.string.chat_attachment_compat_corrupted),
            )
        } else {
            when (attachment.kind) {
                ComposerMediaKind.IMAGE -> if (capabilities.supportsImageInput) {
                    AttachmentCompatibilityItem(
                        attachmentId = attachment.id,
                        displayName = attachment.displayName,
                        kind = attachment.kind,
                        supported = true,
                        deliveryMode = AttachmentDeliveryMode.DIRECT_MULTIMODAL,
                        retentionScope = attachment.retentionScope,
                        notice = null,
                    )
                } else {
                    AttachmentCompatibilityItem(
                        attachmentId = attachment.id,
                        displayName = attachment.displayName,
                        kind = attachment.kind,
                        supported = false,
                        deliveryMode = AttachmentDeliveryMode.TEXT_ONLY_OMITTED,
                        retentionScope = attachment.retentionScope,
                        notice = strings.get(R.string.chat_attachment_compat_image_unsupported),
                    )
                }
                ComposerMediaKind.VIDEO -> if (capabilities.supportsVideoInput) {
                    AttachmentCompatibilityItem(
                        attachmentId = attachment.id,
                        displayName = attachment.displayName,
                        kind = attachment.kind,
                        supported = true,
                        deliveryMode = AttachmentDeliveryMode.DIRECT_MULTIMODAL,
                        retentionScope = attachment.retentionScope,
                        notice = null,
                    )
                } else {
                    AttachmentCompatibilityItem(
                        attachmentId = attachment.id,
                        displayName = attachment.displayName,
                        kind = attachment.kind,
                        supported = false,
                        deliveryMode = AttachmentDeliveryMode.TEXT_ONLY_OMITTED,
                        retentionScope = attachment.retentionScope,
                        notice = strings.get(R.string.chat_attachment_compat_video_unsupported),
                    )
                }
                ComposerMediaKind.AUDIO -> if (capabilities.supportsAudioInput) {
                    AttachmentCompatibilityItem(
                        attachmentId = attachment.id,
                        displayName = attachment.displayName,
                        kind = attachment.kind,
                        supported = true,
                        deliveryMode = AttachmentDeliveryMode.DIRECT_MULTIMODAL,
                        retentionScope = attachment.retentionScope,
                        notice = null,
                    )
                } else {
                    AttachmentCompatibilityItem(
                        attachmentId = attachment.id,
                        displayName = attachment.displayName,
                        kind = attachment.kind,
                        supported = false,
                        deliveryMode = AttachmentDeliveryMode.TEXT_ONLY_OMITTED,
                        retentionScope = attachment.retentionScope,
                        notice = strings.get(R.string.chat_attachment_compat_audio_unsupported),
                    )
                }
                ComposerMediaKind.DOCUMENT -> if (capabilities.supportsDocumentTextFallback) {
                    AttachmentCompatibilityItem(
                        attachmentId = attachment.id,
                        displayName = attachment.displayName,
                        kind = attachment.kind,
                        supported = true,
                        deliveryMode = AttachmentDeliveryMode.DOCUMENT_TEXT_EXTRACTED,
                        retentionScope = attachment.retentionScope,
                        notice = null,
                    )
                } else {
                    AttachmentCompatibilityItem(
                        attachmentId = attachment.id,
                        displayName = attachment.displayName,
                        kind = attachment.kind,
                        supported = false,
                        deliveryMode = AttachmentDeliveryMode.TEXT_ONLY_OMITTED,
                        retentionScope = attachment.retentionScope,
                        notice = strings.get(R.string.chat_attachment_compat_document_unsupported),
                    )
                }
            }
        }
    }

    val directKinds = items
        .filter { it.deliveryMode == AttachmentDeliveryMode.DIRECT_MULTIMODAL }
        .map(AttachmentCompatibilityItem::kind)
        .distinct()
    val hasExtractedDoc = items.any { it.deliveryMode == AttachmentDeliveryMode.DOCUMENT_TEXT_EXTRACTED }
    val hasOmittedOrCorrupted = items.any {
        it.deliveryMode == AttachmentDeliveryMode.TEXT_ONLY_OMITTED ||
            it.deliveryMode == AttachmentDeliveryMode.BLOCKED_CORRUPTED
    }

    val requestModeLabel = when {
        directKinds.isNotEmpty() -> {
            val labels = directKinds.joinToString("/") { kind ->
                when (kind) {
                    ComposerMediaKind.IMAGE -> strings.get(R.string.chat_media_kind_image)
                    ComposerMediaKind.VIDEO -> strings.get(R.string.chat_media_kind_video)
                    ComposerMediaKind.AUDIO -> strings.get(R.string.chat_media_kind_audio)
                    ComposerMediaKind.DOCUMENT -> strings.get(R.string.chat_media_kind_document)
                }
            }
            if (hasOmittedOrCorrupted) {
                strings.get(R.string.chat_composer_request_mode_multimodal_skipped, labels)
            } else {
                strings.get(R.string.chat_composer_request_mode_multimodal, labels)
            }
        }
        hasExtractedDoc -> strings.get(R.string.chat_composer_request_mode_document_text)
        hasOmittedOrCorrupted -> strings.get(R.string.chat_composer_request_mode_text_only)
        else -> strings.get(R.string.chat_composer_request_mode_plain_text)
    }

    val memoryIndexableIds = draft.memorySearchableAttachments().map(DraftAttachmentEntry::id)

    return AttachmentCompatibilityReport(
        items = items,
        allSupported = items.all(AttachmentCompatibilityItem::supported),
        preservesTextDraft = true,
        actualRequestModeLabel = requestModeLabel,
        memoryIndexableAttachmentIds = memoryIndexableIds,
    )
}

/** 表情回应发起方，区分用户与助手双方对同一消息的回应。 */
enum class ReactionActor {
    USER,
    ASSISTANT,
}

/** 表情回应目标消息的当前稳定身份快照。 */
data class ReactionTargetMessage(
    val stableMessageId: String,
    val activeRetryVariantId: String?,
    val isDeleted: Boolean,
    val isPlaceholder: Boolean = false,
    val sessionId: String,
)

/** 表情回应绑定请求。 */
data class ReactionBindingRequest(
    val targetMessageId: String,
    val expectedRetryVariantId: String? = null,
    val sessionId: String,
    val actor: ReactionActor,
    val emoji: String,
)

/** 表情回应拒绝原因。 */
enum class ReactionRejectionReason {
    BLANK_MESSAGE_ID,
    BLANK_EMOJI,
    MESSAGE_DELETED,
    MESSAGE_PLACEHOLDER,
    SESSION_MISMATCH,
    STALE_RETRY_VARIANT,
}

/** 表情回应绑定判定结果。 */
sealed interface ReactionBindingDecision {
    data class Allowed(
        val stableMessageId: String,
        val actor: ReactionActor,
        val emoji: String,
    ) : ReactionBindingDecision

    data class Rejected(
        val reason: ReactionRejectionReason,
    ) : ReactionBindingDecision
}

/**
 * 校验表情回应能否绑定到目标消息。
 *
 * 仅允许绑定到同会话内未被删除、非占位、且与当前生效重试分支一致的稳定消息 ID，
 * 防止回应误挂到已删除消息或过期重试分支上。
 */
fun canAttachReaction(
    target: ReactionTargetMessage?,
    request: ReactionBindingRequest,
): ReactionBindingDecision {
    if (request.targetMessageId.isBlank()) {
        return ReactionBindingDecision.Rejected(ReactionRejectionReason.BLANK_MESSAGE_ID)
    }
    val trimmedEmoji = request.emoji.trim()
    if (trimmedEmoji.isEmpty()) {
        return ReactionBindingDecision.Rejected(ReactionRejectionReason.BLANK_EMOJI)
    }
    if (target == null || target.isDeleted) {
        return ReactionBindingDecision.Rejected(ReactionRejectionReason.MESSAGE_DELETED)
    }
    if (target.isPlaceholder) {
        return ReactionBindingDecision.Rejected(ReactionRejectionReason.MESSAGE_PLACEHOLDER)
    }
    if (target.sessionId != request.sessionId || target.stableMessageId != request.targetMessageId) {
        return ReactionBindingDecision.Rejected(ReactionRejectionReason.SESSION_MISMATCH)
    }
    if (request.expectedRetryVariantId != null && target.activeRetryVariantId != request.expectedRetryVariantId) {
        return ReactionBindingDecision.Rejected(ReactionRejectionReason.STALE_RETRY_VARIANT)
    }
    return ReactionBindingDecision.Allowed(
        stableMessageId = target.stableMessageId,
        actor = request.actor,
        emoji = trimmedEmoji,
    )
}

