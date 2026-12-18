package io.zer0.muse.schedule

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import io.zer0.muse.R
import io.zer0.muse.ui.common.Ui107WebArticleReader
import io.zer0.muse.ui.common.Ui107WebFeedFooter
import io.zer0.muse.ui.common.Ui107WebLoadState
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.nio.charset.Charset
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class, qualifiers = "zh-rCN-w390dp-h840dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class Ui107WebContinuousFeedAndReaderTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val tempDir = TemporaryFolder()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val scopeA = Ui107WebScope("space-a", "assistant-1", "topic-kotlin")
    private val scopeB = Ui107WebScope("space-b", "assistant-1", "topic-kotlin")
    private val now = Instant.parse("2026-12-18T12:00:00Z").toEpochMilli()

    @Test
    fun ledgerAppendsMultipleBatchesAndDeduplicatesByStableUrlWithoutConsumingRefreshQuota() = runBlocking {
        val ledgerFile = File(tempDir.newFolder(), "ledger.json")
        val ledger = Ui107WebLedger(ledgerFile)
        val url1 = "https://blog.jetbrains.com/kotlin/2026/12/kotlin-2-4-release/"
        val url2 = "https://kotlinlang.org/docs/whatsnew24.html"
        val url3 = "https://github.com/JetBrains/kotlin/releases/tag/v2.4.0"

        val batch1 = listOf(
            Ui107WebUpdate(scopeA, "grant-1", "Kotlin 2.4", "First batch excerpt", url1, "2026-12-18", now),
            Ui107WebUpdate(scopeA, "grant-1", "What's new", "Second item excerpt", url2, "2026-12-17", now),
        )
        val batch2 = listOf(
            Ui107WebUpdate(scopeA, "grant-1", "Kotlin 2.4 Updated", "Updated excerpt", url1, "2026-12-18", now + 1_000),
            Ui107WebUpdate(scopeA, "grant-1", "Release v2.4.0", "Third unique item", url3, "2026-12-16", now + 2_000),
        )

        // Verify pure multi-batch URL deduplication and stable ordering.
        val merged = mergeWebUpdates(batch1, batch2)
        assertEquals(3, merged.size)
        assertEquals(listOf(url1, url2, url3), merged.map { it.url })
        assertEquals("Kotlin 2.4 Updated", merged.first().title)

        // Verify ledger persistence does not consume daily refresh attempts.
        assertEquals(3, ledger.appendUpdates(merged) { true })
        val loaded = ledger.load()
        assertEquals(3, loaded.updates.size)
        assertEquals(listOf(url1, url2, url3), loaded.updates.map { it.url })
        assertEquals("Kotlin 2.4 Updated", loaded.updates.first().title)
        assertTrue(loaded.attempts.isEmpty())
    }

    @Test
    fun articleExtractorStripsScriptsControlCharsCredentialsAndCapsLength() {
        val url = "https://blog.jetbrains.com/kotlin/2026/12/kotlin-2-4/".toHttpUrl()
        val longParagraph = "Kotlin release notes detail compiler performance gains. ".repeat(600)
        val html = """
            <html><head>
              <meta property="article:published_time" content="2026-12-18" />
              <meta property="og:title" content="Kotlin 2.4 正文测试" />
            </head><body>
              <main><article>
                <h1>Kotlin 2.4 正文测试</h1>
                <script>alert('xss')</script>
                <p>第一段正文包含控制字符${"\u0007"}以及凭据 sk-1234567890abcdef1234567890abcdef 不应原样暴露。</p>
                <p>$longParagraph</p>
              </article></main>
            </body></html>
        """.trimIndent()

        val extracted = Ui107WebEvidence.extractArticle(url, html)
        assertNotNull(extracted)
        val body = requireNotNull(extracted)
        assertEquals("Kotlin 2.4 正文测试", body.title)
        val joined = body.paragraphs.joinToString("\n")
        assertFalse(joined.contains("alert('xss')"))
        assertFalse(joined.contains('\u0007'))
        assertFalse(joined.contains("sk-1234567890abcdef1234567890abcdef"))
        assertTrue(joined.length <= Ui107WebEvidence.MAX_ARTICLE_CHARS)
    }

    @Test
    fun decodeHtmlBytesHandlesGbkHeaderAndMetaCharsetWithoutMojibake() {
        val sample = "<html><head><meta charset=\"gbk\"></head><body><p>中文财经与科技快讯</p></body></html>"
        val gbk = Charset.forName("GBK")
        val encoded = sample.toByteArray(gbk)

        assertEquals(sample, decodeHtmlBytes(encoded, gbk))
        assertEquals(sample, decodeHtmlBytes(encoded, null))
    }

    @Test
    fun articleCacheIsolatesBodiesFromLedgerAndPrunesOnRevocationOrExpiry() = runBlocking {
        val cache = Ui107WebArticleCache(tempDir.newFolder())
        val url = "https://kotlinlang.org/docs/whatsnew24.html"
        val article = Ui107WebCachedArticle(
            url = url,
            scope = scopeA,
            grant = "grant-a",
            title = "Kotlin 2.4",
            paragraphs = listOf("正文第一段内容非常完整，适合应用内阅读。"),
            publishedOn = "2026-12-18",
            fetchedAt = now,
        )
        assertTrue(cache.write(article))
        assertNotNull(cache.read(url, scopeA, "grant-a", now + 1_000))
        // Different space or revoked grant cannot read cached body.
        assertNull(cache.read(url, scopeB, "grant-a", now + 1_000))
        assertTrue(cache.write(article))
        assertNull(cache.read(url, scopeA, "grant-new", now + 1_000))
        // Expired cache (> 24h) is rejected and deleted.
        assertTrue(cache.write(article))
        assertNull(cache.read(url, scopeA, "grant-a", now + 24 * 60 * 60 * 1_000L + 1))
    }

    @Test
    fun inAppArticleReaderHandlesReadyAndLiveRevocation() {
        val update = Ui107WebUpdate(
            scope = scopeA,
            grant = "grant-1",
            title = "Kotlin 2.4 发布说明",
            excerpt = "性能改进与新特性",
            url = "https://blog.jetbrains.com/kotlin/2026/12/kotlin-2-4/",
            publishedOn = "2026-12-18",
            checkedAt = now,
        )
        var authorized by mutableStateOf(true)

        compose.setContent {
            MuseTheme {
                Ui107WebArticleReader(
                    update = update,
                    spaceId = scopeA.spaceId,
                    assistantIds = listOf(scopeA.assistantId),
                    onClose = {},
                    loader = {
                        Ui107WebArticleState.Ready(
                            update = it,
                            title = it.title,
                            paragraphs = listOf("应用内排版展示的正文第一段。", "第二段支持自由选择复制。"),
                            fromCache = false,
                        )
                    },
                    canOpenExternal = { authorized },
                    isStillAuthorized = authorized,
                )
            }
        }

        compose.onNodeWithText("应用内排版展示的正文第一段。").assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.ui107_webfeed_open_source)).assertIsDisplayed()

        // Revoking authorization immediately hides content and shows unavailable state.
        compose.runOnIdle { authorized = false }
        compose.waitForIdle()
        compose.onNodeWithText("应用内排版展示的正文第一段。").assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.ui107_webfeed_reader_unavailable)).assertIsDisplayed()
    }

    @Test
    fun feedFooterDisplaysFailedStateAndTriggersRetry() {
        var retryClicks = 0
        compose.setContent {
            MuseTheme {
                Ui107WebFeedFooter(state = Ui107WebLoadState.FAILED, onLoadMore = { retryClicks++ })
            }
        }
        compose.onNodeWithText(context.getString(R.string.ui107_webfeed_load_more_failed)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.common_retry)).performClick()
        compose.runOnIdle { assertEquals(1, retryClicks) }
    }
}
