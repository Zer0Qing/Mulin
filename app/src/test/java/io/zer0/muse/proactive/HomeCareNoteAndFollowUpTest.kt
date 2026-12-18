package io.zer0.muse.proactive

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import io.zer0.muse.data.HomeSummaryRecord
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.agentbot.AgentStreamCoordinator
import io.zer0.muse.data.agentbot.BotCardKind
import io.zer0.muse.data.agentbot.BotCardStatus
import io.zer0.muse.data.proactive.PendingThoughtEntity
import io.zer0.muse.ui.agentbot.AGENT_CUE_FOLLOWUP_PILL_TAG
import io.zer0.muse.ui.agentbot.AgentCueFollowUpPillDock
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w360dp-h760dp")
class HomeCareNoteAndFollowUpTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun selectTopCareThoughtPrioritizesActiveHighWeightThought() {
        val now = 1_700_000_000_000L
        val expired = PendingThoughtEntity(
            id = "t-expired",
            assistantId = "a1",
            kind = "REMINDER",
            seed = "过期考试",
            source = "CONVERSATION",
            createdAt = now - 10_000L,
            expiresAt = now - 1_000L,
            weight = 0.95f,
        )
        val lowWeight = PendingThoughtEntity(
            id = "t-low",
            assistantId = "a1",
            kind = "CARE",
            seed = "小事",
            source = "CONVERSATION",
            createdAt = now - 5_000L,
            weight = 0.3f,
        )
        val examCare = PendingThoughtEntity(
            id = "t-exam",
            assistantId = "a1",
            kind = "CARE",
            seed = "周五要考高数，有点紧张",
            source = "CONVERSATION",
            createdAt = now - 2_000L,
            expiresAt = now + 86_400_000L,
            weight = 0.85f,
        )

        val picked = HomeCareNoteService.selectTopCareThought(listOf(expired, lowWeight, examCare), now)
        assertEquals("t-exam", picked?.id)
        assertNull(HomeCareNoteService.selectTopCareThought(listOf(expired, lowWeight), now))
    }

    @Test
    fun recordFromProactiveMessagePersistsThoughtMetadataAndDeduplicatesByWindow() = runTest {
        val saved = mutableListOf<HomeSummaryRecord>()
        val thought = PendingThoughtEntity(
            id = "t-exam",
            assistantId = "a1",
            kind = "CARE",
            seed = "明天考试",
            source = "CONVERSATION",
            createdAt = 1_700_000_000_000L,
            weight = 0.9f,
        )
        val first = HomeCareNoteService.recordFromProactiveMessage(
            assistantId = "a1",
            assistantName = "小聆",
            content = "  明天考试加油，今晚别熬太晚啦。 ",
            selectedThought = thought,
            spaceId = "default",
            now = 1_700_000_000_000L,
            save = { saved += it },
        )
        val second = HomeCareNoteService.recordFromProactiveMessage(
            assistantId = "a1",
            assistantName = "小聆",
            content = "明天考试加油，今晚别熬太晚啦。",
            selectedThought = thought,
            spaceId = "default",
            now = 1_700_000_600_000L,
            save = { saved += it },
        )
        assertNotNull(first)
        assertEquals("t-exam", first?.thoughtId)
        assertEquals("CARE", first?.thoughtKind)
        assertEquals(first?.id, second?.id)
        assertEquals("明天考试加油，今晚别熬太晚啦。", first?.text)
    }

    @Test
    fun bottomFollowUpPillOpensSheetAndInvokesAction() {
        val option = AgentStreamCoordinator.ChoiceOption(
            id = "opt-1",
            label = "展开处理这件事",
        )
        val cue = AgentBotUiState.MessageCardUi(
            cardId = "cue-1",
            taskId = "task-1",
            kind = BotCardKind.CUE_BRIEFING,
            status = BotCardStatus.ACTIVE,
            title = "可跟进是否继续对比计划栏",
            subtitle = "计划栏我先给你留着了，要关的话随时告诉我。",
            options = listOf(option),
            anchorMessageId = "",
        )
        var selectedOptionId: String? = null

        compose.setContent {
            MuseTheme {
                AgentCueFollowUpPillDock(
                    cueCards = listOf(cue),
                    onSelectAction = { _, opt -> selectedOptionId = opt.id },
                    onDismiss = {},
                )
            }
        }

        compose.onNodeWithTag(AGENT_CUE_FOLLOWUP_PILL_TAG).assertIsDisplayed().performClick()
        compose.onNodeWithText("展开处理这件事").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals("opt-1", selectedOptionId)
        }
    }
}
