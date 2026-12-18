package io.zer0.ai.openai

import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test

class OpenAIImageInputTest {
    private val config = ProviderConfig(
        id = "test", displayName = "test", type = ProviderType.OPENAI, baseUrl = "https://example.invalid/v1",
    )
    private val provider = OpenAIProvider(config)
    private val model = Model(id = "vision", providerId = config.id, supportsVision = true)
    private val image = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+XnIoAAAAASUVORK5CYII="

    @Test
    fun responsesWireSendsAllImagesAndOmitsEmptyText() {
        val images = List(7) { image }
        val user = UIMessage(role = MessageRole.USER, content = "", imageBase64List = images)
        val previousOutput = user.copy(role = MessageRole.ASSISTANT)
        val payload = provider.buildResponsesRequestPayload(ChatRequest(listOf(previousOutput, user), model), stream = true)
        val parts = payload.getValue("input").jsonArray.single().jsonObject.getValue("content").jsonArray

        assertEquals(List(7) { "input_image" }, parts.map { it.jsonObject.getValue("type").jsonPrimitive.content })
        assertEquals(List(7) { "auto" }, parts.map { it.jsonObject.getValue("detail").jsonPrimitive.content })
    }

    @Test
    fun completionsWirePreservesAllImagesAndText() {
        val large = image.dropLast(1) + "A".repeat(2 * 1024 * 1024)
        val user = UIMessage(role = MessageRole.USER, content = "看这些图片", imageBase64List = listOf(large) + List(5) { image })
        val payload = AppJson.parseToJsonElement(provider.buildRequestBody(ChatRequest(listOf(user), model))).jsonObject
        val parts = payload.getValue("messages").jsonArray.single().jsonObject.getValue("content").jsonArray

        assertEquals("看这些图片", parts.first().jsonObject.getValue("text").jsonPrimitive.content)
        assertEquals(List(6) { "image_url" }, parts.drop(1).map { it.jsonObject.getValue("type").jsonPrimitive.content })
        val actual = parts[1].jsonObject.getValue("image_url").jsonObject.getValue("url").jsonPrimitive.content
        assertEquals("data:image/png;base64," + large, actual)
    }

    @Test
    fun streamedBodyUsesTheSameJsonAndUtf8ContentLength() {
        val user = UIMessage(role = MessageRole.USER, content = "看这些图片\n🙂", imageBase64List = listOf(image))
        val payload = provider.buildResponsesRequestPayload(ChatRequest(listOf(user), model), stream = false)
        val streamingBody = responsesHttpBody(payload, hasInlineImages = true)
        val sink = Buffer()

        streamingBody.writeTo(sink)

        assertEquals(sink.size, streamingBody.contentLength())
        assertEquals(payload, AppJson.parseToJsonElement(sink.readUtf8()))
    }
}
