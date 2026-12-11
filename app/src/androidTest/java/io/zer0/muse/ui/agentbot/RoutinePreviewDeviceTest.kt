package io.zer0.muse.ui.agentbot

import android.content.Context
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.agentbot.BotRoutineEntity
import io.zer0.muse.data.agentbot.RoutineTriggerType
import io.zer0.muse.ui.theme.MuseTheme
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoutinePreviewDeviceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun sampleChecksTheConfiguredKeywordWithoutDispatching() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dispatched = AtomicInteger()
        val routine = BotRoutineEntity(
            routineId = "routine-preview-test",
            title = "Meetings",
            goalPrompt = "Prepare an agenda",
            stepsSummary = "Read the invitation\nList the topics",
            triggerType = RoutineTriggerType.CHANNEL,
            triggerExpr = "meeting",
            runStepByStep = true,
        )
        compose.setContent {
            MuseTheme {
                RoutineWorkflowStartDialog(
                    routine = routine,
                    previewOnly = true,
                    onDismiss = {},
                    onRun = { dispatched.incrementAndGet() },
                )
            }
        }

        compose.onNodeWithText(context.getString(R.string.routine_trigger_event_sample)).assertExists()
        compose.onAllNodes(hasSetTextAction()).assertCountEquals(2)[1].performTextInput("Weekly MEETING")
        compose.onNodeWithText(context.getString(R.string.routine_trigger_check)).performClick()
        val result = context.getString(R.string.routine_trigger_matched, "meeting")
        compose.waitUntil(5_000) { compose.onAllNodesWithText(result).fetchSemanticsNodes().size == 1 }
        assertEquals(0, dispatched.get())
        compose.onNodeWithText(context.getString(R.string.routine_trigger_no_actions)).assertExists()
    }
}
