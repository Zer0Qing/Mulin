package io.zer0.muse.data.plugin

import io.zer0.muse.tools.script.SkillBridgeHttpClient
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import okhttp3.Dns
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.jsoup.Jsoup
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ToolPkgTransfersTest {
    @get:Rule val root = TemporaryFolder()

    @Test fun retryOptionDoesNotReplayAnHttpResponseOrAnAmbiguousWrite() = runBlocking {
        localServer { server, url, http ->
            server.enqueue(MockResponse().setResponseCode(408).addHeader("Retry-After", "0"))
            assertEquals(408, http.exchange(args("url" to url)).int("statusCode"))
            assertEquals(1, server.requestCount)
            val read = buildJsonObject {
                put("url", url)
                put("retryOnConnectionFailure", true)
            }
            for (status in listOf(408, 503)) {
                server.enqueue(MockResponse().setResponseCode(status).addHeader("Retry-After", "0"))
                val response = http.exchange(read)
                assertEquals(status, response.int("statusCode"))
                assertEquals("0", response.getValue("headers").jsonObject.string("Retry-After"))
            }
            assertEquals(3, server.requestCount)
            for (verb in listOf("POST", "PUT", "PATCH", "DELETE", "OPTIONS")) {
                server.enqueue(MockResponse().setResponseCode(503).addHeader("Retry-After", "0"))
                val post = buildJsonObject {
                    put("url", url)
                    put("method", verb)
                    put("retryOnConnectionFailure", true)
                }
                assertEquals(503, http.exchange(post).int("statusCode"))
            }
            assertEquals(8, server.requestCount)
            for (verb in listOf("GET", "POST")) {
                server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
                val disconnected = buildJsonObject {
                    put("url", url)
                    put("method", verb)
                    put("retryOnConnectionFailure", true)
                }
                assertTrue(runCatching { http.exchange(disconnected) }.exceptionOrNull() is java.io.IOException)
            }
            assertEquals(10, server.requestCount)
        }
    }

    @Test fun connectionRetryUsesOnlyTheOriginalValidatedAddresses() = runBlocking {
        localServer { server, _, _ ->
            val dnsQueries = AtomicInteger()
            val first = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2))
            val second = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val http = ToolPkgHttp(
                SkillBridgeHttpClient(
                    dns = Dns { host ->
                        assertEquals("fixture.invalid", host)
                        dnsQueries.incrementAndGet()
                        listOf(first, second)
                    },
                    addressAllowed = { it.isLoopbackAddress },
                ),
            )
            val url = "http://fixture.invalid:${server.port}/"
            server.enqueue(MockResponse().setBody("second route"))
            assertTrue(runCatching { http.exchange(args("url" to url)) }.isFailure)
            assertTrue(runCatching { http.exchange(args("url" to url, "retryOnConnectionFailure" to "true")) }.isFailure)
            val post = buildJsonObject {
                put("url", url)
                put("method", "POST")
                put("retryOnConnectionFailure", true)
            }
            assertTrue(runCatching { http.exchange(post) }.isFailure)
            assertEquals(0, server.requestCount)
            val retry = buildJsonObject {
                put("url", url)
                put("retryOnConnectionFailure", true)
            }
            assertEquals("second route", http.exchange(retry).string("content"))
            server.enqueue(MockResponse().setResponseCode(204))
            val head = JsonObject(retry + args("method" to "HEAD"))
            assertEquals(204, http.exchange(head).int("statusCode"))
            assertEquals(5, dnsQueries.get())
            assertEquals(2, server.requestCount)
            assertEquals("GET", requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)).method)
            assertEquals("HEAD", requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)).method)
        }
    }

    @Test fun connectionRetryHasOneSlotAndRechecksTheOriginalLease() = runBlocking {
        localServer { server, _, _ ->
            val first = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2))
            val second = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 3))
            val listening = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
            val request = buildJsonObject {
                put("url", "http://fixture.invalid:${server.port}/")
                put("retryOnConnectionFailure", true)
            }
            val dnsQueries = AtomicInteger()
            val limited = ToolPkgHttp(
                SkillBridgeHttpClient(
                    dns = Dns {
                        dnsQueries.incrementAndGet()
                        listOf(first, second, listening)
                    },
                    addressAllowed = { it.isLoopbackAddress },
                ),
            )
            assertTrue(runCatching { limited.exchange(request) }.exceptionOrNull() is java.net.ConnectException)
            assertEquals(1, dnsQueries.get())

            val checks = AtomicInteger()
            val revoked = ToolPkgHttp(
                SkillBridgeHttpClient(
                    dns = Dns {
                        dnsQueries.incrementAndGet()
                        listOf(first, listening)
                    },
                    addressAllowed = { it.isLoopbackAddress },
                ),
                checkLease = {
                    check(checks.incrementAndGet() < 3) { "Fixture grant revoked" }
                },
            )
            assertEquals("Fixture grant revoked", runCatching { revoked.exchange(request) }.exceptionOrNull()?.message)
            assertEquals(3, checks.get())
            assertEquals(2, dnsQueries.get())
            assertEquals(0, server.requestCount)

            server.enqueue(MockResponse().setResponseCode(302).addHeader("Location", "/next"))
            server.enqueue(MockResponse().setBody("unexpected second retry"))
            val redirect = ToolPkgHttp(
                SkillBridgeHttpClient(
                    dns = Dns {
                        dnsQueries.incrementAndGet()
                        listOf(first, listening)
                    },
                    addressAllowed = { it.isLoopbackAddress },
                ),
            )
            assertTrue(runCatching { redirect.exchange(request) }.exceptionOrNull() is java.net.ConnectException)
            assertEquals(4, dnsQueries.get())
            assertEquals(1, server.requestCount)
            assertEquals("/", requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)).path)
        }
    }

    @Test fun multipartReadsOnlyPrivateBytesAndSendsOneBinaryPart() = runBlocking {
        localServer { server, url, http ->
            val files = ToolPkgFiles(root.newFolder())
            val raw = byteArrayOf(0, -1, -128, 10, 42)
            raw.inputStream().use { files.importTransfer("/temp/local.bin", it, 10) {} }
            val upload = buildJsonObject {
                put("url", url)
                put("form_data", args("label" to "fixture"))
                put(
                    "files",
                    JsonArray(
                        listOf(
                            args(
                                "file_path" to "/temp/local.bin",
                                "field_name" to "payload",
                                "file_name" to "binary.bin",
                                "content_type" to "application/octet-stream",
                            ),
                        ),
                    ),
                )
            }
            server.enqueue(MockResponse().setBody("received"))
            val response = http.exchange(ToolPkgFileTransfers.multipart(upload, files) {})
            assertEquals("received", response.string("content"))
            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("POST", request.method)
            assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data; boundary="))
            val body = request.body.readByteArray()
            assertTrue(body.toString(Charsets.ISO_8859_1).contains("filename=\"binary.bin\""))
            assertTrue(body.asList().windowed(raw.size).any { it == raw.asList() })
            val outside = JsonObject(upload + ("files" to JsonArray(listOf(args("file_path" to "/outside.bin", "field_name" to "x")))))
            assertTrue(runCatching { ToolPkgFileTransfers.multipart(outside, files) {} }.isFailure)
            assertEquals(1, server.requestCount)
        }
    }

    @Test fun downloadAboveRpcLimitCommitsAndFailedOrCancelledDownloadKeepsDestination() = runBlocking {
        localServer { server, url, http ->
            val cache = root.newFolder()
            val files = ToolPkgFiles(root.newFolder())
            val destination = "/downloads/blob"
            val raw = ByteArray(1_050_000) { index -> (index % 251).toByte() }
            suspend fun fetch(): JsonObject = ToolPkgFileTransfers.download(cache, http, args("url" to url), destination) { stage ->
                stage.inputStream().use { files.importTransfer(destination, it, ToolPkgFiles.MAX_TRANSFER_BYTES) {} }
            }
            server.enqueue(MockResponse().setBody(Buffer().write(raw)))
            assertEquals(1_050_000, fetch().int("size"))
            val exported = root.newFile()
            files.copyForHandoff(destination, exported) {}
            assertArrayEquals(raw, exported.readBytes())
            server.enqueue(MockResponse().setResponseCode(404).setBody("missing"))
            assertTrue(runCatching { fetch() }.isFailure)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val stalled = async { fetch() }
            repeat(
                3,
            ) {
                assertNotNull(
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { server.takeRequest(2, TimeUnit.SECONDS) },
                )
            }
            stalled.cancel()
            withTimeout(3_000) { stalled.join() }
            assertTrue(stalled.isCancelled)
            assertTrue(cache.listFiles().orEmpty().isEmpty())
            files.copyForHandoff(destination, exported) {}
            assertArrayEquals(raw, exported.readBytes())
        }
    }

    @Test fun streamedResponseStopsBeforePublishingBytesAboveTheBodyLimit() = runBlocking {
        localServer { server, url, http ->
            val limit = 1024 * 1024
            server.enqueue(MockResponse().setBody(Buffer().write(ByteArray(limit + 64))))
            var received = 0
            var started = 0
            val failure = runCatching {
                http.exchange(args("url" to url)) { event ->
                    when (event.string("type")) {
                        "response_started" -> started++
                        "chunk" -> received = requireNotNull(event.int("receivedBytes"))
                    }
                }
            }
            assertEquals(1, started)
            assertTrue(received in 1..limit)
            assertEquals("Payload too large", failure.exceptionOrNull()?.message)
        }
    }

    @Test fun visitKeysAreOneBasedAndScopedToRevisionPackageAndSource() {
        var time = 0L
        val visits = ToolPkgVisits { time }
        val owner = ToolPkgVisits.Owner("pkg", "signed", "view:one", 2, 3)
        val page = buildJsonObject {
            put("statusCode", 200)
            put("url", "http://fixture.invalid/a/")
            put(
                "content",
                "<title>Fixture</title><main>body<script>skip()</script><a href='../next'>Next</a><a href='javascript:skip()'>bad</a><img src='p.png'></main>",
            )
        }
        val value = visits.parse(owner, page, buildJsonObject { put("include_image_links", true) })
        assertEquals("Fixture", value.string("title"))
        assertFalse(value.string("content").orEmpty().contains("skip()"))
        assertEquals(1, (value["links"] as? JsonArray)?.size)
        val key = value.string("visitKey")
        val link = buildJsonObject {
            put("visit_key", key)
            put("link_number", 1)
        }
        val image = buildJsonObject {
            put("visit_key", key)
            put("image_number", 1)
        }
        assertEquals("http://fixture.invalid/next", visits.resolve(owner, link, false))
        assertEquals("http://fixture.invalid/a/p.png", visits.resolve(owner, image, true))
        for (other in listOf(
            owner.copy(pkg = "other"),
            owner.copy(identity = "other"),
            owner.copy(source = "view:two"),
            owner.copy(revision = 3),
            owner.copy(permissionRevision = 4),
        )) {
            assertTrue(runCatching { visits.resolve(other, link, false) }.isFailure)
        }
        time = 301_000
        assertTrue(runCatching { visits.resolve(owner, link, false) }.isFailure)
    }

    @Test fun contextualRankingUsesBoundedPrivateFilesAndReturnsWholeLineContext() {
        val files = ToolPkgFiles(root.root)
        fun write(name: String, text: String) = text.byteInputStream().use { files.importTransfer("/config/$name", it, 200) {} }
        write("a.md", "apple\nnoise")
        write("b.md", "before\napple and pear\nafter")
        val search = buildJsonObject {
            put("op", "grepContext")
            put("path", "/config")
            put("pattern", "apple pear")
            put(
                "options",
                buildJsonObject {
                    put("file_pattern", "*.md")
                    put("max_results", 1)
                },
            )
        }
        val result = files.operate(search, setOf("resource.read"))
        assertEquals(1, result.int("totalMatches"))
        assertEquals(2, result.int("filesSearched"))
        val match = (result["matches"] as? JsonArray)?.single()?.jsonObject
        assertEquals("config/b.md", match?.string("filePath"))
        val line = (match?.get("lineMatches") as? JsonArray)?.single()?.jsonObject
        assertEquals(2, line?.int("lineNumber"))
        assertEquals("before\napple and pear\nafter", line?.string("matchContext"))
        assertTrue(runCatching { files.operate(search, setOf("resource.write")) }.isFailure)
    }

    @Test fun browserSeparatesTabsAndEditsOnlySanitizedFormCopies() {
        val browser = ToolPkgBrowser()
        val owner = ToolPkgVisits.Owner("pkg", "signed", "view:one", 1, 1)
        val other = owner.copy(source = "view:two")
        fun page(name: String) = browser.navigatePage(
            "toolpkg:$name",
            """<title>$name</title><form action="https://invalid.test"><input id="entry" onclick="bad()"><input type="password" value="hidden"><input id="done" type="checkbox"><select id="choice"><option value="a">A</option><option value="b">B</option></select></form><script>bad()</script>""",
        )
        browser.apply(owner, args("op" to "start"), page("first"))
        val initial = requireNotNull(browser.preview.value)
        assertFalse(initial.html.contains("onclick"))
        assertFalse(initial.html.contains("password"))
        assertFalse(initial.html.contains("invalid.test"))
        assertTrue(runCatching { browser.apply(other, args("op" to "snapshot")) }.isFailure)
        browser.apply(owner, args("op" to "type", "selector" to "#entry", "text" to "a < b"))
        browser.apply(owner, args("op" to "click", "selector" to "#done"))
        val updated = Jsoup.parse(requireNotNull(browser.preview.value).html)
        assertEquals("a < b", updated.selectFirst("#entry")?.attr("value"))
        assertTrue(updated.selectFirst("#done")?.hasAttr("checked") == true)
        browser.apply(owner, args("op" to "navigate"), page("second"))
        browser.apply(owner, args("op" to "back"))
        assertEquals("first", browser.preview.value?.title)
        assertTrue(browser.preview.value?.canForward == true)
        browser.apply(owner, args("op" to "forward"))
        assertEquals("second", browser.preview.value?.title)
        browser.apply(owner, args("op" to "start"), page("third"))
        assertEquals(2, browser.preview.value?.tabs)
        browser.apply(owner, args("op" to "closeAll"))
        assertEquals(null, browser.preview.value)
    }

    private fun args(vararg fields: Pair<String, String>) = buildJsonObject { fields.forEach { (key, value) -> put(key, value) } }

    private suspend fun localServer(test: suspend (MockWebServer, String, ToolPkgHttp) -> Unit) {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val http = ToolPkgHttp(SkillBridgeHttpClient(addressAllowed = { it.isLoopbackAddress }))
            test(server, "http://127.0.0.1:${server.port}/fixture", http)
        }
    }
}
