package io.zer0.muse.data.review

import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageReviewContractTest {

    @Test
    fun sameProviderEndpointIsNotCrossProvider() {
        val model = Model(id = "m1", name = "Model 1", providerId = "p1")
        val provider = provider("p1", "https://api.example.com/v1", "Provider A")

        val scope = reviewProviderScope(provider, provider.copy(models = listOf(model)), model)

        assertFalse(scope.crossProvider)
        assertEquals("api.example.com", scope.targetProviderHost)
        assertEquals("Provider A", scope.targetProviderName)
        assertEquals("m1", scope.targetModelId)
    }

    @Test
    fun sameIdWithDifferentPathIsCrossProvider() {
        val model = Model(id = "m1", name = "Model 1", providerId = "p1")
        val source = provider("p1", "https://api.example.com/v1", "Provider A")
        val otherPath = provider("p1", "https://api.example.com/v2", "Provider A")

        assertTrue(reviewProviderScope(source, otherPath, model).crossProvider)
        val original = reviewProviderScope(null, source, model)
        val changed = reviewProviderScope(null, otherPath, model)
        assertEquals(original.targetProviderHost, changed.targetProviderHost)
        assertFalse(original.targetDestinationDigest == changed.targetDestinationDigest)
    }

    @Test
    fun differentProviderIdTypeOrEndpointIsCrossProvider() {
        val model = Model(id = "m1", name = "Model 1", providerId = "p2")
        val source = provider("p1", "https://api.example.com/v1", "Provider A")
        val otherId = provider("p2", "https://api.example.com/v1", "Provider B")
        val otherHost = provider("p1", "https://api.other.example/v1", "Provider A")
        val otherType = provider("p1", "https://api.example.com/v1", "Provider A", ProviderType.ANTHROPIC)

        val byId = reviewProviderScope(source, otherId, model)
        val byHost = reviewProviderScope(source, otherHost, model.copy(providerId = "p1"))
        val byType = reviewProviderScope(source, otherType, model.copy(providerId = "p1"))

        assertTrue(byId.crossProvider)
        assertTrue(byHost.crossProvider)
        assertTrue(byType.crossProvider)
        assertEquals("api.other.example", byHost.targetProviderHost)
    }

    @Test
    fun unknownSourceProviderIsTreatedAsCrossProvider() {
        val model = Model(id = "m1", name = "Model 1", providerId = "p1")
        val scope = reviewProviderScope(null, provider("p1", "https://api.example.com/v1"), model)

        assertTrue(scope.crossProvider)
        assertEquals("", scope.sourceProviderName)
        assertEquals("", scope.sourceProviderHost)
    }

    @Test
    fun promptOnlyCarriesMinimalHandoffAndReadOnlyRules() {
        val handoff = handoffWith(
            commands = listOf(
                ReviewCommand(
                    command = "pytest -q",
                    exitCode = 0,
                    verification = ReviewVerification.PASSED,
                    detail = "exit=0\n3 passed",
                    source = ref(seq = 3, tool = "terminal_exec"),
                ),
            ),
        )

        val system = MessageReviewPrompt.SYSTEM_PROMPT
        val user = MessageReviewPrompt.userPrompt(handoff)

        assertTrue(system.contains("只读"))
        assertTrue(system.contains("禁止调用任何工具"))
        assertTrue(system.contains("不算验证"))
        assertTrue(system.contains("JSON"))
        assertTrue(user.contains("整理报告"))
        assertTrue(user.contains("pytest -q"))
        assertTrue(user.contains("退出码 0"))
        assertTrue(user.contains("验证通过"))
        assertTrue(user.contains("来源消息 #3 · terminal_exec"))
        assertFalse(user.contains("完整系统提示SECRET"))
        assertFalse(user.contains("其他会话内容SECRET"))
        assertTrue(MessageReviewPrompt.allSourceLabels(handoff).contains("来源消息 #3 · terminal_exec"))
    }

    @Test
    fun parserReadsFencedJsonAndKeepsOnlyKnownSourceLabels() {
        val handoff = handoffWith(
            commands = listOf(
                ReviewCommand("pytest", 0, ReviewVerification.PASSED, "ok", ref(seq = 3, tool = "terminal_exec")),
            ),
        )
        val raw = """
            ```json
            {"verdict":"confirmed","summary":"证据一致","findings":[
              {"kind":"agreement","summary":"命令验证通过","sources":["来源消息 #3 · terminal_exec","不存在的来源"]},
              {"kind":"disagreement","summary":"自述夸大","sources":[]},
              {"kind":"weird","summary":"其他意见","sources":[]}
            ]}
            ```
        """.trimIndent()

        val result = MessageReviewParser.parse(raw, handoff)

        assertEquals(MessageReviewVerdict.CONFIRMED, result.verdict)
        assertEquals("证据一致", result.summary)
        assertEquals(
            listOf(
                MessageReviewFindingKind.AGREEMENT,
                MessageReviewFindingKind.DISAGREEMENT,
                MessageReviewFindingKind.UNVERIFIED,
            ),
            result.findings.map { it.kind },
        )
        assertEquals(listOf("来源消息 #3 · terminal_exec"), result.findings.first().sources)
        assertEquals(1, result.disagreements.size)
    }

    @Test
    fun emptyReviewCannotConfirmOrPublishPrivateReasoning() {
        val handoff = handoffWith(
            commands = listOf(ReviewCommand("pytest", 0, ReviewVerification.PASSED, "ok", ref(seq = 3, tool = "terminal_exec"))),
        )
        val empty = MessageReviewParser.parse("""{"verdict":"PASS","summary":"  ","findings":[]}""", handoff)
        assertEquals(MessageReviewVerdict.UNVERIFIED, empty.verdict)
        val invalid = MessageReviewParser.parse("<think>PRIVATE</think>malformed", handoff)
        assertEquals(MessageReviewVerdict.UNVERIFIED, invalid.verdict)
        assertFalse(invalid.summary.contains("PRIVATE"))
    }

    @Test
    fun parserNeverConfirmsWhenEvidenceFailedOrIsMissing() {
        val failedHandoff = handoffWith(
            commands = listOf(
                ReviewCommand("pytest", 2, ReviewVerification.FAILED, "exit=2", ref(seq = 3)),
            ),
        )
        val unverifiedHandoff = handoffWith(
            pending = listOf(
                ReviewHandoffItem(
                    text = "已完成",
                    detail = "仅助手自述",
                    source = ref(seq = 4),
                    verification = ReviewVerification.UNVERIFIED,
                ),
            ),
        )
        val confirmed = """{"verdict":"CONFIRMED","summary":"通过"}"""

        assertEquals(
            MessageReviewVerdict.ISSUES,
            MessageReviewParser.parse(confirmed, failedHandoff).verdict,
        )
        assertEquals(
            MessageReviewVerdict.UNVERIFIED,
            MessageReviewParser.parse(confirmed, unverifiedHandoff).verdict,
        )
    }

    @Test
    fun parserFallsBackHonestlyWhenResponseIsNotStructured() {
        val handoff = handoffWith()

        val result = MessageReviewParser.parse("模型输出不是 JSON，但认为已完成", handoff)

        assertEquals(MessageReviewVerdict.UNVERIFIED, result.verdict)
        assertTrue(result.summary.contains("不是 JSON"))
        assertTrue(result.findings.isEmpty())
    }

    @Test
    fun parserTruncatesOversizedFields() {
        val handoff = handoffWith()
        val longSummary = "x".repeat(4000)
        val raw = """{"verdict":"UNVERIFIED","summary":"$longSummary","findings":[]}"""

        val result = MessageReviewParser.parse(raw, handoff)

        assertTrue(result.summary.length <= 1200)
    }

    private fun provider(
        id: String,
        baseUrl: String,
        displayName: String = id,
        type: ProviderType = ProviderType.OPENAI,
    ): ProviderConfig = ProviderConfig(
        id = id,
        displayName = displayName,
        type = type,
        baseUrl = baseUrl,
        apiKey = "synthetic-key",
    )

    private fun ref(seq: Long, tool: String? = null): ReviewSourceRef =
        ReviewSourceRef(messageId = "raw-$seq", seq = seq, role = "ASSISTANT", toolName = tool)

    private fun handoffWith(
        commands: List<ReviewCommand> = emptyList(),
        pending: List<ReviewHandoffItem> = emptyList(),
    ): MessageReviewHandoff = MessageReviewExtractor.withDigest(
        MessageReviewHandoff(
            goal = ReviewHandoffItem("整理报告", "整理报告", ref(seq = 1)),
            constraints = listOf(
                ReviewHandoffItem("不要改原始数据", "不要改原始数据", ref(seq = 1)),
            ),
            pending = pending,
            commands = commands,
            sourceMessageExcerpt = "已完成整理",
            sourceSeq = 4,
        ),
    )
}
