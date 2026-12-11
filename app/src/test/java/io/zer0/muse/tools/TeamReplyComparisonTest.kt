package io.zer0.muse.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TeamReplyComparisonTest {
    private val replies = listOf(
        TeamReplyExcerpt("a", "Check route", "The north gate opens at 10:00."),
        TeamReplyExcerpt("b", "Check hours", "The north gate opens at 11:00."),
    )

    @Test
    fun conflictKeepsExactQuotesFromDifferentAssistants() {
        val raw = """{"findings":[{"kind":"DISAGREEMENT","summary":"Opening time differs.",
            "sources":[{"reply":1,"text":"opens at 10:00"},{"reply":2,"text":"opens at 11:00"}]}]}"""
        val review = checkNotNull(TeamReplyComparison.decode(raw, replies))

        assertEquals(TeamReplyComparison.Kind.DISAGREEMENT, review.findings.single().kind)
        assertEquals(listOf(1, 2), review.findings.single().sources.map { it.reply })
    }

    @Test
    fun fabricatedQuotesAndDuplicateSpeakersDoNotSupportConsensus() {
        val raw = """{"findings":[{"kind":"AGREEMENT","summary":"Both agree.",
            "sources":[{"reply":1,"text":"opens at 10:00"},{"reply":2,"text":"opens at 10:00"}]}]}"""
        val twoStepsByOneAssistant = listOf(replies.first(), replies.last().copy(assistantId = "a", text = replies.first().text))

        assertNull(TeamReplyComparison.decode(raw, replies))
        assertNull(TeamReplyComparison.decode(raw, twoStepsByOneAssistant))
    }

    @Test
    fun replyIdentityMatchesMailboxKeyAndBody() {
        val request = TeamReplyKey.nodeRequest("team-run", "schedule")

        assertEquals("delegation-result:team-run/schedule", TeamReplyKey.mailbox(request))
        assertEquals("[delegation_result] taskId=team-run/schedule\nReply", TeamReplyKey.body(request, "Reply"))
    }
}
