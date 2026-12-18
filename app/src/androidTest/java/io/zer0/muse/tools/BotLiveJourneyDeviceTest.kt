package io.zer0.muse.tools

import android.content.Context
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.automation.executors.TeachReplayFixtureActivity
import io.zer0.muse.data.agentbot.AgentBotRepository
import io.zer0.muse.data.agentbot.AgentBotRepositoryDaos
import io.zer0.muse.data.agentbot.AgentBotRepositoryRuntime
import io.zer0.muse.data.agentbot.AgentTurnIdentity
import io.zer0.muse.data.agentbot.BotLiveActionKind
import io.zer0.muse.data.agentbot.BotLiveActionPage
import io.zer0.muse.data.agentbot.BotLiveActionReceipt
import io.zer0.muse.data.agentbot.BotLiveActionSource
import io.zer0.muse.data.agentbot.BotLiveActionStatus
import io.zer0.muse.data.agentbot.BotLiveActionsPolicy
import io.zer0.muse.data.agentbot.BotLiveCommandKind
import io.zer0.muse.data.agentbot.BotLiveCommandOutcome
import io.zer0.muse.data.agentbot.BotLiveDeliveryAction
import io.zer0.muse.data.agentbot.BotLiveDeliveryApproval
import io.zer0.muse.data.agentbot.BotLiveDeliveryAuthority
import io.zer0.muse.data.agentbot.BotLiveDeliveryBody
import io.zer0.muse.data.agentbot.BotLiveDeliveryFailure
import io.zer0.muse.data.agentbot.BotLiveDeliveryFormat
import io.zer0.muse.data.agentbot.BotLiveDeliveryPage
import io.zer0.muse.data.agentbot.BotLiveDeliveryResult
import io.zer0.muse.data.agentbot.BotLiveDeliverySales
import io.zer0.muse.data.agentbot.BotLiveDeliverySalesScope
import io.zer0.muse.data.agentbot.BotLiveDeliveryScope
import io.zer0.muse.data.agentbot.BotLiveDeliverySource
import io.zer0.muse.data.agentbot.BotLiveDeliverySourceOpener
import io.zer0.muse.data.agentbot.BotLiveDeliveryStore
import io.zer0.muse.data.agentbot.BotLiveDeliveryTransfer
import io.zer0.muse.data.agentbot.BotLiveInputCommand
import io.zer0.muse.data.agentbot.BotLiveIntents
import io.zer0.muse.data.agentbot.BotLivePermit
import io.zer0.muse.data.agentbot.BotLivePhase
import io.zer0.muse.data.agentbot.BotLiveScopeField
import io.zer0.muse.data.agentbot.BotLiveWebRegisteredSite
import io.zer0.muse.data.agentbot.BotLiveWebRoutes
import io.zer0.muse.data.agentbot.BotLiveWebSession
import io.zer0.muse.data.agentbot.BotLiveWebStatus
import io.zer0.muse.data.agentbot.ExecutionScope
import io.zer0.muse.data.agentbot.TaskCreationInput
import io.zer0.muse.data.agentbot.TaskRunEntity
import io.zer0.muse.data.agentbot.executionSpaceId
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.session.MessageFtsDdl
import io.zer0.muse.data.session.MessageImageStore
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionEntity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.agentbot.BotLiveChatInput
import io.zer0.muse.ui.agentbot.BotLiveChatScope
import io.zer0.muse.ui.agentbot.BotLiveRow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.time.Instant
import java.time.YearMonth
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

