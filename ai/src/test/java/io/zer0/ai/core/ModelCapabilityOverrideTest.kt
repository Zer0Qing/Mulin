package io.zer0.ai.core

import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.registry.CapabilitySupport
import io.zer0.ai.registry.ModelCapabilityQuery
import io.zer0.ai.registry.ModelRegistry
import io.zer0.ai.shouldSendTools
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

class ModelCapabilityOverrideTest {

    @After
    fun clearCatalog() = ModelRegistry.installCatalog(ModelCatalog())

    private val sampleTools = listOf(
        ToolDefinition(
            name = "echo",
            description = "Echo text",
            parametersJsonSchema = """{"type":"object","properties":{}}""",
        ),
    )

    @Test
    fun missingToolUseInCatalogRemainsUnknownAndDoesNotSilentlyDisableDeepSeekChat() {
        ModelRegistry.installCatalog(
            ModelCatalog(
                providers = mapOf(
                    "deepseek" to mapOf(
                        "deepseek-chat" to ModelCatalogEntry(
                            name = "DeepSeek Chat",
                            context = 64_000,
                            maxOutput = 8_192,
                            reasoning = false,
                        ),
                    ),
                ),
            ),
        )
        val config = ProviderConfig(
            id = "preset_deepseek",
            displayName = "DeepSeek",
            specId = "deepseek",
            baseUrl = "https://api.deepseek.com/v1",
            apiKey = "fixture",
        )
        val projected = ModelRegistry.enhanceForProvider(
            Model(id = "deepseek-chat", providerId = config.id),
            config,
        )

        assertEquals(CapabilitySupport.UNKNOWN, projected.catalogCapability(ModelEditField.TOOLS))
        assertEquals(CapabilitySupport.UNKNOWN, projected.effectiveCapability(ModelEditField.TOOLS))
        assertEquals(CapabilitySupport.UNKNOWN, ModelCapabilityQuery.snapshot(projected).toolCalling)
        assertTrue(projected.allowsToolCalling(protocolDefault = true))
        assertTrue(shouldSendTools(projected, config, sampleTools))
    }

