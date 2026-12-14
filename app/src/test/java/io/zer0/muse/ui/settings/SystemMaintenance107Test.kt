package io.zer0.muse.ui.settings

import io.zer0.muse.crash.CrashShareSummary
import io.zer0.muse.crash.removeConfirmedCrashReports
import io.zer0.muse.data.ProxyConfig
import io.zer0.muse.data.audit.AuditLogEntity
import io.zer0.muse.data.audit.Ui107DataAuditActions
import io.zer0.muse.diagnostics.CONNECTION_PROBE_ACTION
import io.zer0.muse.diagnostics.ConnectionProbe
import java.io.StringWriter
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SystemMaintenance107Test {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun probeSelectsActualRouteAndHonorsBypass() {
        val http = ProxyConfig(enabled = true, host = "proxy.invalid", port = 8080)
        assertEquals(ConnectionProbe.Route.HTTP, ConnectionProbe.route(http))
        assertEquals(ConnectionProbe.Route.SOCKS5, ConnectionProbe.route(http.copy(type = "SOCKS5")))
        assertEquals(ConnectionProbe.Route.DIRECT, ConnectionProbe.route(http.copy(enabled = false)))
        assertEquals(ConnectionProbe.Route.DIRECT, ConnectionProbe.route(http.copy(bypassHosts = "*.gstatic.com")))
    }

    @Test
    fun diagnosticConfirmationSharesFrozenProjectionAndCancellationDoesNothing() = runTest {
        val probe = ConnectionProbe.Result(ConnectionProbe.Route.HTTP, ConnectionProbe.Status.TIMED_OUT)
        val payload = connectionDiagnosticJson("""{"collectedAt":"2026-12-14T00:00:00Z"}""", probe, true)
        val connection = Json.parseToJsonElement(payload).jsonObject.getValue("connection").jsonObject
        assertEquals(setOf("route", "status"), connection.keys)
        val preview = DiagnosticSharePreview89()
        val sent = mutableListOf<String>()
        preview.open(DiagnosticShareFormat.JSON) { sent += payload }
        val cancelled = checkNotNull(preview.pending)
        preview.cancel(cancelled)
        preview.confirm(cancelled)
        assertTrue(sent.isEmpty())
        preview.open(DiagnosticShareFormat.JSON) { sent += payload }
        preview.confirm(checkNotNull(preview.pending))
        assertEquals(listOf(payload), sent)
    }

    @Test
    fun auditUsesRecordedSourceAndExportsNoRawTargetOrDetail() {
        val probe = AuditLogEntity(
            id = 1,
            timestamp = 1,
            category = "system",
            action = CONNECTION_PROBE_ACTION,
            target = "private-proxy.invalid",
            detail = """{"password":"sensitive-test-value"}""",
        )
        val backup = probe.copy(id = 2, action = "backup_create")
        assertEquals(listOf(probe), filterAuditLogs(listOf(backup, probe), null, "", AuditSource.SYSTEM))
        val unsupported = probe.copy(id = 3, category = "sensitive-category", action = "sensitive-action")
        val data = listOf(
            Ui107DataAuditActions.LOCAL_BACKUP,
            Ui107DataAuditActions.IMPORT_PREVIEW,
            Ui107DataAuditActions.IMPORT_APPLY,
        ).mapIndexed { index, action -> probe.copy(id = index.toLong() + 4, action = action) }
        assertEquals(data, filterAuditLogs(listOf(probe, unsupported) + data, null, "", AuditSource.DATA))
        val output = StringWriter()
        writeAuditJson(listOf(probe, unsupported) + data, output)
        assertTrue(CONNECTION_PROBE_ACTION in output.toString())
        data.forEach { assertTrue(it.action in output.toString()) }
        assertFalse("private-proxy.invalid" in output.toString())
        assertFalse("sensitive" in output.toString())
    }

    @Test
    fun queueRemovalPreservesUnconfirmedAndRepeatedReports() {
        assertEquals(listOf("old", "same", "new"), removeConfirmedCrashReports(listOf("old", "same", "same", "new"), listOf("same")))
        val summary = CrashShareSummary.fromTrace("java.lang.IllegalStateException: sensitive-test-message")
        assertEquals("java.lang.IllegalStateException", summary)
    }

    @Test
    fun storageCheckRemovesItsScratchFile() {
        val folder = temporary.newFolder()
        assertTrue(checkDiagnosticStorage(folder))
        assertEquals(0, folder.listFiles()?.size)
        assertFalse(checkDiagnosticStorage(folder.resolve("missing")))
    }
}
