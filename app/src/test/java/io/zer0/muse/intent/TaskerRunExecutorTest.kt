package io.zer0.muse.intent

import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class TaskerRunExecutorTest {
    @get:Rule val temporary = TemporaryFolder()
    private var elapsed = 100L

    @After fun resetGuard() = TaskerTriggerGuard.resetClaimForTest()

    private inner class Fixture {
        val file = File(temporary.root, "runs.json")
        val store = TaskerRunStore(file)
        val saved = mutableMapOf<String, Pair<String, String>>()
        var grant: String? = "grant-a"
        var modelCalls = 0
        var authorizationBeforeSend: suspend () -> Unit = {}
        var fakeModel: suspend () -> String = { "mock response" }
        var fakeSave: (TaskerRun, String) -> Boolean = { _, _ -> true }
        var fakeNotification: suspend () -> TaskerNotice = { TaskerNotice.POSTED }
        var disallowedSession: String? = null

        fun accept(prompt: String = "synthetic prompt", key: String? = null): TaskerIntake =
            store.accept(UUID.randomUUID().toString(), key, prompt, grant, ProcessWriteGate.generation, elapsed)

        fun executor(store: TaskerRunStore = this.store) = TaskerRunExecutor(
            store = store,
            authorization = { grant },
            sessionUsable = { it != disallowedSession },
            complete = { _, beforeSend ->
                authorizationBeforeSend()
                beforeSend()
                modelCalls++
                fakeModel()
            },
            save = { run, reply, _ ->
                fakeSave(run, reply).also { ok ->
                    if (ok) saved[run.id] = requireNotNull(run.sessionId) to reply
                }
            },
            hasSavedPair = { it.id in saved },
            notify = { _, _ -> fakeNotification() },
            timeoutMillis = 100,
        )
    }

    @Test fun `legacy receipts are durable before model and still honor rate limits`() = runTest {
        val f = Fixture()
        val intake = f.accept()
        assertEquals("accepted", intake.status)
        val id = requireNotNull(intake.run).id
        val reloaded = TaskerRunStore(f.file)
        assertEquals(TaskerRunState.QUEUED, reloaded.receipt(id)?.state)
        assertEquals(0, f.modelCalls)
        assertEquals("rejected_throttled", f.accept().status)
        val dispatched = CompletableDeferred<Unit>()
        val response = CompletableDeferred<String>()
        f.fakeModel = {
            dispatched.complete(Unit)
            response.await()
        }
        val worker = async { f.executor(reloaded).execute(id) }
        dispatched.await()
        assertEquals(TaskerRunState.DISPATCHED, reloaded.receipt(id)?.state)
        assertNull(reloaded.receipt(id)?.prompt)
        response.complete("delayed fake response")
        worker.await()
        assertEquals(TaskerRunState.COMPLETED, reloaded.receipt(id)?.state)

        elapsed += TaskerTriggerGuard.MIN_INTERVAL_MS
        val next = requireNotNull(f.accept().run)
        assertNotEquals(id, next.id)
        f.executor().execute(next.id)
        assertEquals(2, f.modelCalls)
        assertEquals(f.saved[id]?.first, f.saved[next.id]?.first)
    }

    @Test fun `request ID deduplication survives restart and conflicting input is rejected`() = runTest {
        val f = Fixture()
        val first = requireNotNull(f.accept(key = "request-1").run)
        f.executor().execute(first.id)
        elapsed += 60_000
        val duplicate = TaskerRunStore(f.file).accept(
            UUID.randomUUID().toString(),
            "request-1",
            "synthetic prompt",
            "grant-a",
            ProcessWriteGate.generation,
            elapsed,
        )
        assertEquals("duplicate", duplicate.status)
        assertEquals(first.id, duplicate.run?.id)
        assertEquals("request_id_conflict", f.accept("different prompt", "request-1").status)
        assertEquals(1, f.modelCalls)
    }

    @Test fun `notification policy outcome is stored independently of successful reply`() = runTest {
        val f = Fixture()
        val run = requireNotNull(f.accept().run)
        f.fakeNotification = { TaskerNotice.POLICY_SUPPRESSED }
        f.executor().execute(run.id)
        val receipt = requireNotNull(f.store.receipt(run.id))
        assertEquals(TaskerRunState.COMPLETED, receipt.state)
        assertEquals(TaskerNotice.POLICY_SUPPRESSED, receipt.notice)
        assertNotNull(receipt.dispatchedAt)
        assertNotNull(receipt.finishedAt)
        assertTrue(run.id in f.saved)
        assertFalse(f.file.readText().contains("synthetic prompt"))
    }

    @Test fun `model timeout and model failure settle their distinct receipts`() = runTest {
        val f = Fixture()
        val timeout = requireNotNull(f.accept().run)
        f.fakeModel = { awaitCancellation() }
        f.executor().execute(timeout.id)
        assertEquals(TaskerRunState.TIMED_OUT, f.store.receipt(timeout.id)?.state)
        elapsed += TaskerTriggerGuard.MIN_INTERVAL_MS
        val failure = requireNotNull(f.accept().run)
        f.fakeModel = { error("fake model unavailable") }
        f.executor().execute(failure.id)
        assertEquals(TaskerRunState.MODEL_FAILED, f.store.receipt(failure.id)?.state)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun `revocation immediately before dispatch blocks the model`() = runTest {
        val f = Fixture()
        val run = requireNotNull(f.accept().run)
        f.authorizationBeforeSend = { f.grant = null }
        f.executor().execute(run.id)
        val receipt = requireNotNull(f.store.receipt(run.id))
        assertEquals(TaskerRunState.REVOKED, receipt.state)
        assertNull(receipt.dispatchedAt)
        assertEquals(0, f.modelCalls)
    }

    @Test fun `regranting after intake cannot reauthorize the old run`() = runTest {
        val f = Fixture()
        val run = requireNotNull(f.accept().run)
        f.grant = "grant-b"
        f.executor().execute(run.id)
        assertEquals(TaskerRunState.REVOKED, f.store.receipt(run.id)?.state)
        assertEquals(0, f.modelCalls)
    }

    @Test fun `revocation while model is running discards its result`() = runTest {
        val f = Fixture()
        val run = requireNotNull(f.accept().run)
        f.fakeModel = {
            f.grant = null
            "stale synthetic reply"
        }
        f.executor().execute(run.id)
        assertEquals(TaskerRunState.REVOKED, f.store.receipt(run.id)?.state)
        assertTrue(f.saved.isEmpty())
    }

    @Test fun `restart after dispatch reconciles without another model call`() = runTest {
        val f = Fixture()
        val run = requireNotNull(f.accept().run)
        val dispatched = CompletableDeferred<Unit>()
        f.fakeModel = {
            dispatched.complete(Unit)
            awaitCancellation()
        }
        val first = launch { f.executor().execute(run.id) }
        dispatched.await()
        first.cancelAndJoin()
        f.executor(TaskerRunStore(f.file)).execute(run.id)
        assertEquals(TaskerRunState.OUTCOME_UNKNOWN, f.store.receipt(run.id)?.state)
        assertEquals(1, f.modelCalls)
    }

    @Test fun `restart after chat commit preserves success without reposting notice`() = runTest {
        val f = Fixture()
        val run = requireNotNull(f.accept().run)
        val posting = CompletableDeferred<Unit>()
        f.fakeNotification = {
            posting.complete(Unit)
            awaitCancellation()
        }
        val first = launch { f.executor().execute(run.id) }
        posting.await()
        first.cancelAndJoin()
        f.executor(TaskerRunStore(f.file)).execute(run.id)
        val receipt = requireNotNull(f.store.receipt(run.id))
        assertEquals(TaskerRunState.COMPLETED, receipt.state)
        assertEquals(TaskerNotice.UNKNOWN, receipt.notice)
        assertEquals(1, f.modelCalls)
    }

    @Test fun `restore invalidates queued and dispatched receipts and prevents stale writes`() = runTest {
        val f = Fixture()
        val running = requireNotNull(f.accept().run)
        elapsed += TaskerTriggerGuard.MIN_INTERVAL_MS
        val queued = requireNotNull(f.accept().run)
        f.fakeModel = {
            assertTrue(ProcessWriteGate.begin())
            try {
                f.store.invalidateForRestore()
            } finally {
                ProcessWriteGate.end()
            }
            "old response"
        }
        f.executor().execute(running.id)
        f.executor(TaskerRunStore(f.file)).execute(queued.id)
        assertEquals(TaskerRunState.RESTORE_CHANGED, f.store.receipt(running.id)?.state)
        assertEquals(TaskerRunState.RESTORE_CHANGED, f.store.receipt(queued.id)?.state)
        assertTrue(f.saved.isEmpty())
        assertEquals(1, f.modelCalls)
    }

    @Test fun `deleting the bound session causes a new binding and leaves old receipt intact`() = runTest {
        val f = Fixture()
        val first = requireNotNull(f.accept().run)
        f.executor().execute(first.id)
        f.disallowedSession = f.store.receipt(first.id)?.sessionId
        elapsed += TaskerTriggerGuard.MIN_INTERVAL_MS
        val next = requireNotNull(f.accept().run)
        f.executor().execute(next.id)
        assertNotNull(f.disallowedSession)
        assertNotEquals(f.disallowedSession, f.store.receipt(next.id)?.sessionId)
        assertEquals(f.disallowedSession, f.store.receipt(first.id)?.sessionId)
    }
}