    @Test
    fun explicitUserOverridesControlRealRequestToolsAndReasoning() = runBlocking {
        MockWebServer().use { server ->
            ModelRegistry.installCatalog(
                ModelCatalog(
                    providers = mapOf(
                        "openai" to mapOf(
                            "gpt-4o" to ModelCatalogEntry(
                                name = "GPT-4o",
                                context = 128_000,
                                reasoning = false,
                                toolUse = ToolUseSpec(supportsTools = true),
                            ),
                        ),
                    ),
                ),
            )
            val baseConfig = ProviderConfig(
                id = "preset_openai",
                displayName = "OpenAI",
                specId = "openai",
                baseUrl = server.url("/v1").toString(),
                apiKey = "fixture",
            )
            val projected = ModelRegistry.enhanceForProvider(
                Model(id = "gpt-4o", providerId = baseConfig.id),
                baseConfig,
            )
            val edited = projected.withCapabilityEdits(
                tools = ModelCapabilityOverride.DISABLED,
                reasoning = ModelCapabilityOverride.ENABLED,
            )
            val persisted = edited.forPersistence()
            val reloaded = ModelRegistry.enhanceForProvider(persisted, baseConfig)

            assertEquals(CapabilitySupport.UNSUPPORTED, reloaded.effectiveCapability(ModelEditField.TOOLS))
            assertEquals(CapabilitySupport.SUPPORTED, reloaded.effectiveCapability(ModelEditField.REASONING))
            assertFalse(reloaded.allowsToolCalling(protocolDefault = true))
            assertEquals(ReasoningControl.EFFORT, baseConfig.reasoningControl(reloaded))

            val configWithModel = baseConfig.copy(models = listOf(reloaded))
            val chat = ChatService(object : ProviderConfigStore {
                override suspend fun get() = configWithModel
                override suspend fun getAllProviders() = listOf(configWithModel)
            })
            server.enqueue(
                MockResponse().setHeader("Content-Type", "application/json").setBody(
                    """{"id":"r1","choices":[{"index":0,"message":{"role":"assistant","content":"ok"},"finish_reason":"stop"}]}""",
                ),
            )
            chat.completeText(
                messages = listOf(UIMessage(role = MessageRole.USER, content = "Hi")),
                model = reloaded,
                tools = sampleTools,
                reasoningLevel = ReasoningLevel.HIGH,
                mode = ChatRequestMode.CHAT,
            )
            val body = AppJson.parseToJsonElement(
                checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)).body.readUtf8(),
            ).jsonObject
            assertFalse("tools" in body)
            assertEquals("high", body.getValue("reasoning_effort").jsonPrimitive.content)
        }
    }

    @Test
    fun legacyUserEditedModelWithoutEditedFieldsDoesNotFreezeUntouchedFieldsOnResave() {
        ModelRegistry.installCatalog(
            ModelCatalog(
                providers = mapOf(
                    "openai" to mapOf(
                        "gpt-4o" to ModelCatalogEntry(
                            name = "GPT-4o",
                            context = 128_000,
                            maxOutput = 16_384,
                            image = true,
                            reasoning = false,
                            toolUse = ToolUseSpec(supportsTools = true),
                        ),
                    ),
                ),
            ),
        )
        val config = ProviderConfig(
            id = "preset_openai",
            displayName = "OpenAI",
            specId = "openai",
            baseUrl = "https://api.openai.com/v1",
        )
        val legacy = Model(
            id = "gpt-4o",
            providerId = config.id,
            abilities = setOf(ModelAbility.TOOL),
            supportsVision = true,
            inputModalities = setOf("text", "image"),
            contextWindow = 128_000,
            maxOutputTokens = 16_384,
            userEdited = true,
            editedFields = null,
        )
        val projected = ModelRegistry.enhanceForProvider(legacy, config)
        val resaved = projected.withCapabilityEdits(
            reasoning = ModelCapabilityOverride.ENABLED,
        ).forPersistence()

        assertEquals(setOf(ModelEditField.REASONING), resaved.editedFields)
        assertTrue(resaved.userEdited)

        ModelRegistry.installCatalog(
            ModelCatalog(
                providers = mapOf(
                    "openai" to mapOf(
                        "gpt-4o" to ModelCatalogEntry(
                            name = "GPT-4o",
                            context = 256_000,
                            maxOutput = 32_768,
                            image = false,
                            reasoning = false,
                            toolUse = ToolUseSpec(supportsTools = false),
                        ),
                    ),
                ),
            ),
        )
        val refreshed = ModelRegistry.enhanceForProvider(resaved, config)
        assertEquals(CapabilitySupport.SUPPORTED, refreshed.effectiveCapability(ModelEditField.REASONING))
        assertEquals(256_000, refreshed.contextWindow)
        assertEquals(32_768, refreshed.maxOutputTokens)
        assertEquals(CapabilitySupport.UNSUPPORTED, refreshed.effectiveCapability(ModelEditField.VISION))
        assertEquals(CapabilitySupport.UNSUPPORTED, refreshed.effectiveCapability(ModelEditField.TOOLS))
    }

    @Test
    fun clearingUserOverrideAllowsSubsequentCloudRefreshToTakeEffect() {
        ModelRegistry.installCatalog(
            ModelCatalog(
                providers = mapOf(
                    "openai" to mapOf(
                        "gpt-4o" to ModelCatalogEntry(
                            context = 128_000,
                            reasoning = false,
                            toolUse = ToolUseSpec(supportsTools = true),
                        ),
                    ),
                ),
            ),
        )
        val config = ProviderConfig(
            id = "preset_openai",
            displayName = "OpenAI",
            specId = "openai",
            baseUrl = "https://api.openai.com/v1",
        )
        val initial = ModelRegistry.enhanceForProvider(Model(id = "gpt-4o", providerId = config.id), config)
        val overridden = initial.withCapabilityEdits(
            tools = ModelCapabilityOverride.DISABLED,
            reasoning = ModelCapabilityOverride.ENABLED,
        ).forPersistence()

        val loadedOverridden = ModelRegistry.enhanceForProvider(overridden, config)
        assertEquals(CapabilitySupport.UNSUPPORTED, loadedOverridden.effectiveCapability(ModelEditField.TOOLS))
        assertEquals(CapabilitySupport.SUPPORTED, loadedOverridden.effectiveCapability(ModelEditField.REASONING))

        val cleared = loadedOverridden.withCapabilityEdits(
            tools = ModelCapabilityOverride.FOLLOW_CATALOG,
            reasoning = ModelCapabilityOverride.FOLLOW_CATALOG,
        ).forPersistence()
        assertEquals(emptySet<ModelEditField>(), cleared.editedFields)
        assertFalse(cleared.userEdited)

        ModelRegistry.installCatalog(
            ModelCatalog(
                providers = mapOf(
                    "openai" to mapOf(
                        "gpt-4o" to ModelCatalogEntry(
                            context = 128_000,
                            reasoning = true,
                            toolUse = ToolUseSpec(supportsTools = true),
                        ),
                    ),
                ),
            ),
        )
        val afterRefresh = ModelRegistry.enhanceForProvider(cleared, config)
        assertEquals(CapabilitySupport.SUPPORTED, afterRefresh.effectiveCapability(ModelEditField.TOOLS))
        assertEquals(CapabilitySupport.SUPPORTED, afterRefresh.effectiveCapability(ModelEditField.REASONING))
    }
}
