package io.zer0.muse.ui.chat

import android.content.Context
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlin.uuid.Uuid

/** v1.205 B2: 待发送队列上限。 */
internal const val MAX_PENDING_SEND_QUEUE = 8

/**
 * v1.x: 从 ChatViewModel 抽离的输入/草稿/待发送队列/输入历史 Controller。
 *
 * 职责边界:
 *  - 输入框文本、草稿标记、待发送队列(入队/出队/编辑/清空/发送)、输入历史导航。
 *  - 全部通过 [ChatStateAccessor] 读写共享 state,自身不持有 state。
 *  - "发送"动作通过 [onEnqueueSend] 回调交给宿主(走发送管道),本类不持有生成逻辑。
 */
internal class ChatInputController(
    private val accessor: ChatStateAccessor,
    private val appContext: Context,
    private val onEnqueueSend: (message: PendingMessage, sessionId: String) -> Boolean,
    private val persistQueueChange: suspend (ComposerQueueChange) -> Boolean,
) {

    fun updateInput(text: String, imageBase64: String? = null) {
        // v1.0.47 P5: 用户手动编辑输入时退出历史导航,重置 inputHistoryIndex
        // v2.6.7: hasDraft 退回“已存草稿”的原义 —— 只有从持久化恢复的内容才算草稿。
        //         上一版改成 text.isNotBlank() 是错的：那样键入任何字符都会点亮
        //         「草稿」标签并弹“草稿已恢复”提示，用户看到的是“我打什么都是草稿”。
        //         输入就是输入，不是状态。
        accessor.update { state ->
            state.copy(
                input = text,
                inputHistoryIndex = null,
                pendingImages = imageBase64?.let { state.pendingImages + it } ?: state.pendingImages,
            )
        }
    }

    suspend fun enqueuePendingSend(): Boolean {
        val state = accessor.snapshot
        val sessionId = activeQueueSession(state) ?: return false
        if (state.visiblePendingMessages().size >= MAX_PENDING_SEND_QUEUE) {
            MuseToast.show(appContext.getString(R.string.chat_pending_queue_full))
            return false
        }
        val item = state.pendingMessage(sessionId, autoSteer = true)
        if (!item.hasContent) return false
        return commitQueueChange(ComposerQueueChange(
            sessionId,
            added = item,
            composer = ComposerDraftSnapshot("", emptyList(), emptyList(), null, null),
        ))
    }

    suspend fun removePendingSend(id: Uuid): Boolean {
        val item = accessor.snapshot.pendingMessageById(id) ?: return false
        return commitQueueChange(ComposerQueueChange(requireNotNull(item.sessionId), removed = listOf(id)))
    }

    fun sendPendingSend(id: Uuid) {
        var claimed: PendingMessage? = null
        accessor.update { state ->
            val item = state.pendingMessageById(id)
            claimed = item?.takeIf { !state.isStreaming && !state.isDrawMode && it.hasContent }
            val request = claimed
            if (request == null) state else state.copy(sendQueue = state.sendQueue.filterNot { it.id == request.id })
        }
        val message = claimed ?: return
        val sessionId = requireNotNull(message.sessionId)
        if (!onEnqueueSend(message, sessionId)) accessor.restorePendingMessages(listOf(message))
    }

    /** 原草稿只能在用户明确同意后暂存；暂存草稿不会在工具轮之间自动发出。 */
    suspend fun editPendingSend(id: Uuid, keepCurrentDraft: Boolean): Boolean {
        val state = accessor.snapshot
        val item = state.pendingMessageById(id)?.takeUnless { state.isDrawMode } ?: return false
        val sessionId = requireNotNull(item.sessionId)
        val hasDraft = state.hasPendingComposerDraft()
        if (hasDraft && !keepCurrentDraft) {
            MuseToast.show(appContext.getString(R.string.chat_pending_edit_draft))
            return false
        }
        val parked = state.takeIf { hasDraft }?.pendingMessage(sessionId, autoSteer = false)?.copy(
            text = state.inputHistoryDraft ?: state.input,
            queueOrder = item.queueOrder,
        )
        return commitQueueChange(ComposerQueueChange(
            sessionId,
            removed = listOf(id),
            added = parked,
            composer = ComposerDraftSnapshot(item.text, item.images, item.documents, item.replySource, item.replyOverride),
        ))
    }

    suspend fun clearPendingQueue(expectedSessionId: String?): Boolean {
        val state = accessor.snapshot
        val sessionId = activeQueueSession(state) ?: return false
        if (sessionId != expectedSessionId) return false
        val ids = state.visiblePendingMessages().map(PendingMessage::id)
        if (ids.isEmpty()) return false
        return commitQueueChange(ComposerQueueChange(sessionId, removed = ids))
    }

    private suspend fun commitQueueChange(change: ComposerQueueChange): Boolean {
        if (!persistQueueChange(change)) return false
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != change.generation) return false
        accessor.update { state ->
            val queue = state.sendQueue.filterNot { it.sessionId == change.sessionId && it.id in change.removed } +
                listOfNotNull(change.added)
            val updated = state.copy(sendQueue = queue.sortedBy(PendingMessage::queueOrder))
            val composer = change.composer
            if (composer == null || effectiveChatSessionId(state) != change.sessionId) updated
            else updated.copy(
                input = composer.input,
                pendingImages = composer.images,
                pendingDocuments = composer.documents,
                replyingTo = composer.replyingTo,
                replyQuoteOverride = composer.replyQuoteOverride,
                hasDraft = composer.input.isNotBlank() || composer.images.isNotEmpty() ||
                    composer.documents.isNotEmpty() || composer.replyingTo != null,
                inputHistoryIndex = null,
            )
        }
        return true
    }

    private fun activeQueueSession(state: ChatUiState): String? =
        effectiveChatSessionId(state)?.takeUnless { state.isSwitchingSession || ProcessWriteGate.restoring }

    private fun ChatUiState.pendingMessageById(id: Uuid): PendingMessage? {
        val sessionId = activeQueueSession(this) ?: return null
        return sendQueue.firstOrNull { it.id == id && it.sessionId == sessionId && it.storageGeneration == ProcessWriteGate.generation }
    }

    private fun ChatUiState.pendingMessage(sessionId: String, autoSteer: Boolean) = PendingMessage(
        text = input,
        images = pendingImages,
        sessionId = sessionId,
        replySource = replyingTo,
        replyOverride = replyQuoteOverride,
        documents = pendingDocuments,
        autoSteer = autoSteer,
    )

    /**
     * v1.0.47 P5: 输入框上/下箭头回调,遍历本会话输入历史。
     * 约定:inputHistory 按"新→旧"存储(index 0 = 最近一条)。
     */
    fun navigateInputHistory(direction: Int): Boolean {
        var handled = false
        accessor.update { state ->
            if (state.isSwitchingSession || state.isDrawMode || ProcessWriteGate.restoring ||
                (state.inputHistoryIndex == null && '\n' in state.input)
            ) return@update state
            val target = historyNavigationTarget(direction, state.inputHistory, state.inputHistoryIndex) ?: return@update state
            handled = true
            if (target == -1) {
                state.copy(input = state.inputHistoryDraft.orEmpty(), inputHistoryIndex = null)
            } else {
                state.copy(
                    input = state.inputHistory[target],
                    inputHistoryIndex = target,
                    inputHistoryDraft = state.inputHistoryDraft ?: state.input,
                )
            }
        }
        return handled
    }

    /**
     * 计算输入历史导航目标。约定 inputHistory 按"新→旧"存储(index 0 = 最近一条)。
     *
     * @return 目标索引(>=0);-1 表示"退出导航,清空输入";null 表示无操作。
     */
    private fun historyNavigationTarget(direction: Int, history: List<String>, current: Int?): Int? {
        if (history.isEmpty() || direction == 0) return null
        return when {
            // 上箭头:向更旧
            direction < 0 -> {
                val candidate = (current ?: -1) + 1
                if (candidate >= history.size) null else candidate
            }
            // 下箭头:向更新;未在导航中不动,已在最旧则退出导航
            current == null -> null
            current <= 0 -> -1
            else -> current - 1
        }
    }
}

