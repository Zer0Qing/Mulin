package io.zer0.muse.ui.chat

import io.zer0.muse.data.session.MessageOutboxEntity

// A manual retry can only reclaim the original pending request, never the next queued question.
internal fun firstRecoverableSend(sessionId: String, rows: List<MessageOutboxEntity>, retry: ChatRetryTarget? = null): RestoredSend? =
    rows.firstNotNullOfOrNull { row ->
        if (row.sessionId != sessionId || (
                retry != null &&
                    (retry.sessionId != sessionId || retry.pendingSendId != row.id || retry.questionId.toString() != row.userMessageId)
                )
        ) {
            null
        } else {
            row.restoreSubmittedSend()
        }
    }

/** 恢复旧消息时的三种互斥动作：核对、恢复副本、明确重发。 */
internal sealed interface OutboxRecoveryAction {
    val outboxId: String

    /** 只读核对发送箱里的原记录，不改变任何状态。 */
    data class Verify(override val outboxId: String) : OutboxRecoveryAction

    /** 把原消息恢复成一份副本；输入栏的新草稿保持不变。 */
    data class RestoreCopy(override val outboxId: String) : OutboxRecoveryAction

    /** 用户明确选择后才重发这一条原消息；不会触发下一条。 */
    data class Resend(override val outboxId: String) : OutboxRecoveryAction
}

internal sealed interface OutboxRecoveryResult {
    data class Verified(val send: RestoredSend) : OutboxRecoveryResult
    data class CopyRestored(val copy: RestoredSend, val currentDraft: String) : OutboxRecoveryResult
    data class ExplicitResend(val send: RestoredSend) : OutboxRecoveryResult
    data object NotRecoverable : OutboxRecoveryResult
}

/**
 * 一次只执行一种动作：核对不改发送箱，恢复副本不覆盖输入栏草稿，明确重发只认原记录本身。
 * 不是该会话发送箱里的原消息、或草稿里的新句子不在发送箱时，一律返回 [OutboxRecoveryResult.NotRecoverable]。
 */
internal fun recoverOutboxMessage(
    sessionId: String,
    rows: List<MessageOutboxEntity>,
    action: OutboxRecoveryAction,
    currentDraft: String,
): OutboxRecoveryResult {
    val row = rows.firstOrNull { it.sessionId == sessionId && it.id == action.outboxId } ?: return OutboxRecoveryResult.NotRecoverable
    val send = row.restoreSubmittedSend() ?: return OutboxRecoveryResult.NotRecoverable
    return when (action) {
        is OutboxRecoveryAction.Verify -> OutboxRecoveryResult.Verified(send)
        is OutboxRecoveryAction.RestoreCopy -> OutboxRecoveryResult.CopyRestored(send, currentDraft)
        is OutboxRecoveryAction.Resend -> OutboxRecoveryResult.ExplicitResend(send)
    }
}

/**
 * 恢复副本时用来判断现场是否仍是同一次打开的会话、分支、草稿与恢复世代。
 * 任一项不同都说明现场已变化，副本不能写入。
 */
internal data class OutboxCopyTarget(
    val sessionId: String,
    val branchId: String,
    val storedDraft: String,
    val generation: Long,
)

internal sealed interface OutboxCopyOutcome {
    /** 副本已写入输入栏和草稿；原待发记录保持不变，也不会自动重发。 */
    data class Restored(val copy: RestoredSend, val images: List<String>) : OutboxCopyOutcome

    /** 输入栏或已存草稿已有内容，禁止覆盖。 */
    data object InputOccupied : OutboxCopyOutcome

    /** 会话、分支、草稿或恢复世代与打开核对时不一致，拒绝写入。 */
    data object Stale : OutboxCopyOutcome

    /** 待发附件不能完整恢复，不写入残缺副本。 */
    data object AttachmentsUnavailable : OutboxCopyOutcome

    /** 写入前草稿已变化或保存失败。 */
    data object WriteFailed : OutboxCopyOutcome

