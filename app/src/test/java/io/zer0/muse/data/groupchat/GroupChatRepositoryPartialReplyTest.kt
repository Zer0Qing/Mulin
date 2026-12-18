package io.zer0.muse.data.groupchat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class GroupChatRepositoryPartialReplyTest {
    private val checkpoint = GroupChatGenerationLedgerEntity("run", "group", "auto", 2, 1)

    @Test
    fun partialIdentityBindsTheLedgerRoundMemberAndInput() {
        val id = groupPartialReplyId(checkpoint, "member", "input")
        assertEquals(id, groupPartialReplyId(checkpoint.copy(updatedAt = 10), "member", "input"))
        assertNotEquals(id, groupPartialReplyId(checkpoint.copy(chatId = "other"), "member", "input"))
        assertNotEquals(id, groupPartialReplyId(checkpoint.copy(id = "other"), "member", "input"))
        assertNotEquals(id, groupPartialReplyId(checkpoint.copy(round = 3), "member", "input"))
        assertNotEquals(id, groupPartialReplyId(checkpoint.copy(memberIndex = 2), "member", "input"))
        assertNotEquals(id, groupPartialReplyId(checkpoint, "other", "input"))
        assertNotEquals(id, groupPartialReplyId(checkpoint, "member", "other"))
    }

    @Test
    fun partialReplyAdvancesMemberAndPreservesExistingCompletedReplyStatus() {
        val advanced = advanceGroupCheckpoint(checkpoint, completeReply = false, timestamp = 100)
        assertEquals(2, advanced.memberIndex)
        assertEquals("running", advanced.status)
        assertEquals(100L, advanced.updatedAt)

        val completed = advanceGroupCheckpoint(checkpoint, completeReply = true, timestamp = 100)
        assertEquals(GROUP_ROUND_HAS_REPLY, completed.status)
        assertEquals(GROUP_ROUND_HAS_REPLY, advanceGroupCheckpoint(completed, false, 200).status)
    }
}
