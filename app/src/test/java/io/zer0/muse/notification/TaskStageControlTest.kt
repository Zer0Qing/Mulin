package io.zer0.muse.notification

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.mockk.verify
import io.zer0.muse.schedule.ChatGenerationManager
import io.zer0.muse.session.ConversationSessionManager
import io.zer0.muse.session.GenerationIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class TaskStageControlTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val notifications = mockk<MuseNotificationManager>(relaxed = true)
    private fun stage(id: String) = TaskStageControl(id, "call", GenerationIdentity(id, "turn", "generation", "stream"))

    @Test
    fun stopOnlyCancelsTheOriginGenerationEvenAfterSwitchingSessions() = runTest {
        val manager = ChatGenerationManager(backgroundScope, ConversationSessionManager(backgroundScope))
        val gate = CompletableDeferred<Unit>()
        for (id in listOf("a", "b")) {
            manager.launchGeneration(id, "assistant", id, generationId = "generation") { gate.await() }
        }
        val task = stage("a")
        val stop = TaskStageActionReceiver.stopIntent(context, task.id)
        task.track {
            task.update(notifications, "running", false)
            TaskStageControl.dispatch(stop, manager::stopGeneration)
            assertEquals(setOf("b"), manager.activeGenerations.value.keys)
        }
        TaskStageControl.dispatch(stop) { _, _ -> error("An expired stop must be ignored") }
        gate.complete(Unit)
    }

    @Test
    fun parallelStagesHaveDistinctTargetsAndCleanup() = runTest {
        val first = stage("a")
        val second = stage("a")
        assertNotEquals(first.id, second.id)
        second.track {
            second.update(notifications, "running", false)
            first.track { first.update(notifications, "waiting", true) }
            verify(exactly = 1) {
                notifications.updateTaskStage(null, match { it.requestKey == "tool-stage:" + first.id })
            }
            verify(exactly = 0) {
                notifications.updateTaskStage(null, match { it.requestKey == "tool-stage:" + second.id })
            }
            val stops = mutableListOf<String>()
            TaskStageControl.dispatch(TaskStageActionReceiver.stopIntent(context, second.id)) { id, _ -> stops.add(id) }
            assertEquals(listOf("a"), stops)
        }
        verify(exactly = 1) {
            notifications.updateTaskStage(null, match { it.requestKey == "tool-stage:" + second.id })
        }
    }

    @Test
    fun unscopedOrUnrelatedRequestsAreIgnored() = runTest {
        val task = stage("a")
        task.track {
            task.update(notifications, "running", false)
            val invalid = listOf(
                Intent(TaskStageActionReceiver.ACTION_STOP),
                TaskStageActionReceiver.stopIntent(context, "unknown"),
                TaskStageActionReceiver.stopIntent(context, task.id).setAction("unrelated"),
            )
            invalid.forEach { intent ->
                TaskStageControl.dispatch(intent) { _, _ -> error("Unexpected cancellation") }
            }
        }
    }

    @Test
    fun receiverSharesNotificationId() {
        assertEquals(1005, TaskStageActionReceiver.NOTIF_ID_TASK_STAGE)
    }
}
