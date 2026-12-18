package io.zer0.muse.ui.groupchat

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupChatListStatesComposeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun loadingAndRetryPrecedeEmptyStateThatCreatesTheFirstGroup() {
        val list = MutableStateFlow(GroupChatListState())
        val assistant = AssistantEntity(id = "assistant", name = "Test member", allowGroupChat = true)
        val groupName = "Planning"
        val viewModel = mockk<GroupChatViewModel>(relaxed = true) {
            every { activeList } returns list
            every { state } returns MutableStateFlow(GroupChatUiState(assistants = listOf(assistant)))
            every { retryGroupList(archived = false) } answers { list.value = GroupChatListState() }
            coEvery { createChat(groupName, listOf(assistant.id), null, "round_robin", "standard", any()) } returns "new-group"
        }
        val opened = mutableListOf<String>()
        compose.setContent {
            MuseTheme { GroupChatListScreen(viewModel = viewModel, onOpenChat = { opened += it }) }
        }

        val busy = compose.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo.Indeterminate),
            useUnmergedTree = true,
        )
        val title = compose.onNodeWithText(label(R.string.groupchat_list_empty_title))
        val failure = compose.onNodeWithText(label(R.string.groupchat_list_load_failed))
        busy.assertCountEquals(1)
        title.assertDoesNotExist()

        compose.runOnIdle { list.value = GroupChatListState(loading = false, failed = true) }
        busy.assertCountEquals(0)
        title.assertDoesNotExist()
        failure.assertIsDisplayed()
        compose.onNodeWithText(label(R.string.common_retry)).performClick()
        verify(exactly = 1) { viewModel.retryGroupList(archived = false) }
        busy.assertCountEquals(1)

        compose.runOnIdle { list.value = GroupChatListState(loading = false) }
        busy.assertCountEquals(0)
        failure.assertDoesNotExist()
        title.assertIsDisplayed().assert(!hasClickAction())
        compose.onNodeWithText(label(R.string.groupchat_empty_hint)).assertDoesNotExist()
        val create = compose.onNode(hasText(label(R.string.groupchat_create_cd)) and hasClickAction())
        create.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertTrue(title.fetchSemanticsNode().boundsInRoot.bottom <= create.fetchSemanticsNode().boundsInRoot.top)
        create.performClick()

        compose.onNode(hasSetTextAction() and hasAnyAncestor(isDialog())).performTextInput(groupName)
        compose.onNodeWithText(assistant.name).performClick()
        compose.onNodeWithText(label(R.string.groupchat_create_btn)).performClick()
        compose.runOnIdle { assertEquals(listOf("new-group"), opened) }
    }

    private fun label(id: Int): String = compose.activity.getString(id)
}
