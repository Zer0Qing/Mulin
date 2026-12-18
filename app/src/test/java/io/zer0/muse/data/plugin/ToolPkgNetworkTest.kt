package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.muse.tools.script.SkillBridgeHttpClient
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ToolPkgNetworkTest {
    @Test fun scopedHttpRetainsBodyStatusAndValidatesRedirects() {
        val server = MockWebServer()
        server.start(java.net.InetAddress.getByName("127.0.0.1"), 0)
        try {
            val direct = ToolPkgHttp(SkillBridgeHttpClient(addressAllowed = { true }))
            val url = server.url("/sample").newBuilder().host("127.0.0.1").build().toString()
            val args = AppJson.parseToJsonElement(
                """{"url":"$url","method":"PUT","body":"你好","headers":{"X-Example":"yes"}}""",
            ).jsonObject
            server.enqueue(MockResponse().setResponseCode(201).setHeader("X-Sample", "demo").setBody("响应"))
            val response = direct.execute(args)
            val sent = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            assertEquals("PUT", sent.method)
            assertEquals("yes", sent.getHeader("X-Example"))
            assertEquals("你好", sent.body.readUtf8())
            assertEquals("响应", response.string("content"))
            assertEquals("demo", response.getValue("headers").jsonObject.string("X-Sample"))
            assertEquals(201, response.int("statusCode"))
            val read = AppJson.parseToJsonElement("""{"url":"$url"}""").jsonObject
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/page"))
            server.enqueue(MockResponse().setBody("ok"))
            assertEquals("ok", direct.execute(read).string("content"))
            assertEquals(3, server.requestCount)
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/other").newBuilder().port(8081).build()))
            assertTrue(
                runCatching {
                    direct.execute(AppJson.parseToJsonElement("""{"url":"$url","headers":{"X-Sample":"test"}}""").jsonObject)
                }.isFailure,
            )
            assertTrue(runCatching { ToolPkgHttp().execute(read) }.isFailure)
            assertTrue(
                runCatching { direct.execute(AppJson.parseToJsonElement("""{"url":"$url","ignore_ssl":true}""").jsonObject) }.isFailure,
            )
            assertEquals(4, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test fun messageProcessingRespectsBlockAndRejectsEmptyReplacement() {
        val first = ToolPkgEvents.Input("draft")
        val replaced = ToolPkgEvents.reduce(first, JsonPrimitive("edited"))
        assertEquals("edited", replaced.text)
        assertFalse(replaced.blocked)
        assertTrue(ToolPkgEvents.reduce(first, JsonPrimitive(" ")).blocked)
        assertTrue(ToolPkgEvents.reduce(first, AppJson.parseToJsonElement("""{"action":"block","message":"busy"}""")).blocked)
        assertEquals(first, ToolPkgEvents.reduce(first, AppJson.parseToJsonElement("""{"matched":false,"text":"ignored"}""")))
    }
}