@RunWith(AndroidJUnit4::class)
class BotLiveJourneyDeviceTest {
    @Test
    fun loginAmendmentAndFreshReceiptDeliverOneVerifiedEastReport() = runBlocking<Unit> {
        withJourney { fixture ->
            val first = fixture.start()
            val firstPage = fixture.openReport(first.permit)
            fixture.signIn(firstPage, verifyMissingEvidence = true)
            assertEquals("2026-11 全国销售报表", firstPage.summary())

            val original = BotLiveActionSource(originalRequest, REQUEST_TIME)
            assertTrue(BotLiveActionsPolicy.permits(BotLiveActionKind.DOWNLOAD, listOf(original), downloadArguments(firstPage.stamp)))
            assertFalse(
                BotLiveActionsPolicy.permits(
                    BotLiveActionKind.DOWNLOAD,
                    listOf(original),
                    downloadArguments(firstPage.stamp, YearMonth.of(2026, 10)),
                ),
            )
            val stale = requireNotNull(fixture.ledger.prepareAction(first.permit, downloadSpec))
            val revised = fixture.amend(first, stale)
            assertFalse(fixture.approve(first.permit, stale))
            assertNull(fixture.ledger.beginAction(first.permit, downloadSpec))
            assertTrue(fixture.ledger.unresolvedActions(revised.permit.binding).isEmpty())
            assertEquals(0, fixture.downloadRequests.get())
            assertBlocked(BotLiveBrowserBlock.STALE, firstPage.web.snapshot())
            withContext(Dispatchers.Main) { firstPage.web.close() }

            val currentPage = fixture.openReport(revised.permit)
            fixture.signIn(currentPage)
            currentPage.selectEast()
            io.zer0.muse.ui.agentbot.captureBotLiveEvidence(
                androidx.test.core.app.ApplicationProvider.getApplicationContext(),
                "verified-east-preview",
            )
            val source = fixture.amendmentSource(revised.permit)
            assertFalse(
                "A model retry must still respect the user's download hold",
                BotLiveActionsPolicy.permits(
                    BotLiveActionKind.DOWNLOAD,
                    listOf(original, source),
                    downloadArguments(currentPage.stamp),
                ),
            )

            val fresh = requireNotNull(fixture.ledger.prepareAction(revised.permit, downloadSpec))
            assertEquals(stale.actionId, fresh.actionId)
            assertNotEquals(stale.confirmationId, fresh.confirmationId)
            assertFalse(fixture.approve(revised.permit, stale))
            assertNull(fixture.ledger.beginAction(revised.permit, downloadSpec))
            assertEquals(0, fixture.downloadRequests.get())

            val sent = fixture.confirmAndBegin(revised.permit, fresh)
            val delivery = fixture.delivery(currentPage, sent, reportCsv)
            val receipt = available(delivery.store.deliver(delivery.approval))
            assertTrue(fixture.ledger.markActionVerified(sent))
            val reopened = available(delivery.store.open(delivery.approval.scope, receipt.deliveryId))
            assertEquals(receipt, reopened.receipt)
            assertEquals(BotLiveDeliverySales("2026-11", "华东", "CNY", 2, "30.75"), reopened.receipt.sales)
            assertEquals(reportCsv, reopened.text)
            assertFalse(reopened.truncated)
            assertEquals(1, fixture.downloadRequests.get())
            assertNull(fixture.ledger.beginAction(revised.permit, downloadSpec))
        }
    }

    @Test
    fun loginHtmlDisguisedAsTheReportIsNeverPublished() = runBlocking<Unit> {
        assertRejectedDownload(
            BotLiveDeliveryFailure.AUTHENTICATION_REQUIRED,
            "<html><body><form><input type=\"password\"></form></body></html>",
        )
    }

    @Test
    fun interruptedTransferProducesNoFileAndCannotBlindlyReplay() = runBlocking<Unit> {
        assertRejectedDownload(
            BotLiveDeliveryFailure.INTERRUPTED,
            reportCsv.substringBeforeLast("2026-11-27"),
            expectedBytes = reportCsv.encodeToByteArray().size.toLong(),
        )
    }

