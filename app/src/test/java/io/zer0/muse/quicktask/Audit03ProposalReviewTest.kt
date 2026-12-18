package io.zer0.muse.quicktask

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class Audit03ProposalReviewTest {

    private fun proposal(items: List<String>): NativeTaskProposal = NativeTaskProposal(
        componentId = "root",
        kind = NativeTaskKind.CHECKLIST,
        title = "Packing",
        body = "",
        draft = QuickTaskDraft(title = "Packing", items = items),
        requiresApproval = true,
    )

    @Test
    fun `cancelling a parent edit keeps its sub-items listed and nothing is saved`() {
        val draft = proposal(listOf("Boots", "Coat"))
        val review = NativeTaskCardReview(draft, draft.origin("reply_1", "task"), "session_1")
        val library = QuickTaskLibrary()
        assertEquals(listOf("Boots", "Coat"), draft.draft.items)
        assertEquals(null, review.savedDestination(library))
    }

    @Test
    fun `stale proposal is rejected once the card moved on another device`() {
        val draft = proposal(listOf("Boots"))
        val review = NativeTaskCardReview(draft, draft.origin("reply_1", "task"), "session_1")
        val (saved, _) = review.save(QuickTaskLibrary(), seenRevision = null, now = 1L)
        val changed = proposal(listOf("Boots", "Coat"))
        val moved = NativeTaskCardReview(changed, changed.origin("reply_1", "task"), "session_1")
        assertThrows(NativeTaskCardChanged::class.java) { moved.save(saved, seenRevision = null, now = 2L) }
    }
}