    data object NotRecoverable : OutboxCopyOutcome
}

/**
 * 恢复副本入口依赖的窄接口：读待发记录、读草稿、恢复附件与受守卫的写入。
 */
internal interface OutboxCopyHost {
    /** 重新读取现场；会话不再显示、正在恢复或读取失败时返回 null。 */
    suspend fun currentTarget(sessionId: String): OutboxCopyTarget?

    suspend fun readOutbox(sessionId: String): List<MessageOutboxEntity>

    /** 返回可恢复的图片；任何一张附件不能恢复时返回 null。 */
    suspend fun recoverImages(send: RestoredSend): List<String>?

    fun inputEmpty(): Boolean

    /** 在互斥与同代校验下，仅当库中草稿仍为 [OutboxCopyTarget.storedDraft] 且输入为空时写入副本。 */
    suspend fun writeCopy(guard: OutboxCopyTarget, images: List<String>, draft: ChatInputDraft): Boolean
}

/** 恢复副本入口：打开核对时捕获现场，用户点选时按同一现场写入。 */
internal interface OutboxCopyEntry {
    suspend fun capture(sessionId: String): OutboxCopyTarget?

    suspend fun restore(guard: OutboxCopyTarget, outboxId: String): OutboxCopyOutcome
}

/** 用原待发内容构造输入栏副本草稿；副本带新 revision，重开时不会被当成已发送草稿丢弃。 */
internal fun RestoredSend.copyDraft(branchId: String?): ChatInputDraft {
    val composer = payload?.composer
    return ChatInputDraft(
        text = row.text,
        documents = composer?.documents.orEmpty(),
        reply = composer?.reply,
        branchId = branchId,
    ).withRevision()
}

/**
 * 把待发记录恢复为输入栏副本：原待发记录保留在发送箱，不调用重发。
 * 只有输入完全为空、附件可完整恢复、且会话/分支/草稿/恢复世代与 [guard] 一致时才写入；
 * 已有草稿或输入内容一律拒绝，避免覆盖新稿或造成重复重发。
 */
internal suspend fun restoreOutboxCopy(
    outboxId: String,
    guard: OutboxCopyTarget,
    host: OutboxCopyHost,
): OutboxCopyOutcome {
    if (guard.storedDraft.isNotEmpty()) return OutboxCopyOutcome.InputOccupied
    if (host.currentTarget(guard.sessionId) != guard) return OutboxCopyOutcome.Stale
    if (!host.inputEmpty()) return OutboxCopyOutcome.InputOccupied
    val rows = host.readOutbox(guard.sessionId)
    val restored = recoverOutboxMessage(guard.sessionId, rows, OutboxRecoveryAction.RestoreCopy(outboxId), guard.storedDraft)
    val send = (restored as? OutboxRecoveryResult.CopyRestored)?.copy ?: return OutboxCopyOutcome.NotRecoverable
    val payload = send.payload
    if (payload?.composer == null && payload?.attachments.orEmpty().isNotEmpty()) return OutboxCopyOutcome.AttachmentsUnavailable
    val images = host.recoverImages(send) ?: return OutboxCopyOutcome.AttachmentsUnavailable
    if (host.currentTarget(guard.sessionId) != guard) return OutboxCopyOutcome.Stale
    if (!host.inputEmpty()) return OutboxCopyOutcome.InputOccupied
    val written = host.writeCopy(guard, images, send.copyDraft(guard.branchId))
    if (!written) {
        // 写入可能因输入或草稿在最后一步变化而被拒，区分“已有内容”与一般失败。
        return when {
            host.currentTarget(guard.sessionId) != guard -> OutboxCopyOutcome.Stale
            !host.inputEmpty() -> OutboxCopyOutcome.InputOccupied
            else -> OutboxCopyOutcome.WriteFailed
        }
    }
    return OutboxCopyOutcome.Restored(send, images)
}
