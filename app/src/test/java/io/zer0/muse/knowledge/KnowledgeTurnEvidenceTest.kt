package io.zer0.muse.knowledge

import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.RagCitation
import io.zer0.ai.core.UIMessage
import io.zer0.muse.knowledge.integration.KnowledgeTurnEvidence
import io.zer0.muse.knowledge.integration.bindKnowledgeCitations
import io.zer0.muse.knowledge.integration.verifiedKnowledgeCitations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KnowledgeTurnEvidenceTest {
    @Test
    fun systemRetrievalIsNotEvidenceOfAnAdoptedToolResult() {
        val ledger = KnowledgeTurnEvidence()
        val context = UIMessage(role = MessageRole.SYSTEM, content = "[K1000] automatic retrieval")
        assertTrue(ledger.select("answer [K1000]", listOf(context)).citations.isEmpty())
        val passage = successfulSearch(ledger, "read", source("doc", "Title", "Excerpt"))
        assertTrue(ledger.select(marker(passage.content), listOf(context)).citations.isEmpty())
    }

    @Test
    fun `three successful searches for a rename expose only the passage adopted by this reply`() {
        val ledger = KnowledgeTurnEvidence()
        val math = source("math", "高数练习", "求以下积分")
        val exercises = source("more-math", "高数练习（二）", "求函数极限")
        val official = source("rename", "沐聆改名记录", "应用名称改为沐聆")
        val first = successfulSearch(ledger, "mulin", math, exercises)
        val second = successfulSearch(ledger, "muse", exercises)
        val third = successfulSearch(ledger, "rename", official, math)
        val request = listOf(UIMessage(role = MessageRole.SYSTEM, content = "资料预览：${math.snippet}"), first, second, third)

        val answer = "沐聆原来叫 Muse。"
        assertTrue(ledger.select(answer, request).citations.isEmpty())
        assertTrue(ledger.select("$answer [1000] [1001] [K1000] [K1001]", request).citations.isEmpty())
        val adopted = ledger.select("$answer ${marker(third.content)}", request)
        assertEquals("$answer [K1002]", adopted.answer)
        val selected = adopted.citations.single()
        assertEquals(official.copy(index = 1002), selected.citation)
        assertEquals("rename", selected.toolCallId)
    }

    @Test
    fun `only selected returned passages in a mixed result carry source location`() {
        val ledger = KnowledgeTurnEvidence()
        val expected = source("rename", "沐聆改名记录", "应用名称改为沐聆")
        val call = requireNotNull(ledger.openCall("knowledge_search", "mixed"))
        val math = passage(call, source("math", "高数练习", "求以下积分"))
        val rename = passage(call, expected)
        val repeated = passage(call, expected)
        val output = "$math\n$rename\n$repeated"
        call.finish(output, success = true)

        val selection = ledger.select("应用名称改为沐聆 ${marker(rename)} ${marker(repeated)}", listOf(result("mixed", output)))
        assertEquals("应用名称改为沐聆 [K1001] [K1001]", selection.answer)
        val selected = selection.citations.single()
        assertEquals(expected.copy(index = 1001), selected.citation)
        assertEquals("mixed", selected.toolCallId)
    }

    @Test
    fun `failures cancellations and replaced or truncated tool output cannot provide a citation`() {
        val ledger = KnowledgeTurnEvidence()
        val document = source("rename", "沐聆改名记录", "应用名称改为沐聆")
        assertNull(ledger.openCall("knowledge_list_docs", "listing"))
        val failed = requireNotNull(ledger.openCall("knowledge_search", "failed"))
        val cancelled = requireNotNull(ledger.openCall("knowledge_read_doc", "cancelled"))
        val clipped = requireNotNull(ledger.openCall("knowledge_read_doc", "clipped"))
        val delivered = requireNotNull(ledger.openCall("knowledge_search", "delivered"))
        val failedText = passage(failed, document)
        val cancelledText = passage(cancelled, document)
        val clippedText = passage(clipped, document)
        val deliveredText = passage(delivered, document)
        failed.finish(failedText, success = false)
        clipped.finish(clippedText.takeWhile { it != '\n' }, success = true)
        delivered.finish(deliveredText, success = true)

        val otherResults = listOf(result("failed", failedText), result("cancelled", cancelledText), result("clipped", clippedText))
        assertTrue(ledger.select(marker(deliveredText), otherResults).citations.isEmpty())
        assertTrue(
            ledger.select(marker(deliveredText), listOf(result("delivered", deliveredText.substringBefore('\n')))).citations.isEmpty(),
        )
        assertTrue(ledger.select(marker(deliveredText), listOf(result("unrelated-tool", deliveredText))).citations.isEmpty())
        assertEquals(
            document.docId,
            ledger.select(marker(deliveredText), listOf(result("delivered", deliveredText))).citations.single().citation.docId,
        )
    }

    @Test
    fun `retry with reused tool id and edited reply never borrow a prior versions citation`() {
        val original = KnowledgeTurnEvidence()
        val originalCall = requireNotNull(original.openCall("knowledge_read_doc", "reused-tool-id"))
        val output = passage(originalCall, source("rename", "改名记录", "名称改为沐聆"))
        originalCall.finish(output, success = true)
        val selected = original.select("改名 ${marker(output)}", listOf(result("reused-tool-id", output)))
        val bound = bindKnowledgeCitations(selected.citations, "session", "first-answer", selected.answer)
        assertEquals(bound, verifiedKnowledgeCitations(bound, "session", "first-answer", selected.answer))
        assertTrue(verifiedKnowledgeCitations(bound, "session", "retried-answer", selected.answer).isEmpty())
        assertTrue(verifiedKnowledgeCitations(bound, "session", "first-answer", "编辑后的答案 [K1000]").isEmpty())
        assertTrue(verifiedKnowledgeCitations(bound, "other-session", "first-answer", selected.answer).isEmpty())

        val retry = KnowledgeTurnEvidence()
        val retryCall = requireNotNull(retry.openCall("knowledge_search", "reused-tool-id"))
        val retryOutput = passage(retryCall, source("math", "高数练习", "求以下积分"))
        retryCall.finish(retryOutput, success = true)
        val request = listOf(result("reused-tool-id", output), result("reused-tool-id", retryOutput))
        assertTrue(retry.select("改名 ${marker(output)}", request).citations.isEmpty())
        assertTrue(retry.select(selected.answer, request).citations.isEmpty())
    }

    private fun passage(call: KnowledgeTurnEvidence.Call, citation: RagCitation): String =
        requireNotNull(call.format(citation) { "$it ${citation.docTitle}\n${citation.snippet}" })

    private fun successfulSearch(ledger: KnowledgeTurnEvidence, id: String, vararg citations: RagCitation): UIMessage {
        val call = requireNotNull(ledger.openCall("knowledge_search", id))
        val output = citations.joinToString("\n") { passage(call, it) }
        call.finish(output, success = true)
        return result(id, output)
    }

    private fun marker(output: String): String = output.substringBefore(' ')

    private fun result(id: String, output: String) = UIMessage(role = MessageRole.TOOL, content = output, toolCallId = id)

    private fun source(id: String, title: String, snippet: String) = RagCitation(
        0, id, title, "$id-chunk", 1, snippet, 1f, "tool_search", revisionId = "rev", locator = "p2s1",
    )
}
