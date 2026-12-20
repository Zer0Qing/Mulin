package io.zer0.muse.ui.agentbot

import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import android.os.SystemClock
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.agentbot.AgentBotError
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.ui.theme.MuseMotion
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first

internal class AgentTranscriptFollow(
    val list: LazyListState,
    followingState: MutableState<Boolean>,
) {
    val readingCount = mutableIntStateOf(0)
    val selection = io.zer0.muse.ui.chat.ConversationTextSelection()
    var correctionPending by mutableStateOf(false)
    var following by followingState
    var jumpRailActive by mutableStateOf(false)
        private set
    var footerHeight by mutableIntStateOf(0)
        private set
    var jumpHeight by mutableIntStateOf(0)
        private set
    var jumpEndInset by mutableIntStateOf(0)
        private set
    val readableItemKeys by derivedStateOf { list.visibleAgentMessageKeys() }

    private val connection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput && available.y > 0f) following = false
            return Offset.Zero
        }

        override suspend fun onPostFling(
            consumed: androidx.compose.ui.unit.Velocity,
            available: androidx.compose.ui.unit.Velocity,
        ): androidx.compose.ui.unit.Velocity {
            if (!jumpRailActive && consumed.y < 0f && !list.canScrollForward) following = true
            return androidx.compose.ui.unit.Velocity.Zero
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (!jumpRailActive && source == NestedScrollSource.UserInput && consumed.y != 0f) {
                following = !io.zer0.muse.ui.chat.readingAfterScroll(!following, consumed.y, list.canScrollForward)
            }
            return Offset.Zero
        }
    }

    val transcriptModifier: Modifier = Modifier.testTag("bot_conversation_transcript").nestedScroll(connection)
    fun onFooterSizeChanged(height: Int) {
        footerHeight = height
    }

    fun onJumpSizeChanged(height: Int, endInset: Int) {
        jumpHeight = height
        jumpEndInset = endInset
    }

    fun onJumpRailChanged(active: Boolean) {
        jumpRailActive = active
        following = !active && !list.canScrollForward
    }

    fun mayFollow(autoScroll: Boolean) = autoScroll && following && !jumpRailActive &&
        !list.isScrollInProgress && readingCount.intValue == 0 && !selection.active

    suspend fun scrollToEnd(reducedMotion: Boolean) {
        val last = list.layoutInfo.totalItemsCount - 1
        if (last < 0) return
        if (!reducedMotion && list.canScrollForward) list.animateScrollToItem(last)
        // A final row can be taller than the reading viewport.
        val tail = list.layoutInfo.totalItemsCount - 1
        if (tail >= 0 && list.canScrollForward) list.scrollToItem(tail, scrollOffset = Int.MAX_VALUE / 2)
    }
}

internal fun LazyListLayoutInfo.isAgentItemReadable(item: LazyListItemInfo): Boolean {
    val top = maxOf(0, viewportStartOffset)
    val bottom = viewportEndOffset - afterContentPadding
    val readableHeight = bottom - top
    if (readableHeight <= 0 || item.size <= 0) return false
    val visible = minOf(bottom, item.offset + item.size) - maxOf(top, item.offset)
    // A clipped sliver cannot clear unread, even when a long message spans the viewport.
    val required = minOf(item.size, readableHeight)
    return visible > 0 && visible >= required - required / 2
}

internal fun LazyListState.visibleAgentMessageKeys(): Set<String> {
    val layout = layoutInfo
    return buildSet {
        for (item in layout.visibleItemsInfo) {
            val id = item.key as? String ?: continue
            if (layout.isAgentItemReadable(item)) add(id)
        }
    }
}

@Composable
internal fun agentTranscriptItemSemantics(follow: AgentTranscriptFollow, itemKey: String): Modifier {
    val readable by remember(follow, itemKey) {
        derivedStateOf { itemKey in follow.readableItemKeys }
    }
    return if (readable) Modifier else Modifier.clearAndSetSemantics { hideFromAccessibility() }
}

@Composable
internal fun FollowPendingAgentInput(follow: AgentTranscriptFollow, id: String?, index: Int, autoScroll: Boolean) {
    LaunchedEffect(follow, id) {
        if (id == null || index < 0 || !follow.mayFollow(autoScroll)) return@LaunchedEffect
        val layout = follow.list.layoutInfo
        if (layout.visibleItemsInfo.none { it.key == id && layout.isAgentItemReadable(it) }) {
            follow.list.requestScrollToItem(index)
        }
    }
}

@Composable
internal fun rememberAgentTranscriptFollow(
    sessionId: String,
    lastMessageId: String?,
    streaming: AgentBotUiState.StreamingBubble,
    approvalId: String?,
    inProgressCount: Int?,
    error: AgentBotError?,
    preferences: ChatPreferences,
    isCurrentConversation: () -> Boolean = { true },
): AgentTranscriptFollow {
    val list = key(sessionId) { rememberLazyListState() }
    val following = rememberSaveable(sessionId) { mutableStateOf(true) }
    val follow = remember(list, following) { AgentTranscriptFollow(list, following) }
    val currentConversation by rememberUpdatedState(isCurrentConversation)
    val currentPreferences by rememberUpdatedState(preferences)
    val reducedMotion = MuseMotion.isReducedMotion()

    LaunchedEffect(follow, lastMessageId, streaming.active, approvalId, inProgressCount, error, reducedMotion) {
        if (!currentConversation() || !follow.mayFollow(currentPreferences.autoScrollToBottom)) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > 0 }
        withFrameNanos { }
        if (currentConversation() && follow.mayFollow(currentPreferences.autoScrollToBottom)) follow.scrollToEnd(reducedMotion)
    }
    LaunchedEffect(follow) {
        snapshotFlow {
            val layout = list.layoutInfo
            // The status island can change the reading height without resizing the list itself.
            layout.viewportSize to (layout.beforeContentPadding + layout.afterContentPadding)
        }.collectLatest { (viewport, _) ->
            if (viewport.height <= 0 || !follow.mayFollow(currentPreferences.autoScrollToBottom)) {
                return@collectLatest
            }
            withFrameNanos { }
            if (currentConversation() && follow.mayFollow(currentPreferences.autoScrollToBottom)) follow.scrollToEnd(reducedMotion = true)
        }
    }
    LaunchedEffect(follow) {
        // Layout, not token arrival, tells us when the final line actually overflows.
        var nextScrollAt = 0L
        snapshotFlow {
            val info = list.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            Triple(last?.index, last?.size, list.canScrollForward && !list.isScrollInProgress)
        }.conflate().collect { (_, _, overflow) ->
            if (!overflow || !currentConversation() || !follow.mayFollow(currentPreferences.autoScrollToBottom)) return@collect
            follow.correctionPending = true
            try {
                kotlinx.coroutines.delay((nextScrollAt - SystemClock.uptimeMillis()).coerceAtLeast(0L))
                withFrameNanos { }
                launch {
                    if (currentConversation() && list.canScrollForward && follow.mayFollow(currentPreferences.autoScrollToBottom)) {
                        nextScrollAt = SystemClock.uptimeMillis() + 280L
                        follow.scrollToEnd(reducedMotion = true)
                    }
                }.join()
            } finally {
                follow.correctionPending = false
            }
        }
    }
    return follow
}
