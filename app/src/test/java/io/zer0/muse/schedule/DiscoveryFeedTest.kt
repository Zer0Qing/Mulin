package io.zer0.muse.schedule

import io.zer0.common.Hashing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset
import java.time.Instant

class DiscoveryFeedTest {
    private val now = Instant.parse("2026-12-17T04:00:00Z").toEpochMilli()

    @Test
    fun rssItemsAreCleanedDatedAndFiltered() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/">
            <channel>
            <title>文化</title>
            <item>
            <title>故宫新展 &amp; 文物修复</title>
            <link>https://www.chinanews.com.cn/cul/2026/12-16/123456.shtml#comments</link>
            <description><![CDATA[<p>本次展览  展出<b>百余件</b>文物。</p><script>bad()</script>]]></description>
            <pubDate>Wed, 16 Dec 2026 08:00:00 +0800</pubDate>
            <category>文博</category>
            </item>
            <item>
            <title>上个月的旧闻</title>
            <link>https://www.chinanews.com.cn/cul/2026/11-02/100001.shtml</link>
            <description>旧闻内容</description>
            <pubDate>Mon, 02 Nov 2026 08:00:00 +0800</pubDate>
            </item>
            <item>
            <title>日期在未来的稿件</title>
            <link>https://www.chinanews.com.cn/cul/2027/01-05/100002.shtml</link>
            <description>未来内容</description>
            <pubDate>Tue, 05 Jan 2027 08:00:00 +0800</pubDate>
            </item>
            <item>
            <title>没有发布时间的条目</title>
            <link>https://www.chinanews.com.cn/cul/2026/12-15/100003.shtml</link>
            <description>没有日期时仍保留条目</description>
            </item>
            <item>
            <title>明文链接</title>
            <link>http://www.chinanews.com.cn/cul/2026/12-15/100004.shtml</link>
            <description>http 链接应被丢弃</description>
            <pubDate>Wed, 16 Dec 2026 09:00:00 +0800</pubDate>
            </item>
            <item>
            <title>   </title>
            <link>https://www.chinanews.com.cn/cul/2026/12-15/100005.shtml</link>
            <description>空标题应被丢弃</description>
            <pubDate>Wed, 16 Dec 2026 09:00:00 +0800</pubDate>
            </item>
            </channel>
            </rss>
        """.trimIndent()

        val stories = DiscoveryFeed.parseFeed(xml, "culture", now)
        assertEquals(2, stories.size)

        val first = stories[0]
        val expectedUrl = "https://www.chinanews.com.cn/cul/2026/12-16/123456.shtml"
        assertEquals(expectedUrl, first.url)
        assertEquals(Hashing.sha256Hex(expectedUrl), first.id)
        assertEquals("culture", first.source)
        assertEquals("故宫新展 & 文物修复", first.title)
        assertEquals("本次展览 展出百余件文物。", first.excerpt)
        assertEquals("2026-12-16", first.published)
        assertEquals("文博", first.topic)

        val undated = stories[1]
        assertEquals("没有发布时间的条目", undated.title)
        assertEquals("", undated.published)
        assertEquals("文化", undated.topic)
        assertTrue(undated.url.startsWith("https://www.chinanews.com.cn/cul/2026/12-15/"))
    }

    @Test
    fun atomEntriesPreferAlternateLinksAndKeepStableIds() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
            <title>少数派</title>
            <entry>
            <title type="html">先看 &lt;b&gt;效率&lt;/b&gt; 工具</title>
            <link rel="self" href="https://sspai.com/feed/entry/1"/>
            <link rel="alternate" type="text/html" href="https://sspai.com/post/90001"/>
            <published>2026-12-15T10:00:00+08:00</published>
            <updated>2026-12-15T12:00:00+08:00</updated>
            <summary type="html">&lt;p&gt;这是一篇关于&lt;em&gt;工具&lt;/em&gt;的文章，用来测试 Atom 解析。&lt;/p&gt;</summary>
            <category term="效率"/>
            </entry>
            <entry>
            <title>没有 alternate 的条目</title>
            <link href="https://sspai.com/post/90002"/>
            <updated>2026-12-14T09:30:00Z</updated>
            <content type="html">&lt;p&gt;正文内容&lt;/p&gt;</content>
            </entry>
            <entry>
            <title>内网地址</title>
            <link rel="alternate" href="https://192.168.0.8/post/1"/>
            <updated>2026-12-14T09:30:00Z</updated>
            <summary>内网链接应被丢弃</summary>
            </entry>
            </feed>
        """.trimIndent()

        val stories = DiscoveryFeed.parseFeed(xml, "tech", now)
        assertEquals(2, stories.size)

        val first = stories[0]
        assertEquals("https://sspai.com/post/90001", first.url)
        assertEquals("先看 效率 工具", first.title)
        assertEquals("这是一篇关于工具的文章，用来测试 Atom 解析。", first.excerpt)
        assertEquals("2026-12-15", first.published)
        assertEquals("效率", first.topic)
        assertEquals("tech", first.source)
        assertEquals(Hashing.sha256Hex("https://sspai.com/post/90001"), first.id)

