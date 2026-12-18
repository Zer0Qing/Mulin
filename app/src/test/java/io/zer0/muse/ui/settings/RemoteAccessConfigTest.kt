package io.zer0.muse.ui.settings

import io.zer0.muse.web.WebServerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteAccessConfigTest {
    @Test
    fun copyUsesCurrentInterfaceAndNeverFallsBackToAnOldAddress() {
        val config = WebServerConfig(allowLan = true, httpsEnabled = true)
        var address: String? = "192.168.0.2"
        fun url() = config.currentAddress(443) { address }.url
        assertEquals("https://192.168.0.2:443", url())
        address = "192.168.1.7"
        assertEquals("https://192.168.1.7:443", url())
        address = null
        assertNull(url())
        val local = config.copy(allowLan = false).currentAddress(443) { error("unexpected lookup") }
        assertEquals("https://127.0.0.1:443", local.url)
    }

    @Test
    fun regenerationRejectsACollisionAndRetainsOtherPreferences() {
        val current = WebServerConfig(pin = "112233", allowLan = true, httpsEnabled = true)
        val attempts = listOf(current.pin, "332211").iterator()
        assertEquals(current.copy(pin = "332211"), current.withNewPin { attempts.next() })
    }
}
