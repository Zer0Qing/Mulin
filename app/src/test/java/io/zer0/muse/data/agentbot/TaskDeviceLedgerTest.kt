package io.zer0.muse.data.agentbot

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import io.zer0.muse.data.session.MuseDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class TaskDeviceLedgerTest {
    private lateinit var db: MuseDb
    private var target = "node:station"

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), MuseDb::class.java)
            .allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun repository() = AgentBotRepository(
        AgentBotRepositoryDaos(
            db.botTaskDao(),
            db.taskRunDao(),
            db.taskStepDao(),
            db.botEventDao(),
            db.approvalRequestDao(),
            db.publicationOutboxDao(),
            db.botBindingDao(),
        ),
        AgentBotRepositoryRuntime(database = db, currentExecutionTarget = { target }),
    )

    @Test
    fun stableBindingAndDeviceHistorySurviveChangingTheSelectorRemovingThePairAndPruningEvents() = runTest {
        val node = RemoteComputeNodeEntity(nodeId = "station", name = "Desk", encryptedNodeToken = "fixture")
        db.remoteComputeNodeDao().upsert(node)
        val repo = repository()
        val task = repo.createTask("bot", "session", "source", "synthetic", "")
        val run = checkNotNull(repo.openRun(task.taskId))
        val selection = repo.taskDeviceSelection(task)
        assertEquals("Desk", selection.name)
        target = "local"
        assertEquals(selection, repo.approvalDevice(task, run.runId, "execute_shell"))
        assertNull(repo.approvalDevice(task, "older-run", "execute_shell"))
        assertNull(repo.approvalDevice(task, run.runId, "web_search"))
        val device = TaskDeviceReceipt(
            operationId = "operation",
            revision = task.revision,
            kind = DeviceOperation.PYTHON,
            selected = selection,
            phase = DeviceReceiptPhase.OBSERVED,
            actual = selection,
            executionId = "execution",
            process = "previous",
        )
        val generation = ProcessWriteGate.generation
        assertTrue(repo.recordDeviceReceipt(task, run, generation, device))
        assertFalse(repo.recordDeviceReceipt(task, run, generation, device))
        assertFalse(repo.recordDeviceReceipt(task, run.copy(runId = "wrong"), generation, device.copy(operationId = "other")))
        assertFalse(repo.recordDeviceReceipt(task, run, generation + 1, device.copy(operationId = "stale")))
        db.remoteComputeNodeDao().deleteById(node.nodeId)
        repo.pruneEvents(-1L)
        val reopened = repository()
        assertEquals(selection, reopened.taskDeviceSelection(task))
        val history = checkNotNull(reopened.observeTaskHistory(task.taskId).first())
        val row = history.entries.map { it.event }.filterIsInstance<TaskHistoryEvent.Device>().single()
        assertEquals(DeviceReceiptPhase.INTERRUPTED, row.receipt.phase)
        assertEquals("Desk", row.receipt.actual?.name)
        assertEquals("execution", row.receipt.executionId)
        assertEquals(run.attempt, row.attempt)
    }
}
