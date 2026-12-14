package io.zer0.muse.ui.taskcard

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlanProgressCardDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun collapsedCardKeepsTheCurrentStepCountAndExceptionsAtLargeFont() {
        val longTitle = "Check the full statement against the original records before sharing the report"
        var plan by mutableStateOf(
            AgentPlan(
                "plan-320",
                "Reconcile monthly statement",
                listOf(
                    AgentPlanStep("s0", "Read statement", status = AgentPlanStepStatus.DONE),
                    AgentPlanStep("s1", "Skip duplicate", status = AgentPlanStepStatus.SKIPPED),
                    AgentPlanStep("s2", "Check totals", status = AgentPlanStepStatus.FAILED, result = "The totals differ"),
                    AgentPlanStep("s3", "Load archived statement", status = AgentPlanStepStatus.TIMED_OUT),
                    AgentPlanStep("s4", longTitle, status = AgentPlanStepStatus.IN_PROGRESS),
                    AgentPlanStep("s5", "Archive draft", status = AgentPlanStepStatus.CANCELLED),
                    AgentPlanStep("s6", "Send report"),
                ),
            ),
        )

        compose.setContent {
            val systemDensity = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(systemDensity, 1.6f)) {
                MuseTheme(darkTheme = true) {
                    Box(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                        PlanCard(plan)
                    }
                }
            }
        }

        compose.onNodeWithText(context.getString(R.string.ux91_planui_completed_count, 1, 7), substring = true)
            .assertIsDisplayed()
        compose.onNodeWithText(longTitle, substring = true).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.ux91_planui_skipped_count, 1), substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.ux91_planui_failed_count, 1), substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.ux91_planui_timeout_count, 1), substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.ux91_planui_cancelled_count, 1), substring = true).assertExists()
        compose.onNodeWithText("Read statement").assertDoesNotExist()

        compose.onNodeWithText(plan.title).performClick()
        compose.onNodeWithText("Check totals").performClick()
        compose.onNode(hasText("The totals differ") and hasAnyAncestor(isDialog())).assertExists()
        compose.onNodeWithText(context.getString(R.string.common_close)).performClick()
        compose.runOnIdle { plan = plan.copy(title = "Updated monthly statement") }
        compose.onNodeWithText("Read statement").assertExists()
        compose.onNodeWithText(plan.title).performClick()
        compose.onNodeWithText("Read statement").assertDoesNotExist()
    }

    @Test
    fun emptyPlanStaysHiddenAndARevisionStartsWithItsOwnDisclosure() {
        var plan by mutableStateOf(AgentPlan("plan-1", "Statement", emptyList(), createdAt = 10L))
        compose.setContent { MuseTheme { PlanCard(plan) } }
        compose.onNodeWithText("Statement").assertDoesNotExist()

        compose.runOnIdle {
            plan = plan.copy(steps = listOf(AgentPlanStep("s0", "Read statement", status = AgentPlanStepStatus.DONE)))
        }
        compose.onNodeWithText("Statement").performClick()
        compose.onNodeWithText("Read statement").assertExists()
        compose.runOnIdle { plan = plan.copy(createdAt = 20L) }
        compose.onNodeWithText("Read statement").assertDoesNotExist()
    }
}
