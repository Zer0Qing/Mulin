package io.zer0.muse.ui.chat

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Magnifier
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuItem
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuKeys
import androidx.compose.foundation.text.contextmenu.data.TextContextMenuSession
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AssistantReaction
import io.zer0.muse.data.agentbot.BotAnnotationService
import io.zer0.muse.data.groupchat.GroupChatMessageEntity
import io.zer0.muse.tools.NativeChatDestination
import io.zer0.muse.ui.agentbot.AgentMessageBubble
import io.zer0.muse.ui.common.chat.AssistantReactionBubbleCorner
import io.zer0.muse.ui.groupchat.GroupChatMessageBubble
import io.zer0.muse.ui.navigation.LocalNativeChatLinkOpener
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [33],
    application = Application::class,
    qualifiers = "en-rUS-w411dp-h891dp-mdpi",
    shadows = [MessageBodyGestureTest.MagnifierSurfaceShadow::class],
)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MessageBodyGestureTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val clipboard get() = requireNotNull(compose.activity.getSystemService(ClipboardManager::class.java))
    private val menuTitle get() = compose.activity.getString(R.string.chat_message_menu_actions)

    @Test fun holdingAndDraggingUserTextCopiesOnlyTheSelectedRangeOnCopy() {
        assertPartialCopy(MessageRole.USER, "alpha bravo charlie delta", "alpha bravo charlie delta")
    }

    @Test fun holdingAndDraggingMarkdownNextToALinkStartsSelection() {
        assertPartialCopy(MessageRole.ASSISTANT, "alpha bravo charlie [delta](https://example.com)", "alpha bravo charlie delta")
    }

    @Test fun actualSelectionMenuCopiesOnlyTheDraggedRangeAndCloses() {
        val source = "alpha bravo charlie delta"
        compose.runOnUiThread { clipboard.setPrimaryClip(ClipData.newPlainText("seed", "unchanged")) }
        compose.setContent { MuseTheme { Bubble(UIMessage(role = MessageRole.USER, content = source)) } }
        val body = compose.onNodeWithText(source, useUnmergedTree = true)
        val start = body.characterCenter(source.indexOf("bravo") + 2)
        val end = body.characterCenter(source.indexOf("charlie") + 3)
        body.performTouchInput { down(start) }
        compose.mainClock.advanceTimeBy(650)
        body.performTouchInput { moveTo(end) }
        val menu = compose.onNodeWithTag("message-selection-menu", useUnmergedTree = true)
        menu.assertDoesNotExist()
        body.performTouchInput { up() }
        // The popup is installed by the selection session on a subsequent frame.
        val menus = compose.onAllNodesWithTag("message-selection-menu", useUnmergedTree = true)
        compose.waitUntil { menus.fetchSemanticsNodes().size == 1 }
        menu.assertExists()
        assertEquals("unchanged", clipboardText())
        compose.onNodeWithText(compose.activity.getString(android.R.string.copy)).performClick()
        compose.waitUntil { clipboardText() != "unchanged" }
        val copied = clipboardText()
        assertTrue("bravo" in copied && "char" in copied && "alpha" !in copied && "delta" !in copied)
        compose.waitUntil { menus.fetchSemanticsNodes().isEmpty() }
        menu.assertDoesNotExist()
    }

    private fun assertPartialCopy(role: MessageRole, source: String, rendered: String) {
        val toolbar = SelectionToolbar()
        compose.runOnUiThread { clipboard.setPrimaryClip(ClipData.newPlainText("seed", "unchanged")) }
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalTextContextMenuToolbarProvider provides toolbar) {
                    Bubble(UIMessage(role = role, content = source))
                }
            }
        }
        val body = compose.onNodeWithText(rendered, useUnmergedTree = true)
        val start = body.characterCenter(rendered.indexOf("bravo") + 2)
        val end = body.characterCenter(rendered.indexOf("charlie") + 3)
        body.performTouchInput { down(start) }
        compose.mainClock.advanceTimeBy(650)
        body.performTouchInput {
            moveTo(end)
            up()
        }
        compose.onAllNodesWithText(menuTitle).assertCountEquals(0)
        compose.waitUntil { toolbar.data != null }
        compose.runOnIdle {
            assertEquals("unchanged", clipboardText())
            toolbar.requestCopy()
        }
        compose.waitUntil { clipboardText() != "unchanged" }
        val copied = clipboardText()
        assertTrue(copied.contains("bravo"))
        assertTrue(copied.contains("char"))
        assertTrue(!copied.contains("alpha") && !copied.contains("delta"))
    }

    @Test fun tappingAndScrollingDoNotOpenMenuAndEachDoubleTapTargetsTheDisplayedVersion() {
        val user = UIMessage(role = MessageRole.USER, content = "A question from the user")
        val replies = listOf(
            UIMessage(role = MessageRole.ASSISTANT, content = "First answer"),
            UIMessage(role = MessageRole.ASSISTANT, content = "Second answer"),
        )
        val version = mutableStateOf(0)
        val copied = mutableListOf<String>()
        val scroll = ScrollState(0)
        compose.setContent {
            MuseTheme {
                Column(Modifier.height(360.dp).verticalScroll(scroll)) {
                    Spacer(Modifier.height(96.dp))
                    Bubble(user, onCopy = { copied.add(it) })
                    Bubble(replies[version.value], onCopy = { copied.add(it) })
                    Spacer(Modifier.height(440.dp))
                }
            }
        }
        val body = compose.onNodeWithText(user.content, useUnmergedTree = true)
        body.performTouchInput { click() }
        compose.onAllNodesWithText(menuTitle).assertCountEquals(0)
        body.performTouchInput {
            advanceEventTime(650)
            swipe(center, center - Offset(0f, 58f), durationMillis = 300)
        }
        compose.runOnIdle { assertTrue(scroll.value > 0) }
        compose.onAllNodesWithText(menuTitle).assertCountEquals(0)
        body.performTouchInput {
            advanceEventTime(650)
            doubleClick()
        }
        compose.onAllNodesWithText(menuTitle).assertCountEquals(1)
        copyFromSheet()
        compose.runOnIdle { version.value = 1 }
        compose.onNodeWithText(replies.last().content, useUnmergedTree = true).performTouchInput { doubleClick() }
        compose.onAllNodesWithText(menuTitle).assertCountEquals(1)
        copyFromSheet()
        compose.runOnIdle { assertEquals(listOf(user.content, replies.last().content), copied) }
    }

    @Test fun botAndGroupUseTheSameBodyGestureWithoutStealingMultiSelect() {
        val group = GroupChatMessageEntity("group-message", "room", "user", "user", "User", "Group message body")
        val bot = AgentBotUiState.PublishedMessage("bot-message", AgentBotUiState.Role.BOT, "BOT message body", 1L)
        val selecting = mutableStateOf(false)
        var groupMenus = 0
        var picked = 0
        compose.setContent {
            MuseTheme {
                Column {
                    GroupChatMessageBubble(
                        group,
                        emptyList(),
                        onOpenMenu = { groupMenus++ },
                        selectionMode = selecting.value,
                        onSelectToggle = { picked++ },
                        assistantReactions = listOf(reactionFor(group.id, group.body)),
                        reactionNames = mapOf("member" to "Juniper"),
                    )
                    AgentMessageBubble(bot, emptyList(), onDelete = {}, onReact = {}, onRemoveReaction = {})
                }
            }
        }
        val body = compose.onNodeWithText(group.body, useUnmergedTree = true)
        val corner = compose.onNodeWithContentDescription("Juniper reacted with 👍", useUnmergedTree = true)
        corner.assertHasNoClickAction().performTouchInput { doubleClick() }
        compose.runOnIdle { assertEquals(0, groupMenus) }
        body.performTouchInput { doubleClick() }
        compose.runOnIdle { assertEquals(1, groupMenus) }
        compose.runOnIdle { selecting.value = true }
        body.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, picked)
            assertEquals(1, groupMenus)
        }
        compose.onNodeWithText(bot.text, useUnmergedTree = true).performTouchInput { doubleClick() }
        compose.onAllNodesWithText(menuTitle).assertCountEquals(1)
    }

    @Test fun thePaintedOverlapPassesTheTapToTheMessageCorner() {
        var taps = 0
        compose.setContent {
            MuseTheme {
                AssistantReactionBubbleCorner(
                    reactions = listOf(reactionFor("fixture", "Message")),
                    assistantNames = mapOf("member" to "Juniper"),
                    showNames = true,
                ) {
                    Box(Modifier.size(200.dp, 70.dp).testTag("reaction-target").clickable { taps++ })
                }
            }
        }
        compose.onNodeWithContentDescription("Juniper reacted with 👍", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("reaction-target").performTouchInput {
            click(Offset(width - 24f, height - 1f))
        }
        compose.runOnIdle { assertEquals(1, taps) }
    }

    @Test fun nativeLinkAndCodeCopyKeepTheirOwnTapTargets() {
        val destination = NativeChatDestination.Page.DIAGNOSTICS
        val source = "Read [diagnostics](${destination.url}) first.\n\n```text\ncopy this line\n```"
        val opened = mutableListOf<NativeChatDestination>()
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalNativeChatLinkOpener provides { _, page -> opened.add(page) }) {
                    Bubble(UIMessage(role = MessageRole.ASSISTANT, content = source))
                }
            }
        }
        val body = compose.onNodeWithText("Read diagnostics first.", useUnmergedTree = true)
        val link = body.characterCenter(7)
        body.performTouchInput { click(link) }
        compose.runOnIdle { assertEquals(listOf(destination), opened) }
        compose.onAllNodesWithText(menuTitle).assertCountEquals(0)
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.markdown_copy_code_cd))
            .performTouchInput { click() }
        compose.runOnIdle { assertEquals("copy this line", clipboardText().trim()) }
        compose.onAllNodesWithText(menuTitle).assertCountEquals(0)
        val prose = body.characterCenter(1)
        body.performTouchInput { doubleClick(prose) }
        compose.onAllNodesWithText(menuTitle).assertCountEquals(1)
    }

    @Test fun secondaryClickAndAccessibilityActionOpenTheSameGroupMessageMenu() {
        val message = GroupChatMessageEntity("message", "room", "user", "user", "User", "Text with menu actions")
        var opens = 0
        compose.setContent { MuseTheme { GroupChatMessageBubble(message, emptyList(), onOpenMenu = { opens++ }) } }
        val body = compose.onNodeWithText(message.body, useUnmergedTree = true)
        body.performMouseInput { click(button = MouseButton.Secondary) }
        compose.runOnIdle { assertEquals(1, opens) }
        val actions = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions), useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        compose.runOnIdle {
            assertTrue(actions.single { it.label == menuTitle }.action())
            assertEquals(2, opens)
        }
    }

    @Composable
    private fun Bubble(message: UIMessage, onCopy: (String) -> Unit = {}) {
        MessageBubble(
            msg = message,
            isStreaming = false,
            isLastAssistant = message.role == MessageRole.ASSISTANT,
            isTranslating = false,
            onEdit = null,
            onQuote = {},
            onRegenerate = {},
            onTranslate = {},
            onCopyMessage = onCopy,
            showAvatar = false,
            assistantReactions = if (message.role == MessageRole.USER) {
                listOf(reactionFor(message.id.toString(), message.content))
            } else {
                emptyList()
            },
            reactionNames = mapOf("member" to "Juniper"),
        )
    }

    private fun reactionFor(messageId: String, content: String) =
        AssistantReaction(messageId, BotAnnotationService.hashOf(content), "member", "👍").toAnnotation("fixture")

    private fun copyFromSheet() {
        // The sheet has its own Compose root. Its scrim is a stable marker for the active menu.
        compose.onNodeWithTag("muse-sheet-scrim").assertExists()
        compose.onNodeWithText(compose.activity.getString(R.string.common_copy)).performTouchInput { click() }
    }

    private fun SemanticsNodeInteraction.characterCenter(index: Int): Offset {
        val layouts = mutableListOf<TextLayoutResult>()
        performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        return layouts.single().getBoundingBox(index).center
    }

    private fun clipboardText(): String = clipboard.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()

    @Suppress("UNUSED_PARAMETER")
    @Implements(Magnifier::class)
    class MagnifierSurfaceShadow {
        // The emulator-free test still dispatches selection gestures, but Robolectric has no magnifier surface.
        @Implementation fun show(sourceX: Float, sourceY: Float) = Unit

        @Implementation fun show(sourceX: Float, sourceY: Float, windowX: Float, windowY: Float) = Unit

        @Implementation fun update() = Unit

        @Implementation fun dismiss() = Unit
    }

    private class SelectionToolbar : TextContextMenuProvider {
        @Volatile var data: TextContextMenuDataProvider? = null
            private set

        override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
            data = dataProvider
            try {
                awaitCancellation()
            } finally {
                data = null
            }
        }

        fun requestCopy() {
            val copy = requireNotNull(data).data().components.filterIsInstance<TextContextMenuItem>()
                .single { it.key === TextContextMenuKeys.CopyKey }
            copy.onClick(object : TextContextMenuSession {
                override fun close() = Unit
            })
        }
    }
}
