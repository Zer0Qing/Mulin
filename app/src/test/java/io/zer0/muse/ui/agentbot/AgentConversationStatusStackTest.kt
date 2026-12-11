package io.zer0.muse.ui.agentbot

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.mockk.mockk
import io.zer0.muse.R
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.ui.common.chat.ConversationStatusEvent
import io.zer0.muse.ui.common.chat.ConversationStatusKind
import io.zer0.muse.ui.common.chat.rememberConversationStatus
import io.zer0.muse.ui.theme.MusePaddings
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
class AgentConversationStatusStackTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val settings = mockk<SettingsRepository>(relaxed = true)

    @Test fun compactPillStaysSingleLineForLongPromptAndOpensSheetToRunAction() {
        val detail = "调研 2027 年中国大陆普通专升本各省份的考试大纲发布规律与报名时间，取样不少于 8 个省份并归纳早开、常规、晚开节奏"
        var opened = 0
        compose.setContent {
            MuseTheme {
                StatusBars("conversation", listOf(event("task", detail) { opened++ }))
            }
        }

        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(detail, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { read -> assertTrue(read(layouts)) }
        assertEquals(1, layouts.single().lineCount)

        pill().performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.chat_status_title)).assertIsDisplayed()
        compose.onNode(hasText("查看") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun multiStatusShowsCountPillAndOpensBottomSheetForIndividualActions() {
        val selected = mutableListOf<String>()
        compose.setContent {
            MuseTheme {
                StatusBars("conversation", listOf(
                    event("first", "待查看的审批") { selected += "first" },
                    event("second", "后台任务") { selected += "second" },
                ))
            }
        }

        compose.onNodeWithText("后台任务").assertDoesNotExist()
        pill().performClick()
        compose.onNodeWithText("后台任务").assertIsDisplayed()
        compose.onNode(hasText("后台任务") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(listOf("second"), selected) }
    }

    @Test fun pillCloseHidesCurrentConversationWithoutCrossingConversations() {
        val scope = mutableStateOf("conversation-a")
        val events = listOf(
            event("approval", "待查看的审批") {},
            event("task", "后台任务") {},
        )
        compose.setContent { MuseTheme { StatusBars(scope.value, events) } }

        compose.onNodeWithContentDescription(compose.activity.getString(R.string.chat_status_hide)).performClick()
        pill().assertDoesNotExist()

        compose.runOnIdle { scope.value = "conversation-b" }
        pill().assertIsDisplayed()
    }

    @Composable
    private fun StatusBars(conversationKey: String, events: List<ConversationStatusEvent>) {
        val presentation = key(conversationKey) {
            rememberConversationStatus(conversationKey, events, hiddenKinds = emptySet(), settings = settings)
        }
        AgentConversationStatusStack(
            conversationKey = conversationKey,
            events = presentation.visible,
            onHideEvent = presentation.hideEvent,
            hiddenKinds = presentation.hiddenKinds,
            onToggleKind = presentation.toggleKind,
            modifier = Modifier.padding(horizontal = MusePaddings.screen),
        )
    }

    private fun pill() = compose.onNode(SemanticsMatcher("Status pill") {
        it.config.getOrNull(SemanticsActions.OnClick)?.label == compose.activity.getString(R.string.agent_status_expand)
    })

    private fun event(id: String, detail: String, action: () -> Unit) = ConversationStatusEvent(
        id = id,
        kind = ConversationStatusKind.ACTION,
        detail = detail,
        actionLabel = "查看",
        action = action,
    )
}
