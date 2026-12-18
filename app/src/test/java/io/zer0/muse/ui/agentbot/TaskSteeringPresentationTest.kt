package io.zer0.muse.ui.agentbot

import io.zer0.muse.data.agentbot.BotTaskStatus
import io.zer0.muse.data.agentbot.TaskSteeringEvent
import io.zer0.muse.data.agentbot.TaskSteeringNotExecutedReason
import io.zer0.muse.data.agentbot.TaskSteeringOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskSteeringPresentationTest {

    @Test
    fun `stop labels keep requested confirmed and unverified states separate`() {
        assertEquals(TaskStopStage.Stopping, taskStopStage(BotTaskStatus.CANCEL_REQUESTED))
        assertEquals(TaskStopStage.Stopped, taskStopStage(BotTaskStatus.CANCELLED))
        assertEquals(TaskStopStage.NeedsVerification, taskStopStage(BotTaskStatus.UNKNOWN))
        assertNotEquals(TaskStopStage.Stopped, taskStopStage(BotTaskStatus.CANCEL_REQUESTED))
        assertNull(taskStopStage(BotTaskStatus.RUNNING))
        assertNull(taskStopStage(BotTaskStatus.PARTIAL))
        assertEquals(
            TaskStopStage.StoppedWithEffects,
            taskStopStage(BotTaskStatus.PARTIAL, stopRecorded = true),
        )
    }

    @Test
    fun `steering stage prefers queued work and then the latest recorded outcome`() {
        val received = TaskSteeringOutcome(listOf(TaskSteeringEvent.Received(1)))
        val notExecuted = TaskSteeringOutcome(
            listOf(
                TaskSteeringEvent.NotExecuted(
                    listOf("First", "Second"),
                    TaskSteeringNotExecutedReason.TASK_ENDED,
                ),
            ),
        )
        assertEquals(TaskSteeringStage.Queued(2), taskSteeringStage(2, received))
        assertEquals(TaskSteeringStage.Received(1), taskSteeringStage(0, received))
        assertEquals(
            TaskSteeringStage.NotExecuted(2, TaskSteeringNotExecutedReason.TASK_ENDED),
            taskSteeringStage(0, notExecuted),
        )
        val latestReceived = TaskSteeringOutcome(
            listOf(
                TaskSteeringEvent.NotExecuted(listOf("Old"), TaskSteeringNotExecutedReason.CANCELLED),
                TaskSteeringEvent.Received(1),
            ),
        )
        assertEquals(TaskSteeringStage.Received(1), taskSteeringStage(0, latestReceived))
        assertNull(taskSteeringStage(0, null))
    }
}