    @Test
    fun changedAccountAndRevocationFenceReadsAndUnsentDownload() = runBlocking<Unit> {
        withJourney { fixture ->
            val attempt = fixture.start()
            val page = fixture.openReport(attempt.permit)
            fixture.signIn(page)
            page.selectEast()
            val pending = requireNotNull(fixture.ledger.prepareAction(attempt.permit, downloadSpec))
            val confirmedPage = BotLiveActionPage(page.access.state, page.stamp)

            fixture.setFixtureAccount(page, "different-fixture-account")
            assertBlocked(BotLiveBrowserBlock.NEEDS_HUMAN, page.web.execute(readSummary))
            assertFalse(page.access.state.value.hasPreview)
            assertFalse(confirmedPage.current())
            val human = fixture.takeOver(page)
            assertEquals(
                BotLiveBrowserHandBack.Blocked(BotLiveBrowserBlock.UNVERIFIED),
                page.access.handBack(human),
            )

            requireNotNull(
                fixture.ledger.enqueueUiCommand(
                    attempt.permit.binding,
                    BotLiveCommandKind.REVOKE,
                    "fixture-revoke",
                    attempt.permit.stateVersion,
                ),
            )
            assertBlocked(BotLiveBrowserBlock.STALE, page.web.snapshot())
            assertFalse(fixture.approve(attempt.permit, pending))
            assertNull(fixture.ledger.beginAction(attempt.permit, downloadSpec))
            assertEquals(0, fixture.downloadRequests.get())
        }
    }

    private suspend fun assertRejectedDownload(
        failure: BotLiveDeliveryFailure,
        bytes: String,
        expectedBytes: Long = bytes.encodeToByteArray().size.toLong(),
    ) = withJourney { fixture ->
        val attempt = fixture.start()
        val page = fixture.openReport(attempt.permit)
        fixture.signIn(page)
        page.selectEast()
        val prepared = requireNotNull(fixture.ledger.prepareAction(attempt.permit, downloadSpec))
        val sent = fixture.confirmAndBegin(attempt.permit, prepared)
        val delivery = fixture.delivery(page, sent, bytes, expectedBytes)
        assertEquals(BotLiveDeliveryResult.Rejected(failure), delivery.store.deliver(delivery.approval))
        assertTrue(fixture.ledger.markActionUnknown(sent))
        assertEquals(BotLivePhase.RECOVERY, fixture.ledger.get(sent.taskId)?.phase)
        assertEquals(BotLiveActionStatus.UNKNOWN, fixture.ledger.unresolvedActions(attempt.permit.binding).single().status)
        assertEquals(
            BotLiveDeliveryResult.Rejected(BotLiveDeliveryFailure.MISSING_FILE),
            delivery.store.open(delivery.approval.scope, delivery.approval.deliveryId),
        )
        assertNull(fixture.ledger.beginAction(attempt.permit, downloadSpec))
        assertEquals(1, fixture.downloadRequests.get())
    }

