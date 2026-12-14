package io.zer0.muse.data.agentbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneOffset

class BotLiveActionsPolicyTest {
    private val timestamp = Instant.parse("2026-12-12T12:00:00Z").toEpochMilli()
    private val origin = "https://reports.example.test/"

    @Test
    fun onlyNativeAllowlistedRoutesCanRun() {
        assertEquals(BotLiveActionRoute.READ, BotLiveActionsPolicy.route("calculator", local = true))
        assertEquals(BotLiveActionRoute.WEB_READ, BotLiveActionsPolicy.route("browser_click", local = true))
        assertEquals(BotLiveActionRoute.WEB_DOWNLOAD, BotLiveActionsPolicy.route("browser_download", local = true))
        assertEquals(BotLiveActionRoute.BLOCKED, BotLiveActionsPolicy.route("browser_click", local = false))
        assertEquals(BotLiveActionRoute.BLOCKED, BotLiveActionsPolicy.route("calculator", local = false))
        for (tool in listOf("browser_submit", "browser_upload", "terminal_exec", "clipboard_read", "share_text", "workspace_delete")) {
            assertEquals(tool, BotLiveActionRoute.BLOCKED, BotLiveActionsPolicy.route(tool, local = true))
        }
    }

    @Test
    fun retryOnNewPageReusesEffectIdentityButScopeChangeDoesNot() {
        val initial = report("华东", "2026-11", 3)
        val retry = report("East China", "2026-11", 8)
        fun spec(arguments: kotlinx.serialization.json.JsonObject) = BotLiveActionsPolicy.downloadSpec(
            origin,
            requireNotNull(BotLiveActionsPolicy.downloadMonth(arguments)),
            requireNotNull(BotLiveActionsPolicy.displayRegion(arguments)),
        )
        assertEquals(spec(initial), spec(retry))
        assertNotEquals(spec(initial).actionId, spec(report("华南", "2026-11", 8)).actionId)
        assertNotEquals(spec(initial).actionId, spec(report("华东", "2026-12", 8)).actionId)
        assertNotEquals(
            spec(initial).actionId,
            BotLiveActionsPolicy.downloadSpec("https://other.example.test/", YearMonth.of(2026, 11), "华东").actionId,
        )
    }

    @Test
    fun downloadNeedsExactPageStampedArgumentsAndExcludesUntrustedParameters() {
        assertEquals(4L, BotLiveActionsPolicy.downloadPage(report("华东", "2026-11", 4)))
        val raw = """{"region":"华东","month":"2026-11","pageGeneration":4,"password":"synthetic"}"""
        assertNull(BotLiveActionsPolicy.downloadPage(requireNotNull(BotLiveActionsPolicy.arguments(raw))))
        assertNull(BotLiveActionsPolicy.downloadMonth(report("华东", "2026-00", 4)))
        assertNull(BotLiveActionsPolicy.displayRegion(report("arbitrary text", "2026-11", 4)))
    }

    @Test
    fun laterScopeCorrectionDoesNotEraseAnEarlierProhibition() {
        val original = BotLiveActionSource("帮我查一下上个月的报表。", timestamp)
        val pauseDownload = BotLiveActionSource("等等，只查华东，先别下载。", timestamp)
        val newRegion = BotLiveActionSource("只查华南。", timestamp)
        val typedPermission = BotLiveActionSource("现在可以下载。", timestamp)
        assertFalse(allows(listOf(original, pauseDownload, newRegion, typedPermission), "华南", "2026-11"))
        val sources = listOf(original, pauseDownload, newRegion)
        assertTrue(BotLiveActionsPolicy.permitsDownloadConfirmation(sources, report("华南", "2026-11", 4)))
        assertFalse(BotLiveActionsPolicy.permitsDownloadConfirmation(sources, report("华东", "2026-11", 4)))
        assertFalse(BotLiveActionsPolicy.permitsDownloadConfirmation(sources, report("华南", "2026-12", 4)))
        assertFalse(allows(listOf(original, pauseDownload.copy(activeScope = false), newRegion), "华南", "2026-11"))
        assertFalse(allows(listOf(original, newRegion), "华东", "2026-11"))
        assertFalse(allows(listOf(original, newRegion), "华南", "2026-12"))
        assertTrue(allows(listOf(original, newRegion), "华南", "2026-11"))
        assertFalse(allows(listOf(original, BotLiveActionSource("用上周的数据。", timestamp)), "华南", "2026-11"))
    }

    @Test
    fun originalRequestCanLimitTheEffectWithoutAnyAmendments() {
        val original = BotLiveActionSource("Check the report without downloading it", timestamp)
        assertFalse(allows(listOf(original), "华东", "2026-11"))
        assertFalse(BotLiveActionsPolicy.permitsDownloadConfirmation(listOf(original), report("华东", "2026-11", 4)))
        assertFalse(
            BotLiveActionsPolicy.permits(
                BotLiveActionKind.SUBMIT,
                listOf(BotLiveActionSource("Find the form. Do not submit it.", timestamp)),
                report("华东", "2026-11", 4),
            ),
        )
    }

    private fun allows(sources: List<BotLiveActionSource>, region: String, month: String): Boolean =
        BotLiveActionsPolicy.permits(BotLiveActionKind.DOWNLOAD, sources, report(region, month, 4), ZoneOffset.UTC)

    private fun report(region: String, month: String, page: Int) = requireNotNull(
        BotLiveActionsPolicy.arguments("""{"region":"$region","month":"$month","pageGeneration":$page}"""),
    )
}
