package io.zer0.muse.data.provider

import android.app.Activity
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.OAuthConfig
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.hasProviderCredentials
import io.zer0.muse.auth.OAuthManager
import io.zer0.muse.auth.SecureCredentialStore
import io.zer0.muse.auth.TokenBundle
import io.zer0.muse.auth.authorizeProvider
import io.zer0.muse.data.ProviderBackupPolicy
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.SettingsRepositoryTestApplication
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], application = SettingsRepositoryTestApplication::class)
class ProviderWorkflowTest {
    private lateinit var repo: SettingsRepository
    private lateinit var originalCipher: SecureKeyCipher

    @Before
    fun prepare() {
        originalCipher = SecureKeyStore.delegate
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String): String =
                if (plain.isEmpty() || plain.startsWith("fixture-cipher:")) plain else "fixture-cipher:" + plain.reversed()
            override suspend fun decrypt(stored: String) = if (stored.startsWith("fixture-cipher:")) {
                stored.removePrefix("fixture-cipher:").reversed()
            } else {
                stored
            }
        }
        val context: Context = ApplicationProvider.getApplicationContext()
        repo = SettingsRepository(context, mockk(relaxed = true))
    }

    @After
    fun finish() {
        repo.shutdown()
        SecureKeyStore.delegate = originalCipher
        OAuthManager.resetState()
    }

    @Test
    fun firstRunFetchAndSaveOnlyGenerateForTheFirstUserMessage() = runBlocking {
        MockWebServer().use { server ->
            val config = provider("first-run", server, "").copy(allowMissingApiKey = true, models = emptyList())
            server.enqueue(json("""{"data":[{"id":"shared-text"}]}"""))
            val fetched = ProviderModelFetcher.fetch(config) as? ProviderModelFetcher.Outcome.Success
            val models = requireNotNull(fetched).models
            assertEquals("GET", server.request().method)
            assertEquals(1, server.requestCount)
            repo.saveProviderAndDefault(fetched.usedConfig.copy(models = models), models.single().id)
            assertEquals(1, server.requestCount)
            server.enqueue(reply())
            assertEquals("hello from the fixture", sendUserMessage())
            val request = server.request()
            assertEquals("POST", request.method)
            assertEquals("/v1/chat/completions", request.path)
            assertTrue(request.body.readUtf8().contains("shared-text"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun rotationAndDefaultSwitchKeepSameNamedSessionAndLegacySettingsSeparate() = runBlocking {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                val old = provider("old", first, "fixture-key-old")
                val replacement = provider("replacement", second, "fixture-key-next")
                repo.addProvider(old)
                repo.setActiveProvider(old.id)
                repo.saveSelectedModel("shared-text")
                assertEquals(old.id, repo.getSelectedModel()?.providerId)

                repo.saveProviderAndDefault(old.copy(apiKey = "fixture-key-rotated"), "shared-text")
                repo.saveProviderAndDefault(replacement, "shared-text")

                first.enqueue(reply())
                assertEquals("hello from the fixture", sendUserMessage(old.models.single()))
                assertEquals("Bearer fixture-key-rotated", first.request().getHeader("Authorization"))
                second.enqueue(reply())
                assertEquals("hello from the fixture", sendUserMessage())
                assertEquals("Bearer fixture-key-next", second.request().getHeader("Authorization"))
                repo.deleteProvider(replacement.id)
                assertEquals(replacement.id, repo.defaultChatBindingFlow.first()?.providerId)
                assertTrue(runCatching { sendUserMessage() }.isFailure)
                assertEquals(1, first.requestCount)
                assertEquals(1, second.requestCount)
            }
        }
    }

    @Test
    fun listFailureRetainsDraftAndManualModelCanBeUsedAfterCorrection() = runBlocking {
        MockWebServer().use { server ->
            val draft = provider("manual", server, "fixture-rejected")
            server.enqueue(json("""{"error":{"message":"Unauthorized"}}""").setResponseCode(401))
            assertEquals(ProviderModelFetcher.Outcome.Failure(ProviderProbeFailure.AUTH), ProviderModelFetcher.fetch(draft))
            val listing = server.request()
            assertEquals("GET", listing.method)
            assertEquals("Bearer fixture-rejected", listing.getHeader("Authorization"))
            val corrected = draft.copy(apiKey = "fixture-corrected")
            repo.saveProviderAndDefault(corrected, corrected.models.single().id)
            assertEquals(1, server.requestCount)
            server.enqueue(reply())
            assertEquals("hello from the fixture", sendUserMessage())
            assertEquals("Bearer fixture-corrected", server.request().getHeader("Authorization"))
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun deviceAuthorizationPersistsRefreshesAndStopsAfterDisconnect() = runBlocking {
        val bundles = mutableMapOf<String, TokenBundle>()
        val credentials = mockk<SecureCredentialStore>()
        coEvery { credentials.canStore("fixture-credential") } returns true
        coEvery { credentials.storeOAuthToken(any(), any()) } coAnswers {
            bundles[firstArg()] = secondArg()
            true
        }
        coEvery { credentials.getOAuthToken(any()) } coAnswers { bundles[firstArg<String>()] }
        coEvery { credentials.deleteOAuthToken(any()) } coAnswers {
            bundles.remove(firstArg<String>())
            Unit
        }
        OAuthManager.init(credentials)
        MockWebServer().use { server ->
            val config = provider("linked", server, "").copy(
                oauthConfig = OAuthConfig(
                    authorizeUrl = server.url("/authorize").toString(),
                    tokenUrl = server.url("/token").toString(),
                    clientId = "fixture-client",
                    deviceCodeUrl = server.url("/device").toString(),
                ),
            )
            val verification = server.url("/verify")
            server.enqueue(
                json(
                    """{"device_code":"fixture-device","user_code":"TEST","verification_uri":"$verification","interval":1,"expires_in":60}""",
                ),
            )
            server.enqueue(json("""{"access_token":"fixture-oauth-initial","refresh_token":"fixture-refresh","expires_in":1}"""))
            val binding = authorizeProvider(config, null, "fixture-credential")
            val linked = config.copy(oauthBinding = binding)
            repo.saveProviderAndDefault(linked, "shared-text")
            assertEquals("/device", server.request().path)
            assertEquals("/token", server.request().path)
            assertEquals(2, server.requestCount)
            val restored = repo.providersFlow.first().first { it.id == config.id }
            assertEquals(binding, restored.oauthBinding)
            val oldCopy = restored.copy(id = "old-linked-copy")
            repo.addProvider(oldCopy)
            repo.deleteProvider(oldCopy.id)
            assertTrue(bundles.containsKey(binding.credentialId))
            assertEquals("", restored.apiKey)

            server.enqueue(json("""{"access_token":"fixture-oauth-refreshed","expires_in":3600}"""))
            server.enqueue(reply())
            assertEquals("hello from the fixture", sendUserMessage())
            val refresh = server.request()
            assertEquals("/token", refresh.path)
            assertTrue(refresh.body.readUtf8().contains("grant_type=refresh_token"))
            assertEquals("Bearer fixture-oauth-refreshed", server.request().getHeader("Authorization"))
            assertFalse(repo.exportSettingsSnapshot(includeSecrets = true).values.any { it.contains("fixture-credential") })
            assertEquals(null, ProviderBackupPolicy.redact(restored).oauthBinding)
            val request = io.zer0.muse.ui.settings.balanceRequest(restored.copy(balanceApiPath = "balance"))
            assertEquals("Bearer fixture-oauth-refreshed", request.header("Authorization"))
            repo.disconnectProvider(restored)
            assertTrue(bundles.isEmpty())
            assertTrue(runCatching { sendUserMessage() }.isFailure)
            assertEquals(4, server.requestCount)
        }
    }

    @Test
    fun authCodeCancellationLeavesNoPendingCallbackAndRetryUsesNewState() = runBlocking {
        val tokens = mutableMapOf<String, TokenBundle>()
        val credentialStore = mockk<SecureCredentialStore>()
        coEvery { credentialStore.canStore("abandoned") } returns true
        coEvery { credentialStore.canStore("linked-auth-code") } returns true
        coEvery { credentialStore.storeOAuthToken(any(), any()) } coAnswers {
            tokens[firstArg()] = secondArg()
            true
        }
        coEvery { credentialStore.getOAuthToken(any()) } coAnswers { tokens[firstArg<String>()] }
        coEvery { credentialStore.deleteOAuthToken(any()) } coAnswers {
            tokens.remove(firstArg<String>())
            Unit
        }
        OAuthManager.init(credentialStore)
        val activity = mockk<Activity>()
        var callbackState = ""
        every { activity.startActivity(any()) } answers {
            callbackState = requireNotNull(firstArg<android.content.Intent>().data?.getQueryParameter("state"))
        }
        MockWebServer().use { server ->
            val config = provider("auth-code", server, "").copy(
                oauthConfig = OAuthConfig(
                    authorizeUrl = server.url("/authorize").toString(),
                    tokenUrl = server.url("/token").toString(),
                    clientId = "fixture-client",
                ),
            )
            val firstAttempt = async(start = CoroutineStart.UNDISPATCHED) { authorizeProvider(config, activity, "abandoned") }
            val abandonedState = callbackState
            firstAttempt.cancelAndJoin()
            assertFalse(OAuthManager.completeAuthorizationCodeFlow("expired-attempt", abandonedState))
            assertTrue(tokens.isEmpty())
            assertEquals(0, server.requestCount)

            server.enqueue(json("""{"access_token":"fixture-linked","expires_in":3600}"""))
            val freshAttempt = async(start = CoroutineStart.UNDISPATCHED) { authorizeProvider(config, activity, "linked-auth-code") }
            assertFalse(OAuthManager.completeAuthorizationCodeFlow("wrong-state", abandonedState))
            assertTrue(OAuthManager.completeAuthorizationCodeFlow("fixture-code", callbackState))
            val binding = freshAttempt.await()
            val tokenRequest = server.request()
            assertEquals("/token", tokenRequest.path)
            assertTrue(tokenRequest.body.readUtf8().contains("grant_type=authorization_code"))
            assertEquals("linked-auth-code", binding.credentialId)
            assertEquals(1, server.requestCount)
        }
    }

    @Test
    fun serviceAccountReadinessRequiresTheProjectAndPrivateKey() {
        val provider = ProviderConfig(
            id = "vertex",
            displayName = "Vertex fixture",
            type = ProviderType.GEMINI,
            specific = ProviderSpecificConfig.Gemini(
                useVertexAI = true,
                useServiceAccount = true,
                serviceAccountEmail = "fixture@invalid.test",
                privateKey = "fixture-pem",
                projectId = "fixture-project",
            ),
        )
        assertTrue(provider.hasProviderCredentials())
        val vertex = checkNotNull(provider.resolvedSpecific() as? ProviderSpecificConfig.Gemini)
        assertFalse(provider.copy(specific = vertex.copy(projectId = "")).hasProviderCredentials())
        assertFalse(provider.copy(specific = vertex.copy(privateKey = "")).hasProviderCredentials())
    }

    @Test
    fun restoringOldProviderConfigPreservesOnlyCredentialsForTheSameEndpoint() = runBlocking {
        MockWebServer().use { original ->
            MockWebServer().use { replacement ->
                val provider = provider("restore-fixture", original, "fixture-auth")
                repo.saveProviderAndDefault(provider, "shared-text")
                val portable = repo.exportSettingsSnapshot()
                assertFalse(portable.values.any { it.contains("fixture-auth") })
                repo.restoreSettingsSnapshot(portable)
                assertEquals("fixture-auth", repo.providersFlow.first().first { it.id == provider.id }.apiKey)
                assertEquals(provider.id, repo.defaultChatBindingFlow.first()?.providerId)
                original.enqueue(reply())
                assertEquals("hello from the fixture", sendUserMessage())
                assertEquals("Bearer fixture-auth", original.request().getHeader("Authorization"))

                // An older snapshot used plain provider JSON and the two selection keys.
                val oldSnapshot = portable - "bool:default_chat_pair_explicit" + (
                    "providers_json" to io.zer0.common.AppJson.encodeToString(
                        kotlinx.serialization.builtins.ListSerializer(ProviderConfig.serializer()),
                        listOf(provider.copy(baseUrl = replacement.url("/v1").toString(), apiKey = "")),
                    )
                    )
                repo.restoreSettingsSnapshot(oldSnapshot, includeSecrets = false)
                val restored = repo.providersFlow.first().first { it.id == provider.id }
                assertEquals("", restored.apiKey)
                assertEquals(null, repo.defaultChatBindingFlow.first())
                assertTrue(runCatching { sendUserMessage() }.isFailure)
                assertEquals(0, replacement.requestCount)
                assertEquals(1, original.requestCount)
            }
        }
    }

    private fun provider(id: String, server: MockWebServer, key: String) = ProviderConfig(
        id = id,
        displayName = id,
        baseUrl = server.url("/v1").toString(),
        apiKey = key,
        models = listOf(Model(id = "shared-text", providerId = id)),
    )

    private suspend fun sendUserMessage(model: Model? = null): String = ChatService(repo).streamChat(
        messages = listOf(UIMessage(role = MessageRole.USER, content = "hello")),
        model = model,
    ).toList().filterIsInstance<ChatStreamEvent.ContentDelta>().joinToString("") { it.delta }

    private fun MockWebServer.request(): RecordedRequest = checkNotNull(takeRequest(2, TimeUnit.SECONDS))

    private fun json(body: String): MockResponse = MockResponse().setHeader("Content-Type", "application/json").setBody(body)

    private fun reply(): MockResponse = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
        """
        data: {"id":"fixture","choices":[{"index":0,"delta":{"content":"hello from the fixture"}}]}

        data: {"id":"fixture","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

        data: [DONE]


        """.trimIndent(),
    )
}
