package io.zer0.muse.tools

import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchMode
import io.zer0.muse.web.WebSearchResponse
import io.zer0.muse.web.WebSearchResult
import io.zer0.muse.web.WebSearchService
import io.zer0.muse.web.WebSearchStatus
import java.time.Instant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BotGoalEvidenceTest {
    @Test
    fun acceptsOnlyBoundedPublicKeywordsAndRecognizesExternalFacts() {
        assertEquals(listOf("Android assistant official pricing", "Android offline support"), BotGoalEvidenceQueries.parse(
            " Android assistant official pricing \nAndroid offline support",
        ))
        assertNull(BotGoalEvidenceQueries.parse("Read C:/notes/meeting.txt"))
        assertNull(BotGoalEvidenceQueries.parse("user@example.org"))
        assertNull(BotGoalEvidenceQueries.parse("server 192.168.2.1"))
        assertNull(BotGoalEvidenceQueries.parse("alpha\nbeta\ngamma\ndelta"))
        assertNull(BotGoalEvidenceQueries.parse("Alpha\nalpha"))
        assertTrue(BotGoalEvidenceQueries.needed("Android AI 客户端", listOf("收集功能与定价"), emptyList()))
        assertFalse(BotGoalEvidenceQueries.needed("Compose notes", listOf("Format the provided table"), emptyList()))
    }

    @Test
    fun capturesOnlySearchExcerptsWithPublicUrlsAndReusesTheRecordedAttempt() = runTest {
        val captured = mutableListOf<String>()
        val ledger = mutableMapOf<String, String>()
        val collector = collector(ledger) { query ->
            captured += query
            response(query, WebSearchStatus.RESULTS, listOf(
                WebSearchResult("Public pricing", PUBLIC_URL, "The listed monthly price applies in region A.", "Example"),
                WebSearchResult("Generated claim", "https://example.org/generative", "$99", "Perplexity"),
                WebSearchResult("Private file", "file:///data/local/report", "Unknown", "Example"),
                WebSearchResult("Local intranet", "https://lab.internal/result", "Keep private", "Example"),
                WebSearchResult("Wrong url", "https://user@example.org/result", "Missing verification", "Example"),
            ))
        }
        val queries = listOf("Android assistant official pricing")
        val result = collector.collect(queries)
        assertTrue(result is BotGoalEvidenceResult.Ready)
        if (result is BotGoalEvidenceResult.Ready) {
            val source = result.packet.sources.single()
            assertEquals(PUBLIC_URL, source.url)
            assertEquals("2026-12-13T03:00:00Z", source.retrievedAt)
            assertTrue(result.packet.hasValidCitations("Listed monthly price for region A [E1]"))
            assertFalse(result.packet.hasValidCitations("Unrelated fabricated source [E2]"))
            assertFalse(result.packet.hasValidCitations("Unrelated [source](https://other.example/report)"))
            assertTrue(result.packet.render("Public sources", "Retrieved").contains(PUBLIC_URL))
        }
        assertTrue(collector.collect(queries) is BotGoalEvidenceResult.Ready)
        assertEquals(queries, captured)
        assertTrue(ledger["public-evidence-0"].orEmpty().contains(PUBLIC_URL))
    }

    @Test
    fun absentApprovalAndSmallerConfiguredBudgetNeverSearch() = runTest {
        val ledger = mutableMapOf<String, String>()
        val collector = collector(ledger, maxQueries = 1) { error("Unexpected search") }
        assertEquals(BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.APPROVAL), collector.collect(emptyList()))
        assertEquals(BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE), collector.collect(listOf("One query", "Second query")))
        assertTrue(ledger.isEmpty())
    }

    @Test
    fun emptyAndDisallowedResultsStayGapsAndAreNeverRetriedOnRecovery() = runTest {
        val queries = listOf("Android public price")
        val ledger = mutableMapOf<String, String>()
        var calls = 0
        val missing = collector(ledger) { query ->
            calls++
            response(query, WebSearchStatus.EMPTY)
        }
        repeat(2) {
            assertEquals(BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.NO_RESULTS), missing.collect(queries))
        }
        assertEquals(1, calls)
        ledger.remove("public-evidence-0")
        assertEquals(BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE), missing.collect(queries))
        assertEquals(1, calls)
        val disallowed = collector(mutableMapOf()) { null }
        assertEquals(BotGoalEvidenceResult.Missing(BotGoalEvidenceGap.UNAVAILABLE), disallowed.collect(queries))
    }

    @Test
    fun approvalOfAResearchCriterionRequiresAnExcerptIdInItsOwnReviewedQuote() {
        val evidence = BotGoalEvidencePacket(
            listOf(BotGoalEvidenceSource("Public pricing", PUBLIC_URL, "Prices vary by region.", "2026-12-13T03:00:00Z")),
        )
        val criteria = listOf("Report official pricing", "Describe the covered region")
        val regionCheck = BotGoalReviewCheck(1, "region", "region-attempt", "Prices vary by region [E1].")
        val decision = BotGoalReviewDecision(BotGoalReviewVerdict.ACCEPT, "digest", "Reported the covered region.", checks = listOf(regionCheck))
        assertFalse(evidence.supportsReview(criteria, decision))
        val pricingCheck = BotGoalReviewCheck(0, "pricing", "price-attempt", "Regional terms use this price tier [E1].")
        assertTrue(evidence.supportsReview(criteria, decision.copy(checks = listOf(pricingCheck, regionCheck))))
        assertFalse(evidence.supportsReview(criteria, decision.copy(
            checks = listOf(pricingCheck.copy(quote = "Unregistered claim [E2]."), regionCheck),
        )))
    }

    @Test
    fun providerGuardStopsRevokedDispatchAndDisallowsAnotherProviderPerQuery() = runTest {
        val service = object : WebSearchService {
            override val name = "offline"
            override suspend fun search(query: String, maxResults: Int): List<WebSearchResult> = error("Do not use a real provider")
        }
        val config = WebSearchConfig(enabled = true, mode = WebSearchMode.LOCAL)
        assertTrue(config.allowsGoalPublicSearch())
        assertFalse(config.copy(mode = WebSearchMode.NATIVE).allowsGoalPublicSearch())
        assertFalse(config.copy(enabled = false).allowsGoalPublicSearch())
        val revoked = BotGoalSearchDispatch { false }
        assertFalse(revoked.allow(service, config))
        assertTrue(revoked.stoppedByPermission)
        val allowed = BotGoalSearchDispatch { it == config }
        assertTrue(allowed.allow(service, config))
        assertFalse(allowed.allow(service, config))
        assertFalse(allowed.stoppedByPermission)
    }

    private fun collector(
        ledger: MutableMap<String, String>,
        maxQueries: Int = 3,
        search: suspend (String) -> WebSearchResponse?,
    ) = BotGoalEvidenceCollector(
        read = { ledger[it] },
        write = { key, value -> ledger.putIfAbsent(key, value).let { it == null || it == value } },
        now = { Instant.parse("2026-12-13T03:00:00Z") },
        maxQueries = maxQueries,
        search = { query, _ -> search(query) },
    )

    private fun response(query: String, status: WebSearchStatus, results: List<WebSearchResult> = emptyList()) =
        WebSearchResponse(query, query, results = results, status = status)

    private companion object {
        const val PUBLIC_URL = "https://example.org/pricing"
    }
}
