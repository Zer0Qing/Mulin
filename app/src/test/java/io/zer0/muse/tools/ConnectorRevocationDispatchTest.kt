package io.zer0.muse.tools

import io.zer0.muse.connector.ConnectorConfig
import io.zer0.muse.connector.ConnectorStore
import io.zer0.muse.data.SecureKeyCipher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import kotlin.reflect.KClass

class ConnectorRevocationDispatchTest {
    @get:Rule val directory = TemporaryFolder()

    private val cipher = object : SecureKeyCipher {
        override suspend fun encrypt(plain: String): String = plain.reversed()
        override suspend fun decrypt(stored: String): String = stored.reversed()
    }

    private fun store(revoke: suspend (String) -> Unit = {}): ConnectorStore =
        ConnectorStore(directory.root.resolve("connectors.json"), cipher, revoke = revoke)

    @Test
    fun disconnectRetainsConfigurationAndStopsOldCallbacksEvenWhileCleanupWaits() = runBlocking {
        val cleanupStarted = CompletableDeferred<String>()
        val finishCleanup = CompletableDeferred<Unit>()
        val store = store {
            cleanupStarted.complete(it)
            finishCleanup.await()
        }
        val before = store.save(listOf(ConnectorConfig("one", createdAt = 1), ConnectorConfig("two", createdAt = 2)))
        val after = store.disconnect(before[0])
        assertNotEquals(before[0].credentialId, after[0].credentialId)
        assertEquals(before[0], after[0].copy(authRevision = before[0].authRevision))
        assertEquals(before[1], after[1])
        val cleanup = async { store.cleanupRetired() }
        try {
            assertEquals(before[0].credentialId, withTimeout(5_000) { cleanupStarted.await() })
            assertTrue(runCatching { store.persistIfCurrent(before[0]) { error("stale callback ran") } }.isFailure)
            var storedCurrent = false
            store.persistIfCurrent(after[0]) { storedCurrent = true }
            assertTrue(storedCurrent)
            val call = DelayedCall("POST")
            assertTrue(executeConnectorRequest(store, before[0], call).startsWith("[未派发]"))
            assertFalse(call.enqueued.isCompleted)
        } finally {
            finishCleanup.complete(Unit)
        }
        cleanup.await()
        assertEquals(after, store.loadOrNull())
    }

    @Test
    fun disconnectCancelsOnlyOldCallsAndHidesALateWriteResponse() = runBlocking {
        val store = store()
        val before = store.save(listOf(ConnectorConfig("one"), ConnectorConfig("two")))
        val old = DelayedCall("POST")
        val other = DelayedCall("GET")
        val stale = async { executeConnectorRequest(store, before[0], old) }
        val stillAuthorized = async { executeConnectorRequest(store, before[1], other) }
        withTimeout(5_000) {
            old.enqueued.await()
            other.enqueued.await()
        }
        store.disconnect(before[0])
        assertTrue(old.isCanceled())
        assertFalse(other.isCanceled())
        old.respond("late body")
        other.respond("current body")
        assertTrue(stale.await().startsWith("[结果未知]"))
        assertEquals("HTTP 200\ncurrent body", stillAuthorized.await())
    }

    @Test
    fun missingWriteReceiptIsUnconfirmedAndNeverRedispatched() = runBlocking {
        val store = store()
        val row = store.save(listOf(ConnectorConfig("one"))).single()
        val call = DelayedCall("POST")
        val request = async { executeConnectorRequest(store, row, call) }
        withTimeout(5_000) { call.enqueued.await() }.onFailure(call, IOException("fixture disconnect"))
        assertTrue(request.await().startsWith("[结果未知]"))
        assertEquals(1, call.starts)
    }

    @Test
    fun failedDisconnectKeepsOriginalAuthorizationAndItsRequest() = runBlocking {
        val store = store()
        val row = store.save(listOf(ConnectorConfig("one", createdAt = 1))).single()
        val call = DelayedCall("GET")
        val pending = async { executeConnectorRequest(store, row, call) }
        withTimeout(5_000) { call.enqueued.await() }
        val failing = ConnectorStore(
            directory.root.resolve("connectors.json"),
            cipher,
            revoke = { error("Unexpected cleanup") },
            write = { _, _ -> throw IOException("fixture write failure") },
        )
        assertTrue(runCatching { failing.disconnect(row) }.isFailure)
        assertTrue(store.isCurrent(row))
        assertFalse(call.isCanceled())
        call.respond("still authorized")
        assertEquals("HTTP 200\nstill authorized", pending.await())
    }

    private class DelayedCall(method: String) : Call {
        private val request = Request.Builder().url("https://fixture.example.test")
            .method(method, if (method == "GET") null else "".toRequestBody()).build()
        val enqueued = CompletableDeferred<Callback>()
        var starts = 0
            private set
        private var canceled = false

        override fun request(): Request = request
        override fun execute(): Response = error("Only async calls are expected")
        override fun enqueue(responseCallback: Callback) {
            starts++
            check(enqueued.complete(responseCallback))
        }
        override fun cancel() {
            canceled = true
        }
        override fun isExecuted(): Boolean = enqueued.isCompleted
        override fun isCanceled(): Boolean = canceled
        override fun timeout(): Timeout = Timeout.NONE
        override fun clone(): Call = DelayedCall(request.method)
        override fun <T : Any> tag(type: KClass<T>): T? = null
        override fun <T> tag(type: Class<out T>): T? = null
        override fun <T : Any> tag(type: KClass<T>, computeIfAbsent: () -> T): T = computeIfAbsent()
        override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T = computeIfAbsent()

        suspend fun respond(body: String) {
            val response = Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
            enqueued.await().onResponse(this, response)
        }
    }
}
