package io.zer0.muse.data.agentbot

import android.content.Context
import android.os.SystemClock
import android.webkit.CookieManager
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewFeature
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.automation.executors.TeachReplayFixtureActivity
import io.zer0.muse.tools.BotLiveBrowserAccountCheck
import io.zer0.muse.tools.BotLiveBrowserBlock
import io.zer0.muse.tools.BotLiveBrowserCommand
import io.zer0.muse.tools.BotLiveBrowserDocument
import io.zer0.muse.tools.BotLiveBrowserFlight
import io.zer0.muse.tools.BotLiveBrowserHandBack
import io.zer0.muse.tools.BotLiveBrowserPhase
import io.zer0.muse.tools.BotLiveBrowserPool
import io.zer0.muse.tools.BotLiveBrowserResult
import io.zer0.muse.tools.BotLiveBrowserTarget
import io.zer0.muse.tools.BotLiveBrowserTransport
import io.zer0.muse.tools.BotLiveBrowserViewFactory
import java.util.concurrent.ConcurrentLinkedQueue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BotLiveWebBridgeDeviceTest {
    @Test
    fun nativeReceiptHandoverAndReportFilterUseOneIsolatedPage() = runBlocking {
        withContext(Dispatchers.Main) { assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) }
        val fixture = withContext(Dispatchers.Main) { Fixture(supportsProfiles = true) }
        val activity = ActivityScenario.launch(TeachReplayFixtureActivity::class.java)
        try {
            val session = fixture.session()
            val confirmation = session.ui.value as? BotLiveWebStatus.Confirm ?: error("Missing native receipt")
            withContext(Dispatchers.Main) {
                assertFalse(session.decide(confirmation.copy(id = "other-receipt"), true, fixture.pool::open))
                assertTrue(fixture.requests.isEmpty())
                assertTrue(session.decide(confirmation, true, fixture.pool::open))
                assertFalse(session.decide(confirmation, true, fixture.pool::open))
            }
            val access = (session.ui.value as? BotLiveWebStatus.Visible)?.access ?: error("Missing isolated page")
            activity.onActivity { screen: TeachReplayFixtureActivity ->
                val container = FrameLayout(screen)
                screen.setContentView(container)
                assertTrue(access.attach(container, access.state.value.pageGeneration))
            }
            val nav = command("browser_navigate", """{"url":"$report"}""")
            withContext(Dispatchers.Main) {
                assertEquals(BotLiveBrowserResult.Blocked(BotLiveBrowserBlock.NEEDS_HUMAN), session.execute(nav))
                assertTrue(access.requestTakeover(access.state.value.pageGeneration))
            }
            val human = withTimeout(10_000) {
                access.state.first { it.phase == BotLiveBrowserPhase.HUMAN && it.humanPageCommitted }
            }
            val waiting = async(Dispatchers.Main) { session.awaitVerifiedReturn() }
            withContext(Dispatchers.Main) {
                assertEquals(BotLiveBrowserHandBack.Blocked(BotLiveBrowserBlock.UNVERIFIED), access.handBack(human.pageGeneration))
                assertFalse(waiting.isCompleted)
                assertTrue(fixture.requests.isEmpty())
                assertTrue(access.requestTakeover(access.state.value.pageGeneration))
            }
            val second = withTimeout(10_000) {
                access.state.first { it.phase == BotLiveBrowserPhase.HUMAN && it.humanPageCommitted }
            }
            withContext(Dispatchers.Main) {
                fixture.accountVerified = true
                assertTrue(access.handBack(second.pageGeneration) is BotLiveBrowserHandBack.AccountVerified)
            }
            assertTrue(withTimeout(10_000) { waiting.await() })
            withContext(Dispatchers.Main) {
                assertTrue(session.execute(command("browser_type", """{"selector":"region","text":"east"}"""))
                    is BotLiveBrowserResult.Ready)
                assertTrue(session.execute(command("browser_click", """{"selector":"region"}""")) is BotLiveBrowserResult.Ready)
                val text = session.execute(command("browser_extract", """{"selector":"summary"}"""))
                assertEquals("East only", (text as? BotLiveBrowserResult.UntrustedText)?.text)
                session.fence()
                assertEquals(BotLiveBrowserResult.Blocked(BotLiveBrowserBlock.STALE), session.execute(nav))
            }
            assertEquals(listOf(report, east), fixture.requests.toList())
        } finally {
            activity.close()
            withContext(Dispatchers.Main) { fixture.pool.close() }
        }
    }

    @Test
    fun unsupportedProfilesPermitOnlyExplicitExternalBrowserAndNoAutomatedRequest() = runBlocking {
        withContext(Dispatchers.Main) {
            val fixture = Fixture(supportsProfiles = false)
            try {
                val session = fixture.session()
                val confirmation = session.ui.value as? BotLiveWebStatus.Confirm ?: error("Missing native receipt")
                assertFalse(session.external { error("No native consent") })
                assertTrue(session.decide(confirmation, true, fixture.pool::open))
                assertEquals(BotLiveWebStatus.ManualOnly(report.host, canOpen = true), session.ui.value)
                assertTrue(session.external { it == report.newBuilder().encodedPath("/").build() })
                assertFalse(session.waitUntilOpened())
                assertTrue(fixture.requests.isEmpty())
            } finally {
                fixture.pool.close()
            }
        }
    }

    @Test
    fun downloadEvidenceRequiresTheCurrentPublicDocumentAndItsActualSameOriginLink() = runBlocking {
        withContext(Dispatchers.Main) {
            assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE))
            val fixture = Fixture(supportsProfiles = true, publicSite = true)
            try {
                val session = fixture.session()
                val confirmation = session.ui.value as? BotLiveWebStatus.Confirm ?: error("Missing native receipt")
                assertTrue(session.decide(confirmation, true, fixture.pool::open))
                val asset = "https://bridge-fixture.test/east.csv"
                assertNull(session.publicDownloadUrl(0L, asset))
                val loaded = session.execute(BotLiveBrowserCommand.Navigate(report.toString())) as? BotLiveBrowserResult.Ready
                    ?: error("Fixture page was not verified")
                val generation = loaded.pageGeneration
                assertEquals(asset, session.publicDownloadUrl(generation, asset)?.toString())
                assertNull(session.publicDownloadUrl(generation - 1, asset))
                assertNull(session.publicDownloadUrl(generation, "https://different-fixture.test/outside.csv"))
                assertNull(session.publicDownloadUrl(generation, "https://bridge-fixture.test/hidden.csv"))
                assertNull(session.publicDownloadUrl(generation, "https://bridge-fixture.test/east.csv?key=fixture"))
                assertNull(session.publicDownloadUrl(generation, "https://bridge-fixture.test/unlinked.tsv"))
                assertEquals(listOf(report), fixture.requests.toList())
                session.fence()
                assertNull(session.publicDownloadUrl(generation, asset))
            } finally {
                fixture.pool.close()
            }
        }
    }

    private class Fixture(supportsProfiles: Boolean, private val publicSite: Boolean = false) : BotLiveBrowserTransport {
        val requests = ConcurrentLinkedQueue<HttpUrl>()
        @Volatile var accountVerified = false
        private val context = ApplicationProvider.getApplicationContext<Context>()
        private val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this).apply { currentState = Lifecycle.State.RESUMED }
        }
        val pool = BotLiveBrowserPool(
            context, this,
            BotLiveBrowserViewFactory(context, supportsProfiles = { supportsProfiles }, offlineHumanPage = {
                "<html><body><h1>Synthetic report sign-in</h1></body></html>"
            }),
            lifecycle = owner.lifecycle,
            isLocked = { false },
        )

        fun session(): BotLiveWebSession {
            val permit = BotLivePermit(
                BotLiveBinding("task", "bot", "conversation", "request", "run", 1, "space", ProcessWriteGate.generation),
                controlSequence = 0, stateVersion = 1, fenceToken = 1,
            )
            val expiry = SystemClock.elapsedRealtime() + 60_000
            if (publicSite) return BotLiveWebSession(permit, BotLiveWebRoutes.publicGrant(report, expiry), { true }, { true }, pool::invalidate)
            val site = BotLiveWebRegisteredSite(
                permit.binding.botId, permit.binding.spaceId, report,
                BotLiveBrowserAccountCheck("fixture-account", marker, "fixture-proof"),
                publicPages = emptySet(), accountPageMarkers = mapOf(report to "#summary", east to "#summary"),
                targets = mapOf(
                    "summary" to BotLiveBrowserTarget.Text("#summary"),
                    "region" to BotLiveBrowserTarget.Filter("#region", mapOf("east" to east)),
                ),
                loginPaths = setOf("/sign-in"),
            )
            return BotLiveWebSession(
                permit, site.grant(expiry), { true }, { true }, pool::invalidate,
                canOpenExternal = { it == report.newBuilder().encodedPath("/").build() },
            )
        }

        override fun document(url: HttpUrl, cookies: CookieManager?, flight: BotLiveBrowserFlight): BotLiveBrowserDocument {
            if (!flight.eligible()) return BotLiveBrowserDocument.Failed
            if (publicSite && cookies == null && url == report) {
                requests.add(url)
                return BotLiveBrowserDocument.Html("""
                    <a href="/east.csv" download>East report</a>
                    <a href="https://different-fixture.test/outside.csv">Other site</a>
                    <div hidden><a href="/hidden.csv">Hidden link</a></div>
                    <a href="/east.csv?key=fixture">Signed link</a>
                """.trimIndent())
            }
            if (!accountVerified || cookies == null) return BotLiveBrowserDocument.Failed
            requests.add(url)
            val page = when (url) {
                report -> """<h1 id="summary">All regions</h1><select id="region"><option value="east">East</option></select>"""
                east -> """<h1 id="summary">East only</h1>"""
                else -> error("Unexpected synthetic page")
            }
            return BotLiveBrowserDocument.Html(page)
        }

        override fun verify(check: BotLiveBrowserAccountCheck, cookies: CookieManager, flight: BotLiveBrowserFlight): Boolean =
            check.endpoint == marker && check.accountScopeId == "fixture-account" && flight.eligible() && accountVerified
    }

    private companion object {
        val report = "https://bridge-fixture.test/report".toHttpUrl()
        val east = "https://bridge-fixture.test/report/east".toHttpUrl()
        val marker = "https://bridge-fixture.test/account-scope".toHttpUrl()

        fun command(name: String, arguments: String): BotLiveBrowserCommand =
            requireNotNull(BotLiveWebRoutes.command(name, arguments))
    }
}
