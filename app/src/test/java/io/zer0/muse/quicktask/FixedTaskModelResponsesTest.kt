package io.zer0.muse.quicktask

import io.zer0.common.AppJson
import io.zer0.muse.ui.markdown.MarkdownBlock
import io.zer0.muse.ui.markdown.parseMarkdown
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FixedTaskModelResponsesTest {
    @Serializable
    private enum class Outcome { MATCH, CONTENT_MISMATCH, NO_CARD, UNAVAILABLE, WITHDRAWN }

    @Serializable
    private data class Sample(
        val id: String,
        val prompt: String,
        val response: JsonElement,
        val observed: Outcome,
        val proposal: ExpectedProposal? = null,
        val expectation: String,
    )

    @Serializable
    private data class ExpectedProposal(
        val kind: NativeTaskKind,
        val title: String,
        val items: List<String> = emptyList(),
        val start: String = "",
        val end: String = "",
        val location: String = "",
        val approval: Boolean = false,
    )

    @Test
    fun replayFixedModelOutputsThroughTheMessageParserAndTaskReview() {
        val file = checkNotNull(javaClass.getResourceAsStream("/phone_workflows/fixed_task_responses.json"))
        val samples = AppJson.decodeFromString<List<Sample>>(file.bufferedReader().use { it.readText() })
        assertEquals(samples.size, samples.map(Sample::id).distinct().size)
        assertEquals(Outcome.entries.toSet(), samples.map(Sample::observed).toSet())
        for (sample in samples) {
            assertTrue(sample.id, sample.prompt.isNotBlank() && sample.expectation.isNotBlank())
            assertEquals(sample.id, sample.observed, evaluate(sample))
        }
    }

    private fun evaluate(sample: Sample): Outcome {
        val raw = sample.response
        val reply = if (raw is JsonPrimitive && raw.isString) raw.content else "```a2ui\n$raw\n```"
        val card = parseMarkdown(reply).filterIsInstance<MarkdownBlock.CodeBlock>()
            .singleOrNull { it.closed && it.language == NativeTaskCard.LANGUAGE }
            ?: return Outcome.NO_CARD
        val parsed = NativeTaskCard.parse(card.code) as? NativeTaskCardResult.Ready ?: return Outcome.UNAVAILABLE
        val surface = parsed.surfaces.singleOrNull() ?: return Outcome.WITHDRAWN
        val proposal = (surface.root as? NativeTaskNode.Proposal)?.value ?: return Outcome.UNAVAILABLE
        val observed = ExpectedProposal(
            proposal.kind,
            proposal.title,
            proposal.draft.items,
            proposal.draft.whenText,
            proposal.draft.endText,
            proposal.draft.location,
            proposal.requiresApproval,
        )
        if (observed != sample.proposal) return Outcome.CONTENT_MISMATCH
        val review = NativeTaskCardReview(proposal, proposal.origin(sample.id, surface.id), "fixture-session")
        val empty = QuickTaskLibrary()
        assertNull(review.savedDestination(empty))
        val (saved, destination) = review.save(empty, seenRevision = null, now = 1L)
        assertEquals(1, saved.materials.size)
        val receipt = saved.receipts.single()
        assertEquals(QuickTaskStatus.REVIEW, receipt.status)
        assertNull(receipt.reminderAt)
        assertEquals(saved to destination, review.save(saved, seenRevision = null, now = 2L))
        return Outcome.MATCH
    }
}
