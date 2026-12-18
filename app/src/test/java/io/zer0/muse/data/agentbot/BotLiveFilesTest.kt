package io.zer0.muse.data.agentbot

import androidx.test.core.app.ApplicationProvider
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class BotLiveFilesTest {
    @get:Rule
    val files = TemporaryFolder()

    private val binding = BotLiveBinding(
        "task",
        "bot",
        "conversation",
        "request",
        "run",
        1,
        "space",
        ProcessWriteGate.generation,
    )
    private val fence = BotLiveFilesFence(binding, 7, 4)
    private val november = YearMonth.of(2026, 11)
    private val target = BotLiveDeliverySalesScope(november, "华东", "CNY")

    @Test
    fun amendmentScopesOriginalMonthAndRejectsWrongRegion() {
        val scope = BotLiveFilesScope.from(
            listOf(
                BotLiveActionSource("下载上个月的销售报表 https://example.com", epoch("2026-11-30T16:45:00Z")),
                BotLiveActionSource("只查华东，先别下载", epoch("2026-12-01T11:00:00Z")),
            ),
            ZoneId.of("Asia/Singapore"),
        )
        assertEquals(november, scope.month)
        assertEquals("华东", scope.region)
        assertTrue(scope.accepts(target))
        assertFalse(scope.accepts(target.copy(region = "华南")))
        assertFalse(scope.accepts(target.copy(month = november.plusMonths(1))))
    }

    @Test
    fun dateRangesAreNotSilentlyExpandedToAFullMonth() {
        for (text in listOf("下载上周华东报表", "下载 2026-11-01 至 2026-11-10 的报表", "下载 11 月报表", "取最近 30 天报表")) {
            val scope = BotLiveFilesScope.from(listOf(BotLiveActionSource(text, epoch("2026-12-05T01:00:00Z"))))
            assertTrue(scope.requiresNewRange)
            assertFalse(scope.accepts(target))
        }
    }

    @Test
    fun comparingTwoExplicitMonthsDoesNotApproveAFurtherMonth() {
        val scope = BotLiveFilesScope.from(
            listOf(
                BotLiveActionSource(
                    "对比华东 2026-10 和 2026-11 两份报表",
                    epoch("2026-12-05T01:00:00Z"),
                ),
            ),
        )
        assertTrue(scope.accepts(target))
        assertTrue(scope.accepts(target.copy(month = november.minusMonths(1))))
        assertFalse(scope.accepts(target.copy(month = november.minusMonths(2))))
    }

    @Test
    fun publicDownloadRequiresTheExactSentApprovalAndConfirmedRange() {
        OkHttp.initialize(ApplicationProvider.getApplicationContext())
        val url = "https://reports.example.com/november.csv"
        val source = BotLiveDeliverySource.PublicHttps(BotLiveDeliveryPage("https://reports.example.com/", "page", 3), url)
        val spec = BotLiveActionsPolicy.downloadSpec(source.page.origin, target.month, target.region)
        val report = BotLiveFilesPublicReport(target, BotLiveDeliveryFormat.CSV, spec)
        val sent = BotLiveActionReceipt(
            binding.taskId, spec.actionId, spec.kind, spec.actionDigest, binding.runId, binding.revision,
            binding.generation, "process", fence.controlSequence, fence.version, BotLiveActionStatus.SENT,
            "native-confirmation", "native-confirmation", Long.MAX_VALUE, 0L,
        )
        assertTrue(publicReportMatches(fence, report, sent, source))
        assertFalse(publicReportMatches(fence.copy(version = 8), report, sent, source))
        assertFalse(publicReportMatches(fence.copy(controlSequence = 5), report, sent, source))
        assertFalse(publicReportMatches(fence, report, sent.copy(approvalId = "other"), source))
        assertFalse(publicReportMatches(fence, report, sent, source.copy(url = "https://other.example.com/november.csv")))
        assertFalse(
            approvedPublicReportUrl(
                "https://reports.example.com/substitute.csv",
                "https://reports.example.com/",
                setOf(url),
            ),
        )
        assertTrue(approvedPublicReportUrl(url, "https://reports.example.com/", setOf(url)))
        assertTrue(approvedPublicReportUrl(url, url, emptySet()))
        assertFalse(publicReportMatches(fence, report.copy(sales = target.copy(region = "华南")), sent, source))
        assertFalse(publicReportMatches(fence, report.copy(sales = target.copy(month = november.plusMonths(1))), sent, source))
    }

    @Test
    fun filtersOnlyMatchingPublicEvidenceAndReopensItBySource() {
        val first = requireNotNull(
            BotLiveFilesFinding.capture(
                "https://example.com/first",
                "content",
                "First public document. Target match.",
                "2026-12-01T00:00:00Z",
            ),
        )
        val unrelated = requireNotNull(
            BotLiveFilesFinding.capture(
                "https://example.com/second",
                "title",
                "Unrelated public document.",
                "2026-12-01T00:01:00Z",
            ),
        )
        val selected = BotLiveFilesFinding.filter(listOf(first, unrelated), "match")
        assertEquals(listOf(first), selected)
        assertEquals(selected, BotLiveFilesFinding.decode(BotLiveFilesFinding.encode(selected, "match")))
        assertEquals(
            null,
            BotLiveFilesFinding.capture(
                "https://example.com/?private=1",
                "content",
                "Target match.",
                "2026-12-01T00:02:00Z",
            ),
        )
    }

    @Test
    fun amendedFileScopeRejectsWrongBytesAndOnlyVerifiedReportsContributeToDifference() = runBlocking<Unit> {
        val root = files.newFolder()
        val reports = mapOf(
            "left" to "date,region,amount,currency\n2026-11-01,华东,100.05,CNY\n2026-11-30,华东,-0.10,CNY\n",
            "right" to "date,region,amount,currency\n2026-11-05,华东,105.10,CNY\n",
            "wrong" to "date,region,amount,currency\n2026-11-05,华南,1000,CNY\n",
        )
        val authority = object : BotLiveDeliveryAuthority {
            override suspend fun isCurrent(approval: BotLiveDeliveryApproval) = approval.scope == fence.scope
            override suspend fun <T> withCurrent(approval: BotLiveDeliveryApproval, operation: () -> T): T? =
                if (isCurrent(approval)) operation() else null
            override suspend fun <T> withReadAccess(scope: BotLiveDeliveryScope, deliveryId: String, operation: () -> T): T? =
                if (scope == fence.scope) operation() else null
        }
        val opener = BotLiveDeliverySourceOpener { source ->
            val selection = source as? BotLiveDeliverySource.PickedFile ?: return@BotLiveDeliverySourceOpener null
            reports[selection.selectionId]?.let { BotLiveFilesBytes(it.toByteArray()) }
        }
        val store = BotLiveDeliveryStore(root, authority, opener, elapsedMs = { 0L })
        fun approvalFor(id: String) = BotLiveDeliveryApproval(
            fence.scope,
            id,
            BotLiveDeliveryAction.Receive(
                BotLiveDeliverySource.PickedFile(id),
                BotLiveDeliveryFormat.CSV,
                target,
            ),
            1000L,
        )
        val wrong = approvalFor("wrong")
        assertEquals(BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.SCOPE_MISMATCH), store.deliver(wrong))
        assertEquals(
            BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.MISSING_FILE),
            store.open(fence.scope, wrong.deliveryId),
        )
        val left = available(store.deliver(approvalFor("left")))
        val right = available(store.deliver(approvalFor("right")))
        val approval = BotLiveDeliveryApproval(
            fence.scope,
            "comparison",
            BotLiveDeliveryAction.Compare(left.deliveryId, right.deliveryId),
            1000L,
        )
        val compared = available(store.deliver(approval))
        assertEquals("5.15", compared.comparison?.rightMinusLeftTotal)
        assertEquals(-1, compared.comparison?.rightMinusLeftRows)
        assertEquals(left.deliveryId, compared.comparison?.left?.deliveryId)
        assertEquals(right.deliveryId, compared.comparison?.right?.deliveryId)
        val reopened = BotLiveDeliveryStore(root, authority, opener, elapsedMs = { 0L })
        assertEquals(compared, available(reopened.open(fence.scope, approval.deliveryId)).receipt)
        assertEquals(BotLiveDeliveryResult.Available(compared, reused = true), reopened.deliver(approval))
    }

    private fun epoch(value: String) = Instant.parse(value).toEpochMilli()

    private fun <T> available(result: BotLiveDeliveryResult<T>): T = when (result) {
        is BotLiveDeliveryResult.Available -> result.value
        is BotLiveDeliveryResult.Rejected -> error("Unexpected rejection: ${result.reason}")
    }
}
