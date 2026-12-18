package io.zer0.muse.data.review

import kotlinx.serialization.Serializable

internal const val MESSAGE_REVIEW_ERROR_CANCELLED = "cancelled"
internal const val MESSAGE_REVIEW_ERROR_REQUEST_FAILED = "request_failed"
internal const val MESSAGE_REVIEW_ERROR_SPACE_CHANGED = "space_changed"
internal const val MESSAGE_REVIEW_ERROR_SOURCE_CHANGED = "source_changed"

/**
 * 交接证据的来源定位。
 *
 * [messageId] 是持久化消息原始 id（不是投影后的显示 id），[seq] 是会话内顺序号，
 * [toolName] 只在证据来自工具调用时出现，便于在复核卡片中展开回看。
 */
@Serializable
internal data class ReviewSourceRef(
    val messageId: String,
    val seq: Long,
    val role: String,
    val toolName: String? = null,
)

@Serializable
internal enum class ReviewVerification { PASSED, FAILED, UNVERIFIED }

@Serializable
internal data class ReviewHandoffItem(
    val text: String,
    val detail: String,
    val source: ReviewSourceRef,
    val verification: ReviewVerification? = null,
)

@Serializable
internal data class ReviewCommand(
    val command: String,
    val exitCode: Int? = null,
    val verification: ReviewVerification = ReviewVerification.UNVERIFIED,
    val detail: String = "",
    val source: ReviewSourceRef,
)

/**
 * 发给另一位助手的“最小交接内容”。
 *
 * 只带目标、用户明确限制、工具证据支持的文件改动/已完成项、待验证或失败项，
 * 以及命令和明确退出码；不包含完整对话、系统提示、环境或附件原件。
 * 助手自述只出现在 [pending]，且固定为 UNVERIFIED，不进入 [completed]。
 */
@Serializable
internal data class MessageReviewHandoff(
    val goal: ReviewHandoffItem? = null,
    val constraints: List<ReviewHandoffItem> = emptyList(),
    val files: List<ReviewHandoffItem> = emptyList(),
    val completed: List<ReviewHandoffItem> = emptyList(),
    val pending: List<ReviewHandoffItem> = emptyList(),
    val commands: List<ReviewCommand> = emptyList(),
    val omittedCount: Int = 0,
    val sourceMessageExcerpt: String = "",
    val sourceSeq: Long = 0L,
    val digest: String = "",
) {
    val passedCommands: Int get() = commands.count { it.verification == ReviewVerification.PASSED }
    val failedCommands: Int get() = commands.count { it.verification == ReviewVerification.FAILED }
    val unverifiedCommands: Int get() = commands.count { it.verification == ReviewVerification.UNVERIFIED }
}

@Serializable
internal enum class MessageReviewVerdict { CONFIRMED, ISSUES, UNVERIFIED }

@Serializable
internal enum class MessageReviewFindingKind { AGREEMENT, DISAGREEMENT, UNVERIFIED }

@Serializable
internal data class MessageReviewFinding(
    val kind: MessageReviewFindingKind,
    val summary: String,
    val sources: List<String> = emptyList(),
)

@Serializable
internal data class MessageReviewResult(
    val verdict: MessageReviewVerdict,
    val summary: String,
    val findings: List<MessageReviewFinding> = emptyList(),
) {
    val disagreements: List<MessageReviewFinding>
        get() = findings.filter { it.kind == MessageReviewFindingKind.DISAGREEMENT }
}

@Serializable
internal enum class MessageReviewStatus { RUNNING, DONE, FAILED }

/**
 * 一条消息的一次复核记录。
 *
 * 记录 spaceId、来源消息 id 与版本、交接摘要和发送到的供应商/模型，
 * 展示前必须与当前空间和当前来源版本重新核对。
 */
@Serializable
internal data class MessageReviewRecord(
    val id: String,
    val spaceId: String,
    val sessionId: String,
    val sourceMessageId: String,
    val sourceDisplayId: String,
    val sourceSeq: Long,
    val sourceVersion: String,
    val sourceAssistantId: String,
    val targetAssistantId: String,
    val targetAssistantName: String,
    val sourceProviderName: String,
    val targetProviderName: String,
    val targetProviderHost: String,
    val targetModelId: String,
    val targetModelName: String,
    val crossProvider: Boolean,
    val handoff: MessageReviewHandoff,
    val status: MessageReviewStatus,
    val result: MessageReviewResult? = null,
    val error: String? = null,
    val createdAt: Long,
    val completedAt: Long? = null,
    val generation: Long = 0L,
)

internal data class ReviewProviderScope(
    val sourceProviderId: String?,
    val sourceProviderName: String,
    val sourceProviderHost: String,
    val targetProviderId: String,
    val targetProviderName: String,
    val targetProviderHost: String,
    val targetModelId: String,
    val targetModelName: String,
    val crossProvider: Boolean,
    val targetDestinationDigest: String,
)
