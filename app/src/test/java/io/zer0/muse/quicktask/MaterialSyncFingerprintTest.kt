package io.zer0.muse.quicktask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MaterialSyncFingerprintTest {
    @Test
    fun acceptsTheCopiedFingerprintAndItsReadableGrouping() {
        val raw = "a9bf".repeat(16)
        assertEquals(raw, normalizeMaterialSyncFingerprint(raw))
        assertEquals(raw, normalizeMaterialSyncFingerprint(raw.uppercase().chunked(4).joinToString(" ")))
        assertEquals(raw, normalizeMaterialSyncFingerprint(raw.chunked(2).joinToString(":")))
    }

    @Test
    fun rejectsTruncatedFingerprintsAndUnrelatedText() {
        assertNull(normalizeMaterialSyncFingerprint("a9bf".repeat(15)))
        assertNull(normalizeMaterialSyncFingerprint("Muse " + "a9bf".repeat(16)))
        assertNull(normalizeMaterialSyncFingerprint("z9bf".repeat(16)))
    }
}
