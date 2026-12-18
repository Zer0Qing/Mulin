package io.zer0.muse.schedule

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverySourcesTest {
    @Test
    fun feedAddressesMustBePublicHttps() {
        assertTrue(DiscoverySources.validFeed("https://www.chinanews.com.cn/rss/culture.xml"))
        assertTrue(DiscoverySources.validFeed("https://www.chinanews.com.cn/rss/dxw.xml"))
        assertTrue(DiscoverySources.validFeed("https://sspai.com/feed"))
        assertTrue(DiscoverySources.validFeed("https://example.com/blog/feed.xml"))
        assertFalse(DiscoverySources.validFeed("http://sspai.com/feed"))
        assertFalse(DiscoverySources.validFeed("ftp://example.com/feed"))
        assertFalse(DiscoverySources.validFeed("https://user:secret@sspai.com/feed"))
        assertFalse(DiscoverySources.validFeed("https://sspai.com:8443/feed"))
        assertFalse(DiscoverySources.validFeed("https://localhost/feed"))
        assertFalse(DiscoverySources.validFeed("https://printer.local/feed"))
        assertFalse(DiscoverySources.validFeed("https://127.0.0.1/feed"))
        assertFalse(DiscoverySources.validFeed("https://10.0.0.8/feed"))
        assertFalse(DiscoverySources.validFeed("https://192.168.1.20/feed"))
        assertFalse(DiscoverySources.validFeed("https://[::1]/feed"))
        assertFalse(DiscoverySources.validFeed("https://example.com/feed with space"))
        assertFalse(DiscoverySources.validFeed(""))
    }

    @Test
    fun articleAddressesRejectPrivateAndCredentialedLinks() {
        assertTrue(DiscoverySources.validArticle("https://www.chinanews.com.cn/cul/2026/12-16/123456.shtml"))
        assertTrue(DiscoverySources.validArticle("https://sspai.com/post/90001?utm_source=feed#top"))
        assertTrue(DiscoverySources.validArticle("https://zh.wikipedia.org/wiki/%E9%87%8F%E5%AD%90%E5%8A%9B%E5%AD%A6"))
        assertFalse(DiscoverySources.validArticle("http://www.chinanews.com.cn/cul/2026/12-16/123456.shtml"))
        assertFalse(DiscoverySources.validArticle("javascript:alert(1)"))
        assertFalse(DiscoverySources.validArticle("https://169.254.169.254/latest/meta-data/"))
        assertFalse(DiscoverySources.validArticle("https://172.16.0.5/admin"))
        assertFalse(DiscoverySources.validArticle("https://account:password@sspai.com/post/1"))
        assertFalse(DiscoverySources.validArticle("https://localhost:443/post/1"))
        assertFalse(DiscoverySources.validArticle(""))
    }

    @Test
    fun fetchStopsBeforeNetworkWhenNotAllowed() = runTest {
        assertTrue(DiscoverySources.fetch("culture") { false }.isEmpty())
        assertTrue(DiscoverySources.fetch("history") { false }.isEmpty())
        assertTrue(DiscoverySources.fetch("tech") { false }.isEmpty())
        assertTrue(DiscoverySources.fetch("wiki") { false }.isEmpty())
        assertTrue(DiscoverySources.fetch("https://example.com/feed.xml") { false }.isEmpty())
    }

    @Test
    fun invalidOrUnknownSourcesAreIgnored() = runTest {
        assertTrue(DiscoverySources.fetch("travel") { true }.isEmpty())
        assertTrue(DiscoverySources.fetch("http://example.com/feed.xml") { true }.isEmpty())
        assertTrue(DiscoverySources.fetch("https://192.168.1.20/feed.xml") { true }.isEmpty())
        assertTrue(DiscoverySources.fetch("https://user:secret@example.com/feed.xml") { true }.isEmpty())
        assertTrue(DiscoverySources.fetch("") { true }.isEmpty())
    }
}
