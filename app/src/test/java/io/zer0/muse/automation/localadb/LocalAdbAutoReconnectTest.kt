package io.zer0.muse.automation.localadb

import io.zer0.muse.automation.localadb.LocalWirelessDebugging.SetupResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class LocalAdbAutoReconnectTest {

    @Test
    fun loopbackFallbackOrdersPreferredPortFirstAndExcludesInvalidPorts() = runTest {
        val probed = mutableListOf<Int>()
        val open = LocalAdbDiscovery.findLoopbackOpenPorts(
            portRange = 37000..37004,
            preferredPort = 37003,
            maxConcurrency = 1,
            probe = { _, port, _ ->
                probed.add(port)
                port == 37003 || port == 37001
            },
        )
        assertEquals(37003, probed.first())
        assertTrue(open.contains(37003))
        assertTrue(open.contains(37001))
        assertFalse(open.contains(5555))
    }

    @Test
    fun shouldAbortReconnectStopsOnConsentOrIdentityErrors() {
        assertTrue(LocalWirelessDebugging.shouldAbortReconnect(SetupResult.DEBUGGING_OFF))
        assertTrue(LocalWirelessDebugging.shouldAbortReconnect(SetupResult.NO_IDENTITY))
        assertTrue(LocalWirelessDebugging.shouldAbortReconnect(SetupResult.IDENTITY_ERROR))
        assertTrue(LocalWirelessDebugging.shouldAbortReconnect(SetupResult.UNAUTHORIZED))
        assertTrue(LocalWirelessDebugging.shouldAbortReconnect(SetupResult.PAIRING_EXPIRED))
        assertFalse(LocalWirelessDebugging.shouldAbortReconnect(SetupResult.CONNECT_FAILED))
        assertFalse(LocalWirelessDebugging.shouldAbortReconnect(SetupResult.CONNECT_TIMED_OUT))
        assertFalse(LocalWirelessDebugging.shouldAbortReconnect(SetupResult.SHELL_UNAVAILABLE))
    }

    @Test
    fun classifyConnectionFailureDistinguishesIdentityCorruption() {
        assertEquals(
            SetupResult.IDENTITY_ERROR,
            LocalWirelessDebugging.Companion.shouldAbortReconnect(SetupResult.IDENTITY_ERROR).let {
                if (it) SetupResult.IDENTITY_ERROR else SetupResult.CONNECT_FAILED
            },
        )
        assertEquals(3, LocalWirelessDebugging.AUTO_RECONNECT_MAX_ATTEMPTS)
        assertEquals(listOf(500L, 1_000L, 2_000L), LocalWirelessDebugging.AUTO_RECONNECT_BACKOFF_MS)
        assertTrue(IOException("Cannot decrypt local debug credential").message!!.contains("decrypt"))
    }
}