        val second = stories[1]
        assertEquals("https://sspai.com/post/90002", second.url)
        assertEquals("正文内容", second.excerpt)
        assertEquals("2026-12-14", second.published)
        assertEquals("科技", second.topic)

        val again = DiscoveryFeed.parseFeed(xml, "tech", now)
        assertEquals(stories.map { it.id }, again.map { it.id })
    }

    @Test
    fun customFeedTopicFallsBackToFeedTitleAndLengthsAreLimited() {
        val longText = "长".repeat(300)
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <rss version="2.0"><channel>
            <title>我的博客</title>
            <item>
            <title>一篇很长的文章</title>
            <link>https://example.com/posts/1</link>
            <description>$longText</description>
            <pubDate>2026-12-16 08:00:00</pubDate>
            </item>
            </channel></rss>
        """.trimIndent()

        val story = DiscoveryFeed.parseFeed(xml, "https://example.com/feed.xml", now).single()
        assertEquals("https://example.com/feed.xml", story.source)
        assertEquals("我的博客", story.topic)
        assertEquals("2026-12-16", story.published)
        assertEquals(180, story.excerpt.length)
        assertTrue(story.title.length <= 120)
    }

    @Test
    fun wikiPagesBecomeStoriesWithIntroAndNoDate() {
        val json = """
            {"batchcomplete":true,"query":{"pages":[
            {"pageid":1,"ns":0,"title":"量子力学","extract":"量子力学是研究微观粒子运动规律的科学。\n\n它属于物理学。","fullurl":"https://zh.wikipedia.org/wiki/%E9%87%8F%E5%AD%90%E5%8A%9B%E5%AD%A6","index":1},
            {"pageid":2,"ns":0,"title":"没有链接的页面","extract":"缺少链接的页面应被丢弃","index":2}
            ]}}
        """.trimIndent()

        val story = DiscoveryFeed.parseWiki(json, "wiki").single()
        val expectedUrl = "https://zh.wikipedia.org/wiki/%E9%87%8F%E5%AD%90%E5%8A%9B%E5%AD%A6"
        assertEquals(expectedUrl, story.url)
        assertEquals(Hashing.sha256Hex(expectedUrl), story.id)
        assertEquals("wiki", story.source)
        assertEquals("量子力学", story.title)
        assertEquals("量子力学是研究微观粒子运动规律的科学。 它属于物理学。", story.excerpt)
        assertEquals("", story.published)
        assertEquals("百科", story.topic)

        val objectPages = """{"query":{"pages":{"7":{"title":"黑洞","extract":"黑洞是时空曲率极大的天体。","fullurl":"https://zh.wikipedia.org/wiki/%E9%BB%91%E6%B4%9E"}}}}"""
        val fromObject = DiscoveryFeed.parseWiki(objectPages, "wiki").single()
        assertEquals("黑洞", fromObject.title)
        assertEquals("百科", fromObject.topic)
    }

    @Test
    fun legacyDeclaredEncodingIsDecoded() {
        val xml = """<?xml version="1.0" encoding="gb2312"?><rss version="2.0"><channel><title>文化</title>""" +
            """<item><title>中文标题</title><link>https://www.chinanews.com.cn/cul/2026/12-16/123456.shtml</link>""" +
            """<description>中文摘要</description><pubDate>Wed, 16 Dec 2026 08:00:00 +0800</pubDate></item></channel></rss>"""
        val bytes = xml.toByteArray(Charset.forName("GBK"))
        val story = DiscoveryFeed.parseFeed(DiscoveryFeed.decodeXml(bytes), "culture", now).single()
        assertEquals("中文标题", story.title)
        assertEquals("中文摘要", story.excerpt)
    }

    @Test
    fun malformedInputYieldsNothing() {
        assertTrue(DiscoveryFeed.parseFeed("", "culture", now).isEmpty())
        assertTrue(DiscoveryFeed.parseFeed("<html><body><p>not a feed</p></body></html>", "culture", now).isEmpty())
        assertTrue(DiscoveryFeed.parseWiki("not json", "wiki").isEmpty())
        assertTrue(DiscoveryFeed.parseWiki("""{"error":{"code":"bad"}}""", "wiki").isEmpty())
    }

    @Test
    fun cleanStripsMarkupAndRedactsCredentialShapedText() {
        val cleaned = DiscoveryFeed.clean("<p>联系 <b>api_key=abcdef123456</b> 获取</p>", 180)
        assertFalse(cleaned.contains("abcdef123456"))
        assertTrue(cleaned.contains("[REDACTED]"))
        assertEquals("联系 api_key=[REDACTED] 获取", cleaned)
        assertNotNull(DiscoveryFeed.clean("<p>正常内容</p>", 180))
    }
}
