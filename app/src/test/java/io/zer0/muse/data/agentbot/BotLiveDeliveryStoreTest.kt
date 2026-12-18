package io.zer0.muse.data.agentbot

import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.YearMonth
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class BotLiveDeliveryStoreTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun verifiesSalesAndReturnsTheSamePrivateReceiptAfterRestart() = runBlocking<Unit> {
        val fixture = fixture()
        val approval = fixture.receive(
            "first",
            "\uFEFF日期,地区,金额,币种,备注\r\n2026-11-02,华东,12.30,CNY,\"a,b\"\r\n2026-11,华东,-0.30,CNY,\"a\"\"b\"\r\n",
        )
        val first = available(fixture.store().deliver(approval))
        assertEquals("12.00", first.sales?.total)
        assertEquals(2, first.sales?.rows)
        assertEquals(BotLiveDeliverySourceKind.PICKED_FILE, first.evidence.kind)
        assertEquals(64, first.evidence.sha256.length)
        val restarted = fixture.store()
        val replay = restarted.deliver(approval)
        assertEquals(BotLiveDeliveryResult.Available(first, reused = true), replay)
        assertEquals(1, fixture.opens.get())
        val preview = available(restarted.open(approval.scope, first.deliveryId))
        assertEquals(first, preview.receipt)
        assertTrue(preview.text.startsWith("日期"))
        assertFalse(preview.truncated)
    }

    @Test
    fun rejectsWrongScopeDisguisedLoginUnknownRegionAndBrokenTransfers() = runBlocking<Unit> {
        val fixture = fixture()
        val valid = "date,region,amount,currency\n2026-11,华东,8,CNY\n"
        val wrong = listOf(
            "date,region,amount,currency\n2026-11,华南,8,CNY\n" to BotLiveDeliveryFailure.SCOPE_MISMATCH,
            "date,region,amount,currency\n2026-10,华东,8,CNY\n" to BotLiveDeliveryFailure.SCOPE_MISMATCH,
            valid + "2026-11,华南,1,CNY\n" to BotLiveDeliveryFailure.SCOPE_MISMATCH,
            "date,region,amount,currency\n2026-11,华东,8,USD\n" to BotLiveDeliveryFailure.SCOPE_MISMATCH,
            "date,region,amount,currency\n2026-11,,8,CNY\n" to BotLiveDeliveryFailure.UNVERIFIED_SCOPE,
            "date,amount,currency\n2026-11,8,CNY\n" to BotLiveDeliveryFailure.UNVERIFIED_SCOPE,
            "date,region,amount,currency\n2026-02-30,华东,8,CNY\n" to BotLiveDeliveryFailure.UNVERIFIED_SCOPE,
            "date,region,amount,currency\n2026-11,华东,=1,CNY\n" to BotLiveDeliveryFailure.INVALID_FORMAT,
            "date,region,amount,currency\n2026-11,\"华东,8,CNY" to BotLiveDeliveryFailure.INVALID_FORMAT,
            "\uFEFF \r\n<!doctype html><form>Sign in</form>" to BotLiveDeliveryFailure.AUTHENTICATION_REQUIRED,
        )
        val store = fixture.store()
        wrong.forEachIndexed { index, (content, failure) ->
            val approval = fixture.receive("wrong-$index", content)
            rejected(failure, store.deliver(approval))
            rejected(BotLiveDeliveryFailure.MISSING_FILE, store.open(approval.scope, approval.deliveryId))
        }
        val short = fixture.receive("short", valid, expectedLength = valid.encodeToByteArray().size.toLong() + 20)
        rejected(BotLiveDeliveryFailure.INTERRUPTED, store.deliver(short))
        val oversized = fixture.receive("large", valid, expectedLength = BotLiveDeliveryFormat.CSV.maxBytes + 1)
        rejected(BotLiveDeliveryFailure.TOO_LARGE, store.deliver(oversized))
        val badEncoding = fixture.approveReceive("invalid-utf8")
        fixture.transfers["invalid-utf8"] = {
            val malformed = byteArrayOf(0xC3.toByte(), 0x28)
            transfer(malformed, malformed.size.toLong())
        }
        rejected(BotLiveDeliveryFailure.INVALID_FORMAT, store.deliver(badEncoding))
    }

    @Test
    fun rejectsChangedScopeAndIdentityWithoutOpeningSource() = runBlocking<Unit> {
        val fixture = fixture()
        val approval = fixture.receive("first", "date,region,amount,currency\n2026-11,华东,8,CNY\n")
        val action = requireNotNull(approval.action as? BotLiveDeliveryAction.Receive)
        val scope = approval.scope
        val mutations = listOf(
            approval.copy(scope = scope.copy(botId = "different-bot")),
            approval.copy(scope = scope.copy(originSessionId = "different-session")),
            approval.copy(scope = scope.copy(requestMessageId = "different-message")),
            approval.copy(scope = scope.copy(taskId = "different-task")),
            approval.copy(scope = scope.copy(runId = "different-run")),
            approval.copy(scope = scope.copy(revision = scope.revision + 1)),
            approval.copy(scope = scope.copy(spaceId = "different-space")),
            approval.copy(scope = scope.copy(generation = scope.generation + 1)),
            approval.copy(scope = scope.copy(accountRef = "different-account")),
            approval.copy(action = action.copy(sales = action.sales?.copy(region = "华南"))),
            approval.copy(action = action.copy(source = BotLiveDeliverySource.PickedFile("different-pick"))),
            approval.copy(expiresAtElapsedMs = 10),
        )
        for (mutation in mutations) {
            rejected(BotLiveDeliveryFailure.STALE_AUTHORIZATION, fixture.store().deliver(mutation))
        }
        assertEquals(0, fixture.opens.get())
    }

    @Test
    fun finalFenceRejectsRevokedPageOrRevisionAfterBytesAreVerified() = runBlocking<Unit> {
        val fixture = fixture()
        val report = "date,region,amount,currency\n2026-11,华东,8,CNY\n".encodeToByteArray()
        val page = BotLiveDeliveryPage("https://reports.example.test/", "page", 2)
        val source = BotLiveDeliverySource.PageExport(page, "export")
        val action = BotLiveDeliveryAction.Receive(source, BotLiveDeliveryFormat.CSV)
        val approval = fixture.approve("first", action)
        fixture.transfers["export"] = { transfer(report, report.size.toLong()) }
        fixture.authority.denyAfter = 1
        val store = fixture.store()
        val changed = approval.copy(action = action.copy(source = source.copy(page = page.copy(version = 3))))
        rejected(BotLiveDeliveryFailure.STALE_AUTHORIZATION, store.deliver(changed))
        assertEquals(0, fixture.opens.get())
        rejected(BotLiveDeliveryFailure.STALE_AUTHORIZATION, store.deliver(approval))
        assertEquals(1, fixture.opens.get())
        rejected(BotLiveDeliveryFailure.MISSING_FILE, store.open(approval.scope, approval.deliveryId))
        fixture.authority.denyAfter = Int.MAX_VALUE
        val renewed = fixture.approve("renewed", action)
        assertEquals(page.origin, available(store.deliver(renewed)).evidence.approvedOrigin)
    }

    @Test
    fun cancellationUnblocksTheTransferAndDoesNotPublish() = runBlocking<Unit> {
        val fixture = fixture()
        val approval = fixture.approveReceive("blocked")
        val reading = CompletableDeferred<Unit>()
        val closed = CountDownLatch(1)
        fixture.transfers["blocked"] = {
            object : BotLiveDeliveryTransfer {
                override fun open(): BotLiveDeliveryBody = BotLiveDeliveryBody(
                    object : InputStream() {
                        override fun read(): Int {
                            reading.complete(Unit)
                            closed.await(5, TimeUnit.SECONDS)
                            throw IOException("synthetic disconnect")
                        }
                    },
                    100,
                )

                override fun cancel() {
                    closed.countDown()
                }
            }
        }
        val store = fixture.store()
        withTimeout(4_000) {
            val job = async { store.deliver(approval) }
            reading.await()
            rejected(BotLiveDeliveryFailure.BUSY, store.deliver(approval))
            job.cancelAndJoin()
        }
        assertEquals(0L, closed.count)
        assertEquals(1, fixture.opens.get())
        rejected(BotLiveDeliveryFailure.MISSING_FILE, store.open(approval.scope, approval.deliveryId))
    }

    @Test
    fun comparesTwoApprovedFilesAndKeepsOriginalsAndEvidence() = runBlocking<Unit> {
        val fixture = fixture()
        val left = fixture.receive("left", "date,region,amount,currency\n2026-11,华东,0.1,CNY\n2026-11,华东,0.2,CNY\n")
        val right = fixture.receive(
            "right",
            "month\tregion\tamount\tcurrency\n2026-11\t华东\t1.50\tCNY\n",
            format = BotLiveDeliveryFormat.TSV,
        )
        val store = fixture.store()
        val leftReceipt = available(store.deliver(left))
        val rightReceipt = available(store.deliver(right))
        val approval = fixture.approve("comparison", BotLiveDeliveryAction.Compare(left.deliveryId, right.deliveryId))
        val receipt = available(store.deliver(approval))
        val comparison = requireNotNull(receipt.comparison)
        assertEquals(-1, comparison.rightMinusLeftRows)
        assertEquals("1.20", comparison.rightMinusLeftTotal)
        assertEquals(leftReceipt.evidence, comparison.left.evidence)
        assertEquals(rightReceipt.evidence, comparison.right.evidence)
        assertEquals("0.3", comparison.left.sales.total)
        assertEquals("1.50", comparison.right.sales.total)
        val opened = available(store.open(approval.scope, receipt.deliveryId))
        assertTrue(opened.text.contains("rightMinusLeftTotal"))
        assertEquals(leftReceipt, available(store.open(left.scope, left.deliveryId)).receipt)
        assertEquals(rightReceipt, available(store.open(right.scope, right.deliveryId)).receipt)
        assertEquals(2, fixture.opens.get())
    }

    @Test
    fun refusesCrossAccountSourcesAndNeverOverwritesAnExistingActionSlot() = runBlocking<Unit> {
        val fixture = fixture()
        val report = "date,region,amount,currency\n2026-11,华东,8,CNY\n"
        val original = fixture.receive("first", report)
        val store = fixture.store()
        val receipt = available(store.deliver(original))
        val otherAccount = fixture.scope.copy(accountRef = "another-account")
        fixture.authority.readScope = otherAccount
        rejected(BotLiveDeliveryFailure.MISSING_FILE, store.open(otherAccount, original.deliveryId))
        val compare = fixture.approve(
            "comparison",
            BotLiveDeliveryAction.Compare(original.deliveryId, "7".repeat(64)),
            scope = otherAccount,
        )
        rejected(BotLiveDeliveryFailure.MISSING_FILE, store.deliver(compare))
        val replacement = fixture.approveReceive("first", format = BotLiveDeliveryFormat.JSON, sales = null)
        rejected(BotLiveDeliveryFailure.CONFLICT, store.deliver(replacement))
        fixture.authority.readScope = fixture.scope
        assertEquals(receipt, available(store.open(fixture.scope, original.deliveryId)).receipt)
        assertEquals(1, fixture.opens.get())
    }

    @Test
    fun supportsInertTextAndStructuredJsonWithoutAcceptingAnErrorPayload() = runBlocking<Unit> {
        val fixture = fixture()
        val text = fixture.receive("notes", "Synthetic notes\nVisible as plain text", format = BotLiveDeliveryFormat.TEXT, sales = null)
        val data = fixture.receive("data", """{"rows":[1,2,3]}""", format = BotLiveDeliveryFormat.JSON, sales = null)
        val error = fixture.receive("error", """{"login_required":true}""", format = BotLiveDeliveryFormat.JSON, sales = null)
        val store = fixture.store()
        assertEquals(BotLiveDeliveryFormat.TEXT, available(store.deliver(text)).format)
        assertEquals(BotLiveDeliveryFormat.JSON, available(store.deliver(data)).format)
        rejected(BotLiveDeliveryFailure.AUTHENTICATION_REQUIRED, store.deliver(error))
    }

    @Test
    fun diskExhaustionLeavesAnEarlierDeliveryIntact() = runBlocking<Unit> {
        val fixture = fixture()
        val report = "date,region,amount,currency\n2026-11,华东,8,CNY\n"
        val first = fixture.receive("first", report)
        val receipt = available(fixture.store().deliver(first))
        val second = fixture.receive("second", report)
        val fullStore = fixture.store(usableBytes = { 0L })
        rejected(BotLiveDeliveryFailure.DISK_FULL, fullStore.deliver(second))
        assertEquals(receipt, available(fullStore.open(first.scope, first.deliveryId)).receipt)
        rejected(BotLiveDeliveryFailure.MISSING_FILE, fullStore.open(second.scope, second.deliveryId))
    }

    @Test
    fun pagesLargePreviewsWithoutSplittingSurrogatePairs() = runBlocking<Unit> {
        val fixture = fixture()
        val prefix = "x".repeat(BotLiveDeliveryVerification.PREVIEW_CHARACTERS - 1)
        val content = prefix + "\uD83D\uDCC4end"
        val approval = fixture.receive("paged", content, format = BotLiveDeliveryFormat.TEXT, sales = null)
        val store = fixture.store()
        val receipt = available(store.deliver(approval))
        val first = available(store.open(approval.scope, receipt.deliveryId))
        assertEquals(prefix, first.text)
        val second = available(store.open(approval.scope, receipt.deliveryId, requireNotNull(first.nextOffset)))
        assertEquals(content, first.text + second.text)
        assertFalse(second.truncated)
    }

    private fun fixture() = Fixture(temporary.newFolder())

    private fun <T> available(result: BotLiveDeliveryResult<T>): T = when (result) {
        is BotLiveDeliveryResult.Available -> result.value
        is BotLiveDeliveryResult.Rejected -> throw AssertionError(result.reason)
    }

    private fun rejected(reason: BotLiveDeliveryFailure, result: BotLiveDeliveryResult<*>) {
        assertEquals(BotLiveDeliveryResult.Rejected(reason), result)
    }

    private class Fixture(root: File) {
        val scope = BotLiveDeliveryScope(
            "bot", "session", "question", "task", "run", 1, "default", ProcessWriteGate.generation, "account",
        )
        val authority = Authority(scope)
        val opens = AtomicInteger()
        val transfers = mutableMapOf<String, () -> BotLiveDeliveryTransfer>()
        private val storage = root
        private val requestedSales = BotLiveDeliverySalesScope(YearMonth.of(2026, 11), "华东", "CNY")
        private val opener = BotLiveDeliverySourceOpener { source ->
            opens.incrementAndGet()
            val id = when (source) {
                is BotLiveDeliverySource.PickedFile -> source.selectionId
                is BotLiveDeliverySource.PageExport -> source.transferId
                is BotLiveDeliverySource.PublicHttps -> error("The synthetic opener never makes network requests")
            }
            transfers[id]?.invoke()
        }

        fun store(usableBytes: (File) -> Long = { it.usableSpace }) =
            BotLiveDeliveryStore(storage, authority, opener, elapsedMs = { 10L }, wallMs = { 1_000L }, usableBytes = usableBytes)

        fun receive(
            id: String,
            content: String,
            format: BotLiveDeliveryFormat = BotLiveDeliveryFormat.CSV,
            sales: BotLiveDeliverySalesScope? = requestedSales,
            expectedLength: Long = content.encodeToByteArray().size.toLong(),
        ): BotLiveDeliveryApproval {
            transfers[id] = { transfer(content.encodeToByteArray(), expectedLength) }
            return approveReceive(id, format, sales)
        }

        fun approveReceive(
            id: String,
            format: BotLiveDeliveryFormat = BotLiveDeliveryFormat.CSV,
            sales: BotLiveDeliverySalesScope? = requestedSales,
        ) = approve(id, BotLiveDeliveryAction.Receive(BotLiveDeliverySource.PickedFile(id), format, sales))

        fun approve(id: String, action: BotLiveDeliveryAction, scope: BotLiveDeliveryScope = this.scope) =
            BotLiveDeliveryApproval(scope, id, action, expiresAtElapsedMs = 10_000).also { authority.grants.add(it.digest) }
    }

    private class Authority(var readScope: BotLiveDeliveryScope) : BotLiveDeliveryAuthority {
        val grants = mutableSetOf<String>()
        private val checks = AtomicInteger()
        var denyAfter = Int.MAX_VALUE

        override suspend fun isCurrent(approval: BotLiveDeliveryApproval) = approval.digest in grants

        override suspend fun <T> withCurrent(approval: BotLiveDeliveryApproval, operation: () -> T): T? =
            if (isCurrent(approval) && checks.incrementAndGet() <= denyAfter) operation() else null

        override suspend fun <T> withReadAccess(scope: BotLiveDeliveryScope, deliveryId: String, operation: () -> T): T? =
            if (scope == readScope) operation() else null
    }

    private companion object {
        fun transfer(bytes: ByteArray, length: Long) = object : BotLiveDeliveryTransfer {
            override fun open() = BotLiveDeliveryBody(bytes.inputStream(), length)
            override fun cancel() = Unit
        }
    }
}
