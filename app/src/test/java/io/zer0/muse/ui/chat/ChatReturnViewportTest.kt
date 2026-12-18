package io.zer0.muse.ui.chat

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.common.forReading
import io.zer0.muse.ui.common.form.JumpRailAnchor
import io.zer0.muse.ui.common.form.JumpRailAnchors
import io.zer0.muse.ui.common.form.museJumpRail
import io.zer0.muse.ui.common.surface.MusePageScaffold
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MusePaddings
import io.zer0.muse.ui.theme.MuseSpacing
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-rUS-w360dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChatReturnViewportTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun scrolledActionsCannotDrawOrReceiveTapsBehindTheChangingHeader() {
        val state = LazyListState()
        val rowHeight = MuseIconSizes.touchTarget
        val header = mutableStateOf(rowHeight * 2)
        val taps = mutableListOf<Int>()
        val navigation = mutableListOf<Boolean>()
        val anchors = JumpRailAnchors(List(32) { JumpRailAnchor(it, "row-$it") })
        compose.setContent {
            MuseTheme {
                Box(Modifier.fillMaxSize().testTag("screen")) {
                    MusePageScaffold(
                        enableAutoBackdrop = false,
                        topBar = { Box(Modifier.fillMaxWidth().height(header.value).testTag("header")) },
                    ) { padding ->
                        val viewport = remember(padding) { ChatMessageViewport(padding, ChatSurface.FULL) }
                        LazyColumn(
                            state = state,
                            modifier = Modifier.fillMaxSize().then(viewport.modifier)
                                .museJumpRail(
                                    state, "fixture", viewport.contentPadding, MuseSpacing.sm, { anchors },
                                    onNavigationChanged = { navigation += it },
                                ),
                            contentPadding = viewport.contentPadding,
                        ) {
                            items(32, key = { "row-$it" }) { index ->
                                Box(
                                    Modifier.fillMaxWidth().height(rowHeight).background(MaterialTheme.colorScheme.primary)
                                        // 边缘操作行覆盖整宽，普通正文两侧留出拖动区。
                                        .then(if (index == 8) Modifier else Modifier.padding(horizontal = MusePaddings.screen))
                                        .clickable { taps += index }.testTag("action-$index"),
                                )
                            }
                        }
                    }
                }
            }
        }
        val screen = compose.onNodeWithTag("screen")
        fun headerBottom() = compose.onNodeWithTag("header").fetchSemanticsNode().boundsInRoot.bottom
        val height = compose.onNodeWithTag("action-0").fetchSemanticsNode().boundsInRoot.height
        assertEquals(headerBottom(), compose.onNodeWithTag("action-0").fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.runOnIdle { state.requestScrollToItem(8, (height / 2).toInt()) }
        for (lines in listOf(2, 4, 1)) {
            compose.runOnIdle { header.value = rowHeight * lines }
            val edge = headerBottom()
            val hidden = Offset(height, edge - height / 4)
            val visible = Offset(height, edge + height / 4)
            screen.performTouchInput {
                click(hidden)
                click(Offset(right - 1f, hidden.y))
            }
            compose.runOnIdle { assertTrue("Tap behind header reached $taps", taps.isEmpty()) }
            val origin = screen.fetchSemanticsNode().positionInWindow
            compose.runOnIdle {
                val decor = compose.activity.window.decorView
                val frame = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                decor.draw(Canvas(frame))
                fun pixel(at: Offset) = frame.getPixel((origin.x + at.x).toInt(), (origin.y + at.y).toInt())
                assertNotEquals(pixel(hidden), pixel(visible))
                assertEquals(pixel(hidden), pixel(Offset(height, edge / 4)))
                assertEquals(pixel(visible), pixel(Offset(height, edge + height)))
            }
            assertEquals(edge, compose.onNodeWithTag("action-8").fetchSemanticsNode().boundsInRoot.top, 1f)
            assertEquals(edge + height / 2, compose.onNodeWithTag("action-9").fetchSemanticsNode().boundsInRoot.top, 1f)
            screen.performTouchInput { click(visible) }
            compose.runOnIdle {
                assertEquals(listOf(8), taps)
                taps.clear()
            }
            screen.performTouchInput { click(Offset(right - 1f, visible.y)) }
            compose.runOnIdle {
                assertEquals(listOf(8), taps)
                taps.clear()
                assertEquals(8, state.firstVisibleItemIndex)
                assertEquals((height / 2).toInt(), state.firstVisibleItemScrollOffset)
            }
        }
        screen.performTouchInput {
            down(Offset(right - 1f, centerY))
            advanceEventTime(750L)
            moveTo(Offset(right - 1f, bottom - 1f))
            up()
        }
        compose.runOnIdle {
            assertEquals(listOf(true, false), navigation)
            assertFalse(state.canScrollForward)
            assertTrue(taps.isEmpty())
        }
    }

    @Test
    fun embeddedSurfacesKeepTheirInsetsAndAllComposersKeepBottomClearance() {
        val padding = PaddingValues(top = MuseIconSizes.touchTarget, bottom = MuseIconSizes.touchTarget)
        val full = ChatMessageViewport(padding, ChatSurface.FULL)
        for (surface in listOf(ChatSurface.AGENT, ChatSurface.MINI_PHONE, ChatSurface.HOME_DRAWER_TASK)) {
            val embedded = ChatMessageViewport(padding, surface)
            assertEquals(Modifier, embedded.modifier)
            assertEquals(padding.calculateTopPadding(), embedded.contentPadding.calculateTopPadding())
            assertEquals(full.contentPadding.calculateBottomPadding(), embedded.contentPadding.calculateBottomPadding())
        }
        assertTrue(full.contentPadding.calculateBottomPadding() > padding.calculateBottomPadding())
    }

    @Test
    fun toolTextKeepsItsOwnIdentityAndAnAssistantCardStillBelongsToTheReply() {
        val tool = UIMessage(role = MessageRole.TOOL, content = "Synthetic tool output")
        val reply = UIMessage(role = MessageRole.ASSISTANT, content = "Synthetic reply")
        val card = reply.copy(content = "", toolCallInfo = ToolCallInfo("show_card", "{}", "{}", true))
        assertTrue(isRenderableChatMessage(tool, ChatPreferences().forReading().showToolCallDetails))
        assertFalse(isRenderableChatMessage(tool, ChatPreferences(showProcess = false).forReading().showToolCallDetails))
        assertFalse(isRenderableChatMessage(tool, showToolCallDetails = false))
        assertFalse(isRenderableChatMessage(tool.copy(role = MessageRole.SYSTEM)))
        assertTrue(isRenderableChatMessage(card, showToolCallDetails = false))
        assertFalse(startsChatMessageGroup(reply, card))
        assertTrue(startsChatMessageGroup(reply, tool))
        assertTrue(startsChatMessageGroup(tool, reply))
        assertFalse(startsChatMessageGroup(tool, tool.copy(content = "More output")))
    }

    @Test
    fun standaloneToolIsLabelledWithoutTheAssistantName() {
        val tool = UIMessage(role = MessageRole.TOOL, content = "Synthetic tool output")
        val assistant = AssistantEntity(id = "fixture", name = "Synthetic assistant")
        val message = mutableStateOf(tool)
        compose.setContent {
            MuseTheme {
                MessageBubble(
                    msg = message.value,
                    assistant = assistant,
                    isStreaming = false,
                    isLastAssistant = false,
                    isTranslating = false,
                    onEdit = null,
                    onQuote = {},
                    onRegenerate = null,
                    onTranslate = {},
                )
            }
        }
        val label = compose.activity.getString(R.string.favorites_role_tool)
        compose.onNodeWithText(tool.content, substring = true).assertIsDisplayed()
        compose.onNodeWithText(assistant.name).assertDoesNotExist()
        compose.onNodeWithText(label).assertIsDisplayed()
        compose.runOnIdle { message.value = UIMessage(role = MessageRole.ASSISTANT, content = "Synthetic reply") }
        compose.onNodeWithText(assistant.name).assertIsDisplayed()
        compose.onNodeWithText(label).assertDoesNotExist()
    }
}
