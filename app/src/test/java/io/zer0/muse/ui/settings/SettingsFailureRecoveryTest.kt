package io.zer0.muse.ui.settings

import io.mockk.coEvery
import io.mockk.mockk
import io.zer0.muse.data.audit.AuditLogDao
import io.zer0.muse.data.audit.AuditLogEntity
import io.zer0.muse.data.audit.AuditLogger
import io.zer0.muse.update.UpdateNotifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.StringWriter

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [33], application = android.app.Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class SettingsFailureRecoveryTest {
    @Test
    fun leavingTheEditorCommitsOnlyTheLastEditIncludingClear() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        val writes = mutableListOf<String>()
        val draft = SettingsDraft(scope, 300, { "saved" }, { error("unexpected error") }) {
            delay(50)
            writes.add(it)
        }
        draft.value = "one"
        advanceTimeBy(50)
        draft.value = ""
        advanceTimeBy(50)
        assertTrue(writes.isEmpty())
        scope.cancel()
        advanceUntilIdle()
        assertEquals(listOf(""), writes)
    }

    @Test
    fun leavingDuringAnEarlierWriteSerializesTheNewValue() = runTest {
        val scope = CoroutineScope(coroutineContext + Job())
        val writes = mutableListOf<String>()
        val draft = SettingsDraft(scope, 400, { "old" }, { error("unexpected error") }) {
            if (it == "first") delay(100)
            writes.add(it)
        }
        draft.value = "first"
        advanceTimeBy(420)
        draft.value = "last"
        scope.cancel()
        advanceUntilIdle()
        assertEquals(listOf("first", "last"), writes)
    }

    @Test
    fun failedWriteReportsFailureAndReturnsToStoredValue() = runTest {
        var errors = 0
        val draft = SettingsDraft(this, 400, { 1 }, { errors++ }) { throw IOException() }
        draft.value = 2
        advanceUntilIdle()
        assertEquals(1, errors)
        assertEquals(1, draft.value)
    }

    @Test
    fun snapshotFailureIsDistinctFromLoadingAndRefreshCanRecover() = runTest {
        assertTrue(collectDiagnostics<String> { throw IOException() }.isFailure)
        assertEquals("fresh", collectDiagnostics { "fresh" }.getOrThrow())
        val cancelled = runCatching { collectDiagnostics<String> { throw CancellationException() } }
        assertTrue(cancelled.exceptionOrNull() is CancellationException)
    }

    @Test
    fun automaticUpdateRequiresBothSuccessfulReads() = runTest {
        val now = 172800000L
        val failed = flow<Nothing> { throw IOException() }
        assertFalse(UpdateNotifier.automaticCheckDue(failed, flowOf(0L), now))
        assertFalse(UpdateNotifier.automaticCheckDue(flowOf(true), failed, now))
        assertFalse(UpdateNotifier.automaticCheckDue(flowOf(false), flowOf(0L), now))
        assertFalse(UpdateNotifier.automaticCheckDue(flowOf(true), flowOf(now - 1), now))
        assertTrue(UpdateNotifier.automaticCheckDue(flowOf(true), flowOf(0L), now))
    }

    @Test
    fun auditFiltersAndExportReachTheFourthPageAndDoNotSwallowFailures() = runTest {
        val rows = List(301) {
            AuditLogEntity(
                id = it.toLong() + 1,
                timestamp = it.toLong(),
                category = "auth",
                action = if (it == 300) "needle" else "other",
            )
        }
        val dao = mockk<AuditLogDao>()
        coEvery { dao.query(any(), 0) } answers { rows.take(firstArg<Int>()) }
        val logger = AuditLogger(dao)
        val all = logger.snapshot()
        assertEquals(301, all.size)
        val hits = filterAuditLogs(all, "auth", " NEEDLE ")
        assertTrue(filterAuditLogs(all, "system", "needle").isEmpty())
        val out = StringWriter()
        writeAuditJson(hits, out)
        assertEquals("301", Json.parseToJsonElement(out.toString()).jsonArray.single().jsonObject.getValue("id").jsonPrimitive.content)
        coEvery { dao.query(any(), 0) } throws IOException()
        coEvery { dao.deleteAll() } throws IOException()
        assertTrue(runCatching { logger.snapshot() }.exceptionOrNull() is IOException)
        assertTrue(runCatching { logger.clearAll() }.exceptionOrNull() is IOException)
    }
}
