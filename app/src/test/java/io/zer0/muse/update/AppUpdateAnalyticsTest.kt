package io.zer0.muse.update

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AppUpdateAnalyticsTest {

    private lateinit var server: MockWebServer
    private lateinit var context: Context

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("muse_update_analytics", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun sendsExpectedParamsAndDeduplicatesSameVersionAndEvent() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(204))
        val analytics = AppUpdateAnalytics(
            context = context,
            client = OkHttpClient(),
            endpointUrl = server.url("/__muse_analytics.gif").toString(),
            monthProvider = { "2026-12" },
        )

        val first = analytics.sendEventBlocking(
            AppUpdateAnalytics.EVENT_DOWNLOAD,
            "v2.8.0",
            "arm64-v8a",
            AppUpdateAnalytics.TARGET_MIRROR_START,
        )
        val duplicate = analytics.sendEventBlocking(
            AppUpdateAnalytics.EVENT_DOWNLOAD,
            "v2.8.0",
            "arm64-v8a",
            AppUpdateAnalytics.TARGET_MIRROR_START,
        )
        assertTrue(first)
        assertFalse(duplicate)
        assertEquals(1, server.requestCount)

        val url = server.takeRequest().requestUrl!!
        assertEquals("1", url.queryParameter("v"))
        assertEquals("app_update_download", url.queryParameter("event"))
        assertEquals("/in-app/v2.8.0", url.queryParameter("page"))
        assertEquals("in_app", url.queryParameter("source"))
        assertEquals("arm64-v8a", url.queryParameter("arch"))
        assertEquals("mirror_start", url.queryParameter("target"))
        assertEquals(32, url.queryParameter("visitor")?.length)
    }

    @Test
    fun rotatesVisitorIdWhenMonthChangesAndSwallowsNetworkErrors() = runBlocking {
        var month = "2026-12"
        val analytics = AppUpdateAnalytics(
            context = context,
            client = OkHttpClient(),
            endpointUrl = server.url("/__muse_analytics.gif").toString(),
            monthProvider = { month },
        )

        val dec1 = analytics.getOrRotateVisitorId()
        val dec2 = analytics.getOrRotateVisitorId()
        assertEquals(dec1, dec2)

        month = "2027-01"
        val jan = analytics.getOrRotateVisitorId()
        assertNotEquals(dec1, jan)

        server.shutdown()
        val ok = analytics.sendEventBlocking(
            AppUpdateAnalytics.EVENT_READY,
            "v2.8.0",
            "arm64-v8a",
            UpdateDownloadChannel.MIRROR.analyticsTarget,
        )
        assertFalse(ok)
    }
}
