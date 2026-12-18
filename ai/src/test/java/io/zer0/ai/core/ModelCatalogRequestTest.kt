package io.zer0.ai.core

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.registry.CapabilitySupport
import io.zer0.ai.registry.ModelCapabilityQuery
import io.zer0.ai.registry.ModelRegistry
import io.zer0.common.AppJson
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class ModelCatalogRequestTest {
    @After
    fun clearRegistry() = ModelRegistry.installCatalog(ModelCatalog())

    @Test
    fun exactWireIdWinsAndNewCatalogControlsTheNextRequest() = runBlocking {
        MockWebServer().use { server ->
            val stale = Model(
                id = "opencode-go/same",
                providerId = "preset_opencode",
                maxOutputTokens = 1024,
                abilities = setOf(ModelAbility.REASONING, ModelAbility.TOOL),
            )
            val config = ProviderConfig(
                id = stale.providerId,
                displayName = "Test",
                specId = "opencode",
                baseUrl = server.url("/v1").toString(),
                apiKey = "fixture",
                models = listOf(stale),
                specific = ProviderSpecificConfig.OpenAI(stripModelPrefix = "opencode-go/"),
            )
            val chat = ChatService(object : ProviderConfigStore {
                override suspend fun get() = config
                override suspend fun getAllProviders() = listOf(config)
            })
            fun install(row: ModelCatalogEntry) {
                ModelRegistry.installCatalog(
                    ModelCatalog(
                        providers = mapOf(
                            "opencode-go" to mapOf(
                                "same" to row,
                                "opencode-go/same" to ModelCatalogEntry(maxOutput = 999, toolUse = ToolUseSpec(true)),
                            ),
                            "siliconflow" to mapOf("same" to ModelCatalogEntry(image = true, toolUse = ToolUseSpec(true))),
                        ),
                    ),
                )
            }
            suspend fun send() {
                server.enqueue(
                    MockResponse().setHeader("Content-Type", "application/json").setBody(
                        """{"id":"catalog","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}""",
                    ),
                )
                chat.completeText(
                    listOf(UIMessage(role = MessageRole.USER, content = "Hi")),
                    stale,
                    tools = listOf(ToolDefinition("fixture", "Fixture", """{"type":"object"}""")),
                )
            }
            fun body() = AppJson.parseToJsonElement(
                checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8(),
            ).jsonObject

            install(ModelCatalogEntry(context = 16000, maxOutput = 256, toolUse = ToolUseSpec(false)))
            send()
            val first = body()
            assertEquals("same", first.getValue("model").jsonPrimitive.content)
            assertEquals("256", first.getValue("max_tokens").jsonPrimitive.content)
            assertFalse("tools" in first)

            install(ModelCatalogEntry(context = 32000, toolUse = ToolUseSpec(true)))
            send()
            val next = body()
            assertFalse("max_tokens" in next)
            assertTrue("tools" in next)
            assertEquals(CapabilitySupport.UNKNOWN, ModelCapabilityQuery.snapshot("same", providerId = "opencode-go").visionInput)
            assertEquals(CapabilitySupport.SUPPORTED, ModelCapabilityQuery.snapshot("same", providerId = "siliconflow").visionInput)

            install(ModelCatalogEntry(availability = "retired"))
            val retired = runCatching { send() }.exceptionOrNull()
            assertTrue(retired is IllegalStateException)
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun explicitAliasIsScopedAndModalityDirectionAndLimitsArePreserved() {
        val entry = ModelCatalogEntry(
            aliases = setOf("alias"),
            context = 8000,
            maxInput = 2000,
            image = false,
            audio = true,
            video = true,
            inputModalities = setOf("text", "image"),
            outputModalities = setOf("text"),
        )
        ModelRegistry.installCatalog(ModelCatalog(providers = mapOf("factory" to mapOf("exact" to entry))))
        val model = ModelRegistry.enhanceModel(Model(id = "alias", providerId = "factory", supportsVideo = true))
        assertEquals(2000, model.maxInputTokens)
        assertEquals(setOf("text", "audio", "video"), model.inputModalities)
        assertFalse(model.supportsVisionInput())
        assertFalse(model.supportsVideoOutput())
        assertEquals(null, ModelRegistry.catalogEntryOf("alias", "unrelated"))
        val input = listOf(UIMessage(role = MessageRole.USER, content = "x".repeat(9000)))
        assertTrue(runCatching { ModelOutputPolicy.fitContext(input, null, model, 0) }.exceptionOrNull() is ModelInputBudgetException)
    }
}