internal data class ComposerQueueChange(
    val sessionId: String,
    val generation: Long = ProcessWriteGate.generation,
    val removed: List<Uuid> = emptyList(),
    val added: PendingMessage? = null,
    val composer: ComposerDraftSnapshot? = null,
)

internal fun ChatUiState.hasPendingComposerDraft(): Boolean =
    (inputHistoryDraft ?: input).isNotBlank() || pendingImages.isNotEmpty() || pendingDocuments.isNotEmpty() ||
        replyingTo != null || replyQuoteOverride != null

internal fun ChatUiState.visiblePendingMessages(): List<PendingMessage> {
    val sessionId = effectiveChatSessionId(this) ?: return emptyList()
    if (isSwitchingSession || ProcessWriteGate.restoring) return emptyList()
    return sendQueue.filter { it.sessionId == sessionId && it.storageGeneration == ProcessWriteGate.generation }
}

internal fun ChatStateAccessor.claimSteeringMessages(sessionId: String): List<PendingMessage> {
    if (isComposerQueueChanging) return emptyList()
    var claimed = emptyList<PendingMessage>()
    update { state ->
        claimed = if (effectiveChatSessionId(state) == sessionId) {
            selectSteeringMessages(state.visiblePendingMessages(), sessionId)
        } else {
            emptyList()
        }
        if (claimed.isEmpty()) state else state.copy(sendQueue = state.sendQueue - claimed.toSet())
    }
    return claimed
}

internal fun ChatStateAccessor.restorePendingMessages(messages: List<PendingMessage>) {
    if (ProcessWriteGate.restoring) return
    update { state ->
        val live = messages.filter { it.storageGeneration == ProcessWriteGate.generation }
        state.copy(sendQueue = (live + state.sendQueue).distinctBy { it.id }.sortedBy(PendingMessage::queueOrder))
    }
}
