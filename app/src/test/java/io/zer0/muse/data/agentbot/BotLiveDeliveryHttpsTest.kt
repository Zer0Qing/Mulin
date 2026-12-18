package io.zer0.muse.data.agentbot

import androidx.test.core.app.ApplicationProvider
import okhttp3.OkHttp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = android.app.Application::class)
class BotLiveDeliveryHttpsTest {
    @Test
    fun acceptsOnlyTheCanonicalSameOriginCredentialFreeUrl() {
        OkHttp.initialize(ApplicationProvider.getApplicationContext())
        val page = BotLiveDeliveryPage("https://reports.example.com/", "page", 1)
        fun url(raw: String) = BotLiveDeliveryHttps.approvedUrl(BotLiveDeliverySource.PublicHttps(page, raw))
        assertNotNull(url("https://reports.example.com/exports/monthly.csv"))
        listOf(
            "https://other.example.com/exports/monthly.csv",
            "https://reports.example.com:444/exports/monthly.csv",
            "https://reports.example.com/exports/monthly.csv?key=synthetic",
            "https://reports.example.com/exports/monthly.csv#section",
            "https://demo:synthetic@reports.example.com/exports/monthly.csv",
            "https://reports.example.com/exports/../monthly.csv",
            "http://reports.example.com/exports/monthly.csv",
        ).forEach { assertNull(url(it)) }
    }

    @Test
    fun deniesPrivateReservedAndTransitionAddressesWithoutResolvingNames() {
        fun address(vararg octets: Int) = InetAddress.getByAddress(ByteArray(octets.size) { octets[it].toByte() })
        assertTrue(BotLiveDeliveryHttps.isPublicAddress(address(8, 8, 8, 8)))
        listOf(
            address(0, 0, 0, 0),
            address(10, 0, 0, 1),
            address(100, 64, 0, 2),
            address(127, 0, 0, 1),
            address(169, 254, 169, 254),
            address(172, 16, 0, 1),
            address(192, 168, 0, 1),
            address(198, 18, 0, 1),
            address(203, 0, 113, 1),
            address(224, 0, 0, 1),
            address(240, 0, 0, 1),
            address(0x00, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0, 127, 0, 0, 1),
        ).forEach { assertFalse(BotLiveDeliveryHttps.isPublicAddress(it)) }
    }
}
