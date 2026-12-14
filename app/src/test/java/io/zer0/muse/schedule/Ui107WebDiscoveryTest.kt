package io.zer0.muse.schedule

import io.zer0.muse.web.WebSearchConfig
import io.zer0.muse.web.WebSearchMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.time.Instant
import java.time.LocalDate

class Ui107WebDiscoveryTest {
    private val scope = Ui107WebScope("space-one", "assistant-one", "topic-one")
    private val now = Instant.parse("2026-12-14T01:00:00Z").toEpochMilli()
    private val source = "https://developer.android.com/jetpack/androidx/releases/compose-runtime"

    @Test
    fun publicQueriesRequireExplicitShortTerms() {
        assertEquals("Jetpack Compose Android", Ui107WebEvidence.publicQuery(listOf(" Jetpack Compose ", "Android")))
        assertNull(Ui107WebEvidence.publicQuery(listOf("api_key syntheticcredential")))
        assertNull(Ui107WebEvidence.publicQuery(listOf("engineer@example.invalid")))
        assertNull(Ui107WebEvidence.publicQuery(listOf("https://example.invalid/public")))
        assertNull(Ui107WebEvidence.publicQuery(listOf("Android\nprivate note")))
        assertNull(Ui107WebEvidence.publicQuery(emptyList()))
    }

    @Test
    fun sourcesMustBeOriginalAndUseCleanPublicLinks() {
        assertEquals(source, Ui107WebEvidence.originalUrl("$source?utm_campaign=example#latest").toString())
        assertNull(Ui107WebEvidence.originalUrl(source.replace("https", "http")))
        assertNull(Ui107WebEvidence.originalUrl("https://developer.android.com.example.invalid/jetpack/androidx/releases/compose-runtime"))
        assertNull(Ui107WebEvidence.originalUrl("https://account@developer.android.com/jetpack/androidx/releases/compose-runtime"))
        assertNull(Ui107WebEvidence.originalUrl("https://github.com/unrelated/compose/releases/tag/latest"))
        assertFalse(ui107WebPublicAddress(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))))
        assertFalse(ui107WebPublicAddress(InetAddress.getByAddress(byteArrayOf(100, 64, 0, 1))))
        assertTrue(ui107WebPublicAddress(InetAddress.getByAddress(byteArrayOf(9, 9, 9, 9))))
    }

    @Test
    fun verifiesPublicationAndExpiresCache() {
        val link = requireNotNull(Ui107WebEvidence.originalUrl(source))
        val html = article("2026-12-13")
        val update = requireNotNull(Ui107WebEvidence.extract(scope, "grant-one", link, html, "Compose", now))
        assertEquals("2026-12-13", update.publishedOn)
        assertEquals("Compose runtime release", update.title)
        assertTrue(Ui107WebEvidence.isVisible(update, now))
        assertFalse(Ui107WebEvidence.isVisible(update, now + 86_400_000))
        assertNull(Ui107WebEvidence.extract(scope, "grant-one", link, article("2026-12-01"), "Compose", now))
        assertNull(Ui107WebEvidence.extract(scope, "grant-one", link, article("2026-12-15"), "Compose", now))
        assertNull(Ui107WebEvidence.extract(scope, "grant-one", link, article("yesterday"), "Compose", now))
        assertNull(Ui107WebEvidence.extract(scope, "grant-one", link, article("2026-12-13", "2026-12-12"), "Compose", now))
        assertNull(Ui107WebEvidence.extract(scope, "grant-one", link, html, "unrelated", now))
    }

    @Test
    fun oneAttemptPerTopicAndTwoAcrossSpacesBeforeDayRollover() {
        val day = LocalDate.parse("2026-12-14")
        val (first, ledger) = Ui107WebLedgerState().reserve(day, scope)
        assertEquals(Ui107WebReservation.RESERVED, first)
        assertEquals(Ui107WebReservation.ALREADY_CHECKED, ledger.reserve(day, scope).first)
        val second = scope.copy(spaceId = "space-two")
        val (secondResult, full) = ledger.reserve(day, second)
        assertEquals(Ui107WebReservation.RESERVED, secondResult)
        assertEquals(Ui107WebReservation.DAILY_LIMIT, full.reserve(day, scope.copy(topicId = "third")).first)
        assertEquals(Ui107WebReservation.DAILY_LIMIT, full.reserve(day.minusDays(1), scope.copy(topicId = "third")).first)
        assertEquals(Ui107WebReservation.RESERVED, full.reserve(day.plusDays(1), scope).first)
    }

    @Test
    fun scheduleApprovalBindsProviderAndExactOutboundTerms() {
        val config = WebSearchConfig(enabled = true)
        val provider = Ui107WebProvider("Example search", "search.example.invalid")
        val consent = Ui107WebApproval(scope, "version-one", "Compose Android", provider, config)
        assertNotEquals(consent.binding, Ui107WebApproval(scope, "version-one", "Compose", provider, config).binding)
        assertNotEquals(
            consent.binding,
            Ui107WebApproval(scope, "version-one", consent.query, provider.copy(host = "different.example.invalid"), config).binding,
        )
        assertTrue(ui107WebSearchEnabled(config))
        assertFalse(ui107WebSearchEnabled(config.copy(mode = WebSearchMode.NATIVE)))
        assertFalse(ui107WebSearchEnabled(config.copy(enabled = false)))
        assertFalse(ui107WebSearchEnabled(config.copy(maxSearchesPerTurn = 0)))
    }

    private fun article(date: String, additional: String? = null): String {
        val extra = additional?.let { """<time itemprop="datePublished" datetime="$it">$it</time>""" }.orEmpty()
        return """
        <html><head>
        <link rel="canonical" href="$source">
        <meta property="article:published_time" content="$date">
        </head><body><main><article>
        <h1>Compose runtime release</h1>
        <p>This release improves cancellation in the Compose runtime.</p>
        $extra
        </article></main></body></html>
        """.trimIndent()
    }
}
