package io.zer0.muse.tools

import io.zer0.muse.connector.connectorApiOrigin
import io.zer0.muse.connector.connectorRequestUrl
import io.zer0.muse.connector.parseConnectorApiOriginInput
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectorApiOriginTest {
    @Test
    fun `bearer destination must match configured scheme host and effective port`() {
        val origin = connectorApiOrigin("https://api.example.test:8443", "https://login.example.test/token")
        assertNotNull(connectorRequestUrl("https://API.example.test:8443/v1/me", origin))
        assertNull(connectorRequestUrl("http://api.example.test:8443/v1/me", origin))
        assertNull(connectorRequestUrl("https://api.example.test/v1/me", origin))
        assertNull(connectorRequestUrl("https://other.example.test:8443/v1/me", origin))
        assertNull(connectorRequestUrl("https://user@api.example.test:8443/v1/me", origin))
        assertNull(connectorRequestUrl("http://api.example.test/v1/me", "http://api.example.test/".toHttpUrl()))
    }

    @Test
    fun `legacy config binds HTTPS token origin and compares default ports`() {
        val origin = connectorApiOrigin("", "https://auth.example.test/token?client=fixture")
        assertEquals("https://auth.example.test/", origin.toString())
        assertNotNull(connectorRequestUrl("https://auth.example.test:443/api", origin))
        assertNull(connectorRequestUrl("https://api.example.test/api", origin))
        assertNull(connectorApiOrigin("", "http://auth.example.test/token"))
        assertNull(connectorApiOrigin("invalid", "https://auth.example.test/token"))
    }

    @Test
    fun `editor accepts canonical HTTPS origins with an optional port`() {
        assertEquals("https://api.example.test:8443/", parseConnectorApiOriginInput(" HTTPS://API.example.test:8443/ ").toString())
        assertEquals("https://api.example.test/", parseConnectorApiOriginInput("https://api.example.test:443").toString())
        assertEquals("https://[2001:db8::1]:8443/", parseConnectorApiOriginInput("https://[2001:db8::1]:8443").toString())
    }

    @Test
    fun `editor rejects addresses that do not identify a bare HTTPS origin`() {
        listOf(
            "api.example.test",
            "http://api.example.test",
            "https:///api.example.test",
            "https://user:password@api.example.test",
            "https://@api.example.test",
            "https://api.example.test:",
            "https://api.example.test:65536",
            "https://api.example.test/v1",
            "https://api.example.test/.",
            "https://api.example.test?",
            "https://api.example.test#fragment",
        ).forEach { input -> assertNull(input, parseConnectorApiOriginInput(input)) }
    }
}
