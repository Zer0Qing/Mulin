package io.zer0.muse.web

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * H70：搜索摘要、已读正文、读取失败三种来源各自带时间和降级原因，能区分。
 */
class WebEvidenceSourceTest {

    private val utc = TimeZone.getTimeZone("UTC")

    /** 2026-11-02T13:05:33Z */
    private val observedAt = 1793624733000L

    @Test
    fun `search snippet and page body headers say different things`() {
        val search = WebSnapshotContract.evidenceHeader(
            WebEvidence(
                source = WebEvidenceSource.SEARCH_SNIPPET_ONLY,
                url = "https://example.com/a",
                observedAtMs = observedAt,
                provider = "Google",
            ),
            utc,
        )
        val body = WebSnapshotContract.evidenceHeader(
            WebEvidence(
                source = WebEvidenceSource.PAGE_BODY,
                url = "https://example.com/a",
                observedAtMs = observedAt,
            ),
            utc,
        )
        assertTrue("要说明只是摘要: $search", search.contains("仅搜索摘要"))
        assertTrue("要写明没读原网页: $search", search.contains("未读原网页"))
        assertTrue("要带搜索时间: $search", search.contains("2026-11-02 13:05:33"))
        assertTrue("要带搜索服务: $search", search.contains("Google"))
        assertTrue("要说明读过正文: $body", body.contains("已读网页正文"))
        assertFalse("正文头不能写成摘要: $body", body.contains("仅搜索摘要"))
    }

    @Test
    fun `read failed header carries the failure reason and still points at snippet only`() {
        val header = WebSnapshotContract.evidenceHeader(
            WebEvidence(
                source = WebEvidenceSource.READ_FAILED,
                url = "https://paywalled.example.com/story",
                observedAtMs = observedAt,
                provider = "Bing",
                degradedFrom = "正文付费墙/登录墙（HTTP 200）",
            ),
            utc,
        )

        assertTrue(header.contains("读取失败"))
        assertTrue(header.contains("正文付费墙/登录墙（HTTP 200）"))
        assertTrue("降级结果只能标成摘要: $header", header.contains("仅搜索摘要"))
        assertTrue("要带尝试时间: $header", header.contains("2026-11-02 13:05:33"))
    }

    @Test
    fun `paywall pages and near-empty bodies are not treated as read body`() {
        val paywalled = "订阅后查看全文 " + "正文段落示例文本，".repeat(20)
        val verdict = WebSnapshotContract.classifyBody(paywalled)
        val unusable = verdict as? WebBodyReadability.Unusable
            ?: error("付费墙正文不能当成已读正文")
        assertEquals(WebBodyUnusableReason.PAYWALL, unusable.reason)

        val empty = WebSnapshotContract.classifyBody("请开启 JavaScript")
        val emptyVerdict = empty as? WebBodyReadability.Unusable ?: error("几乎为空的正文要标成空")
        assertEquals(WebBodyUnusableReason.EMPTY, emptyVerdict.reason)

        val readable = WebSnapshotContract.classifyBody("这是一段足够长的正常网页正文内容，".repeat(4))
        assertTrue(readable is WebBodyReadability.Readable)
    }

    @Test
    fun `provider chain keeps order and distinguishes primary timeout from fallback`() {
        val attempts = listOf(
            WebSearchAttempt(
                provider = "Google",
                status = WebSearchAttemptStatus.FAILED,
                resultCount = 0,
                elapsedMs = 8_000,
                message = "call timeout after 8s",
            ),
            WebSearchAttempt(
                provider = "Bing",
                status = WebSearchAttemptStatus.SUCCESS,
                resultCount = 3,
                elapsedMs = 1_200,
            ),
        )

        val summary = WebSnapshotContract.providerChainSummary(attempts)

        assertEquals("Google：超时 → Bing：有结果(3)", summary)
        assertEquals("超时", WebSnapshotContract.attemptOutcomeLabel(attempts.first()))
    }

    @Test
    fun `same domain duplicate results stay separate with their own snippet lines`() {
        val rendered = WebSnapshotContract.renderEvidence(
            WebEvidence(
                source = WebEvidenceSource.SEARCH_SNIPPET_ONLY,
                url = "https://news.example.com",
                observedAtMs = observedAt,
                provider = "SearXNG",
            ),
            "[1] A - https://news.example.com/a\n[2] B - https://news.example.com/b",
            utc,
        )
        val lines = rendered.lines()
        assertTrue(lines.first().contains("仅搜索摘要"))
        assertEquals(3, lines.size)
        assertTrue(lines[1].contains("news.example.com/a"))
        assertTrue(lines[2].contains("news.example.com/b"))
        val attempts = listOf(
            WebSearchAttempt(
                provider = "SearXNG",
                status = WebSearchAttemptStatus.SUCCESS,
                resultCount = 2,
                elapsedMs = 400,
            ),
        )
        assertEquals("SearXNG：有结果(2)", WebSnapshotContract.providerChainSummary(attempts))
    }
}
