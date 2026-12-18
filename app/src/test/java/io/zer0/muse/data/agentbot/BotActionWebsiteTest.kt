package io.zer0.muse.data.agentbot

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import okhttp3.OkHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = Application::class)
class BotActionWebsiteTest {
    @Before
    fun initializeSuffixList() {
        OkHttp.initialize(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun extractsOneExplicitHttpsOrigin() {
        assertEquals(
            BotWebsiteOrigin("https://example.org/", "example.org"),
            userSuppliedBotWebsite("请登录https://example.org，登录后我来操作"),
        )
        assertNull(userSuppliedBotWebsite("https://example.com。example.org/"))
        assertEquals(
            BotWebsiteOrigin("https://login.example.com/", "login.example.com"),
            userSuppliedBotWebsite("请打开（HTTPS://Login.Example.COM:443/sign-in）。"),
        )
    }

    @Test
    fun rejectsHttpAndMultipleExplicitAddresses() {
        assertNull(userSuppliedBotWebsite("http://example.com"))
        assertNull(userSuppliedBotWebsite("https://example.com 或 https://example.org"))
        assertNull(userSuppliedBotWebsite("https://example.com 和 http://example.org"))
        assertNull(userSuppliedBotWebsite("https://example.com/path/https://example.org"))
        assertNull(userSuppliedBotWebsite("prefixhttps://example.com"))
        assertNull(userSuppliedBotWebsite("javascript:https://example.com"))
        assertNull(userSuppliedBotWebsite("https://example.com'@example.org"))
    }

    @Test
    fun stripsLoadedPageParametersAndRejectsExplicitOnes() {
        val page = "https://login.example.com/sign-in?step=challenge#challenge"
        assertEquals(
            BotWebsiteOrigin("https://login.example.com/", "login.example.com"),
            botWebsiteOrigin(page, allowPageParameters = true),
        )
        assertNull(userSuppliedBotWebsite(page))
        assertNull(userSuppliedBotWebsite("https://example.com/?"))
        assertNull(userSuppliedBotWebsite("https://example.com/#"))
    }

    @Test
    fun rejectsAmbiguousAndNonPublicAuthorities() {
        for (url in listOf(
            "https://example.com@example.org/",
            "https://@example.org/",
            "https://example.com:8443/",
            "https://example.com./",
            "https://example.com。example.org/",
            "https://exаmple.com/",
            "https://xn--exmple-4nf.com/",
            "https://127.0.0.1/",
            "https://[::1]/",
            "https://host.local/",
            "https://com/",
        )) {
            assertNull(url, botWebsiteOrigin(url, allowPageParameters = true))
        }
    }
}