    private suspend fun withJourney(body: suspend (Journey) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        withContext(Dispatchers.Main) {
            assertTrue(
                "A WebView provider with MULTI_PROFILE is required",
                WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE),
            )
        }
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "bot-live-journey-").toFile()
        try {
            val db = Room.inMemoryDatabaseBuilder(context, MuseDb::class.java)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(MessageFtsDdl.createSql(useFts5 = false))
                    }
                })
                .build()
            try {
                assertEquals(MuseDb.LATEST_SCHEMA_VERSION, db.openHelper.readableDatabase.version)
                ActivityScenario.launch(TeachReplayFixtureActivity::class.java).use { activity ->
                    val fixture = withContext(Dispatchers.Main) { Journey(context, db, root, activity) }
                    try {
                        withTimeout(45_000) { body(fixture) }
                    } finally {
                        withContext(NonCancellable + Dispatchers.Main) { fixture.pool.close() }
                    }
                }
            } finally {
                db.close()
            }
        } finally {
            check(root.deleteRecursively()) { "Could not remove synthetic report files" }
        }
    }

    private data class Attempt(val run: TaskRunEntity, val permit: BotLivePermit)

    private class ReportPage(
        val web: BotLiveWebSession,
        val browser: BotLiveBrowserSession,
        val access: BotLiveBrowserUiAccess,
        val surface: FrameLayout,
        val view: WebView,
    ) {
        val stamp get() = access.state.value.pageGeneration

        suspend fun summary(): String? = (web.execute(readSummary) as? BotLiveBrowserResult.UntrustedText)?.text

        suspend fun selectEast() {
            assertTrue(
                web.execute(command("browser_type", """{"selector":"region","text":"east"}"""))
                    is BotLiveBrowserResult.Ready,
            )
            assertTrue(
                web.execute(command("browser_click", """{"selector":"region"}"""))
                    is BotLiveBrowserResult.Ready,
            )
            assertEquals("2026-11 华东销售报表", summary())
        }
    }

    private data class Delivery(val store: BotLiveDeliveryStore, val approval: BotLiveDeliveryApproval)

    private class Journey(
        context: Context,
        private val db: MuseDb,
        private val root: File,
        private val activity: ActivityScenario<TeachReplayFixtureActivity>,
    ) {
        private val sessions = SessionRepository(
            sessionDao = db.sessionDao(),
            messageDao = db.messageDao(),
            database = db,
            context = context,
            messageImageStore = MessageImageStore(File(root, "images")),
        )
        private val repository = AgentBotRepository(
            AgentBotRepositoryDaos(
                db.botTaskDao(),
                db.taskRunDao(),
                db.taskStepDao(),
                db.botEventDao(),
                db.approvalRequestDao(),
                db.publicationOutboxDao(),
                db.botBindingDao(),
            ),
            AgentBotRepositoryRuntime(database = db, now = { REQUEST_TIME }, currentSpaceId = { SPACE }),
        )
        val ledger = requireNotNull(repository.liveLedger)
        private val site = SyntheticSite()
        val downloadRequests = AtomicInteger()
        private val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        }
        val pool = BotLiveBrowserPool(
            context,
            site,
            BotLiveBrowserViewFactory(context, offlineHumanPage = { url ->
                if (url == reportPage || url == eastPage) "<html><body><h1>Synthetic verification</h1></body></html>" else null
            }),
            lifecycle = owner.lifecycle,
            isLocked = { false },
        )

        suspend fun start(): Attempt {
            db.assistantDao().upsert(AssistantEntity(id = BOT, name = "Fixture BOT"))
            db.sessionDao().insert(
                SessionEntity(
                    id = SESSION,
                    title = "Synthetic BOT conversation",
                    createdAt = REQUEST_TIME,
                    updatedAt = REQUEST_TIME,
                    assistantId = BOT,
                    isAgentSession = true,
                ),
            )
            repository.ensureBinding(BOT, SESSION)
            val input = submit(originalRequest)
            val task = requireNotNull(
                repository.createTaskForInput(
                    TaskCreationInput(
                        identity = AgentTurnIdentity(BOT, SESSION, input.event.dedupeKey.removePrefix("input:"), input.event.sequence),
                        goal = "Find the synthetic sales report",
                        acceptanceCriteria = "Verify period and region",
                        resourceScope = "",
                        spaceId = SPACE,
                        nativeLive = true,
                    ),
                ),
            )
            return claim(task.taskId)
        }

        suspend fun amend(previous: Attempt, pending: BotLiveActionReceipt): Attempt {
            val binding = previous.permit.binding
            val task = requireNotNull(repository.getTask(binding.taskId))
            val state = requireNotNull(ledger.get(binding.taskId))
            val intent = BotLiveIntents.parse(AMENDMENT, listOf(task))
            val input = BotLiveChatInput(
                BotLiveChatScope(BOT, SESSION, SPACE, binding.generation),
                AMENDMENT,
                listOf(BotLiveRow(task, state)),
                intent,
            )
            assertTrue(intent.blockDownload)
            assertEquals("华东", intent.scopeChanges.single { it.field == BotLiveScopeField.REGION }.value)
            val command = requireNotNull(input.command)
            assertEquals(BotLiveCommandKind.AMEND, command.kind)
            assertEquals(BotLiveCommandKind.AMEND, submit(AMENDMENT, command).nativeCommand?.kind)
            assertFalse(ledger.canExecute(previous.permit))
            assertFalse(approve(previous.permit, pending))
            assertNull(ledger.beginAction(previous.permit, downloadSpec))
            assertEquals(0, downloadRequests.get())
            assertTrue(repository.parkStoppedLiveRun(previous.run, binding.generation, "control_pending"))
            val claimed = requireNotNull(ledger.claimCommand(binding))
            assertEquals(AMENDMENT, ledger.commandSource(claimed)?.content)
            assertEquals(BotLivePhase.QUEUED, ledger.acknowledgeCommand(claimed, BotLiveCommandOutcome.APPLIED)?.phase)
            return claim(binding.taskId)
        }

        suspend fun amendmentSource(permit: BotLivePermit): BotLiveActionSource {
            val command = requireNotNull(ledger.appliedAmendments(permit.binding)).single()
            val message = requireNotNull(ledger.amendmentSource(permit.binding, command.sequence))
            return BotLiveActionSource(message.content, message.createdAt)
        }

        private suspend fun claim(taskId: String): Attempt {
            val (task, run) = requireNotNull(repository.claimAndOpenRun(taskId))
            val scope = requireNotNull(
                ledger.snapshotScope(
                    ExecutionScope(
                        botId = task.botId, assistantId = task.botId, originAgentSessionId = task.originSessionId,
                        taskId = task.taskId, runId = run.runId, taskRevision = run.taskRevision,
                        requestMessageId = task.requestMessageId, generationId = run.fenceToken, spaceId = task.executionSpaceId(),
                    ),
                ),
            )
            return Attempt(run, requireNotNull(ledger.executionPermit(scope)))
        }

        private suspend fun submit(text: String, command: BotLiveInputCommand? = null) = requireNotNull(
            repository.commitUserInput(
                sessions = sessions,
                botId = BOT,
                sessionId = SESSION,
                message = UIMessage(role = MessageRole.USER, content = text, createdAt = REQUEST_TIME),
                replacedMessageId = null,
                payloadRef = "",
                nativeLiveSpaceId = SPACE,
                nativeLiveCommand = command,
            ),
        )

        suspend fun openReport(permit: BotLivePermit): ReportPage {
            val expiry = SystemClock.elapsedRealtime() + 60_000
            val configuredSite = BotLiveWebRegisteredSite(
                BOT,
                SPACE,
                reportPage,
                BotLiveBrowserAccountCheck(ACCOUNT, accountEndpoint, ACCOUNT),
                publicPages = emptySet(),
                accountPageMarkers = mapOf(reportPage to "#summary", eastPage to "#summary"),
                targets = mapOf(
                    "summary" to BotLiveBrowserTarget.Text("#summary"),
                    "region" to BotLiveBrowserTarget.Filter("#region", mapOf("east" to eastPage)),
                ),
                loginPaths = setOf("/login"),
            )
            val web = BotLiveWebSession(
                permit,
                configuredSite.grant(expiry),
                { true },
                { ledger.canExecute(permit) },
                pool::invalidate,
            )
            val receipt = checkNotNull(web.ui.value as? BotLiveWebStatus.Confirm)
            val browser = withContext(Dispatchers.Main) {
                assertFalse(web.decide(receipt.copy(id = "stale-native-consent"), true, pool::open))
                var opened: BotLiveBrowserSession? = null
                assertTrue(
                    web.decide(receipt, true) { binding, grant, authority ->
                        pool.open(binding, grant, authority).also {
                            opened = (it as? BotLiveBrowserOpen.Opened)?.session
                        }
                    },
                )
                checkNotNull(opened)
            }
            val access = checkNotNull((web.ui.value as? BotLiveWebStatus.Visible)?.access)
            lateinit var host: FrameLayout
            lateinit var view: WebView
            activity.onActivity { screen ->
                host = FrameLayout(screen)
                screen.setContentView(host)
                assertTrue(access.attach(host, access.state.value.pageGeneration))
                view = checkNotNull(host.getChildAt(0) as? WebView)
            }
            return ReportPage(web, browser, access, host, view)
        }

        suspend fun signIn(page: ReportPage, verifyMissingEvidence: Boolean = false) {
            val before = site.documentRequests.get()
            assertBlocked(BotLiveBrowserBlock.NEEDS_HUMAN, page.web.execute(BotLiveBrowserCommand.Navigate(reportPage.toString())))
            assertFalse(page.access.state.value.hasPreview)
            assertBlocked(BotLiveBrowserBlock.NEEDS_HUMAN, page.browser.tools.execute(page.stamp, readSummary))
            var human = takeOver(page)
            assertBlocked(BotLiveBrowserBlock.NEEDS_HUMAN, page.browser.tools.execute(human, readSummary))
            assertEquals(before, site.documentRequests.get())
            withContext(Dispatchers.Main) {
                assertNull(WebViewCompat.getProfile(page.view).cookieManager.getCookie(reportPage.toString()))
            }
            if (verifyMissingEvidence) {
                assertEquals(BotLiveBrowserHandBack.Blocked(BotLiveBrowserBlock.UNVERIFIED), page.access.handBack(human))
                assertFalse(page.access.state.value.hasPreview)
                assertEquals(before, site.documentRequests.get())
                human = takeOver(page)
            }

            setFixtureAccount(page, ACCOUNT)
            val verified = checkNotNull(page.access.handBack(human) as? BotLiveBrowserHandBack.AccountVerified)
            assertTrue(page.web.awaitVerifiedReturn())
            assertEquals(verified.pageGeneration, page.stamp)
            assertBlocked(BotLiveBrowserBlock.STALE, page.browser.tools.execute(human, readSummary))
            activity.onActivity { assertSame(page.view, page.surface.getChildAt(0)) }
            assertEquals(before + 1, site.documentRequests.get())
        }

        suspend fun setFixtureAccount(page: ReportPage, account: String) {
            withContext(Dispatchers.Main) {
                val cookies = WebViewCompat.getProfile(page.view).cookieManager
                // Supply the synthetic site's sign-in response to the active profile without sending a request.
                val stored = suspendCancellableCoroutine<Boolean> { continuation ->
                    cookies.setCookie(reportPage.toString(), "fixture-account=$account; Path=/; Secure") {
                        continuation.resume(it)
                    }
                }
                assertTrue(stored)
            }
        }

        suspend fun takeOver(page: ReportPage): Long {
            withContext(Dispatchers.Main) { assertTrue(page.access.requestTakeover(page.stamp)) }
            val human = withTimeout(10_000) {
                page.access.state.first { it.phase == BotLiveBrowserPhase.HUMAN && it.humanPageCommitted }
            }
            activity.onActivity { assertSame(page.view, page.surface.getChildAt(0)) }
            return human.pageGeneration
        }

        suspend fun approve(permit: BotLivePermit, receipt: BotLiveActionReceipt): Boolean =
            ledger.authorizeAction(permit.binding, receipt.actionId, receipt.actionDigest, receipt.confirmationId)

        suspend fun confirmAndBegin(permit: BotLivePermit, receipt: BotLiveActionReceipt): BotLiveActionReceipt {
            assertTrue(approve(permit, receipt))
            val attempts = coroutineScope {
                List(2) { async { ledger.beginAction(permit, downloadSpec) } }.awaitAll()
            }
            return attempts.filterNotNull().single().also { assertEquals(BotLiveActionStatus.SENT, it.status) }
        }

        fun delivery(
            page: ReportPage,
            sent: BotLiveActionReceipt,
            content: String,
            expectedBytes: Long = content.encodeToByteArray().size.toLong(),
        ): Delivery {
            val permit = page.web.permit
            val binding = permit.binding
            val pageFence = BotLiveActionPage(page.access.state, page.stamp)
            val scope = BotLiveDeliveryScope(
                binding.botId, binding.originSessionId, binding.requestMessageId, binding.taskId, binding.runId,
                binding.revision, binding.spaceId, binding.generation, ACCOUNT,
            )
            val source = BotLiveDeliverySource.PageExport(BotLiveDeliveryPage(origin, "east-report", page.stamp), "offline-export")
            val approval = BotLiveDeliveryApproval(
                scope,
                sent.actionId,
                BotLiveDeliveryAction.Receive(
                    source,
                    BotLiveDeliveryFormat.CSV,
                    BotLiveDeliverySalesScope(month, "华东", "CNY"),
                ),
                page.web.grant.expiresAtElapsedMs,
            )
            val authority = object : BotLiveDeliveryAuthority {
                override suspend fun isCurrent(candidate: BotLiveDeliveryApproval): Boolean =
                    candidate == approval && pageFence.current() && ledger.canExecute(permit) &&
                        sent in ledger.unresolvedActions(binding)

                override suspend fun <T> withCurrent(candidate: BotLiveDeliveryApproval, operation: () -> T): T? =
                    db.withTransaction { if (isCurrent(candidate)) operation() else null }

                override suspend fun <T> withReadAccess(candidate: BotLiveDeliveryScope, deliveryId: String, operation: () -> T): T? =
                    db.withTransaction {
                        val state = ledger.get(binding.taskId)
                        if (candidate == scope && deliveryId == approval.deliveryId &&
                            state != null && state.binding == binding && !state.revoked
                        ) {
                            operation()
                        } else {
                            null
                        }
                    }
            }
            val bytes = content.encodeToByteArray()
            val opener = BotLiveDeliverySourceOpener { candidate ->
                check(candidate == source) { "Unexpected download source" }
                downloadRequests.incrementAndGet()
                object : BotLiveDeliveryTransfer {
                    override fun open() = BotLiveDeliveryBody(bytes.inputStream(), expectedBytes)
                    override fun cancel() = Unit
                }
            }
            return Delivery(BotLiveDeliveryStore(File(root, "delivery"), authority, opener), approval)
        }
    }

    private class SyntheticSite : BotLiveBrowserTransport {
        val documentRequests = AtomicInteger()

        override fun document(url: HttpUrl, cookies: CookieManager?, flight: BotLiveBrowserFlight): BotLiveBrowserDocument {
            if (!flight.eligible() || cookies == null || !hasAccount(cookies)) return BotLiveBrowserDocument.Failed
            val html = when (url) {
                reportPage -> """
                    <h1 id="summary">2026-11 全国销售报表</h1>
                    <select id="region"><option value="east">华东</option></select>
                """.trimIndent()
                eastPage -> "<h1 id=\"summary\">2026-11 华东销售报表</h1>"
                else -> error("Unexpected synthetic page")
            }
            documentRequests.incrementAndGet()
            return BotLiveBrowserDocument.Html(html)
        }

        override fun verify(check: BotLiveBrowserAccountCheck, cookies: CookieManager, flight: BotLiveBrowserFlight): Boolean =
            flight.eligible() && check.endpoint == accountEndpoint && check.accountScopeId == ACCOUNT &&
                check.expectedMarker == ACCOUNT && hasAccount(cookies)

        private fun hasAccount(cookies: CookieManager): Boolean =
            cookies.getCookie(reportPage.toString()).orEmpty().split(';').any { it.trim() == "fixture-account=$ACCOUNT" }
    }

    private companion object {
        const val BOT = "journey-bot"
        const val SESSION = "journey-session"
        const val SPACE = "journey-space"
        const val ACCOUNT = "synthetic-sales-account"
        const val AMENDMENT = "等等，只查华东，先别下载"
        val REQUEST_TIME = Instant.parse("2026-12-12T12:00:00Z").toEpochMilli()
        val month = YearMonth.of(2026, 11)
        const val origin = "https://bot-journey.example.com/"
        val reportPage = "${origin}reports".toHttpUrl()
        val eastPage = "${origin}reports/east".toHttpUrl()
        val accountEndpoint = "${origin}account-scope".toHttpUrl()
        const val reportFile = "${origin}reports/east.csv"
        val originalRequest = "帮我登录 $reportPage 下载上个月的销售报表"
        val downloadSpec = BotLiveActionsPolicy.downloadSpec(origin, month, "华东")
        val readSummary = BotLiveBrowserCommand.Read("summary")
        const val reportCsv = "date,region,amount,currency\n2026-11-02,华东,12.50,CNY\n2026-11-27,华东,18.25,CNY\n"

        fun command(name: String, arguments: String): BotLiveBrowserCommand = requireNotNull(BotLiveWebRoutes.command(name, arguments))

        fun downloadArguments(pageGeneration: Long, reportMonth: YearMonth = month) = JsonObject(
            mapOf(
                "month" to JsonPrimitive(reportMonth.toString()),
                "region" to JsonPrimitive("华东"),
                "pageGeneration" to JsonPrimitive(pageGeneration),
            ),
        )

        fun assertBlocked(reason: BotLiveBrowserBlock, result: BotLiveBrowserResult) {
            assertEquals(BotLiveBrowserResult.Blocked(reason), result)
        }

        fun <T> available(result: BotLiveDeliveryResult<T>): T = when (result) {
            is BotLiveDeliveryResult.Available -> result.value
            is BotLiveDeliveryResult.Rejected -> throw AssertionError(result.reason)
        }
    }
}
