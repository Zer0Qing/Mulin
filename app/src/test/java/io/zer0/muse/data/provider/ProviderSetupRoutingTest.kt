package io.zer0.muse.data.provider

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SettingsRepositoryTestApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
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
            val added = provider("new", server, "").copy(allowMissingApiKey = true, models = emptyList())
            repo.saveProviderAndDefault(added, null)
            assertEquals(0, server.requestCount)

            server.enqueue(json("""{"data":[{"id":"shared-text"}]}"""))
            val discovery = ProviderModelFetcher.fetch(added, forceFresh = true, exactAddress = true)
            assertTrue(discovery is ProviderModelFetcher.Outcome.Success)
            val target = (discovery as ProviderModelFetcher.Outcome.Success).models.single()
            assertEquals("GET", server.request().method)
            assertEquals(1, server.requestCount)

            server.enqueue(json("""{"choices":[{"message":{"content":"OK"},"finish_reason":"stop"}]}"""))
            server.enqueue(json("""{"error":{"message":"server unavailable"}}""").setResponseCode(503))
            assertEquals(ProviderProbeResult.Replied(target.id), ProviderConnectionProbe().checkModel(added, target))
            val test = server.request()
            assertEquals("POST", test.method)
            assertEquals("/v1/chat/completions", test.path)
            assertEquals(null, test.getHeader("Authorization"))
            assertTrue(test.body.readUtf8().contains(target.id))
            assertTrue(ProviderModelFetcher.fetch(added, forceFresh = true, exactAddress = true) is ProviderModelFetcher.Outcome.Failure)
            assertEquals("GET", server.request().method)
            assertEquals(old.id, repo.getSelectedModel()?.providerId)

            server.enqueue(json("""{"data":[{"id":"shared-text"},{"id":"another-text"}]}"""))
            val retry = ProviderModelFetcher.fetch(added, forceFresh = true, exactAddress = true)
            assertEquals("GET", server.request().method)
            val merged = requireNotNull(repo.mergeDiscoveredModels(added, (retry as ProviderModelFetcher.Outcome.Success).models, true))
            assertEquals(old.id, repo.getSelectedModel()?.providerId)
            assertEquals(4, server.requestCount)
            repo.confirmSavedProviderDefault(merged, target.id)
            assertEquals(added.id, repo.defaultChatBindingFlow.first()?.providerId)
            assertEquals(target.id, repo.defaultChatBindingFlow.first()?.modelId)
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
            assertTrue(actualChat.body.readUtf8().contains(target.id))
            assertEquals(5, server.requestCount)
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

    private fun provider(id: String, server: MockWebServer, key: String) = ProviderConfig(
        id = id,
        displayName = id,
        baseUrl = server.url("/v1").toString(),
        apiKey = key,
        models = listOf(Model(id = "shared-text", providerId = id)),
    )

    private fun json(payload: String) = MockResponse().setHeader("Content-Type", "application/json").setBody(payload)

    private fun MockWebServer.request(): RecordedRequest = requireNotNull(takeRequest(5, TimeUnit.SECONDS))
}
