package io.zer0.muse.backup

import io.zer0.muse.data.session.SessionEntity
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyRestoreLinksTest {
    @Test
    fun onlyDerivedRowsOfMissingSessionsAreOmitted() {
        val links = LegacyMiniFavoriteRestore()
        links.register(SessionEntity(id = "owned", title = "", createdAt = 1, updatedAt = 2))
        links.inspectLegacyTurn("present", "owned")
        links.inspectLegacyTurn("orphan", "expired")
        val orphan = buildJsonObject { put("sessionId", "expired") }
        val kept = buildJsonObject { put("sessionId", "owned") }
        assertFalse(links.skipLegacyLink("conversationTurn", orphan))
        links.enableLegacyLinkRepair()
        for (kind in listOf("sessionBranchHead", "conversationEvent", "conversationTurn")) {
            assertFalse(links.skipLegacyLink(kind, kept))
            assertTrue(links.skipLegacyLink(kind, orphan))
        }
        for (kind in listOf("message", "artifact", "session", "messagePart", "messageOutbox", "summary")) {
            assertFalse(links.skipLegacyLink(kind, orphan))
        }
        assertTrue(links.skipLegacyLink("toolRound", buildJsonObject { put("turnId", "orphan") }))
        assertFalse(links.skipLegacyLink("toolRound", buildJsonObject { put("turnId", "present") }))
        assertFalse(links.skipLegacyLink("toolRound", buildJsonObject { put("turnId", "unknown") }))
        assertEquals(4, links.skippedLegacyLinks)
    }

    @Test
    fun progressClampsRecordCountsAndDoesNotRegressOrOverstateCompletion() {
        val updates = mutableListOf<Int>()
        val clock = RestoreProgress { updates.add(it) }
        clock.report(0)
        clock.expected = 16
        clock.part(4, 0, 32)
        clock.part(5, 0, 32)
        clock.part(1, 0, 32)
        clock.part(99, 0, 32)
        clock.report(35)
        clock.report(96)
        assertEquals(listOf(0, 8, 10, 32, 35, 96), updates)
    }
}
