package io.zer0.muse.asr.local

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RecordingSpeakerGroupsTest {
    @Test
    fun stableWithinRecordingAndNewNumberingForEachRecording() {
        val groups = RecordingSpeakerGroups()
        assertEquals(1, groups.assign(listOf(first)))
        assertEquals(2, groups.assign(listOf(second)))
        assertEquals(1, groups.assign(listOf(floatArrayOf(9f, 1f, 0f), floatArrayOf(2f, 0f, 1f))))
        assertEquals(1, RecordingSpeakerGroups().assign(listOf(second)))
    }

    @Test
    fun uncertainMixedOrInvalidSegmentsDoNotCreateGroups() {
        val groups = RecordingSpeakerGroups()
        assertEquals(1, groups.assign(listOf(first)))
        assertNull(groups.assign(listOf(first, second)))
        assertNull(groups.assign(listOf(first, null)))
        assertNull(groups.assign(listOf(floatArrayOf(Float.NaN, 0f, 0f))))
        assertNull(groups.assign(listOf(floatArrayOf(0.4f, 0.9f, 0f))))
        assertEquals(2, groups.assign(listOf(second)))
        assertNull(groups.assign(listOf(floatArrayOf(0.7f, 0.7f, 0f))))
        assertEquals(3, groups.assign(listOf(floatArrayOf(0f, 0f, 1f))))
    }

    private val first = floatArrayOf(1f, 0f, 0f)
    private val second = floatArrayOf(0f, 1f, 0f)
}
