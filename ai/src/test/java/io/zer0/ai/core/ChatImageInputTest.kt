package io.zer0.ai.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatImageInputTest {
    private val visionModel = Model(id = "vision", providerId = "test", supportsVision = true)
    private val protocol = ProviderType.OPENAI_RESPONSES

    @Test
    fun keepsSupportedImagesInOrderWithoutChangingOriginalMessages() {
        val wrapped = "data:image/png;base64," + PNG.chunked(12).joinToString("\r\n")
        val images = listOf(wrapped, "file:///missing", PNG, PNG, PNG, "broken", PNG, PNG)
        val user = UIMessage(role = MessageRole.USER, content = "Compare these", imageBase64List = images)
        val prepared = prepareChatImageInput(listOf(user), visionModel, protocol)
        val omitted = mutableListOf<Int>()

        prepared.notifyAfterFitting(prepared.messages, ChatImageInputObserver({ omitted.add(it) }, { "unavailable" }))

        assertEquals(listOf(2), omitted)
        assertEquals(List(6) { PNG }, prepared.messages.single().imageBase64List)
        assertEquals("Compare these", prepared.messages.single().content)
        assertEquals(images, user.imageBase64List)
    }

    @Test
    fun historicallyUnavailableImageOnlyTurnsAreSkippedAndTextRemains() {
        val old = UIMessage(role = MessageRole.USER, content = "", imageBase64List = listOf(PNG))
        val latest = UIMessage(role = MessageRole.USER, content = "Question", imageBase64List = listOf(PNG))
        val prepared = prepareChatImageInput(listOf(old, latest), visionModel.copy(supportsVision = false), protocol)
        val omitted = mutableListOf<Int>()

        prepared.notifyAfterFitting(prepared.messages, ChatImageInputObserver({ omitted.add(it) }, { "unavailable" }))

        assertEquals(listOf(1), omitted)
        assertEquals(listOf(latest.copy(imageBase64List = emptyList())), prepared.messages)
        assertEquals(listOf(PNG), old.imageBase64List)
    }

    @Test(expected = ChatImagesUnavailableException::class)
    fun entireCurrentImageOnlySendFailsEvenWithSyntheticPromptText() {
        val user = UIMessage(role = MessageRole.USER, content = "Synthetic input", imageBase64List = listOf("missing"))
        val prepared = prepareChatImageInput(listOf(user), visionModel, protocol)
        prepared.notifyAfterFitting(prepared.messages, ChatImageInputObserver({}, { "unavailable" }, userInputHasOtherContent = false))
    }

    @Test
    fun finalContextFitsAsManyImagesAsPossibleWithTheTextAndToolPair() {
        val user = UIMessage(role = MessageRole.USER, content = "Describe this", imageBase64List = List(6) { PNG })
        val call = UIMessage(role = MessageRole.ASSISTANT, content = "", toolCalls = listOf(ToolCall("id", "lookup", "{}")))
        val result = UIMessage(role = MessageRole.TOOL, content = "result", toolCallId = "id")
        val model = visionModel.copy(contextWindow = 2_500)
        val prepared = prepareChatImageInput(listOf(user, call, result), model, protocol)
        val fitted = ModelOutputPolicy.fitContext(prepared.messages, null, model, reserveTokens = 128, fitImages = true)
        val omitted = mutableListOf<Int>()

        prepared.notifyAfterFitting(fitted, ChatImageInputObserver({ omitted.add(it) }, { "unavailable" }))

        assertEquals(listOf(4), omitted)
        assertEquals(listOf(user.copy(imageBase64List = listOf(PNG, PNG)), call, result), fitted)
    }

    @Test
    fun decodingChecksMalformedDataAndTheEncodedByteBudget() {
        assertEquals(PNG, normalizeChatImage(PNG, PNG.length))
        assertNull(normalizeChatImage(PNG, PNG.length - 1))
        assertNull(normalizeChatImage(PNG.replaceRange(20, 21, "!"), PNG.length))
        assertNull(normalizeChatImage("UklGRiQAAABXQVZF", 100))
    }

    private companion object {
        const val PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+XnIoAAAAASUVORK5CYII="
    }
}
