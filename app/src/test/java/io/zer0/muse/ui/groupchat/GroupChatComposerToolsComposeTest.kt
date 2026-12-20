package io.zer0.muse.ui.groupchat

import android.app.Application
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import io.zer0.muse.R
import io.zer0.muse.ui.chat.InputBar
import io.zer0.muse.ui.chat.MuseInputState
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w320dp-h640dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupChatComposerToolsComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun groupMenuClosesBeforeDispatchingEachAvailableAction() = withReducedMotion {
        val actions = mutableListOf<String>()
        var visible by mutableStateOf(true)
        var fileCount by mutableStateOf(0)
        compose.setContent {
            MuseTheme {
                if (visible) {
                    GroupChatComposerToolSheet(
                        fileCount = fileCount,
                        canEditMemberModels = true,
                        onPickMedia = { actions += "media" },
                        onPickGalleryImages = { actions += "recent" },
                        onCapturePhoto = { actions += "camera" },
                        onPickDocument = { actions += "file" },
                        onPickKnowledge = { actions += "knowledge" },
                        onPickPromptTemplate = { actions += "template" },
                        onExpandInput = { actions += "fullscreen" },
                        onEditMemberModels = { actions += "models" },
                        onOpenSkills = { actions += "skills" },
                        onDismiss = {
                            actions += "dismiss"
                            visible = false
                        },
                    )
                }
            }
        }

        compose.onNodeWithText(label(R.string.chat_web_search_cd)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.chat_deep_thinking_cd)).assertDoesNotExist()
        val toolActions = listOf(
            label(R.string.chat_tool_camera) to "camera",
            label(R.string.native_chat_gallery) to "media",
            attachmentLabel(0) to "file",
            label(R.string.home_drawer_hub_knowledge) to "knowledge",
            label(R.string.native_chat_prompts) to "template",
            label(R.string.chat_input_action_fullscreen) to "fullscreen",
            label(R.string.settings141_chat_member_models) to "models",
            label(R.string.chat_tool_skills) to "skills",
        )
        for ((name, _) in toolActions) {
            compose.runOnIdle { visible = true }
            compose.onNodeWithTag("muse-sheet-scrim").assertExists()
            revealTool(name).assertIsDisplayed().performClick()
            compose.onNodeWithTag("muse-sheet-scrim").assertDoesNotExist()
        }
        compose.runOnIdle {
            assertEquals(toolActions.flatMap { (_, action) -> listOf("dismiss", action) }, actions)
            fileCount = GROUP_FILE_EXCERPT_LIMIT
        }
        compose.runOnIdle { visible = true }
        val fullAttachmentLabel = attachmentLabel(GROUP_FILE_EXCERPT_LIMIT)
        compose.onNodeWithText(fullAttachmentLabel).assertExists()
        revealTool(fullAttachmentLabel).assertIsDisplayed().assertIsNotEnabled()
    }

    @Test
    fun groupComposerMovesFromCompactToExpandedAndKeepsToolsAndMeetingSeparate() {
        val actions = mutableListOf<String>()
        var groupId by mutableStateOf("a")
        lateinit var focus: FocusManager
        compose.setContent {
            MuseTheme {
                focus = LocalFocusManager.current
                val active = groupId
                GroupChatInputBar(
                    chatId = active,
                    text = if (active == "a") "Group draft" else "",
                    enabled = true,
                    sending = false,
                    generating = false,
                    stopping = false,
                    canSend = true,
                    hasAttachments = active == "b",
                    canOpenTools = true,
                    meetingAvailable = true,
                    members = emptyList(),
                    onTextChange = { actions += "$active:edit" },
                    onSend = { actions += "$active:send" },
                    onStop = { actions += "$active:stop" },
                    onOpenTools = { actions += "$active:tools" },
                    meetingSheet = { dismiss ->
                        GroupChatMeetingSheet(
                            onOpenMembers = { actions += "$active:members" },
                            onLaunchVote = { actions += "$active:vote" },
                            onLaunchSummary = { actions += "$active:summary" },
                            onOpenContext = { actions += "$active:context" },
                            onMentionMember = { actions += "$active:mention" },
                            onWhisper = { actions += "$active:whisper" },
                            onEditGroup = { actions += "$active:editGroup" },
                            onDismiss = dismiss,
                        )
                    },
                )
            }
        }
        val editor = compose.onNode(hasSetTextAction())
        val plus = compose.onNodeWithContentDescription(label(R.string.chat_tools_cd))
        val meeting = compose.onNodeWithContentDescription(label(R.string.groupchat_meeting))
        val vote = compose.onNodeWithText(label(R.string.groupchat_tool_vote))

        val compact = editor.fetchSemanticsNode().boundsInRoot
        meeting.assertDoesNotExist()
        plus.assertIsDisplayed().performClick()
        vote.assertDoesNotExist()

        editor.performClick()
        val expanded = editor.fetchSemanticsNode().boundsInRoot
        assertTrue(expanded.width > compact.width)
        meeting.assertIsDisplayed().assertIsEnabled()
        assertTrue(plus.fetchSemanticsNode().boundsInRoot.right <= meeting.fetchSemanticsNode().boundsInRoot.left)
        compose.runOnIdle { focus.clearFocus() }
        meeting.assertDoesNotExist()
        assertEquals(compact.width, editor.fetchSemanticsNode().boundsInRoot.width, 1f)

        editor.performClick()
        meeting.performClick()
        vote.assertIsDisplayed()
        compose.runOnIdle { groupId = "b" }
        vote.assertDoesNotExist()
        meeting.assertDoesNotExist()

        editor.performClick()
        meeting.performClick()
        vote.performClick()
        compose.onNodeWithContentDescription(label(R.string.action_send)).assertIsEnabled().performClick()
        compose.runOnIdle {
            assertEquals(listOf("a:tools", "b:vote", "b:send"), actions)
            groupId = "a"
        }
        vote.assertDoesNotExist()
    }

    @Test
    fun ordinaryComposerHasNoMeetingActionWhenExpanded() {
        compose.setContent {
            MuseTheme {
                Box {
                    InputBar(state = MuseInputState(text = "Draft", showMic = false, autoFocus = false))
                }
            }
        }
        compose.onNode(hasSetTextAction()).performClick()
        compose.onNodeWithContentDescription(label(R.string.chat_tools_cd)).assertIsDisplayed()
        compose.onNodeWithContentDescription(label(R.string.groupchat_meeting)).assertDoesNotExist()
    }

    @Test
    fun groupTitleKeepsMembersAndNavigationAvailableAtLargeFontScaleAndReducedMotion() = withReducedMotion {
        val actions = mutableListOf<String>()
        compose.setContent {
            MuseTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.6f)) {
                    GroupChatTitleBar(
                        name = "周末计划讨论",
                        memberCount = 4,
                        onBack = { actions += "back" },
                        onShowMembers = { actions += "members" },
                        menuOpen = false,
                        onOpenMenu = { actions += "menu" },
                        onStopReading = { actions += "stop" },
                    )
                }
            }
        }
        compose.onNodeWithText("周末计划讨论").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.groupchat_members_title, 4))
            .assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(label(R.string.action_back)).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(label(R.string.chat_tts_stop)).assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription(label(R.string.chat_top_menu_cd)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("members", "back", "stop", "menu"), actions) }
    }

    private fun withReducedMotion(test: () -> Unit) {
        val resolver = compose.activity.contentResolver
        val previousScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            test()
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, previousScale)
        }
    }

    private fun label(resource: Int): String = compose.activity.getString(resource)

    private fun revealTool(name: String): SemanticsNodeInteraction {
        val tool = compose.onNodeWithText(name)
        val row = compose.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange) and
                hasAnyDescendant(hasText(name)),
            useUnmergedTree = true,
        )
        compose.mainClock.autoAdvance = false
        try {
            compose.mainClock.advanceTimeBy(64)
            repeat(8) {
                if (tool.isDisplayed()) return tool
                val width = row.fetchSemanticsNode().boundsInRoot.width
                row.performSemanticsAction(SemanticsActions.ScrollBy) { scroll ->
                    assertTrue(scroll(width / 2, 0f))
                }
                compose.mainClock.advanceTimeBy(500)
            }
            val range = row.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange]
            assertTrue("$name is still clipped at offset ${range.value()} of ${range.maxValue()}", tool.isDisplayed())
            return tool
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    private fun attachmentLabel(count: Int): String = compose.activity.getString(
        R.string.groupchat_file_count_label,
        label(R.string.chat_tool_attachment),
        count,
        GROUP_FILE_EXCERPT_LIMIT,
    )
}
