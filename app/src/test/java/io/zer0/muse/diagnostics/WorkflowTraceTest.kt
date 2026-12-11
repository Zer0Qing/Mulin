package io.zer0.muse.diagnostics

import io.zer0.common.AppJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class WorkflowTraceTest {
    @Test
    fun relatesStagesWithinOneRunAndCapturesIndependentLatencies() {
        var now = 50L
        val recorder = WorkflowTraceRecorder({ now }, capacity = 8)
        val share = recorder.start(WorkflowKind.MATERIAL, WorkflowSource.SHARE_FILES)
        now += 15
        share.record(WorkflowStage.READ)
        now += 5
        val retry = recorder.start(WorkflowKind.LIVE, WorkflowSource.LIVE_RECONNECT)
        now += 35
        retry.record(WorkflowStage.CONNECT)
        share.record(WorkflowStage.ARCHIVE, WorkflowCode.CAPACITY)
        now = 150
        retry.record(WorkflowStage.RELEASE_AUDIO, fromMillis = 148)

        val (read, connect, archive, release) = recorder.snapshot()
        assertEquals(read.run, archive.run)
        assertEquals(connect.run, release.run)
        assertNotEquals(read.run, connect.run)
        assertEquals(listOf(15L, 35L, 55L, 2L), listOf(read, connect, archive, release).map { it.elapsedMs })
        assertEquals(WorkflowCode.CAPACITY, archive.code)
        assertEquals(WorkflowSource.LIVE_RECONNECT, release.source)
    }

    @Test
    fun boundsStorageAndExportsOnlyApprovedFields() {
        var now = 1_000L
        val recorder = WorkflowTraceRecorder({ now }, capacity = 2)
        val trace = recorder.start(WorkflowKind.OCR, WorkflowSource.IMAGE)
        trace.record(WorkflowStage.READ)
        now += 9
        trace.record(WorkflowStage.RECOGNITION, WorkflowCode.EMPTY)
        trace.record(WorkflowStage.RECOGNITION, WorkflowCode.CANCELLED, fromMillis = 2_000)

        val snapshot = recorder.snapshot()
        assertEquals(listOf(WorkflowCode.EMPTY, WorkflowCode.CANCELLED), snapshot.map { it.code })
        assertEquals(0L, snapshot.last().elapsedMs)
        val fields = AppJson.parseToJsonElement(AppJson.encodeToString(snapshot)).jsonArray
        fields.forEach { assertEquals(setOf("run", "kind", "source", "stage", "code", "elapsedMs"), it.jsonObject.keys) }
    }
}
