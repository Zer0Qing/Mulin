package io.zer0.muse.ui.markdown

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import io.zer0.muse.R
import io.zer0.muse.data.subagent.SubagentThreadStore
import io.zer0.muse.tools.DeferredResultStore
import io.zer0.muse.ui.common.form.MuseSearchField
import io.zer0.muse.ui.screen.HtmlPreviewByIdScreen
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.AgentPlanStep
import io.zer0.muse.ui.taskcard.AgentPlanStepStatus
import io.zer0.muse.ui.taskcard.PlanCard
import io.zer0.muse.ui.taskcard.TaskStep
import io.zer0.muse.ui.taskcard.TaskStepRow
import io.zer0.muse.ui.taskcard.TaskStepStatus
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
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class InteractiveCardSurfacesTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun shortPlanShowsFourthLineOnTap() {
        val result = "A\nB\nC\nD"
        val step = AgentPlanStep("one", "Step", status = AgentPlanStepStatus.DONE, result = result)
        val plan = AgentPlan("plan", "Plan", listOf(step))
        compose.setContent { MuseTheme { PlanCard(plan) } }
        compose.onNodeWithText(plan.title).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.ux91_planui_view_result)).performClick()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(result) and hasAnyAncestor(isDialog()), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        assertEquals(4, layouts.single().lineCount)
    }

    @Test
    fun shortTaskResultCanExpandAndCollapse() {
        val step = TaskStep("row", "Step", status = TaskStepStatus.SUCCESS, result = "A\nB\nC")
        compose.setContent { MuseTheme { TaskStepRow(step, onRetry = null) } }
        compose.onNodeWithText(compose.activity.getString(R.string.common_expand)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.action_collapse)).performClick()
    }

    @Test
    fun missingPreviewShowsRecoveryMessage() {
        compose.setContent { MuseTheme { HtmlPreviewByIdScreen("missing-preview", onBack = {}) } }
        val hint = compose.activity.getString(R.string.media_preview_missing)
        compose.waitUntil {
            compose.onAllNodes(androidx.compose.ui.test.hasText(hint)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun liveFilterSearchKeyLeavesSearchField() {
        compose.setContent { MuseTheme { MuseSearchField("a", {}, "Filter") } }
        val field = compose.onNode(hasSetTextAction())
        field.performClick()
        field.performImeAction()
        field.assertIsNotFocused()
    }

    @Test
    fun unlinkedTasksDoNotCoverActiveThreads() {
        val thread = SubagentThreadStore.ThreadEntry("active", "assistant", "session", 1L)
        val task = DeferredResultStore.DeferredTask(
            "task",
            "session",
            null,
            "task",
            "summary",
            DeferredResultStore.TaskStatus.PENDING,
        )
        val threads = listOf(thread)
        assertEquals(threads, io.zer0.muse.ui.chat.SubagentActivity(threads, listOf(task)).unpairedThreads)
        val linked = task.copy(threadId = thread.threadId)
        assertTrue(io.zer0.muse.ui.chat.SubagentActivity(threads, listOf(task, linked)).unpairedThreads.isEmpty())
    }

    @Test
    fun unsupportedChildControlsAreDisabled() {
        val child = TaskStep("child", "Child", status = TaskStepStatus.PENDING)
        val parent = TaskStep(
            "parent",
            "Parent",
            status = TaskStepStatus.SUCCESS,
            subSteps = listOf(child, child.copy(id = "error", status = TaskStepStatus.FAILED)),
        )
        compose.setContent { MuseTheme { TaskStepRow(parent, onRetry = {}) } }
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.task_card_pause_step)).assertIsNotEnabled()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.access_retry_step, child.title)).assertIsNotEnabled()
    }
}
