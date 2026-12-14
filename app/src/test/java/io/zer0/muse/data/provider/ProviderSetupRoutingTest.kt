package io.zer0.muse.data.provider

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import io.zer0.muse.data.museSettingsDataStore
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelCatalog
import io.zer0.ai.core.ModelCatalogEntry
import io.zer0.ai.core.ModelEditField
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.ai.registry.ModelRegistry
import io.zer0.common.AppJson
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SettingsRepositoryTestApplication
import io.zer0.muse.data.routing.UtilityModelBinding
import io.zer0.muse.data.routing.UtilityModelRouter
import io.zer0.muse.data.routing.UtilityTier
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = SettingsRepositoryTestApplication::class)
class ProviderSetupRoutingTest {
    private lateinit var repo: SettingsRepository
    private lateinit var originalCipher: SecureKeyCipher

    @Before
    fun prepare() {
        originalCipher = SecureKeyStore.delegate
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String): String = plain
            override suspend fun decrypt(stored: String): String = stored
        }
        val context: Context = ApplicationProvider.getApplicationContext()
        repo = SettingsRepository(context, mockk(relaxed = true))
    }

    @After
    fun finish() {
        repo.shutdown()
        SecureKeyStore.delegate = originalCipher
    }

    @Test
    fun saveDiscoverTestAndRetryRefreshKeepTheUpgradeDefaultUntilExplicitConfirmation() = runBlocking {
        MockWebServer().use { server ->
            val old = provider("upgrade", server, "fixture-old")
            repo.addProvider(old)
            repo.setActiveProvider(old.id)
            repo.saveSelectedModel("shared-text")
            repo.saveSessionModelPair("fixture-session", old.id, "shared-text")
            val added = provider("new", server, "").copy(
                allowMissingApiKey = true,
                models = emptyList(),
                specific = ProviderSpecificConfig.OpenAI(stripModelPrefix = "relay/"),
            )
            repo.saveProviderAndDefault(added, null)
            assertEquals(added, repo.getProviderById(added.id))
            assertEquals(0, server.requestCount)

            server.enqueue(json("""{"data":[{"id":"relay/shared-text"}]}"""))
            val discovery = ProviderModelFetcher.fetch(added, forceFresh = true, exactAddress = true)
            assertTrue(discovery is ProviderModelFetcher.Outcome.Success)
            val target = requireNotNull(discovery as? ProviderModelFetcher.Outcome.Success).models.single()
            assertEquals("relay/shared-text", target.id)
            assertEquals("shared-text", target.catalogModelId)
            server.assertModelsRequest()
            assertEquals(1, server.requestCount)

            server.enqueue(json("""{"choices":[{"message":{"content":"OK"},"finish_reason":"stop"}]}"""))
            server.enqueue(json("""{"error":{"message":"server unavailable"}}""").setResponseCode(503))
            assertEquals(ProviderProbeResult.Replied(target.id), ProviderConnectionProbe().checkModel(added, target))
            val test = server.request()
            assertEquals("POST", test.method)
            assertEquals("/v1/chat/completions", test.path)
            assertEquals(null, test.getHeader("Authorization"))
            assertEquals("shared-text", test.requestModelId())
            assertTrue(ProviderModelFetcher.fetch(added, forceFresh = true, exactAddress = true) is ProviderModelFetcher.Outcome.Failure)
            server.assertModelsRequest()
            assertEquals(old.id, repo.getSelectedModel()?.providerId)

            server.enqueue(json("""{"data":[{"id":"relay/shared-text"},{"id":"relay/another-text"}]}"""))
            val retry = ProviderModelFetcher.fetch(added, forceFresh = true, exactAddress = true)
            server.assertModelsRequest()
            val retryModels = requireNotNull(retry as? ProviderModelFetcher.Outcome.Success).models
            val merged = requireNotNull(repo.mergeDiscoveredModels(added, retryModels, requireUnchangedConfig = true))
            val reopened = requireNotNull(repo.getProviderById(added.id))
            assertEquals(setOf(target.id, "relay/another-text"), reopened.models.map { it.id }.toSet())
            assertEquals("shared-text", reopened.models.single { it.id == target.id }.catalogModelId)
            assertEquals(old.id, repo.getSelectedModel()?.providerId)
            assertEquals(4, server.requestCount)
            repo.confirmSavedProviderDefault(merged, target.id)
            assertEquals(added.id, repo.defaultChatBindingFlow.first()?.providerId)
            assertEquals(target.id, repo.defaultChatBindingFlow.first()?.modelId)
            assertEquals(old.id, repo.sessionProviderOverridesFlow.first()["fixture-session"])
            assertEquals("shared-text", repo.sessionModelOverridesFlow.first()["fixture-session"])
            assertEquals(4, server.requestCount)
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                """
                data: {"id":"fixture","choices":[{"index":0,"delta":{"content":"Fixture reply"}}]}

                data: {"id":"fixture","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

                data: [DONE]

                """.trimIndent() + "\n\n",
            ))
            val reply = ChatService(repo).streamChat(
                messages = listOf(UIMessage(role = MessageRole.USER, content = "Fixture question")),
            ).toList().filterIsInstance<ChatStreamEvent.ContentDelta>().joinToString("") { it.delta }
            assertEquals("Fixture reply", reply)
            val actualChat = server.request()
            assertEquals("POST", actualChat.method)
            assertEquals("/v1/chat/completions", actualChat.path)
            assertEquals(null, actualChat.getHeader("Authorization"))
            assertEquals("shared-text", actualChat.requestModelId())
            assertEquals(5, server.requestCount)
        }
    }

    @Test
    fun reopenedCatalogProjectionPreservesEditsAndRejectsAConcurrentChange() = runBlocking {
        MockWebServer().use { server ->
            val entry = ModelCatalogEntry(name = "Catalog name", context = 32_000, maxInput = 24_000)
            fun installCatalog(model: ModelCatalogEntry) {
                ModelRegistry.installCatalog(ModelCatalog(providers = mapOf("setup-fixture" to mapOf("shared-text" to model))))
            }
            val original = provider("reopened", server, "").copy(allowMissingApiKey = true, specId = "setup-fixture")
            val manual = original.models.single().copy(
                name = "Saved name",
                contextWindow = 4_096,
                userEdited = true,
                editedFields = setOf(ModelEditField.CONTEXT),
            )
            try {
                installCatalog(entry)
                val projected = ModelRegistry.enhanceForProvider(manual, original)
                repo.saveProviderAndDefault(original.copy(models = listOf(projected)), null)
                val reopened = requireNotNull(repo.getProviderById(original.id))
                val reopenedModel = reopened.models.single()
                assertEquals("Catalog name", reopenedModel.name)
                assertEquals(24_000, reopenedModel.maxInputTokens)
                assertEquals(4_096, reopenedModel.contextWindow)
                assertEquals(
                    manual.copy(catalogProviderId = "setup-fixture", catalogModelId = manual.id),
                    reopenedModel.catalogSource,
                )
                assertEquals(null, repo.defaultChatBindingFlow.first())

                val discovered = Model(id = "extra-text", providerId = original.id)
                val refreshed = requireNotNull(repo.mergeDiscoveredModels(reopened, listOf(discovered), requireUnchangedConfig = true))
                assertEquals(listOf(reopenedModel, discovered), refreshed.models)
                installCatalog(entry.copy(availability = "retired"))
                assertTrue(runCatching { repo.confirmSavedProviderDefault(refreshed, manual.id) }.exceptionOrNull() is IllegalArgumentException)
                assertEquals(null, repo.defaultChatBindingFlow.first())

                installCatalog(entry.copy(name = "Updated catalog", maxInput = 25_000))
                repo.confirmSavedProviderDefault(refreshed, manual.id)
                assertEquals(original.id, repo.defaultChatBindingFlow.first()?.providerId)
                assertEquals(manual.id, repo.defaultChatBindingFlow.first()?.modelId)

                val allowStaleWrite = CompletableDeferred<Unit>()
                val staleWrite = async {
                    allowStaleWrite.await()
                    assertEquals(null, repo.mergeDiscoveredModels(refreshed, listOf(Model("stale", providerId = original.id)), true))
                    assertTrue(runCatching { repo.confirmSavedProviderDefault(refreshed, discovered.id) }.exceptionOrNull() is IllegalStateException)
                    assertTrue(runCatching {
                        repo.saveProviderAndDefault(refreshed, discovered.id, expected = refreshed)
                    }.exceptionOrNull() is IllegalStateException)
                }
                val updated = refreshed.copy(displayName = "Concurrent edit")
                repo.saveProviderAndDefault(updated, null, expected = refreshed)
                allowStaleWrite.complete(Unit)
                staleWrite.await()
                val latest = requireNotNull(repo.getProviderById(original.id))
                assertEquals(updated.displayName, latest.displayName)
                assertEquals(setOf(manual.id, discovered.id), latest.models.map { it.id }.toSet())
                assertEquals("Updated catalog", latest.models.first().name)
                assertEquals(4_096, latest.models.first().contextWindow)
                assertEquals(manual.id, repo.defaultChatBindingFlow.first()?.modelId)
                assertEquals(0, server.requestCount)
            } finally {
                ModelRegistry.installCatalog(ModelCatalog())
            }
        }
    }

    @Test
    fun catalogMergePreservesManualHiddenAndReferencedModelsAndRejectsAnOldAddress() = runBlocking {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                val manual = Model(id = "manual-text", providerId = "new", name = "Manual name")
                val original = provider("new", first, "fixture-key").let {
                    it.copy(models = it.models + manual, hiddenModelIds = setOf("hidden-text"))
                }
                repo.saveProviderAndDefault(original, "shared-text")
                repo.saveSessionModelPair("fixture-session", original.id, manual.id)
                val result = requireNotNull(repo.mergeDiscoveredModels(original, listOf(
                    manual.copy(name = "Remote name"), Model(id = "hidden-text", providerId = "new"),
                    Model(id = "extra-text", providerId = "different-provider"),
                ), true))
                assertEquals(listOf("shared-text", "manual-text", "extra-text"), result.models.map { it.id })
                assertEquals(manual, result.models[1])
                assertEquals(original.id, result.models.last().providerId)
                val changed = result.copy(baseUrl = second.url("/new/v1").toString(), apiKey = "fixture-new-key")
                repo.saveProviderAndDefault(changed, null, result)
                assertEquals(null, repo.mergeDiscoveredModels(result, listOf(Model("stale-result", providerId = "new")), true))
                assertTrue(runCatching { repo.confirmSavedProviderDefault(result, "extra-text") }.isFailure)
                assertEquals(changed.id, repo.defaultChatBindingFlow.first()?.providerId)
                assertEquals("shared-text", repo.defaultChatBindingFlow.first()?.modelId)
                assertEquals(0, first.requestCount + second.requestCount)
            }
        }
    }

    @Test
    fun explicitProbeSendsOneRequestOnAuthenticationFailureOrMissingResponsesEndpoint() = runBlocking {
        MockWebServer().use { server ->
            val config = provider("probe", server, "fixture-one,fixture-two")
            val probe = ProviderConnectionProbe()
            server.enqueue(json("""{"error":{"message":"Unauthorized"}}""").setResponseCode(401))
            assertEquals(ProviderProbeResult.Failed(ProviderProbeFailure.AUTH), probe.checkModel(config, config.models.single()))
            assertEquals("/v1/chat/completions", server.request().path)
            server.enqueue(json("""{"error":{"message":"endpoint not found"}}""").setResponseCode(404))
            val responses = config.copy(type = ProviderType.OPENAI_RESPONSES)
            assertEquals(ProviderProbeResult.Failed(ProviderProbeFailure.ENDPOINT), probe.checkModel(responses, config.models.single()))
            assertEquals("/v1/responses", server.request().path)
            server.enqueue(json("""{"error":{"message":"too many requests"}}""").setResponseCode(429))
            assertEquals(ProviderProbeResult.Failed(ProviderProbeFailure.RATE_LIMIT), probe.checkModel(config, config.models.single()))
            assertEquals("/v1/chat/completions", server.request().path)
            assertEquals(3, server.requestCount)
        }
    }

    @Test
    fun emptyCatalogAndUnavailableCatalogKeepTheManualModelWithoutGenerating() = runBlocking {
        MockWebServer().use { server ->
            val manual = provider("manual", server, "fixture-key")
            val unsupported = manual.copy(
                type = ProviderType.ANTHROPIC,
                specific = ProviderSpecificConfig.Anthropic(modelsPath = ""),
            )
            assertTrue(!ProviderModelFetcher.canList(unsupported))
            assertEquals(
                ProviderModelFetcher.Outcome.Failure(ProviderProbeFailure.EMPTY_MODELS),
                ProviderModelFetcher.fetch(unsupported, forceFresh = true, exactAddress = true),
            )
            assertEquals(0, server.requestCount)
            server.enqueue(json("""{"data":[]}"""))
            assertEquals(
                ProviderModelFetcher.Outcome.Failure(ProviderProbeFailure.EMPTY_MODELS),
                ProviderModelFetcher.fetch(manual, forceFresh = true, exactAddress = true),
            )
            assertEquals("GET", server.request().method)
            assertEquals(manual.models, mergeDiscoveredModels(manual, emptyList()))
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun invalidProviderBetweenValidEntriesPreventsDestructiveChanges() = runBlocking {
        val original = """[{"id":"a","displayName":"A"},{"models":false},{"id":"b","displayName":"B"}]"""
        repo.restoreLocalProviders(original)
        val store = ApplicationProvider.getApplicationContext<Context>().museSettingsDataStore
        val legacyKey = stringPreferencesKey("provider_config_json")
        val legacy = """{"id":"older","displayName":"Legacy"}"""
        store.edit { it[legacyKey] = legacy }
        repo.startStartupWork().join()
        assertEquals(original, repo.rawProvidersForLocalRecovery())
        assertEquals(legacy, store.data.first()[legacyKey])
        assertTrue(repo.providerManagementFlow.first().second)
        val incoming = ProviderConfig("c", "New")
        val actions = listOf<suspend () -> Unit>(
            { repo.addProvider(incoming) },
            { repo.updateProvider(incoming) },
            { repo.saveProviderAndDefault(incoming, null) },
            { repo.deleteProvider("a") },
        )
        for (action in actions) {
            val error = runCatching { action() }.exceptionOrNull()
            assertTrue(error is SettingsRepository.UnreadableProvidersException)
            assertEquals(original, repo.rawProvidersForLocalRecovery())
        }
    }

    @Test
    fun decryptionFailureDoesNotReplaceTheStoredPoolWithEmptyText() = runBlocking {
        repo.addProvider(ProviderConfig("kept", "Kept", apiKey = "synthetic"))
        val original = repo.rawProvidersForLocalRecovery()
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String) = plain
            override suspend fun decrypt(stored: String) = ""
            override suspend fun decryptOrNull(stored: String): String? = stored.takeIf { it.isEmpty() }
        }
        val error = runCatching { repo.addProvider(ProviderConfig("next", "Next")) }.exceptionOrNull()
        assertTrue(error is SettingsRepository.UnreadableProvidersException)
        assertEquals(original, repo.rawProvidersForLocalRecovery())
    }

    @Test
    fun existingProviderEditorRejectsAnEditAfterTheStoredAddressChanged() = runBlocking {
        repo.addProvider(ProviderConfig("editing", "Local", apiKey = "kept", baseUrl = "https://first.invalid"))
        val expected = repo.providersFlow.first().single()
        repo.saveProviderAndDefault(expected.copy(displayName = "Updated"), null, expected)
        val current = repo.providersFlow.first().single()
        assertEquals("Updated", current.displayName)
        repo.updateProvider(current.copy(baseUrl = "https://changed.invalid", apiKey = ""))
        assertTrue(runCatching {
            repo.saveProviderAndDefault(current.copy(apiKey = "new-key"), null, current)
        }.isFailure)
        val after = repo.providersFlow.first().single()
        assertEquals("https://changed.invalid", after.baseUrl)
        assertTrue(after.apiKey.isEmpty())
    }

    @Test
    fun replacingAnUnreadableKeyNeedsConsentAndPreservesEveryOtherSecret() = runBlocking {
        val initial = ProviderConfig("selected", "Local", apiKey = "lost-a")
        repo.addProvider(initial)
        repo.addProvider(ProviderConfig("neighbor", "Other", apiKey = "lost-b"))
        val before = requireNotNull(repo.rawProvidersForLocalRecovery())
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String) = if (plain.isEmpty()) plain else "protected:" + plain.reversed()
            override suspend fun decrypt(stored: String) = decryptOrNull(stored).orEmpty()
            override suspend fun decryptOrNull(stored: String): String? = when {
                stored.startsWith("lost-") -> null
                stored.startsWith("protected:") -> stored.removePrefix("protected:").reversed()
                else -> stored
            }
        }
        val expected = repo.providersFlow.first().single { it.id == "selected" }
        val edited = expected.copy(apiKey = "replacement")
        suspend fun offer(config: ProviderConfig) = (runCatching {
            repo.saveProviderAndDefault(config, null, expected)
        }.exceptionOrNull() as? SettingsRepository.UnreadableProvidersException)?.replacement
        assertEquals(null, offer(expected))
        assertEquals(null, offer(edited.copy(baseUrl = "https://other.invalid/")))
        val consent = requireNotNull(offer(edited))
        assertEquals(before, repo.rawProvidersForLocalRecovery())
        assertTrue(runCatching {
            repo.saveProviderAndDefault(edited.copy(apiKey = "another"), null, expected, consent)
        }.isFailure)
        assertEquals(before, repo.rawProvidersForLocalRecovery())
        repo.restoreLocalProviders(before.replace("Other", "Renamed"))
        assertTrue(runCatching { repo.saveProviderAndDefault(edited, null, expected, consent) }.isFailure)
        val fresh = requireNotNull(offer(edited))
        repo.saveProviderAndDefault(edited, null, expected, fresh)
        val stored = requireNotNull(repo.rawProvidersForLocalRecovery())
        assertTrue("lost-b" in stored && "Renamed" in stored && "lost-a" !in stored && "replacement" !in stored)
        assertEquals("replacement", repo.providersFlow.first().single { it.id == "selected" }.apiKey)
    }

    @Test
    fun ambiguousLegacySelectionDoesNotFollowTheFirstOrOnlyEnabledProvider() = runBlocking {
        val model = Model(id = "repeated", providerId = "first")
        repo.addProvider(ProviderConfig("first", "First", allowMissingApiKey = true, models = listOf(model), enabled = false))
        repo.addProvider(ProviderConfig("second", "Second", allowMissingApiKey = true, models = listOf(model.copy(providerId = "second"))))
        repo.saveToolModel(model.id)
        repo.migrateLegacyUtilityBindingsIfNeeded()
        assertEquals(UtilityModelBinding("", model.id), repo.utilityModelBindingFlow.first())
        assertTrue(runCatching { UtilityModelRouter(repo).resolve(UtilityTier.SMALL) }.isFailure)
        repo.saveSelectedUtilityModel(null, large = false)
        assertEquals(null, repo.utilityModelBindingFlow.first())
        assertEquals(null, repo.toolModelIdFlow.first())
    }

    @Test
    fun uniqueLegacyBindingAndExplicitSelectionUseTheSameTextRules() = runBlocking {
        val model = Model(id = "mixed", providerId = "owner", inputModalities = setOf("Text"), outputModalities = setOf("TEXT"))
        val owner = ProviderConfig("owner", "Owner", allowMissingApiKey = true, models = listOf(model))
        repo.addProvider(owner)
        repo.saveToolModel(model.id)
        repo.migrateLegacyUtilityBindingsIfNeeded()
        val binding = UtilityModelBinding(owner.id, model.id)
        assertEquals(binding, repo.utilityModelBindingFlow.first())
        repo.saveDefaultChatModel(owner.id, model.id)
        assertEquals(binding, repo.defaultChatBindingFlow.first())
        repo.saveSelectedUtilityModel(binding, large = true)
        assertEquals(binding, repo.utilityLargeModelBindingFlow.first())
        repo.saveVisionModel(owner.id, model.id)
        val rejected = owner.copy(id = "other", enabled = false, models = listOf(model.copy(providerId = "other")))
        repo.addProvider(rejected)
        assertTrue(runCatching { repo.saveVisionModel(rejected.id, model.id) }.isFailure)
        assertEquals(owner.id to model.id, repo.visionSelectionFlow.first())
        assertTrue(runCatching { repo.saveSelectedUtilityModel(binding.copy(providerId = rejected.id), large = true) }.isFailure)
        assertEquals(binding, repo.utilityLargeModelBindingFlow.first())
    }

    @Test
    fun historyAndStreamingOptOutSurviveCatalogProjectionAndRequestPreparation() = runBlocking {
        val model = Model(
            "shared", providerId = "edited", supportsStreaming = false, userEdited = true,
            editedFields = setOf(ModelEditField.STREAMING),
        )
        val provider = ProviderConfig(
            "edited", "Edited", allowMissingApiKey = true, models = listOf(model),
            specific = ProviderSpecificConfig.OpenAI(includeHistoryReasoning = false),
        )
        repo.saveProviderAndDefault(provider, model.id)
        val ready = repo.prepareProviderForRequest(requireNotNull(repo.getProviderById(provider.id)))
        assertEquals(false, ready.models.single().supportsStreaming)
        assertEquals(false, (ready.specific as? ProviderSpecificConfig.OpenAI)?.includeHistoryReasoning)
    }

    @Test
    fun customRelayRetainsResponsesSelectionAndTemplateOnReopen() = runBlocking {
        val template = ProviderSpecificConfig.Custom(chatCompletionsPath = "/relay", requestTemplate = "fixture")
        val config = ProviderConfig(
            id = "relay", displayName = "Relay", type = ProviderType.OPENAI_RESPONSES, specific = template,
        )
        repo.saveProviderAndDefault(config, null)
        val restored = requireNotNull(repo.getProviderById(config.id))
        assertEquals(ProviderType.OPENAI_RESPONSES, restored.type)
        assertEquals(template, restored.specific)
    }

    private fun provider(id: String, server: MockWebServer, key: String) = ProviderConfig(
        id = id,
        displayName = id,
        baseUrl = server.url("/v1").toString(),
        apiKey = key,
        models = listOf(Model(id = "shared-text", providerId = id)),
    )

    private fun json(payload: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(payload)

    private fun MockWebServer.request(): RecordedRequest = requireNotNull(takeRequest(5, TimeUnit.SECONDS))

    private fun MockWebServer.assertModelsRequest() {
        val listing = request()
        assertEquals("GET", listing.method)
        assertEquals("/v1/models", listing.path)
    }

    private fun RecordedRequest.requestModelId(): String =
        AppJson.parseToJsonElement(body.readUtf8()).jsonObject.getValue("model").jsonPrimitive.content
}
