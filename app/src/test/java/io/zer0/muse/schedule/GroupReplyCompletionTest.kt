package io.zer0.muse.schedule

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupReplyCompletionTest {
    private val request = "Please answer the question."

    @Test
    fun addressedMemberNeedsVisibleReplyAfterReasoningOrReaction() {
        assertEquals(GroupReplyCompletion.MISSING, classifyGroupReply("", request, true))
        assertEquals(GroupReplyCompletion.MISSING, classifyGroupReply("", request, true, hasReaction = true))
        assertEquals(GroupReplyCompletion.MISSING, classifyGroupReply("👍", request, true))
        assertEquals(GroupReplyCompletion.MISSING, classifyGroupReply("<think>Fixture</think>", request, true))
    }

    @Test
    fun nonAddressedMembersAndExplicitPassCanStayQuiet() {
        assertEquals(GroupReplyCompletion.SKIP, classifyGroupReply("", request, false, hasReaction = true))
        assertEquals(GroupReplyCompletion.SKIP, classifyGroupReply("\u200B\u200D", request, false))
        assertEquals(GroupReplyCompletion.SKIP, classifyGroupReply("", request, true, passed = true))
        assertEquals(GroupReplyCompletion.SKIP, classifyGroupReply("[PASS]", request, true))
    }

    @Test
    fun validPayloadShortAnswersAndRequestedEmojiCount() {
        assertEquals("attachment", GroupReplyCompletion.REPLY, classifyGroupReply("", request, true, hasVisiblePayload = true))
        assertEquals("short answer", GroupReplyCompletion.REPLY, classifyGroupReply("好", request, true))
        assertEquals("requested emoji", GroupReplyCompletion.REPLY, classifyGroupReply("👍", "Reply with only emoji", true))
        assertEquals(
            GroupReplyCompletion.SKIP,
            classifyGroupReply("", "Reply with only emoji", true, hasReaction = true),
        )
        assertEquals(GroupReplyCompletion.SKIP, classifyGroupReply("", "No need to reply", true))
        assertEquals(GroupReplyCompletion.SKIP, classifyGroupReply("&nbsp;\u200B", "No need to reply", true))
    }

    @Test
    fun removesLeadingMemberAddressesBeforeCheckingAnExplicitDirective() {
        val addressed = groupReplyRequestText("@Reviewer @[member-id]：只用表情回复", "member-id", listOf("Reviewer"))
        assertEquals(GroupReplyCompletion.SKIP, classifyGroupReply("", addressed, true, hasReaction = true))
        val unrelated = groupReplyRequestText("@Reviewers say no reply is needed", "member-id", listOf("Reviewer"))
        assertEquals(GroupReplyCompletion.MISSING, classifyGroupReply("", unrelated, true))
    }
}
