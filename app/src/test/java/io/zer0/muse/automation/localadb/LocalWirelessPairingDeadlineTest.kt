package io.zer0.muse.automation.localadb

import io.zer0.muse.automation.localadb.LocalWirelessDebugging.SetupResult
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalWirelessPairingDeadlineTest {
    @Test
    fun deadlineClosesSocketEvenWhenPeerNeverReplies() = runBlocking {
        val address = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 1, address).use { peer ->
            val connected = CompletableDeferred<Unit>()
            val stopped = CompletableDeferred<Boolean>()
            val pairing = async {
                withTimeoutOrNull(1_000) {
                    withPairingSocket { socket ->
                        socket.connect(java.net.InetSocketAddress(address, peer.localPort))
                        connected.complete(Unit)
                        try {
                            socket.getInputStream().read()
                        } finally {
                            stopped.complete(socket.isClosed)
                        }
                    }
                }
            }
            withTimeout(4_000) { connected.await() }
            assertNull(pairing.await())
            assertTrue(withTimeout(4_000) { stopped.await() })
        }
    }

    @Test
    fun errorClassificationPreservesTransportAndTlsFailures() {
        val classify = LocalWirelessDebugging.Companion::classifyPairingFailure
        assertEquals(SetupResult.PAIR_TIMED_OUT, classify(IOException(SocketTimeoutException())))
        assertEquals(SetupResult.PAIR_TLS_ERROR, classify(SSLException("Handshake failed")))
        assertEquals(SetupResult.PAIRING_EXPIRED, classify(ConnectException("Connection refused")))
    }
}
