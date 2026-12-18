package io.zer0.muse.data.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class AgentTeachRecorderTest {

    @Test
    fun emptyFinishStopsRecordingAndDisconnectedModeAllowsManualStepsOnRestart() {
        val recorder = AgentTeachRecorder()
        recorder.setEventSource(true)
        recorder.start("bot")
        assertFalse(recorder.state.value.manualOnly)
        recorder.setEventSource(false)
        assertNull(recorder.finish())
        assertFalse(recorder.state.value.recording)
        assertTrue(recorder.state.value.manualOnly)
        assertFalse(recorder.recordStep("after finish"))
        assertNull(recorder.finish())

        assertTrue(recorder.start("bot"))
        assertTrue(recorder.recordStep("manual"))
        recorder.togglePause()
        assertFalse(recorder.recordStep("paused"))
        assertEquals("manual", recorder.finish()?.steps?.single()?.action)
        assertFalse(recorder.state.value.recording)
    }

    @Test
    fun emptyFinishWorksWhenPausedOrPastTheDeadline() {
        var time = 10L
        val recorder = AgentTeachRecorder { time }
        recorder.start("bot")
        recorder.togglePause()
        assertTrue(recorder.state.value.paused)
        assertNull(recorder.finish())
        assertFalse(recorder.state.value.recording)

        recorder.start("bot")
        time += TeachEventSanitizer.MAX_DURATION_MS
        recorder.refreshLimit()
        assertTrue(recorder.state.value.limitReached)
        assertNull(recorder.finish())
        assertFalse(recorder.state.value.recording)
    }

    @Test
    fun finishRetainsAnyStepCommittedBeforeTheRecorderStopped() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            repeat(32) {
                val recorder = AgentTeachRecorder()
                recorder.start("bot")
                val ready = CountDownLatch(1)
                val task = executor.submit<Boolean> {
                    ready.await()
                    recorder.recordStep("last step")
                }
                ready.countDown()
                val draft = recorder.finish()
                val committed = task.get(5, TimeUnit.SECONDS)
                assertEquals(committed, draft?.steps?.single()?.action == "last step")
                assertFalse(recorder.state.value.recording)
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun failedReviewCanRestoreTheStoppedStepsWithoutDiscardingARecordingAlreadyInProgress() {
        val recorder = AgentTeachRecorder { 10L }
        recorder.setEventSource(true)
        recorder.start("bot", "Recorded title")
        recorder.recordStructuredStep("open checklist", targetPackage = "com.example.fixture", actionKind = "click")
        assertFalse(recorder.start("other"))
        val stopped = checkNotNull(recorder.stop())
        assertFalse(recorder.state.value.recording)
        recorder.setEventSource(false)
        assertTrue(recorder.resume(stopped.copy(paused = true)))
        assertEquals(stopped.steps, recorder.state.value.steps)
        assertEquals(stopped.startedAt, recorder.state.value.startedAt)
        assertTrue(recorder.state.value.manualOnly)
        assertTrue(recorder.state.value.paused)
        assertEquals("com.example.fixture", recorder.finish()?.steps?.single()?.targetPackage)

        recorder.start("other")
        assertFalse(recorder.resume(stopped))
        assertEquals("other", recorder.state.value.botId)
        recorder.cancel()
        assertNull(recorder.finish())
        assertTrue(recorder.start("bot"))
        assertTrue(recorder.state.value.steps.isEmpty())
    }

    @Test
    fun lastAllowedStepCommitsOnceThenBothInputsAreRejected() {
        val recorder = AgentTeachRecorder { 10L }
        recorder.start("bot")
        repeat(59) { assertTrue(recorder.recordStructuredStep("step $it")) }
        assertTrue(recorder.recordStep("last"))
        assertTrue(recorder.state.value.limitReached)
        assertTrue(!recorder.recordStep("extra"))
        assertTrue(!recorder.recordStructuredStep("extra"))
        assertEquals(60, recorder.finish()?.steps?.size)
    }

    @Test
    fun pauseDoesNotExtendTheRecordingDeadline() {
        var now = 10L
        val recorder = AgentTeachRecorder { now }
        recorder.start("bot")
        assertTrue(recorder.recordStep("before pause"))
        recorder.togglePause()
        now += TeachEventSanitizer.MAX_DURATION_MS
        recorder.togglePause()
        assertTrue(recorder.state.value.limitReached)
        assertTrue(!recorder.recordStep("late"))
        assertEquals(1, recorder.finish()?.steps?.size)
    }

    @Test
    fun `resume restores structured steps and original recording window`() {
        val recorder = AgentTeachRecorder()
        val snapshot = AgentTeachRecorder.State(
            recording = true,
            titleDraft = "流程",
            botId = "bot",
            startedAt = 123L,
            steps = listOf(
                AgentTeachRecorder.RecordedStep(
                    index = 1,
                    action = "点击搜索",
                    targetApp = "示例",
                    targetPackage = "com.example.app",
                    contentDesc = "搜索",
                    resourceIdHint = "id/search",
                    actionKind = "click",
                ),
            ),
        )

        recorder.resume(snapshot)

        assertEquals(snapshot, recorder.state.value)
        assertTrue(recorder.state.value.recording)
    }
}
