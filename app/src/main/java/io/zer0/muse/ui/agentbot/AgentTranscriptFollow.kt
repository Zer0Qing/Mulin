package io.zer0.muse.ui.agentbot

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
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (!jumpRailActive && source == NestedScrollSource.UserInput && consumed.y != 0f) {
                following = !list.canScrollForward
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

    fun mayFollow(autoScroll: Boolean) = autoScroll && following && !jumpRailActive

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
): AgentTranscriptFollow {
    val list = key(sessionId) { rememberLazyListState() }
    val following = rememberSaveable(sessionId) { mutableStateOf(true) }
    val follow = remember(list, following) { AgentTranscriptFollow(list, following) }
    val currentStream by rememberUpdatedState(streaming)
    val currentPreferences by rememberUpdatedState(preferences)
    val reducedMotion = MuseMotion.isReducedMotion()

    LaunchedEffect(sessionId, lastMessageId, streaming.active, approvalId, inProgressCount, error, reducedMotion) {
        if (!follow.mayFollow(currentPreferences.autoScrollToBottom)) return@LaunchedEffect
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it > 0 }
        withFrameNanos { }
        if (follow.mayFollow(currentPreferences.autoScrollToBottom)) follow.scrollToEnd(reducedMotion)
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
            if (follow.mayFollow(currentPreferences.autoScrollToBottom)) follow.scrollToEnd(reducedMotion = true)
        }
    }
    LaunchedEffect(sessionId, streaming.active, reducedMotion) {
        if (!streaming.active) return@LaunchedEffect
        var lastScrollAt = 0L
        snapshotFlow {
            val stream = currentStream
            val display = currentPreferences
            (if (display.showAssistantReplyBubbles) 0 else stream.text.length) +
                (if (display.agentShowThinking) stream.reasoning.length else 0) +
                (if (display.agentShowMood) stream.mood.length else 0)
        }.collect { length ->
            if (length <= 0 || !follow.mayFollow(currentPreferences.autoScrollToBottom)) return@collect
            val now = SystemClock.uptimeMillis()
            if (now - lastScrollAt >= 280L) {
                lastScrollAt = now
                follow.scrollToEnd(reducedMotion)
            }
        }
    }
    return follow
}
