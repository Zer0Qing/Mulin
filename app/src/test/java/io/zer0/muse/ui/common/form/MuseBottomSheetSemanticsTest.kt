package io.zer0.muse.ui.common.form

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.ComponentDialog
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.agentdm.AgentDmRepository
import io.zer0.muse.data.agentdm.UserInboxSender
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.ui.agentdm.UserInboxScreen
import io.zer0.muse.ui.chat.ChatMoreMenuButton
import io.zer0.muse.ui.chat.ChatQuickAction
import io.zer0.muse.ui.chat.ChatReplyVersions
import io.zer0.muse.ui.chat.ChatReplyVersionsSheet
import io.zer0.muse.ui.common.icons.MuseIcons
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "en-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MuseBottomSheetSemanticsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val dismissAction = SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss)

    @Test
    fun moreHasOneNamedDismissActionAndReturnsToItsTrigger() {
        var actionRuns = 0
        compose.setContent {
            MuseTheme {
                ChatMoreMenuButton(
                    quickActions = listOf(ChatQuickAction("archive", MuseIcons.inbox, "Archive") { actionRuns++ }),
                    sessionRows = emptyList(),
                    toolRows = emptyList(),
                    onSearch = {},
                )
            }
        }

        val more = label(R.string.action_more)
        val opener = compose.onNodeWithContentDescription(more)
        focusKeyboardWindow()
        opener.performSemanticsAction(SemanticsActions.RequestFocus) { assertTrue(it()) }
        opener.assertIsFocused().performClick()
        val menu = pane(more)
        compose.onNode(menu).assertIsDisplayed()
        val archive = compose.onNode(hasAnyAncestor(menu) and hasText("Archive"))
        archive.assertIsDisplayed()
        scrim()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.HideFromAccessibility))
        compose.onAllNodes(dismissAction).assertCountEquals(1)

        dismiss(more)
        compose.onNode(menu).assertDoesNotExist()
        opener.assertIsFocused().performClick()
        archive.performClick()
        compose.onNode(menu).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, actionRuns) }
    }

    @Test
    fun inboxSenderPickerClosesWithoutApplyingAFilterAndReopensWithTheExistingSelection() {
        val inbox = mockk<AgentDmRepository> {
            every { observeUserInboxSenders() } returns flowOf(listOf(UserInboxSender("writer-id", "Writer")))
            every { observeUserInbox(any(), any(), any()) } returns flowOf(AgentDmRepository.UserInbox(emptyList(), false))
        }
        val assistants = mockk<AssistantRepository> {
            every { observeAll } returns flowOf(emptyList())
        }
        compose.setContent {
            MuseTheme {
                UserInboxScreen(onBack = {}, onOpenMessage = {}, repository = inbox, assistantRepository = assistants)
            }
        }

        val filter = label(R.string.user_inbox_filter_sender)
        val opener = compose.onNodeWithContentDescription(filter)
        val all = compose.onNode(hasText(label(R.string.user_inbox_all_senders)) and hasAnyAncestor(pane(filter)))
        val writer = compose.onNode(hasText("Writer") and hasAnyAncestor(pane(filter)))
        opener.performClick()
        all.assertIsSelected()
        dismiss(filter)
        compose.onNode(pane(filter)).assertDoesNotExist()
        opener.assertIsDisplayed().performClick()
        all.assertIsSelected()
        writer.performClick()
        compose.onNode(pane(filter)).assertDoesNotExist()
        opener.performClick()
        writer.assertIsSelected()
        compose.runOnIdle {
            verify(exactly = 1) { inbox.observeUserInbox("writer-id", false, any()) }
        }
    }

    @Test
    fun replyVersionSwitchBlocksOutsideAndBackUntilTheSwitchFinishes() {
        val first = UIMessage(role = MessageRole.ASSISTANT, content = "First version")
        val second = UIMessage(role = MessageRole.ASSISTANT, content = "Second version")
        val comparison = ChatReplyVersions(question = null, replies = listOf(first, second), selectedId = first.id)
        var switching by mutableStateOf(true)
        var open by mutableStateOf(true)
        var dismissals = 0
        compose.setContent {
            MuseTheme {
                if (open) {
                    ChatReplyVersionsSheet(
                        comparison = comparison,
                        canSwitch = true,
                        switching = switching,
                        switchFailed = false,
                        onDismiss = {
                            dismissals++
                            open = false
                        },
                        onSelect = { error("A closing gesture must not select a version") },
                    )
                }
            }
        }

        val versions = label(R.string.ui107_chat_reply_versions)
        compose.onNode(hasText("Second version") and hasAnyAncestor(pane(versions))).assertIsNotEnabled()
        compose.onNode(dismissAction).assertDoesNotExist()
        tapOutside()
        back()
        compose.onNode(pane(versions)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, dismissals)
            switching = false
        }
        dismiss(versions)
        compose.onNode(pane(versions)).assertDoesNotExist()
        compose.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun disablingBackPreviewStillDeliversEachCloseRequestToTheDraftOwner() {
        var dismissals = 0
        compose.setContent {
            MuseTheme {
                MuseBottomSheet(
                    onDismissRequest = { dismissals++ },
                    canDismiss = { false },
                    paneTitle = "Draft options",
                ) {
                    Spacer(Modifier.height(220.dp))
                }
            }
        }

        tapOutside()
        compose.runOnIdle { assertEquals(1, dismissals) }
        back()
        compose.runOnIdle { assertEquals(2, dismissals) }
        compose.onNodeWithTag("muse-sheet-handle").performTouchInput {
            down(center)
            moveBy(Offset(0f, 150f))
            up()
        }
        compose.runOnIdle { assertEquals(3, dismissals) }
        dismiss("Draft options")
        compose.runOnIdle { assertEquals(4, dismissals) }
        compose.onNode(pane("Draft options")).assertIsDisplayed()
    }

    private fun focusKeyboardWindow() {
        compose.runOnIdle {
            val controller = ReflectionHelpers.getField<ActivityController<ComponentActivity>>(
                shadowOf(compose.activity),
                "controller",
            )
            controller.windowFocusChanged(true)
            InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
            ReflectionHelpers.callInstanceMethod<Unit>(
                compose.activity.window.decorView.viewTreeObserver,
                "dispatchOnTouchModeChanged",
                ClassParameter.from(Boolean::class.java, false),
            )
        }
        compose.mainClock.advanceTimeByFrame()
    }

    private fun dismiss(title: String) {
        val label = label(R.string.muse_bottom_sheet_dismiss)
        val node = compose.onNode(dismissAction and hasContentDescription(label) and hasAnyAncestor(pane(title)))
        node.assertHasClickAction().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals(label, node.fetchSemanticsNode().config[SemanticsActions.Dismiss].label)
        node.performSemanticsAction(SemanticsActions.Dismiss) { assertTrue(it()) }
    }

    private fun pane(title: String) = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, title)

    private fun scrim() = compose.onNodeWithTag("muse-sheet-scrim", useUnmergedTree = true)

    private fun tapOutside() = scrim().performTouchInput { click(Offset(5f, 5f)) }

    private fun back() {
        compose.runOnIdle {
            val dialog = requireNotNull(ShadowDialog.getLatestDialog() as? ComponentDialog)
            dialog.onBackPressedDispatcher.onBackPressed()
        }
        compose.waitForIdle()
    }

    private fun label(id: Int) = compose.activity.getString(id)
}

