package io.zer0.muse.ui.agentbot

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotGoalPlanDraft
import io.zer0.muse.data.agentbot.BotGoalReviewerOption
import io.zer0.muse.data.agentbot.BotGoalTeamOption
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotGoalPlanPreviewDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun previewAndFavoriteHaveNoExecuteEffectAndSoloRemainsAvailable() {
        val actions = mutableListOf<String>()
        mount(emptyList(), actions)

        compose.onNodeWithTag("bot98_planview_fullscreen").assertExists()
        compose.onNodeWithText("research/clients.md").assertExists()
        compose.runOnIdle { assertTrue(actions.isEmpty()) }
        compose.onNodeWithText(label(R.string.bot98_planview_favorite)).performClick()
        compose.runOnIdle { assertEquals(listOf("favorite"), actions) }
        compose.onNodeWithText(label(R.string.bot98_planview_execute)).assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("favorite", "execute:null:null"), actions) }
    }

    @Test
    fun choosingATeamRequiresAnExplicitIndependentReviewer() {
        val actions = mutableListOf<String>()
        mount(listOf(BotGoalTeamOption("research", "Research team", listOf(BotGoalReviewerOption("reviewer", "Reviewer A")))), actions)

        compose.onNodeWithText("Research team").performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.bot98_planview_execute)).assertIsNotEnabled()
        compose.onNodeWithText("Reviewer A").performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.bot98_planview_execute)).performClick()
        compose.runOnIdle { assertEquals(listOf("execute:research:reviewer"), actions) }
    }

    @Test
    fun repeatIsSeparateFromTaskDetailsAndCancelClearsTheNewSelection() {
        val actions = mutableListOf<String>()
        mount(listOf(RESEARCH_TEAM), actions, hasRun = true, repeatTaskId = { "prior-run" })

        compose.onNodeWithText(label(R.string.bot98_planview_execute)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.bot98_planview_progress)).performClick()
        openRepeatConfirmation()
        compose.onNodeWithTag(REPEAT_CONFIRM).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.bot98_planview_repeat_file)).assertExists()
        compose.onNodeWithText(RESEARCH_TEAM.label).performScrollTo().performClick()
        compose.onNodeWithTag(REPEAT_CONFIRM).assertIsNotEnabled()
        compose.onNodeWithText("Reviewer A").performScrollTo().performClick()
        compose.onNodeWithTag(REPEAT_CONFIRM).assertIsEnabled()
        compose.onNodeWithText(label(R.string.common_cancel)).performClick()
        compose.runOnIdle { assertEquals(listOf("open-task"), actions) }

        openRepeatConfirmation()
        compose.onNodeWithTag(REPEAT_CONFIRM).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.bot98_planview_solo)).performScrollTo().performClick()
        compose.onNodeWithTag(REPEAT_CONFIRM).performClick()
        compose.runOnIdle { assertEquals(listOf("open-task", "repeat:prior-run:null:null"), actions) }
    }

    @Test
    fun repeatCannotFollowAReplacementRunAndThenRequiresFreshReviewerSelection() {
        val actions = mutableListOf<String>()
        val latestRepeatId = mutableStateOf<String?>(null)
        mount(listOf(RESEARCH_TEAM), actions, hasRun = true, repeatTaskId = { latestRepeatId.value })

        compose.onNodeWithContentDescription(label(R.string.action_more)).assertDoesNotExist()
        compose.runOnIdle { latestRepeatId.value = "prior-run" }
        openRepeatConfirmation()
        compose.onNodeWithText(RESEARCH_TEAM.label).performScrollTo().performClick()
        compose.onNodeWithText("Reviewer A").performScrollTo().performClick()
        compose.runOnIdle { latestRepeatId.value = "new-run" }
        compose.onNodeWithTag(REPEAT_CONFIRM).assertDoesNotExist()
        compose.runOnIdle { assertTrue(actions.isEmpty()) }

        openRepeatConfirmation()
        compose.onNodeWithTag(REPEAT_CONFIRM).assertIsNotEnabled()
        compose.onNodeWithText(RESEARCH_TEAM.label).performScrollTo().performClick()
        compose.onNodeWithTag(REPEAT_CONFIRM).assertIsNotEnabled()
        compose.onNodeWithText("Reviewer A").performScrollTo().performClick()
        compose.onNodeWithTag(REPEAT_CONFIRM).performClick()
        compose.runOnIdle { assertEquals(listOf("repeat:new-run:research:reviewer"), actions) }
    }

    @Test
    fun repeatAllowsAnExplicitSoloChoiceWhenNoTeamsAreAvailable() {
        val actions = mutableListOf<String>()
        mount(emptyList(), actions, hasRun = true, repeatTaskId = { "prior-run" })

        openRepeatConfirmation()
        compose.onNodeWithTag(REPEAT_CONFIRM).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.bot98_planview_solo)).performScrollTo().performClick()
        compose.onNodeWithTag(REPEAT_CONFIRM).performClick()
        compose.runOnIdle { assertEquals(listOf("repeat:prior-run:null:null"), actions) }
    }

    private fun openRepeatConfirmation() {
        compose.onNodeWithContentDescription(label(R.string.action_more)).performClick()
        compose.onNodeWithText(label(R.string.bot98_planview_repeat)).performClick()
    }

    private fun mount(
        teams: List<BotGoalTeamOption>,
        actions: MutableList<String>,
        hasRun: Boolean = false,
        repeatTaskId: () -> String? = { null },
    ) {
        val draft = requireNotNull(BotGoalPlanDraft.read("assistant-row", SOURCE))
        compose.setContent {
            MuseTheme {
                AgentBotGoalPlanPreview(
                    draft = draft,
                    teams = teams,
                    canExecute = !hasRun,
                    onDismiss = {},
                    onFavorite = { actions += "favorite" },
                    onExecute = { team, reviewer -> actions += "execute:$team:$reviewer" },
                    onOpenRun = if (hasRun) ({ actions += "open-task" }) else null,
                    repeatTaskId = repeatTaskId(),
                    onRepeat = { previous, team, reviewer -> actions += "repeat:$previous:$team:$reviewer" },
                )
            }
        }
    }

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private companion object {
        const val REPEAT_CONFIRM = "bot98_planview_repeat_confirm"
        val RESEARCH_TEAM = BotGoalTeamOption("research", "Research team", listOf(BotGoalReviewerOption("reviewer", "Reviewer A")))
        val SOURCE = """
            ```bot-goal-plan
            {"schema":1,"title":"Compare Android clients","objective":"Compare plans","scope":"Public plans only","steps":["Check sources"],"deliverable":"Markdown report","acceptance":["Cite each source"],"workspaceMarkdownPath":"research/clients.md"}
            ```
        """.trimIndent()
    }
}
