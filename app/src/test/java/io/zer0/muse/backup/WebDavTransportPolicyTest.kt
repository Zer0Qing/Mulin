package io.zer0.muse.backup

import io.zer0.muse.backup.webdav.requireWebDavTransport
import org.junit.Assert.assertThrows
import org.junit.Test

class WebDavTransportPolicyTest {
    @Test
    fun permitsTlsAndExplicitLoopback() {
        requireWebDavTransport("https://backup.example.invalid/dav/")
        requireWebDavTransport("http://localhost/dav/")
        requireWebDavTransport("http://127.0.0.1/dav/")
        requireWebDavTransport("http://[::1]/dav/")
    }

    @Test
    fun rejectsPlaintextOutsideLoopback() {
        assertThrows(IllegalArgumentException::class.java) { requireWebDavTransport("http://backup.example.invalid/dav/") }
        assertThrows(IllegalArgumentException::class.java) { requireWebDavTransport("http://localhost.example.invalid/dav/") }
        assertThrows(IllegalArgumentException::class.java) { requireWebDavTransport("http://localhost@backup.example.invalid/dav/") }
    }
}
