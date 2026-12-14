package io.zer0.muse.data

import android.content.Context
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatCompletion
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.Model
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UtilityPurpose
import io.zer0.ai.core.UtilityRequestOrigin
import io.zer0.ai.core.UtilityTrigger
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class MemoryLlmClientImplTest {

    @Test
    fun retriesTransientBatchTransportFailureWithoutChangingTheRequest() = runTest {
        val model = Model(id = "utility-fixture", providerId = "fixture-provider")
        val chat = mockk<ChatService>()
        val settings = mockk<SettingsRepository>()
        every { settings.getLanguageSync() } returns "en"
        val response = """[{"id":1,"relation":"none"},{"id":2,"relation":"causes"}]"""
        coEvery {
            chat.completeText(
                messages = any(), model = model, temperature = 0.2f, maxTokens = 64,
                reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY,
                utilityPurpose = UtilityPurpose.MEMORY,
            )
        } throws IOException("fixture connection reset")
        coEvery {
            chat.completeText(
                messages = any(), model = model, temperature = 0.2f, maxTokens = 64,
                reasoningLevel = ReasoningLevel.OFF, mode = ChatRequestMode.UTILITY,
                utilityPurpose = UtilityPurpose.MEMORY, utilityTrigger = UtilityTrigger.TRANSPORT_RETRY,
            )
        } returns ChatCompletion(response)
        val client = MemoryLlmClientImpl(chat, settings, mockk<Context>())
        val actual = withContext(UtilityRequestOrigin(UtilityPurpose.MEMORY_EDGE, UtilityTrigger.EDGE_BATCH)) {
            client.callText("Return a JSON array", "fixture pair data", model, temperature = 0.2f, maxTokens = 64)
        }
        assertEquals(response, actual)
        coVerify(exactly = 1) {
            chat.completeText(
                messages = any(),
                model = model,
                temperature = 0.2f,
                maxTokens = 64,
                reasoningLevel = ReasoningLevel.OFF,
                mode = ChatRequestMode.UTILITY,
                utilityPurpose = UtilityPurpose.MEMORY,
                utilityTrigger = UtilityTrigger.TRANSPORT_RETRY,
            )
        }
    }

    @Test
    fun `visible text always wins over reasoning`() {
        val raw = resolveMemoryLlmRawText(
            systemPrompt = "输出合并后的列表",
            text = "用户的名字是子奇",
            reasoningContent = "我们需要 answer in Chinese",
        )
        assertEquals("用户的名字是子奇", raw)
    }

    @Test
    fun `reasoning only rejected when prompt does not require JSON`() {
        val raw = resolveMemoryLlmRawText(
            systemPrompt = "输出合并后的列表,不要使用 Markdown 标题",
            text = "",
            reasoningContent = "我们需要 answer in Chinese. Need merge facts.",
        )
        assertNull(raw)
    }

    @Test
    fun `reasoning only rejected when JSON prompt has no JSON payload`() {
        val raw = resolveMemoryLlmRawText(
            systemPrompt = "只输出 JSON 数组",
            text = "",
            reasoningContent = "我们需要 answer in Chinese. Need merge facts.",
        )
        assertNull(raw)
    }

    @Test
    fun `reasoning accepted when JSON prompt contains JSON payload`() {
        val reasoning = """[
          {"fact": "用户的名字是子奇", "tags": ["子奇"], "importance": 2}
        ]"""
        val raw = resolveMemoryLlmRawText(
            systemPrompt = "只输出 JSON 数组",
            text = "",
            reasoningContent = reasoning,
        )
        assertEquals(reasoning.trim(), raw)
    }

    @Test
    fun `both text and reasoning blank rejected`() {
        val raw = resolveMemoryLlmRawText(
            systemPrompt = "只输出 JSON 数组",
            text = "",
            reasoningContent = null,
        )
        assertNull(raw)
    }

    @Test
    fun `english structured prompt also recognizes JSON reasoning`() {
        val reasoning = """[{"fact": "name is ZiQi"}]"""
        val raw = resolveMemoryLlmRawText(
            systemPrompt = "Output Format\nOutput a strict JSON array only",
            text = "",
            reasoningContent = reasoning,
        )
        assertEquals(reasoning, raw)
    }
}
