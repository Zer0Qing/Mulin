package io.zer0.muse.tools

import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.data.agentbot.AgentTurnIdentity
import io.zer0.muse.data.agentbot.BotActionKind
import io.zer0.muse.data.agentbot.BotActionRequest
import io.zer0.muse.data.agentbot.BotActionWebsite
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.SsrfGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.net.InetAddress
import java.util.UUID
import kotlin.coroutines.resume

@RunWith(AndroidJUnit4::class)
class BotLoginPageDeviceTest {
    @Test
    fun passwordPageOffersOnlyTheOriginAndBlocksPageTools() = runBlocking {
        withBotBrowser {
            loadPage("/login/start?step=entry", PASSWORD_FORM)

            val request = requireWebsiteRequest("password")
            assertTrue(BotActionWebsite.stillCurrent(request))
            assertProtected()
        }
    }

    @Test
    fun oneTimeCodePageOffersOnlyTheOriginAndBlocksPageTools() = runBlocking {
        withBotBrowser {
            loadPage("/verify/code?step=challenge", """<input autocomplete="one-time-code">""")

            val request = requireWebsiteRequest("verification")
            assertTrue(BotActionWebsite.stillCurrent(request))
            assertProtected()
        }
    }

    @Test
    fun changingPagesOrClosingTheBrowserInvalidatesAnExistingRequest() = runBlocking {
        withBotBrowser {
            loadPage("/login", PASSWORD_FORM)
            val original = requireWebsiteRequest("before-navigation")

            loadPage("/public", PUBLIC_CONTENT)
            assertFalse(BotActionWebsite.stillCurrent(original))
            assertNull(currentRequest("public"))
            val publicPage = browser.readCurrentPage().getOrThrow()
            assertEquals("${ORIGIN}public", publicPage.url)
            assertTrue(publicPage.html.contains(PUBLIC_TEXT))

            loadPage("/login", PASSWORD_FORM)
            assertFalse(BotActionWebsite.stillCurrent(original))
            val reopened = requireWebsiteRequest("before-close")
            assertTrue(BotActionWebsite.stillCurrent(reopened))
            withContext(Dispatchers.Main) { registry.closeSession(identity.sessionId) }
            assertFalse(BotActionWebsite.stillCurrent(reopened))
            assertNull(currentRequest("after-close"))
        }
    }

    @Test
    fun aVerificationControlAddedOnTheSamePageEnablesProtection() = runBlocking {
        withBotBrowser {
            loadPage("/dynamic", PUBLIC_CONTENT)
            assertNull(currentRequest("before-insertion"))
            assertTrue(browser.readCurrentPage().getOrThrow().html.contains(PUBLIC_TEXT))
            val cachedPublicHtml = browser.currentHtml.value

            addVerificationField()

            val request = requireWebsiteRequest("after-insertion")
            assertEquals("${ORIGIN}dynamic", browser.currentUrl.value)
            assertTrue(BotActionWebsite.stillCurrent(request))
            assertProtected(cachedPublicHtml)
        }
    }

    private suspend fun withBotBrowser(test: suspend Fixture.() -> Unit) {
        val koin = GlobalContext.get()
        val sessions = koin.get<SessionRepository>()
        val registry = koin.get<BrowserManagerRegistry>()
        val botId = "instrumented-bot-${UUID.randomUUID()}"
        SsrfGuard.setResolverForTest { hostname ->
            // 解析结果只用于地址判定，页面由本地测试 HTML 提供。
            val address = if (hostname == HOST) {
                InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1))
            } else {
                InetAddress.getLoopbackAddress()
            }
            arrayOf(address)
        }
        try {
            val sessionId = sessions.createAgentSession(botId)
            try {
                val identity = AgentTurnIdentity(botId, sessionId, "fixture-question", requestRevision = 1L)
                val browser = registry.getForSession(sessionId)
                assertSame(browser, registry.getIfActive(sessionId))
                val view = withContext(Dispatchers.Main) {
                    browser.initialize().apply { settings.blockNetworkLoads = true }
                }
                browser.navigate("about:blank").getOrThrow()
                Fixture(registry, identity, browser, view).test()
            } finally {
                withContext(NonCancellable) {
                    try {
                        withContext(Dispatchers.Main) { registry.closeSession(sessionId) }
                    } finally {
                        sessions.deleteSession(sessionId)
                    }
                }
            }
        } finally {
            SsrfGuard.resetForTest()
        }
    }

    private class Fixture(
        val registry: BrowserManagerRegistry,
        val identity: AgentTurnIdentity,
        val browser: BrowserManager,
        private val view: WebView,
    ) {
        suspend fun loadPage(path: String, content: String) {
            val url = ORIGIN.removeSuffix("/") + path
            assertFalse(SsrfGuard.isBlockedAsync(url))
            withContext(Dispatchers.Main) {
                assertTrue(view.settings.blockNetworkLoads)
                view.loadDataWithBaseURL(url, "<html><body>$content</body></html>", "text/html", "UTF-8", url)
            }
            withTimeout(PAGE_TIMEOUT_MS) {
                combine(browser.currentUrl, browser.isLoading) { current, loading ->
                    current == url && !loading
                }.first { it }
            }
        }

        suspend fun currentRequest(id: String): BotActionRequest? = BotActionWebsite.current(identity, id, userText = "", loginOnly = true)

        suspend fun requireWebsiteRequest(id: String): BotActionRequest {
            val request = checkNotNull(currentRequest(id)) { "Expected a website action for the loaded fixture page" }
            assertEquals(id, request.id)
            assertEquals(BotActionKind.WEBSITE, request.kind)
            assertEquals(identity.assistantId, request.botId)
            assertEquals(identity.sessionId, request.sessionId)
            assertEquals(identity.requestId, request.questionId)
            assertEquals(ORIGIN, request.website)
            assertEquals(HOST, request.host)
            assertTrue(request.fields.isEmpty())
            return request
        }

        suspend fun assertProtected(previousHtml: String = "") {
            assertTrue(browser.readCurrentPage().exceptionOrNull() is SecurityException)
            assertTrue(browser.captureScreenshot().exceptionOrNull() is SecurityException)
            val cachedHtml = browser.currentHtml.value
            assertTrue("A protected page must not publish HTML", cachedHtml.isEmpty() || cachedHtml == previousHtml)
            assertTrue("A protected page must not publish a screenshot", browser.currentScreenshot.value == null)
        }

        suspend fun addVerificationField() = withContext(Dispatchers.Main) {
            // 直接更新测试页的 DOM，模拟原页在同一 URL 内切换到验证码步骤。
            val inserted = withTimeout(PAGE_TIMEOUT_MS) {
                suspendCancellableCoroutine<Boolean> { continuation ->
                    view.evaluateJavascript(
                        """(function() {
                            const field = document.createElement("input");
                            field.autocomplete = "one-time-code";
                            document.body.appendChild(field);
                            return field.isConnected;
                        })()""",
                    ) { result ->
                        if (continuation.isActive) continuation.resume(result == "true")
                    }
                }
            }
            assertTrue(inserted)
        }
    }

    private companion object {
        const val HOST = "bot-login-fixture.example.com"
        const val ORIGIN = "https://$HOST/"
        const val PASSWORD_FORM = """<form><input type="password"></form>"""
        const val PUBLIC_TEXT = "Offline fixture content"
        const val PUBLIC_CONTENT = "<p>$PUBLIC_TEXT</p>"
        const val PAGE_TIMEOUT_MS = 10_000L
    }
}
