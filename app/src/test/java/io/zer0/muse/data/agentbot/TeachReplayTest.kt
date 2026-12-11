package io.zer0.muse.data.agentbot

import io.zer0.muse.tools.WorkflowJournal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TeachReplayTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun previewIsReadOnlyAndRetryResumesFromTheLastCompletedStep() = runTest {
        val plan = TeachReplayPlan("teach-test", listOf(click(1), click(2)))
        val actions = mutableListOf<Int>()
        var secondPresent = false
        val journal = WorkflowJournal(folder.root)
        val replay = TeachReplay(journal) { step, click ->
            when {
                step.index == 2 && !secondPresent -> TeachReplayCheck.Stopped(TeachReplayStop.CONTROL_MISSING)
                else -> {
                    if (click) actions += step.index
                    TeachReplayCheck.Ready
                }
            }
        }
        assertEquals(0, replay.inspectNext(plan).completed)
        assertTrue(actions.isEmpty())
        assertTrue(journal.loadForDeviceResume(plan.id).isEmpty())
        assertEquals(1, replay.advance(plan, 0).completed)
        assertEquals(TeachReplayStop.CONTROL_MISSING, replay.advance(plan, 1).stop)
        assertEquals(listOf(1), actions)

        secondPresent = true
        assertEquals(1, replay.advance(plan, 0).completed)
        assertTrue(replay.advance(plan, 1).finished)
        assertEquals(listOf(1, 2), actions)
        assertEquals(0, replay.restartFinished(plan).completed)
        assertEquals(0, replay.progress(plan).completed)
    }

    @Test
    fun interruptedClickRequiresHumanConfirmationAfterReload() = runTest {
        val plan = TeachReplayPlan("teach-interrupted", listOf(click(1), click(2)))
        val journal = WorkflowJournal(folder.root)
        val interrupted = TeachReplay(journal) { _, click ->
            if (click) throw CancellationException("Fixture stopped during dispatch")
            TeachReplayCheck.Ready
        }
        assertTrue(runCatching { interrupted.advance(plan, 0) }.exceptionOrNull() is CancellationException)
        val actions = mutableListOf<Int>()
        val restored = TeachReplay(WorkflowJournal(folder.root)) { step, click ->
            if (click) actions += step.index
            TeachReplayCheck.Ready
        }
        assertEquals(TeachReplayStop.RESULT_UNKNOWN, restored.progress(plan).stop)
        assertEquals(TeachReplayStop.RESULT_UNKNOWN, restored.advance(plan, 0).stop)
        assertTrue(actions.isEmpty())
        assertEquals(1, restored.acknowledge(plan, 0).completed)
        assertTrue(restored.advance(plan, 1).finished)
        assertEquals(listOf(2), actions)
    }

    @Test
    fun changedForegroundBetweenInspectionAndClickDoesNotCommitTheStep() = runTest {
        val journal = WorkflowJournal(folder.root)
        val plan = TeachReplayPlan("teach-changed", listOf(click(1)))
        val replay = TeachReplay(journal) { _, click ->
            if (click) TeachReplayCheck.Stopped(TeachReplayStop.PAGE_CHANGED) else TeachReplayCheck.Ready
        }
        assertEquals(TeachReplayStop.PAGE_CHANGED, replay.advance(plan, 0).stop)
        assertEquals(TeachReplayProgress(0, 1), replay.progress(plan))
        assertEquals("blocked", journal.loadForDeviceResume(plan.id).getValue(0).status)
    }

    @Test
    fun discoveredManualStepCanBeConfirmedWithoutSendingAClick() = runTest {
        val plan = TeachReplayPlan("teach-manual", listOf(click(1)))
        val actions = mutableListOf<Int>()
        val replay = TeachReplay(WorkflowJournal(folder.root)) { step, click ->
            if (click) actions += step.index
            TeachReplayCheck.Stopped(TeachReplayStop.MANUAL_STEP)
        }
        assertEquals(TeachReplayStop.MANUAL_STEP, replay.inspectNext(plan).stop)
        assertEquals(0, replay.acknowledge(plan, 0).completed)
        assertTrue(replay.acknowledge(plan, 0, manualConfirmed = true).finished)
        assertTrue(actions.isEmpty())
    }

    private fun click(index: Int) = TeachSkillTrial.Step(
        index, "Select", "click", "muse.fixture", false, TeachAppVersion("muse.fixture", 1L, "1"), 1,
        activityName = "muse.fixture.MainActivity", viewId = "muse.fixture:id/button",
    )
}
