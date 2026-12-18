package io.zer0.muse.workspace

import io.zer0.common.Hashing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 同名等长替换（A→B）必须报告为内容变化，不能被当作同一交付版本。 */
class WorkspaceOutputComparisonTest {
    private val first = "draft-A".encodeToByteArray()
    private val second = "draft-B".encodeToByteArray()

    @Test
    fun equalSizeReplacementIsDetectedAsDifferent() {
        val digest = Hashing.sha256Hex(first)
        assertEquals(first.size, second.size)
        assertEquals(WorkspaceOutputComparison.MATCH, compareWorkspaceOutput(first, first.size.toLong(), digest))
        assertEquals(
            WorkspaceOutputComparison.DIFFERENT_SAME_SIZE,
            compareWorkspaceOutput(second, second.size.toLong(), digest),
        )
    }

    @Test
    fun lengthChangesAndMalformedDigestsNeverMatch() {
        val digest = Hashing.sha256Hex(first)
        assertEquals(
            WorkspaceOutputComparison.DIFFERENT_SIZE,
            compareWorkspaceOutput("draft-A+".encodeToByteArray(), first.size.toLong(), digest),
        )
        assertEquals(
            WorkspaceOutputComparison.DIFFERENT_SIZE,
            compareWorkspaceOutput("draft-".encodeToByteArray(), first.size.toLong(), digest),
        )
        assertEquals(
            WorkspaceOutputComparison.DIFFERENT_SAME_SIZE,
            compareWorkspaceOutput(first, first.size.toLong(), "not-a-digest"),
        )
        assertEquals(
            WorkspaceOutputComparison.MATCH,
            compareWorkspaceOutput(first, first.size.toLong(), digest.uppercase()),
        )
    }

    @Test
    fun digestFormatCheckAcceptsOnlySha256Hex() {
        assertTrue(isWorkspaceSha256Hex(Hashing.sha256Hex(first)))
        assertFalse(isWorkspaceSha256Hex("abc"))
        assertFalse(isWorkspaceSha256Hex("z".repeat(64)))
    }
}
