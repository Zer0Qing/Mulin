package io.zer0.muse.ui

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import io.zer0.muse.R
import io.zer0.muse.ui.chat.InputBar
import io.zer0.muse.ui.chat.MuseInputState
import io.zer0.muse.ui.common.MuseFloatingActionItem
import io.zer0.muse.ui.common.MuseFloatingActionMenu
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.groupchat.GroupChatInputBar
import io.zer0.muse.ui.theme.MuseFloatingMenuSizes
import io.zer0.muse.ui.theme.MuseIconSizes
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.nio.file.Files
import java.nio.file.Path

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w320dp-h480dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CompactChatControlsWiringTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `shared floating menu scrolls within its size tokens and preserves row touch targets`() {
        var clicked = -1
        compose.setContent {
            MaterialTheme {
                Box {
                    MuseFloatingActionMenu(
                        items = List(18) { index ->
                            MuseFloatingActionItem("item-$index", MuseIcons.chat, "Action $index") { clicked = index }
                        },
                        onDismiss = {},
                    )
                }
            }
        }

        val viewport = compose.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot
        val cap = compose.activity.resources.configuration.screenHeightDp.dp * MuseFloatingMenuSizes.windowHeightFraction
        val minWidth = with(compose.density) { MuseFloatingMenuSizes.minWidth.toPx() }
        val maxWidth = with(compose.density) { MuseFloatingMenuSizes.maxWidth.toPx() }
        assertTrue(viewport.width in (minWidth - 1f)..(maxWidth + 1f))
        assertTrue(viewport.height <= with(compose.density) { cap.toPx() } + 1f)

        val first = compose.onNodeWithText("Action 0").assertIsDisplayed()
        assertTouchTarget(first.fetchSemanticsNode().boundsInRoot)
        val last = compose.onNodeWithText("Action 17").assertIsNotDisplayed()
        last.performScrollTo().assertIsDisplayed()
        assertTouchTarget(last.fetchSemanticsNode().boundsInRoot)
        last.performTouchInput { click(Offset(center.x, bottom - 1f)) }
        compose.runOnIdle { assertEquals(17, clicked) }
    }

    @Test
    fun `single and group chat input islands share compact spacing tokens`() {
        val group = mutableStateOf(false)
        val draft = "First line\nSecond line"
        compose.setContent {
            MuseTheme {
                Box(Modifier.width(300.dp)) {
                    key(group.value) {
                        if (group.value) {
                            GroupChatInputBar(
                                chatId = "fixture",
                                text = draft,
                                enabled = true,
                                sending = false,
                                generating = false,
                                stopping = false,
                                canSend = true,
                                hasAttachments = false,
                                canOpenTools = true,
                                meetingAvailable = true,
                                members = emptyList(),
                                onTextChange = {},
                                onSend = {},
                                onStop = {},
                                onOpenTools = {},
                                meetingSheet = {},
                            )
                        } else {
                            InputBar(state = MuseInputState(text = draft, showMic = false, autoFocus = false))
                        }
                    }
                }
            }
        }

        val editor = compose.onNode(hasSetTextAction())
        val tools = compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_tools_cd))
        val send = compose.onNodeWithContentDescription(compose.activity.getString(R.string.action_send))
        val singleCompact = editor.fetchSemanticsNode().boundsInRoot
        val singleCompactTools = tools.fetchSemanticsNode().boundsInRoot
        val singleCompactSend = send.fetchSemanticsNode().boundsInRoot
        assertTouchTarget(singleCompactTools)
        assertTouchTarget(singleCompactSend)
        editor.performClick().assertIsFocused()
        val singleExpanded = editor.fetchSemanticsNode().boundsInRoot
        val singleExpandedTools = tools.fetchSemanticsNode().boundsInRoot
        val singleExpandedSend = send.fetchSemanticsNode().boundsInRoot
        assertTrue(singleExpanded.width > singleCompact.width)
        assertTrue(singleExpanded.height > singleCompact.height)
        assertTrue(singleExpanded.bottom <= singleExpandedSend.top)

        compose.runOnIdle { group.value = true }
        assertEquals(singleCompact, editor.fetchSemanticsNode().boundsInRoot)
        assertEquals(singleCompactTools, tools.fetchSemanticsNode().boundsInRoot)
        assertEquals(singleCompactSend, send.fetchSemanticsNode().boundsInRoot)
        editor.performClick().assertIsFocused()
        assertEquals(singleExpanded, editor.fetchSemanticsNode().boundsInRoot)
        assertEquals(singleExpandedTools, tools.fetchSemanticsNode().boundsInRoot)
        assertEquals(singleExpandedSend, send.fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun `compact input controls preserve 48dp touch target token`() {
        val inputBar = locate("src/main/java/io/zer0/muse/ui/chat/InputBar.kt")
        val groupInputBar = locate("src/main/java/io/zer0/muse/ui/groupchat/GroupChatDetailComponents.kt")
        assertTrue(inputBar.contains("size(MuseIconSizes.touchTarget)"))
        assertTrue(groupInputBar.contains("size = MuseIconSizes.touchTarget"))
    }

    private fun assertTouchTarget(bounds: Rect) {
        val target = with(compose.density) { MuseIconSizes.touchTarget.toPx() }
        assertTrue("Touch width was ${bounds.width}px, expected at least ${target}px", bounds.width >= target - 1f)
        assertTrue("Touch height was ${bounds.height}px, expected at least ${target}px", bounds.height >= target - 1f)
    }

    private fun locate(relativePath: String): String {
        val candidates =
            listOf(Path.of(relativePath), Path.of("app").resolve(relativePath.removePrefix("src/")))
        val path = candidates.firstOrNull(Files::exists)
            ?: error("Unable to locate $relativePath from ${System.getProperty("user.dir")}")
        return Files.newBufferedReader(path).use { it.readText() }
    }
}
