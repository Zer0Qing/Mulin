package io.zer0.muse.ui.chat

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.session.FavoriteSourceLookup
import io.zer0.muse.ui.common.form.JumpRailAnchor
import kotlinx.coroutines.flow.first

internal class FavoriteReturnAnchor(val request: ChatMessageLocation, val revision: Long) {
    private fun matches(message: UIMessage): Boolean {
        val address = request.favoriteAddress ?: return false
        val key = message.storedKey ?: return false
        return address.sessionId == request.sessionId && address.messageId == request.messageId &&
            address.generation == request.generation && address.createdAt == message.createdAt &&
            key.sessionId == request.sessionId && key.id == request.messageId &&
            message.id.toString() == request.displayId &&
            (message.role == MessageRole.USER || message.role == MessageRole.ASSISTANT)
    }

    fun row(rows: List<ChatMessageRenderRow>, start: Int, hidden: Set<String>): JumpRailAnchor? {
        if (request.displayId in hidden) return null
        val index = rows.indexOfFirst { it.rendersMessageBody && it.message?.let(::matches) == true }
        return if (index < 0) null else JumpRailAnchor(start + index, rows[index].key)
    }

    // 只通过现有历史分页扩展当前分支。加载失败、用户接管或版本退役时不再改变阅读位置。
    suspend fun load(viewModel: ChatViewModel, current: () -> Boolean): Boolean {
        val address = request.favoriteAddress ?: return false
        fun valid() = current() && viewModel.snapshot.favoriteStorageIds[request.displayId] == address
        if (!valid()) return false
        suspend fun stillReadable(): Boolean {
            val lookup = viewModel.inspectFavoriteSource(request.displayId)
            return lookup is FavoriteSourceLookup.Available && !lookup.source.superseded &&
                !lookup.source.isAgentSession && lookup.source.sessionId == request.sessionId &&
                lookup.source.messageId == request.messageId
        }
        if (!stillReadable()) return false
        var paged = false
        while (valid()) {
            val messages = viewModel.messages.value
            if (messages.any(::matches)) return !paged || (stillReadable() && valid())
            val state = viewModel.snapshot
            if (!state.hasMoreHistory || state.isStreaming || state.contextCheckpointBoundaryId != null) return false
            paged = true
            if (!state.isLoadingMore) viewModel.loadMoreHistory(automatic = true)
            viewModel.state.first { !it.isLoadingMore }
            if (messages === viewModel.messages.value) return false
        }
        return false
    }
}
