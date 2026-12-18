package io.zer0.muse.ui.agentbot

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState.PublishedMessage
import io.zer0.muse.data.agentbot.AgentBotUiState.Role
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Bot98IslandComposeDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val touch = MuseIconSizes.touchTarget
    private val sessionId = "bot98-session-${java.util.UUID.randomUUID()}"

    @After
    fun clearUnreadSnapshot() {
        BotCasualUnreadMemory.clear(sessionId)
    }

    @Test
    fun firstRowClearsResizedHeaderAndScrollsThroughItsGaps() {
        val extraPlan = mutableStateOf(false)
        val extraEditor = mutableStateOf(false)
        val area = mutableIntStateOf(9)
        val extraHeader = mutableStateOf(false)
        val messages = (1..12).map(::message)
        lateinit var transcript: AgentTranscriptFollow
        compose.setContent {
            MaterialTheme {
                transcript = TranscriptFixture(
                    messages = messages,
                    area = touch * area.intValue,
                    header = touch + if (extraHeader.value) MusePaddings.contentGap else Dp.Hairline,
                    plan = touch + if (extraPlan.value) MusePaddings.contentGap else Dp.Hairline,
                    editor = touch + if (extraEditor.value) MusePaddings.contentGap else Dp.Hairline,
                )
            }
        }

        val first = overlayBounds()
        assertTrue(first.jump.bottom < first.footer.top)
        assertTrue(first.transcript.bottom >= first.footer.bottom)
        assertEquals(first.header.top, first.transcript.top, 1f)
        assertTrue(bounds("bot98-test-message-1").top >= first.header.bottom)

        compose.runOnIdle {
            extraPlan.value = true
            extraEditor.value = true
            area.intValue = 8
            extraHeader.value = true
        }
        val resized = overlayBounds()
        assertTrue(resized.jump.bottom < resized.footer.top)
        assertTrue(resized.jump.top >= resized.header.bottom)
        assertTrue(resized.jump.bottom < first.jump.bottom)
        assertTrue(resized.transcript.bottom >= resized.footer.bottom)
        assertEquals(resized.header.top, resized.transcript.top, 1f)
        assertTrue(bounds("bot98-test-message-1").top >= resized.header.bottom)

        val scroll = with(compose.density) { (touch / 2).roundToPx() }
        compose.runOnIdle { transcript.list.requestScrollToItem(0, scrollOffset = scroll) }
        val message = bounds("bot98-test-message-1")
        assertTrue(message.top < resized.header.bottom)
        assertTrue(message.bottom > resized.header.bottom)
        assertEquals(with(compose.density) { touch.toPx() }, message.height, 1f)
        compose.runOnIdle { transcript.list.requestScrollToItem(1) }
        assertTrue(bounds("bot98-test-message-1").bottom <= resized.header.bottom + with(compose.density) { MusePaddings.contentGap.toPx() } + 1f)
        compose.runOnIdle {
            val layout = transcript.list.layoutInfo
            assertFalse(layout.isAgentItemReadable(layout.visibleItemsInfo.single { it.key == "message-1" }))
            assertTrue(layout.isAgentItemReadable(layout.visibleItemsInfo.single { it.key == "message-2" }))
            transcript.list.requestScrollToItem(0)
        }
        assertTrue(bounds("bot98-test-message-1").top >= resized.header.bottom)
    }

    @Test
    fun obscuredIncomingRowStaysUnreadAndTapUsesFirstUnread() {
        val messages = mutableStateOf((1..2).map(::message))
        lateinit var transcript: AgentTranscriptFollow
        compose.setContent {
            MaterialTheme {
                transcript = TranscriptFixture(
                    messages = messages.value,
                    area = touch * 8,
                    header = touch,
                    plan = touch * 3,
                    editor = touch,
                )
            }
        }

        val jump = compose.onNodeWithTag(JUMP)
        jump.assertContentDescriptionEquals(compose.activity.getString(R.string.agent_hub_scroll_bottom_cd))
        compose.runOnIdle { messages.value = messages.value + message(3) }
        compose.runOnIdle {
            val layout = transcript.list.layoutInfo
            val item = layout.visibleItemsInfo.single { it.key == "message-3" }
            assertFalse(layout.isAgentItemReadable(item))
        }
        jump.assertContentDescriptionEquals(compose.activity.resources.getQuantityString(R.plurals.ux91_casual_unread, 1, 1))
        assertEquals(
            compose.activity.getString(R.string.bot98_island_jump_to_unread),
            jump.fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick)?.label,
        )
        jump.performClick()
        compose.runOnIdle {
            val layout = transcript.list.layoutInfo
            assertEquals(2, transcript.list.firstVisibleItemIndex)
            assertTrue(layout.isAgentItemReadable(layout.visibleItemsInfo.single { it.key == "message-3" }))
        }
        jump.assertContentDescriptionEquals(compose.activity.getString(R.string.agent_hub_scroll_bottom_cd))
    }

    @Test
    fun jumpReachesTailOfAnItemTallerThanTheReadingArea() {
        val messages = (1..6).map(::message)
        lateinit var transcript: AgentTranscriptFollow
        compose.setContent {
            MaterialTheme {
                transcript = TranscriptFixture(
                    messages = messages,
                    area = touch * 7,
                    header = touch,
                    plan = touch,
                    editor = touch,
                    longTail = true,
                )
            }
        }

        compose.onNodeWithTag(JUMP).performClick()
        compose.runOnIdle {
            val layout = transcript.list.layoutInfo
            val last = layout.visibleItemsInfo.last()
            assertEquals("message-6", last.key)
            assertFalse(transcript.list.canScrollForward)
            assertTrue(last.offset < 0)
            assertTrue(last.offset + last.size <= layout.viewportEndOffset - layout.afterContentPadding)
            assertTrue(layout.isAgentItemReadable(last))
        }
        compose.onNodeWithTag(JUMP).assertDoesNotExist()
    }

    @Test
    fun sideDockJumpKeepsTwoMessageRowsReadableInShortViewport() {
        val messages = (1..6).map(::message)
        lateinit var follow: AgentTranscriptFollow
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAgentCompactConversation provides true) {
                    follow = TranscriptFixture(
                        messages = messages,
                        area = touch * 2 + MusePaddings.screen * 2,
                        header = MusePaddings.tightGap,
                        plan = touch + MusePaddings.screen,
                        editor = touch,
                    )
                }
            }
        }

        val regions = overlayBounds()
        assertTrue(regions.jump.left >= regions.transcript.right - 1f)
        assertTrue(regions.jump.top >= regions.header.bottom)
        assertTrue(regions.jump.bottom < regions.footer.top)
        compose.runOnIdle {
            assertEquals(0, follow.jumpHeight)
            assertTrue(follow.list.canScrollForward)
            val layout = follow.list.layoutInfo
            val second = layout.visibleItemsInfo.single { it.key == "message-2" }
            assertTrue(second.offset >= 0)
            assertTrue(second.offset + second.size <= layout.viewportEndOffset - layout.afterContentPadding)
            assertTrue(layout.isAgentItemReadable(second))
        }
    }

    @Test
    fun growingPortraitDockKeepsFullJumpAndMessageSideBySide() {
        val messages = (1..10).map(::message)
        val extraEditor = mutableStateOf(false)
        lateinit var follow: AgentTranscriptFollow
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalAgentCompactHeader provides true) {
                    follow = TranscriptFixture(
                        messages = messages,
                        area = touch * 5 + MusePaddings.screen,
                        header = touch,
                        plan = touch,
                        editor = touch + if (extraEditor.value) MusePaddings.screen else Dp.Hairline,
                    )
                }
            }
        }

        val initial = overlayBounds()
        compose.runOnIdle {
            assertTrue(follow.jumpHeight > 0)
            assertEquals(0, follow.jumpEndInset)
            extraEditor.value = true
        }
        val resized = overlayBounds()
        assertTrue(resized.jump.bottom < resized.footer.top)
        assertTrue(resized.jump.top >= resized.header.bottom)
        assertTrue(resized.jump.height + 1f >= initial.jump.height)
        assertTrue(resized.jump.width + 1f >= initial.jump.width)
        val message = bounds("bot98-test-message-1")
        assertTrue(message.right <= resized.jump.left)
        assertTrue(message.bottom < resized.footer.top)
        compose.runOnIdle {
            assertEquals(0, follow.jumpHeight)
            assertTrue(follow.jumpEndInset > 0)
        }
    }

    @Test
    fun narrowKeyboardDockAvoidsOnlyTheEditorRowOnTheTranscriptSide() {
        val messages = (1..10).map(::message)
        compose.setContent {
            MaterialTheme {
                val editorHeight = remember { mutableIntStateOf(0) }
                CompositionLocalProvider(
                    LocalAgentCompactConversation provides true,
                    LocalAgentNarrowKeyboardDock provides editorHeight,
                ) {
                    TranscriptFixture(
                        messages = messages,
                        area = touch * 5,
                        header = touch,
                        plan = touch,
                        editor = touch,
                    )
                }
            }
        }
        val bounds = overlayBounds()
        val editor = bounds(EDITOR)
        val plan = bounds(PLAN)
        assertTrue(bounds.jump.bottom < editor.top)
        assertTrue(bounds.jump.right < plan.left)
        assertTrue(bounds.transcript.right <= plan.left + 1f)
        assertTrue(bounds.transcript.bottom <= editor.top + 1f)
    }

    @Composable
    private fun TranscriptFixture(
        messages: List<PublishedMessage>,
        area: Dp,
        header: Dp,
        plan: Dp,
        editor: Dp,
        longTail: Boolean = false,
    ): AgentTranscriptFollow {
        val state = rememberLazyListState()
        val follow = remember(state) { AgentTranscriptFollow(state, mutableStateOf(false)) }
        val timeline = remember(messages) { BotCasualTimeline(messages) { false } }
        val unread = rememberBotCasualUnread(sessionId, timeline, state, true, true) { true }
        Box(Modifier.fillMaxWidth().height(area).consumeWindowInsets(WindowInsets.safeDrawing)) {
            LazyColumn(
                state = state,
                modifier = agentConversationTranscriptBounds(follow).then(follow.transcriptModifier),
                contentPadding = agentConversationTranscriptPadding(header, MusePaddings.screen, follow),
            ) {
                items(timeline.messages, key = { it.messageId }) { message ->
                    val height = if (longTail && message == messages.last()) area * 2 else touch
                    Box(
                        Modifier.fillMaxWidth().height(height).testTag("bot98-test-${message.messageId}"),
                        contentAlignment = Alignment.TopStart,
                    ) { Text(message.text) }
                }
                if (!longTail) items(8, key = { "task-$it" }) {
                    Box(Modifier.fillMaxWidth().height(touch))
                }
            }
            Box(Modifier.fillMaxWidth().height(header).testTag(HEADER))
            AgentConversationBottomOverlay(
                top = header,
                follow = follow,
                jump = {
                    BotCasualTranscriptJump(
                        unreadState = unread,
                        timeline = timeline,
                        firstMessageIndex = 0,
                        follow = follow,
                        isConversationVisible = true,
                        autoScroll = true,
                        reducedMotion = true,
                        isCurrentConversation = { true },
                    )
                },
                suggestions = {},
                task = { Box(Modifier.fillMaxWidth().height(plan).testTag(PLAN)) },
                pendingAction = {},
                composer = { Box(Modifier.fillMaxWidth().height(editor).testTag(EDITOR)) },
            )
        }
        return follow
    }

    private fun overlayBounds() = OverlayBounds(bounds(HEADER), bounds(TRANSCRIPT), bounds(FOOTER), bounds(JUMP))

    private fun bounds(tag: String): Rect = compose.onNodeWithTag(tag, useUnmergedTree = true)
        .fetchSemanticsNode().boundsInWindow

    private fun message(index: Int) = PublishedMessage(
        messageId = "message-$index",
        role = Role.BOT,
        text = "Message $index",
        createdAt = index.toLong(),
        seq = index.toLong(),
    )

    private data class OverlayBounds(val header: Rect, val transcript: Rect, val footer: Rect, val jump: Rect)

    private companion object {
        const val HEADER = "bot98_test_header"
        const val EDITOR = "bot98_test_editor"
        const val PLAN = "bot98_test_plan"
        const val TRANSCRIPT = "bot_conversation_transcript"
        const val FOOTER = "bot_conversation_footer"
        const val JUMP = "bot_casual_transcript_jump"
    }
}
