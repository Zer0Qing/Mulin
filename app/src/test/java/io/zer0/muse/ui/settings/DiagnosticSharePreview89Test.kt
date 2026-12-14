package io.zer0.muse.ui.settings

import io.zer0.muse.R
import io.zer0.muse.diagnostics.ConnectionProbe
import io.zer0.muse.diagnostics.DiagnosticsSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class DiagnosticSharePreview89Test {
    @get:Rule
    val exports = TemporaryFolder()

    @Test
    fun `opening and cancelling either preview neither exports nor opens a chooser`() = runBlocking {
        val preview = DiagnosticSharePreview89()
        var chooserCalls = 0
        DiagnosticShareFormat.entries.forEach { format ->
            preview.open(format) {
                exports.newFile(format.name)
                chooserCalls++
            }
            val request = checkNotNull(preview.pending)
            assertSame(format, request.format)
            assertEquals(0, chooserCalls)
            assertTrue(exports.root.list().orEmpty().isEmpty())

            preview.cancel(request)
            preview.confirm(request)
            assertNull(preview.pending)
            assertEquals(0, chooserCalls)
            assertTrue(exports.root.list().orEmpty().isEmpty())
        }
    }

    @Test
    fun `confirm consumes the selected preview once per format`() = runBlocking {
        val preview = DiagnosticSharePreview89()
        val chooserFormats = mutableListOf<DiagnosticShareFormat>()
        DiagnosticShareFormat.entries.forEach { format ->
            preview.open(format) {
                exports.newFile(format.name)
                chooserFormats.add(format)
            }
            val request = checkNotNull(preview.pending)
            preview.confirm(request)
            preview.confirm(request)
            assertNull(preview.pending)
            assertFalse(preview.isSharing)
        }
        assertEquals(DiagnosticShareFormat.entries, chooserFormats)
        assertEquals(setOf("JSON", "ZIP"), exports.root.list().orEmpty().toSet())
    }

    @Test
    fun `a pending choice and a reopened choice ignore other taps and stale callbacks`() = runBlocking {
        val preview = DiagnosticSharePreview89()
        preview.open(DiagnosticShareFormat.JSON) { error("Cancelled share was invoked") }
        val old = checkNotNull(preview.pending)
        preview.open(DiagnosticShareFormat.ZIP) { error("Pending choice was replaced") }
        assertSame(old, preview.pending)

        preview.cancel(old)
        var zipShares = 0
        preview.open(DiagnosticShareFormat.ZIP) { zipShares++ }
        val current = checkNotNull(preview.pending)
        preview.cancel(old)
        preview.confirm(old)
        assertSame(current, preview.pending)
        preview.confirm(current)
        assertEquals(1, zipShares)
    }

    @Test
    fun `a suspended export blocks both formats until it completes`() = runBlocking {
        val preview = DiagnosticSharePreview89()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        preview.open(DiagnosticShareFormat.ZIP) {
            started.complete(Unit)
            finish.await()
        }
        val request = checkNotNull(preview.pending)
        val sharing = launch { preview.confirm(request) }
        started.await()
        assertTrue(preview.isSharing)
        DiagnosticShareFormat.entries.forEach { format ->
            preview.open(format) { error("Export was started concurrently") }
            assertNull(preview.pending)
        }
        finish.complete(Unit)
        sharing.join()
        assertFalse(preview.isSharing)
    }

    @Test
    fun `failed and cancelled exports release the gate`() = runBlocking {
        val preview = DiagnosticSharePreview89()
        preview.open(DiagnosticShareFormat.JSON) { throw IOException("Synthetic export error") }
        val failure = runCatching { preview.confirm(checkNotNull(preview.pending)) }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertFalse(preview.isSharing)

        val started = CompletableDeferred<Unit>()
        preview.open(DiagnosticShareFormat.ZIP) {
            started.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        val request = checkNotNull(preview.pending)
        val sharing = launch { preview.confirm(request) }
        started.await()
        sharing.cancel()
        sharing.join()
        assertFalse(preview.isSharing)

        var jsonShares = 0
        preview.open(DiagnosticShareFormat.JSON) { jsonShares++ }
        preview.confirm(checkNotNull(preview.pending))
        assertEquals(1, jsonShares)
    }

    @Test
    fun `cancelled or superseded report requests cannot reuse clipboard or share callbacks`() = runBlocking {
        val preview = DiagnosticSharePreview89()
        val copied = mutableListOf<String>()
        val shared = mutableListOf<String>()
        fun open(value: String) {
            preview.openReport(value, copy = { copied.add(it) }, share = { shared.add(it) })
        }
        open("first preview")
        val cancelled = checkNotNull(preview.pending)
        preview.cancel(cancelled)
        open("second preview")
        val current = checkNotNull(preview.pending)
        assertFalse(preview.copyReport(cancelled))
        preview.confirm(cancelled)
        assertSame(current, preview.pending)
        assertTrue(copied.isEmpty())
        assertTrue(shared.isEmpty())

        assertEquals("second preview", current.report?.payload)
        assertTrue(preview.copyReport(current))
        assertFalse(preview.copyReport(current))
        preview.confirm(current)
        assertEquals(listOf("second preview"), copied)
        assertTrue(shared.isEmpty())
        assertNull(preview.pending)
    }

    @Test
    fun `network summary keeps probe failures apart from latency sample availability`() {
        val zero = DiagnosticsSnapshot.WebHostSection(0, null, false)
        val few = DiagnosticsSnapshot.WebHostSection(3, 90, false)
        val enough = DiagnosticsSnapshot.WebHostSection(20, 90, true)
        assertEquals(R.string.settings_diagnostics_no_requests, diagnosticNetworkStatus(zero, null))
        assertEquals(R.string.settings_diagnostics_few_samples, diagnosticNetworkStatus(few, null))
        assertEquals(R.string.settings_diagnostics27_recorded, diagnosticNetworkStatus(enough, null))
        assertEquals(
            R.string.settings_diagnostics27_probe_timeout,
            diagnosticNetworkStatus(enough, ConnectionProbe.Status.TIMED_OUT),
        )
        assertEquals(
            R.string.settings_diagnostics27_probe_passed,
            diagnosticNetworkStatus(zero, ConnectionProbe.Status.PASSED),
        )
    }
}
