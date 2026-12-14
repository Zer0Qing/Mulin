package io.zer0.muse.ui.chat

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.ToolProcessEvidence
import io.zer0.ai.core.UIMessage
import io.zer0.muse.R
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.qa91.captureQa91
import io.zer0.muse.ui.common.chat.ReplyOperationKind
import io.zer0.muse.ui.common.chat.ReplyOperationStatus
import io.zer0.muse.ui.common.surface.CardGroup
import io.zer0.muse.ui.settings.replyProcessLayoutSetting
import io.zer0.muse.ui.taskcard.AgentPlan
import io.zer0.muse.ui.taskcard.AgentPlanStep
import io.zer0.muse.ui.taskcard.AgentPlanStepStatus
import io.zer0.muse.ui.taskcard.PlanCard
import io.zer0.muse.ui.theme.MuseTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class Qa91ProcessPlanDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun lightProcessAndPlanHaveSeparateCounts() = verify(dark = false, fontScale = 1f, evidence = "process-light")

    @Test fun darkNarrowLargeTextKeepsFailureAndExpansionVisible() =
        verify(dark = true, fontScale = 1.6f, evidence = "process-dark-320dp-font160")

    @Test
    fun togglesIndependentThoughtAndOperationDisclosures() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val reasoning = "Check the source document."
        val owner = UIMessage(role = MessageRole.ASSISTANT, content = ANSWER, reasoning = reasoning)
        val failed = receipt("qa91-fallback-read", "The source is unavailable.", success = false)
        val tool = checkNotNull(failed.toolCallInfo).copy(
            processEvidence = ToolProcessEvidence("qa91-fallback-read", "qa91-fallback", "FAILED", 1_000L, 3_000L),
        )
        val trace = ChatReplyTrace(listOf(failed.copy(toolCallInfo = tool)), false, false, null)
        val projection = projectChatReplyTrace(
            owner,
            trace,
            taskSteps = emptyList(),
            showReasoning = true,
            currentReasoningMs = null,
            thinkingActive = false,
        )
        compose.setContent {
            var prefs by remember { mutableStateOf(ChatPreferences()) }
            var expanded by remember { mutableStateOf(false) }
            MuseTheme {
                Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState())) {
                    CardGroup {
                        replyProcessLayoutSetting(prefs.combineThinkingAndOperations) {
                            prefs = prefs.copy(combineThinkingAndOperations = it)
                        }
                    }
                    ToolRunCard(
                        projection = projection,
                        expanded = expanded,
                        onToggle = { expanded = !expanded },
                        translucentBackground = false,
                        combineThinkingAndOperations = prefs.combineThinkingAndOperations,
                    )
                    Text(ANSWER)
                }
            }
        }
        val setting = compose.onNode(
            hasClickAction() and hasText(context.getString(R.string.ux91_fallback_combine_thinking_and_operations)),
        )
        val thoughts = compose.onNode(hasClickAction() and hasText(context.getString(R.string.ux91_traceui_thinking)))
        val operationTitle = context.getString(
            R.string.ux91_traceui_action_status,
            context.getString(ReplyOperationKind.READ.label),
            context.getString(ReplyOperationStatus.FAILED.label),
        )
        val operation = compose.onNode(hasClickAction() and hasText(operationTitle))
        val details = compose.onNode(hasClickAction() and hasText(context.getString(R.string.ux91_traceui_details)))

        setting.assertIsOn()
        operation.assertIsDisplayed()
        thoughts.assertDoesNotExist()
        operation.performClick()
        compose.onNodeWithText(reasoning).assertIsDisplayed()
        details.assertIsDisplayed()
        compose.onRoot().captureToImage()
        captureQa91("reply-process-combined")
        operation.performClick()
        setting.performClick()
        setting.assertIsOff()
        thoughts.assertIsDisplayed().performClick()
        compose.onNodeWithText(reasoning).assertIsDisplayed()
        details.assertDoesNotExist()
        operation.performClick()
        details.assertIsDisplayed()
        captureQa91("reply-process-separated")
        thoughts.performClick()
        compose.onNodeWithText(reasoning).assertDoesNotExist()
        details.assertIsDisplayed()
        compose.onNodeWithText(ANSWER).performScrollTo().assertIsDisplayed()
    }

    private fun verify(dark: Boolean, fontScale: Float, evidence: String) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val steps = listOf(
            AgentPlanStep("read", "Read the sample", status = AgentPlanStepStatus.DONE),
            AgentPlanStep("save", "Save the copy", status = AgentPlanStepStatus.FAILED, result = FAILURE),
            AgentPlanStep("publish", "Publish the sample", status = AgentPlanStepStatus.SKIPPED),
            AgentPlanStep("verify", CURRENT, status = AgentPlanStepStatus.IN_PROGRESS),
        )
        val plan = mutableStateOf(AgentPlan("qa91-plan", PLAN, steps))
        val first = receipt("qa91-call-1", "Synthetic file read", success = true)
        val second = receipt("qa91-call-2", "Synthetic read failed", success = false)
        val owner = UIMessage(role = MessageRole.ASSISTANT, content = ANSWER)
        val projection = projectChatReplyTrace(
            owner,
            ChatReplyTrace(listOf(first, second), active = false, toolRoundActive = false, elapsedOriginMs = null),
            taskSteps = emptyList(),
            showReasoning = true,
            currentReasoningMs = null,
            thinkingActive = false,
        )
        compose.setContent {
            var processExpanded by remember { mutableStateOf(false) }
            val original = LocalDensity.current
            val configuration = Configuration(LocalConfiguration.current).apply {
                screenWidthDp = 320
                smallestScreenWidthDp = 320
                this.fontScale = fontScale
            }
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.widthIn(max = 320.dp).fillMaxSize()) {
                    CompositionLocalProvider(
                        LocalConfiguration provides configuration,
                        LocalDensity provides Density(original.density, fontScale),
                    ) {
                        MuseTheme(darkTheme = dark) {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                ToolRunCard(
                                    projection = projection,
                                    expanded = processExpanded,
                                    onToggle = { processExpanded = !processExpanded },
                                    translucentBackground = false,
                                )
                                PlanCard(plan.value)
                                Text(ANSWER, color = MaterialTheme.colorScheme.onSurface)
                            }
                        }
                    }
                }
            }
        }

        val operationCount = context.resources.getQuantityString(R.plurals.chat_process_ops, 2, 2)
        val progress = context.getString(R.string.ux91_planui_completed_count, 1, 4)
        val processState = SemanticsMatcher("Operation count: $operationCount") { node ->
            node.config.getOrNull(SemanticsProperties.StateDescription)?.contains(operationCount) == true
        }
        compose.onNode(hasClickAction() and processState).assertIsDisplayed()
        compose.onNodeWithText(progress, substring = true, useUnmergedTree = true).assertIsDisplayed()
        val header = compose.onNode(hasClickAction() and hasText(PLAN))
        header.assertIsDisplayed()
        val bounds = header.getUnclippedBoundsInRoot()
        assertTrue(bounds.bottom - bounds.top >= 48.dp)
        compose.onNodeWithText(CURRENT, substring = true, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(
            context.getString(R.string.ux91_planui_failed_count, 1),
            substring = true,
            useUnmergedTree = true,
        ).assertIsDisplayed()
        compose.onNodeWithText(FAILURE, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(ANSWER).assertIsDisplayed()
        captureQa91("$evidence-collapsed")

        header.performClick()
        compose.onNodeWithText(FAILURE, substring = true, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        val skipped = context.getString(AgentPlanStepStatus.SKIPPED.labelRes)
        compose.onNodeWithText(skipped, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        captureQa91("$evidence-expanded")

        compose.runOnIdle {
            plan.value = plan.value.copy(steps = steps.dropLast(1) + steps.last().copy(status = AgentPlanStepStatus.CANCELLED))
        }
        val cancelled = context.getString(AgentPlanStepStatus.CANCELLED.labelRes)
        compose.onNodeWithText(cancelled, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(ANSWER).performScrollTo().assertIsDisplayed()
    }

    private fun receipt(callId: String, result: String, success: Boolean) = UIMessage(
        role = MessageRole.ASSISTANT,
        content = "",
        toolCallId = callId,
        toolCallInfo = ToolCallInfo("read_file", "{}", result, isSuccess = success, durationMs = 800),
    )

    private companion object {
        const val PLAN = "Synthetic review plan"
        const val CURRENT = "Verify the row count"
        const val FAILURE = "Sample copy could not be verified"
        const val ANSWER = "The original sample is still available."
    }
}
