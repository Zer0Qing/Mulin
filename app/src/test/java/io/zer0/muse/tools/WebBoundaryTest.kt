package io.zer0.muse.tools

import io.zer0.ai.core.ProxyProvider
import io.zer0.common.AppJson
import io.zer0.muse.data.ProxyConfig
import io.zer0.muse.ui.agentbot.requireBrowserProfileKey
import io.zer0.muse.ui.chat.canShareBrowserPage
import io.zer0.muse.ui.markdown.LinkConfirmation
import io.zer0.muse.ui.settings.parseProxyPort
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy
import java.net.URI

class WebBoundaryTest {
    @Test
    fun proxyPortRejectsTruncationAndDynamicRoutingHonorsBypass() {
        listOf("", "0", "65536", "123456", "12x", "-1", " 1").forEach { assertNull(parseProxyPort(it)) }
        assertEquals(1, parseProxyPort("1"))
        assertEquals(65535, parseProxyPort("65535"))
        val config = ProxyConfig(enabled = true, host = "proxy.invalid", bypassHosts = "*.local,.test,192.168.,exact")
        val selector = ProxyProvider.buildClient().proxySelector
        val previous = ProxyProvider.get()
        try {
            ProxyProvider.set(config.toProxyDescriptor())
            listOf("sub.LOCAL", "test", "a.test", "192.168.1.2", "exact").forEach {
                assertSame(Proxy.NO_PROXY, selector.select(URI("https://$it")).single())
            }
            val uri = URI("https://local.invalid")
            assertEquals(Proxy.Type.HTTP, selector.select(uri).single().type())
            ProxyProvider.set(config.copy(type = "SOCKS5", port = 1080).toProxyDescriptor())
            assertEquals(Proxy.Type.SOCKS, selector.select(uri).single().type())
            ProxyProvider.set(config.copy(enabled = false).toProxyDescriptor())
            assertSame(Proxy.NO_PROXY, selector.select(uri).single())
        } finally {
            ProxyProvider.set(previous)
        }
    }

    @Test
    fun redirectRewritesMethodsAndNeverReplaysBodyAcrossOrigins() {
        val post = Request.Builder().url("https://one.invalid/a").header("Authorization", "fixture")
            .header("X-Custom", "fixture").header("Content-Type", "text/plain").post("value".toRequestBody()).build()
        val local = "https://one.invalid/b".toHttpUrl()
        val same = redirectedWebRequest(post, local, 307).build()
        assertSame(post.body, same.body)
        assertEquals("fixture", same.header("Authorization"))
        listOf(301, 302, 303).forEach { status ->
            val get = redirectedWebRequest(post, local, status).build()
            assertEquals("GET", get.method)
            assertNull(get.body)
            assertNull(get.header("Content-Type"))
        }
        listOf("https://two.invalid", "http://one.invalid", "https://one.invalid:444").forEach {
            val other = it.toHttpUrl()
            val get = redirectedWebRequest(post, other, 303).build()
            assertNull(get.header("Authorization"))
            assertNull(get.header("X-Custom"))
            assertTrue(runCatching { redirectedWebRequest(post, other, 308) }.exceptionOrNull() is RedirectRejected)
        }
    }

    @Test
    fun pageSnapshotRequiresMatchingLoadedDocumentAndRawArguments() {
        val raw = """["https://one.invalid/","<html>updated</html>"]"""
        assertEquals("<html>updated</html>", decodeBrowserPage(raw, "https://one.invalid/").html)
        assertTrue(runCatching { decodeBrowserPage(raw, "https://two.invalid/") }.isFailure)
        assertTrue(runCatching { decodeBrowserPage("null", "about:blank") }.isFailure)
        val input = "a\\b\n\"trailing\""
        assertEquals(input, browserArgument(AppJson.parseToJsonElement(JsonPrimitive(input).toString())))
        assertTrue(resolveBrowserTarget("版本 2.8 更新", BrowserSearchEngine.BING).contains("%202.8%20"))
        assertFalse(canShareBrowserPage("about:blank"))
        assertFalse(canShareBrowserPage("file:///fixture"))
        assertTrue(canShareBrowserPage("https://one.invalid/"))
    }

    @Test
    fun onlyAnExplicitSuccessfulOpenAffectsThatSession() {
        val session = LinkConfirmation()
        session.confirmed(rememberChoice = true, launched = false)
        assertFalse(session.skip)
        session.confirmed(rememberChoice = false, launched = true)
        assertFalse(session.skip)
        session.confirmed(rememberChoice = true, launched = true)
        assertTrue(session.skip)
        assertFalse(LinkConfirmation().skip)
        assertTrue(runCatching { requireBrowserProfileKey(null) }.exceptionOrNull() is java.security.KeyStoreException)
        assertEquals("fixture", requireBrowserProfileKey("fixture"))
    }
}
