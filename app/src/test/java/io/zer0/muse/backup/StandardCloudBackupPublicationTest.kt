package io.zer0.muse.backup

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.zer0.common.Hashing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

class StandardCloudBackupPublicationTest {
    private val service = CloudBackupService(OkHttpClient())

    @Test
    fun latestReadBackCanConfirmDroppedResponseForBothTransports() = runBlocking {
        for (type in listOf("webdav", "s3")) {
            withFixture(type, closeLatestResponse = true) { fixture ->
                assertEquals(StandardCloudBackupWrite.NO_RESPONSE, service.uploadBackupWithLatest(fixture.config, fixture.input) { true })
                assertTrue(service.downloadPublishedLatest(fixture.config, fixture.readBack))
                assertTrue(matchesStandardBackupCopy(fixture.readBack, fixture.input.length(), Hashing.sha256Hex(fixture.input)))
                assertEquals(listOf("PUT archive", "PUT latest", "GET latest"), fixture.operations)
            }
        }
    }

    @Test
    fun archiveDoesNotProveLatestWasReplaced() = runBlocking {
        withFixture("webdav", closeLatestResponse = true, keepOldLatest = true) { fixture ->
            assertEquals(StandardCloudBackupWrite.NO_RESPONSE, service.uploadBackupWithLatest(fixture.config, fixture.input) { true })
            assertTrue(service.downloadPublishedLatest(fixture.config, fixture.readBack))
            assertEquals(fixture.input.length(), fixture.readBack.length())
            assertFalse(matchesStandardBackupCopy(fixture.readBack, fixture.input.length(), Hashing.sha256Hex(fixture.input)))
            assertEquals(listOf("PUT archive", "PUT latest", "GET latest"), fixture.operations)
        }
    }

    @Test
    fun deniedPutAndUnconfirmedArchiveCannotLeadToVerification() = runBlocking {
        withFixture("webdav", latestStatus = 403) { fixture ->
            assertEquals(StandardCloudBackupWrite.REJECTED, service.uploadBackupWithLatest(fixture.config, fixture.input) { true })
            assertEquals(listOf("PUT archive", "PUT latest"), fixture.operations)
        }
        withFixture("s3", closeArchiveResponse = true) { fixture ->
            assertEquals(StandardCloudBackupWrite.REJECTED, service.uploadBackupWithLatest(fixture.config, fixture.input) { true })
            assertEquals(listOf("PUT archive"), fixture.operations)
        }
    }

    @Test
    fun configurationChangeBetweenPutsStopsPublication() = runBlocking {
        withFixture("s3") { fixture ->
            assertEquals(
                StandardCloudBackupWrite.REJECTED,
                service.uploadBackupWithLatest(fixture.config, fixture.input) {
                    fixture.operations.isEmpty()
                },
            )
            assertEquals(listOf("PUT archive"), fixture.operations)
        }
    }

    @Test
    fun missingPermissionOrPartialReadBackCannotVerifyLatest() = runBlocking {
        for (status in listOf(403, 206)) {
            withFixture("s3", latestReadStatus = status) { fixture ->
                assertEquals(StandardCloudBackupWrite.ACKNOWLEDGED, service.uploadBackupWithLatest(fixture.config, fixture.input) { true })
                assertFalse(service.downloadPublishedLatest(fixture.config, fixture.readBack))
                assertEquals(listOf("PUT archive", "PUT latest", "GET latest"), fixture.operations)
            }
        }
    }

    @Test
    fun cancellationAfterArchiveNeverSendsLatest() = runBlocking {
        withFixture("webdav") { fixture ->
            val result = runCatching {
                service.uploadBackupWithLatest(fixture.config, fixture.input) {
                    if (fixture.operations.isNotEmpty()) throw CancellationException("fixture cancelled")
                    true
                }
            }
            assertTrue(result.exceptionOrNull() is CancellationException)
            assertEquals(listOf("PUT archive"), fixture.operations)
        }
    }

    private data class Fixture(val config: CloudBackupConfig, val input: File, val readBack: File, val operations: List<String>)

    private suspend fun withFixture(
        type: String,
        closeLatestResponse: Boolean = false,
        keepOldLatest: Boolean = false,
        closeArchiveResponse: Boolean = false,
        latestStatus: Int = 201,
        latestReadStatus: Int = 200,
        run: suspend (Fixture) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val operations = CopyOnWriteArrayList<String>()
        var latest = "old".toByteArray()
        server.createContext("/") { exchange ->
            val isLatest = exchange.requestURI.path.endsWith("/muse-backup-latest.json")
            when (exchange.requestMethod) {
                "MKCOL" -> respond(exchange, 201)
                "PUT" -> {
                    val payload = exchange.requestBody.use { it.readBytes() }
                    operations.add(if (isLatest) "PUT latest" else "PUT archive")
                    if (isLatest && !keepOldLatest && latestStatus == 201) latest = payload
                    if (isLatest && closeLatestResponse || !isLatest && closeArchiveResponse) {
                        exchange.close()
                    } else {
                        respond(exchange, if (isLatest) latestStatus else 201)
                    }
                }
                "GET" -> {
                    operations.add(if (isLatest) "GET latest" else "GET archive")
                    respond(exchange, if (isLatest) latestReadStatus else 404, if (isLatest) latest else null)
                }
                else -> respond(exchange, 405)
            }
        }
        server.start()
        val input = Files.createTempFile("backup-source", ".json").toFile()
        val readBack = Files.createTempFile("backup-readback", ".json").toFile()
        try {
            input.writeText("new")
            val endpoint = "http://127.0.0.1:${server.address.port}"
            val config = CloudBackupConfig(
                type = type,
                webdavUrl = endpoint,
                webdavUsername = "fixture",
                s3Endpoint = endpoint,
                s3Bucket = "fixture",
                s3AccessKey = "fixture",
                s3SecretKey = "fixture",
            )
            run(Fixture(config, input, readBack, operations))
        } finally {
            server.stop(0)
            Files.deleteIfExists(input.toPath())
            Files.deleteIfExists(readBack.toPath())
        }
    }

    private fun respond(exchange: HttpExchange, status: Int, body: ByteArray? = null) {
        exchange.sendResponseHeaders(status, body?.size?.toLong() ?: -1)
        if (body != null) exchange.responseBody.use { it.write(body) }
        exchange.close()
    }
}
