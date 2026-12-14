package io.zer0.muse.channel

import io.zer0.common.AppJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelManualMediaProtocolTest {
    @Test
    fun `Telegram attachments preserve destination thread and require the original message`() {
        val reply = ManualMediaDestination("-100123#topic:7", "201", "action")
        val form = telegramMediaAddress(reply.target, reply).build()
        assertEquals(
            listOf("-100123", "7", """{"message_id":201}"""),
            form.parts.map { part ->
                Buffer().use { buffer ->
                    part.body.writeTo(buffer)
                    buffer.readUtf8()
                }
            },
        )
        assertTrue(runCatching { telegramMediaAddress("-100123#topic:8", reply) }.isFailure)
        assertTrue(
            runCatching {
                telegramMediaAddress(reply.target, ManualMediaDestination(reply.target, "not-a-message", "action"))
            }.isFailure,
        )
    }

    @Test
    fun `Feishu images files and videos use the reply API with a stable uuid`() {
        val reply = ManualMediaDestination("oc_room#topic:om_root", "om_source", "fixed-id")
        for ((kind, type) in listOf(MediaKind.IMAGE to "image", MediaKind.DOCUMENT to "file", MediaKind.VIDEO to "media")) {
            val request = feishuMediaDeliveryRequest("http://127.0.0.1", "synthetic", reply.target, kind, "uploaded", reply)
            assertEquals("/open-apis/im/v1/messages/om_source/reply", request.url.encodedPath)
            val body = Buffer()
            requireNotNull(request.body).writeTo(body)
            val payload = AppJson.parseToJsonElement(body.readUtf8()).jsonObject
            assertEquals("fixed-id", payload["uuid"]?.jsonPrimitive?.content)
            assertEquals("true", payload["reply_in_thread"]?.jsonPrimitive?.content)
            assertEquals(type, payload["msg_type"]?.jsonPrimitive?.content)
            assertFalse("receive_id" in payload)
            val content = AppJson.parseToJsonElement(requireNotNull(payload["content"]).jsonPrimitive.content).jsonObject
            val key = if (kind == MediaKind.IMAGE) "image_key" else "file_key"
            assertEquals("uploaded", content[key]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun `ClawBot image video and document use distinct native fields`() {
        val image = weClawOutgoingMediaItem(MediaKind.IMAGE, "fixture.png", 30, 32, "synthetic", "abcdef")
        val video = weClawOutgoingMediaItem(MediaKind.VIDEO, "fixture.mp4", 30, 32, "synthetic", "abcdef")
        val file = weClawOutgoingMediaItem(MediaKind.DOCUMENT, "fixture.txt", 30, 32, "synthetic", "abcdef")
        assertEquals("2", image["type"]?.jsonPrimitive?.content)
        assertEquals("32", image["image_item"]?.jsonObject?.get("mid_size")?.jsonPrimitive?.content)
        assertEquals("5", video["type"]?.jsonPrimitive?.content)
        assertEquals("32", video["video_item"]?.jsonObject?.get("video_size")?.jsonPrimitive?.content)
        assertEquals("4", file["type"]?.jsonPrimitive?.content)
        assertEquals("fixture.txt", file["file_item"]?.jsonObject?.get("file_name")?.jsonPrimitive?.content)
        assertEquals("30", file["file_item"]?.jsonObject?.get("len")?.jsonPrimitive?.content)
    }

    @Test
    fun `unknown HTTP acknowledgement is not automatically replayed and rate limit stays explicit`() {
        MockWebServer().use { server ->
            val request = Request.Builder().url(server.url("/deliver")).post("synthetic".toRequestBody()).build()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", server.url("/second")))
            assertTrue(runCatching { MediaHttp.deliver(request) }.exceptionOrNull() is ChannelDeliveryUnconfirmed)
            assertEquals(1, server.requestCount)
            server.enqueue(MockResponse().setBody("not a receipt"))
            assertTrue(runCatching { MediaHttp.deliver(request) }.exceptionOrNull() is ChannelDeliveryUnconfirmed)
            server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", "7"))
            val throttled = runCatching { MediaHttp.deliver(request) }.exceptionOrNull() as? ChannelHttpFailure
            assertEquals(429, throttled?.status)
            assertEquals(7_000L, throttled?.retryAfterMillis)
            assertEquals(3, server.requestCount)
        }
    }
}
