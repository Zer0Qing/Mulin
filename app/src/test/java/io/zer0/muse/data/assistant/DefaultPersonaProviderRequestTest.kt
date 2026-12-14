package io.zer0.muse.data.assistant

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.muse.context.ContextBudget
import io.zer0.muse.context.ContextSection
import io.zer0.muse.data.agentbot.AgentCapabilityPromptBuilder
import io.zer0.muse.transformer.TemplateTransformer
import io.zer0.muse.transformer.TransformContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.concurrent.TimeUnit

class DefaultPersonaProviderRequestTest {
    @Test
    fun renderedPersonasSurviveSystemBudgetAndProviderSerialization() = runBlocking {
        MockWebServer().use { server ->
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            val model = Model(id = "fixture-model", providerId = "fixture")
            val config = ProviderConfig(
                id = "fixture",
                displayName = "Fixture",
                type = ProviderType.OPENAI,
                baseUrl = server.url("/v1").newBuilder().host("127.0.0.1").build().toString(),
                apiKey = "fixture",
                models = listOf(model),
                specific = ProviderSpecificConfig.OpenAI(),
            )
            val service = ChatService(object : ProviderConfigStore {
                override suspend fun get(): ProviderConfig = config
            })
            for (template in DefaultPersonaTemplate.entries) {
                val clamped = ContextBudget().clampText(ContextSection.SYSTEM_PROMPT, template.fallback)
                val ordinary = TemplateTransformer().transform(
                    listOf(UIMessage(role = MessageRole.SYSTEM, content = clamped)),
                    TransformContext(extras = mapOf("assistant_name" to "Fixture Assistant", "user_nickname" to "Fixture User")),
                ).single()
                val (agent, _) = AgentCapabilityPromptBuilder().buildSplit("Fixture Assistant", template.fallback, emptyList())
                val expectedPersona = template.fallback.replace("{{char}}", "Fixture Assistant")
                val agentSystem = UIMessage(role = MessageRole.SYSTEM, content = agent)
                for ((system, expected) in listOf(
                    ordinary to expectedPersona.replace("{{user_name}}", "Fixture User"),
                    agentSystem to expectedPersona.replace("{{user_name}}", "用户"),
                )) {
                    server.enqueue(
                        MockResponse()
                            .setHeader("Content-Type", "application/json")
                            .setBody("""{"choices":[{"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}"""),
                    )
                    service.completeText(
                        messages = listOf(system, UIMessage(role = MessageRole.USER, content = "Fixture question")),
                        model = model,
                        mode = ChatRequestMode.CHAT,
                        singleAttempt = true,
                    )
                    val request = checkNotNull(server.takeRequest(2, TimeUnit.SECONDS))
                    val body = AppJson.parseToJsonElement(request.body.readUtf8()).jsonObject
                    val serialized = body.getValue("messages").jsonArray
                    val prompt = serialized.first().jsonObject
                    assertEquals("system", prompt.getValue("role").jsonPrimitive.content)
                    assertTrue(prompt.getValue("content").jsonPrimitive.content.startsWith(expected))
                    assertEquals("fixture-model", body.getValue("model").jsonPrimitive.content)
                    assertEquals(2, serialized.size)
                    assertFalse("tools" in body)
                }
            }
            assertEquals(4, server.requestCount)
        }
    }
}
