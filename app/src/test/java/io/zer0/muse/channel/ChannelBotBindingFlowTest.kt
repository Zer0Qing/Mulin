package io.zer0.muse.channel

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.zer0.ai.ChatService
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.AppJson
import io.zer0.muse.data.SecureKeyCipher
import io.zer0.muse.data.SecureKeyStore
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.routing.UtilityModelBinding
import io.zer0.muse.knowledge.domain.KnowledgeScope
import io.zer0.muse.knowledge.retrieval.KnowledgeReadAccess
import io.zer0.muse.rag.RagConfig
import io.zer0.muse.rag.RagService
import io.zer0.muse.rag.VectorSearchService
import io.zer0.muse.tools.ToolRegistry
import io.zer0.muse.ui.channel.CHANNEL_RECOVERY_SCOPE
import io.zer0.muse.ui.channel.channelHubMessages
import io.zer0.muse.ui.channel.channelHubSelection
import io.zer0.muse.ui.channel.channelManagementScope
import io.zer0.muse.ui.channel.withoutWeClawAccount
import io.zer0.muse.ui.channel.finishChannelCommit
import io.zer0.muse.ui.channel.saveContactPolicy
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class ChannelBotBindingFlowTest {
    @get:Rule
    val storage = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var journal: ChannelInboxJournal
    private lateinit var previousCipher: SecureKeyCipher
    private val available = mutableSetOf("bot-a", "bot-b")
    private val sender = FixtureSender()
    private var now = System.currentTimeMillis()

    @Before
    fun setUp() {
        val directory = storage.newFolder("config")
        context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = directory
        }
        previousCipher = SecureKeyStore.delegate
        SecureKeyStore.delegate = object : SecureKeyCipher {
            override suspend fun encrypt(plain: String): String = "fixture:$plain"
            override suspend fun decrypt(stored: String): String = stored.removePrefix("fixture:")
        }
        journal = ChannelInboxJournal(nowMillis = { now })
        journal.attach(directory.resolve("inbox.json"), directory.resolve("ledger.json"))
        ChannelConversationStore.attach(context)
        ChannelContactMetaStore.attach(context)
    }

    @After
    fun tearDown() {
        SecureKeyStore.delegate = previousCipher
    }

    @Test
    fun `channel center starts with the current default and honors an available explicit assistant`() {
        val available = linkedSetOf("bot-a", "default", "bot-b")
        assertEquals("bot-b", channelHubSelection(null, "bot-b", available, hasUnassignedChannels = true))
        assertEquals("bot-a", channelHubSelection("bot-a", "bot-b", available, hasUnassignedChannels = true))
        assertEquals("bot-b", channelHubSelection("deleted", "bot-b", available, hasUnassignedChannels = true))
        assertEquals("bot-a", channelHubSelection("deleted", "disabled", available, hasUnassignedChannels = true))
        assertEquals("bot-a", channelHubSelection(null, "", available, hasUnassignedChannels = false))
        assertEquals(null, channelHubSelection(null, null, available, hasUnassignedChannels = false))
        assertEquals("bot-a", channelHubSelection("bot-a", null, available, hasUnassignedChannels = false))
        assertEquals(null, channelHubSelection(null, "bot-b", available, true, initialAssistantId = "missing"))
        assertEquals("bot-a", channelHubSelection(null, null, available, true, initialAssistantId = "bot-a"))
        assertEquals("bot-b", channelHubSelection("bot-b", "default", available, true, initialAssistantId = "bot-a"))
        assertEquals("bot-a", channelHubSelection(null, "disabled", setOf("bot-a"), hasUnassignedChannels = false))
        assertEquals(null, channelHubSelection("deleted", "disabled", emptySet(), hasUnassignedChannels = true))
        assertEquals(
            CHANNEL_RECOVERY_SCOPE,
            channelHubSelection(CHANNEL_RECOVERY_SCOPE, "bot-b", emptySet(), hasUnassignedChannels = true),
        )
        assertEquals("bot-b", channelHubSelection(CHANNEL_RECOVERY_SCOPE, "bot-b", available, hasUnassignedChannels = false))
    }

    @Test
    fun `message scope excludes blocked inbox entries from another owner after a transfer`() {
        val config = ChannelConfig(
            id = "channel",
            platform = ChannelPlatform.QQ,
            assistantId = "bot-b",
            replyRouteId = "current",
            historicalReplyRoutes = listOf(ChannelRouteArchive("previous-owner", "bot-a"), ChannelRouteArchive("earlier", "bot-b")),
        )
        val current = ChannelInbox.Inbound(
            platform = config.platform.name,
            sourceChannelId = config.id,
            replyRouteId = "current",
            dispatchState = ChannelInbox.DispatchState.BLOCKED,
        )
        val previousOwner = current.copy(replyRouteId = "previous-owner")
        val sameOwner = current.copy(replyRouteId = "earlier")
        val otherChannel = current.copy(sourceChannelId = "other")
        assertEquals(
            listOf(current, sameOwner),
            channelHubMessages(listOf(config), listOf(current, previousOwner, sameOwner, otherChannel)),
        )
    }

    @Test
    fun `A and B view switches leave QQ and ClawBot replies owned by the stored bindings`() = runBlocking {
        val manager = manager()
        val first = connect(manager, "qq-a", ChannelPlatform.QQ, "bot-a")
        val wechat = connect(manager, "we-a", ChannelPlatform.WECLAW, "bot-a")
        val second = connect(manager, "qq-b", ChannelPlatform.QQ, "bot-b")
        val original = manager.channels.value
        assertEquals(listOf(first.id, wechat.id), channelManagementScope(original, available, "bot-a").map { it.id })
        assertEquals(listOf(second.id), channelManagementScope(original, available, "bot-b").map { it.id })
        assertEquals(original, manager.channels.value)

        val runtime = runtime(manager)
        assertTrue(recordQq(first, "same-message", "same-peer"))
        assertFalse(recordQq(first, "same-message", "same-peer", event = "http-envelope"))
        assertTrue(recordQq(second, "same-message", "same-peer"))
        assertTrue(
            ChannelInbox.recordWithJournal(
                journal,
                ChannelInbox.Source(
                    "WECLAW",
                    "wechat-peer",
                    wechat.id,
                    "we-message",
                    encryptedReplyContextToken = protectWeClawReplyContextToken("fake-context"),
                    replyRouteId = wechat.replyRouteId,
                    replyPolicyVersion = wechat.replyPolicyVersion,
                ),
                "wechat inbound",
                "",
            ),
        )
        runtime.drainOnePending()
        runtime.drainOnePending()
        now += 3_000L
        runtime.drainOnePending()

        assertEquals(listOf("bot-a", "bot-b", "bot-a"), sender.deliveries.map { it.owner })
        assertEquals(listOf("same-peer", "same-peer", "wechat-peer"), sender.deliveries.map { it.target })
        assertEquals(listOf(1, 1, null), sender.deliveries.map { it.sequence })
        assertEquals("fake-context", sender.deliveries.last().contextToken)
        assertEquals("same-message", sender.deliveries.first().messageId)
        assertFalse(manager.sendText(first.id, "unsolicited").ok)
    }

    @Test
    fun `a stale owner and prior generation cannot send or unbind after transfer`() = runBlocking {
        val manager = manager()
        val original = connect(manager, "qq-transfer", ChannelPlatform.QQ, "bot-a")
        assertTrue(recordQq(original, "held", "peer"))
        val old = requireNotNull(journal.claimNextPending())
        assertTrue(journal.savePreparedReply(old.dispatchId, "prepared for old bot"))
        journal.releaseDispatch(old.dispatchId)
        ChannelContactMetaStore.setAssistantOverride(original.replyScope, "peer", "bot-b")

        assertTrue(manager.saveEditedBinding(original.copy(assistantId = "bot-b")).ok)
        val assigned = manager.channels.value.single()
        assertNotEquals(original.replyScope, assigned.replyScope)
        assertTrue(ChannelRouteArchive(original.replyRouteId, "bot-a") in assigned.historicalReplyRoutes)
        assertFalse(manager.unlinkOwner(original).ok)

        val reloaded = manager()
        reloaded.refresh()
        val runtime = runtime(reloaded)
        runtime.drainOnePending()
        assertTrue(sender.deliveries.isEmpty())
        assertEquals(ChannelInbox.DispatchState.BLOCKED, journal.snapshot().first { it.sourceEventId == "held" }.dispatchState)

        assertTrue(recordQq(assigned, "fresh", "peer"))
        runtime.drainOnePending()
        assertEquals("bot-b", sender.deliveries.single().owner)

        available.remove("bot-b")
        assertEquals(listOf(assigned.id), channelManagementScope(reloaded.channels.value, available, CHANNEL_RECOVERY_SCOPE).map { it.id })
        assertTrue(recordQq(assigned, "disabled", "peer"))
        runtime.drainOnePending()
        assertEquals(1, sender.deliveries.size)
        assertTrue(reloaded.unlinkOwner(assigned).ok)
        reloaded.refresh()
        val detached = reloaded.channels.value.single()
        assertTrue(detached.assistantId.isBlank())
        assertTrue(detached.autoReply)
        assertFalse(detached.hasActiveBinding)
    }

    @Test
    fun `legacy hints cannot claim an unassigned account or override its explicit owner`() = runBlocking {
        val manager = manager()
        val file = File(context.filesDir, "channel_configs.json")
        file.writeText(
            """{"channels":[{"id":"legacy-unassigned","platform":"QQ","autoReply":true},
                 {"id":"legacy-owner","platform":"QQ","assistantId":"bot-a","autoReply":true}]}""",
        )
        context.getSharedPreferences("muse_agent_squad_identities", Context.MODE_PRIVATE).edit()
            .putStringSet("channels_bot-b", setOf("legacy-unassigned", "legacy-owner"))
            .apply()
        manager.refresh()
        val before = manager.channels.value
        val assigned = before.single { it.id == "legacy-owner" }
        val orphan = before.single { it.id == "legacy-unassigned" }
        ChannelContactMetaStore.setAssistantOverride(assigned.replyScope, "peer", "bot-b")
        now += 1_000L
        assertTrue(recordQq(assigned, "legacy-owner-event", "peer"))
        assertTrue(recordQq(orphan, "legacy-orphan-event", "peer"))
        val runtime = runtime(manager)
        runtime.drainOnePending()
        runtime.drainOnePending()
        assertEquals(listOf("bot-a"), sender.deliveries.map { it.owner })
        manager.refresh()
        assertEquals(before, manager.channels.value)
    }

    @Test
    fun `an in flight answer cannot survive transfer and a replay stays tied to platform time`() = runBlocking {
        val manager = manager()
        val original = connect(manager, "qq-in-flight", ChannelPlatform.QQ, "bot-a")
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val runtime = runtime(manager) { config, _ ->
            started.complete(Unit)
            finish.await()
            ChannelAgentRunResult.Ready("draft from ${config.assistantId}")
        }
        assertTrue(recordQq(original, "slow", "peer"))
        val processing = async { runtime.drainOnePending() }
        withTimeout(5_000L) { started.await() }
        val previousEventTime = now
        now += 5_000L
        val update = manager.saveEditedBinding(original.copy(assistantId = "bot-b"))
        finish.complete(Unit)
        processing.await()
        assertTrue(update.ok)
        assertTrue(sender.deliveries.isEmpty())

        val assigned = manager.channels.value.single()
        assertTrue(recordQq(assigned, "replayed", "peer", platformTime = previousEventTime))
        runtime(manager).drainOnePending()
        assertTrue(sender.deliveries.isEmpty())
        assertTrue(recordQq(assigned, "new", "peer"))
        runtime(manager).drainOnePending()
        assertEquals(listOf("bot-b"), sender.deliveries.map { it.owner })
    }

    @Test
    fun `a second account can deliver while the first account is waiting for its model`() = runBlocking {
        val manager = manager()
        val slow = connect(manager, "slow-qq", ChannelPlatform.QQ, "bot-a")
        val fast = connect(manager, "fast-qq", ChannelPlatform.QQ, "bot-b")
        val hold = CompletableDeferred<Unit>()
        val fastReceipt = CompletableDeferred<String>()
        sender.onDelivery = { delivery -> if (delivery.owner == "bot-b") fastReceipt.complete(delivery.owner) }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val runtime = scope.runtime(manager) { config, _ ->
            if (config.id == slow.id) hold.await()
            ChannelAgentRunResult.Ready("fixture answer")
        }
        try {
            assertTrue(recordQq(slow, "slow-message", "peer"))
            assertTrue(recordQq(fast, "fast-message", "peer"))
            runtime.start()
            assertEquals("bot-b", withTimeout(5_000L) { fastReceipt.await() })
            assertEquals(listOf("bot-b"), sender.deliveries.map { it.owner })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `draft rejection and reconnect preserve an explicit opt out after restart`() = runBlocking {
        val manager = manager()
        val bad = ChannelConfig("draft", ChannelPlatform.QQ, appId = "qq-draft", appSecret = "reject", assistantId = "bot-a")
        assertFalse(manager.connectNew(bad).ok)
        assertTrue(manager.channels.value.isEmpty())
        val connected = connect(manager, "qq-settings", ChannelPlatform.QQ, "bot-a")
        assertTrue(manager.saveEditedBinding(connected.copy(autoReply = false)).ok)
        val edited = manager.channels.value.single()
        assertTrue(manager.saveEditedBinding(edited.copy(appSecret = "fake-rebound-token")).ok)
        val reload = manager()
        reload.refresh()
        val rebound = reload.channels.value.single()
        assertFalse(rebound.autoReply)
        assertTrue(recordQq(rebound, "paused", "peer", group = true))
        runtime(reload).drainOnePending()
        assertTrue(sender.deliveries.isEmpty())
        assertTrue(reload.sendManualReply(rebound.id, "group:peer", "human reply", expectedReplyRouteId = rebound.replyRouteId).ok)
        assertFalse(reload.sendManualReply(rebound.id, "group:peer", "duplicate", expectedReplyRouteId = rebound.replyRouteId).ok)
        assertEquals(listOf("human reply"), sender.deliveries.map { it.text })
    }

    @Test
    fun `bound bots use their own provider models and an unavailable explicit model never falls back`() = runBlocking {
        MockWebServer().use { upstreamA ->
            MockWebServer().use { upstreamB ->
                val manager = manager()
                val first = connect(manager, "provider-qq-a", ChannelPlatform.QQ, "bot-a")
                connect(manager, "provider-wechat-a", ChannelPlatform.WECLAW, "bot-a")
                val second = connect(manager, "provider-qq-b", ChannelPlatform.QQ, "bot-b")
                val providerA = fixtureProvider(upstreamA, "a", "model-a")
                val providerB = fixtureProvider(upstreamB, "b", "model-b")
                var providers = listOf(providerA, providerB)
                val runtime = providerRuntime(manager, providerA, providerB, providers = { providers })

                assertEquals(listOf(second.id), channelManagementScope(manager.channels.value, available, "bot-b").map { it.id })
                upstreamA.enqueue(fixtureCompletion("reply from a"))
                upstreamB.enqueue(fixtureCompletion("reply from b"))
                assertTrue(recordQq(first, "same-id", "peer"))
                assertTrue(recordQq(second, "same-id", "peer"))
                assertTrue(runtime.drainOnePending())
                assertTrue(runtime.drainOnePending())
                assertFixtureRequest(upstreamA, "model-a", "a")
                assertFixtureRequest(upstreamB, "model-b", "b")
                assertEquals(listOf("bot-a", "bot-b"), sender.deliveries.map { it.owner })
                assertEquals(listOf("reply from a", "reply from b"), sender.deliveries.map { it.text })
                assertTrue(sender.deliveries.all { it.messageId == "same-id" && it.target == "peer" })

                providers = listOf(
                    providerA.copy(models = emptyList()),
                    providerB.copy(
                        models = providerB.models + Model(id = "model-a", providerId = providerB.id),
                    ),
                )
                now += 5_000
                assertTrue(recordQq(first, "missing-model", "peer"))
                assertTrue(runtime.drainOnePending())
                assertEquals(1, upstreamA.requestCount)
                assertEquals(1, upstreamB.requestCount)
                assertEquals(2, sender.deliveries.size)
                assertEquals(
                    ChannelInbox.DispatchState.BLOCKED,
                    journal.snapshot().first { it.sourceEventId == "missing-model" }.dispatchState,
                )
            }
        }
    }

    @Test
    fun `in flight real provider response cannot send after transfer`() = runBlocking {
        MockWebServer().use { upstreamA ->
            MockWebServer().use { upstreamB ->
                val manager = manager()
                val original = connect(manager, "provider-transfer", ChannelPlatform.QQ, "bot-a")
                val providerA = fixtureProvider(upstreamA, "a", "model-a")
                val providerB = fixtureProvider(upstreamB, "b", "model-b")
                val runtime = providerRuntime(manager, providerA, providerB)
                val requests = LinkedBlockingQueue<RecordedRequest>()
                val releases = LinkedBlockingQueue<MockResponse>()
                upstreamA.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        requests.offer(request)
                        return releases.poll(15, TimeUnit.SECONDS) ?: MockResponse().setResponseCode(503)
                    }
                }
                assertTrue(recordQq(original, "in-flight", "peer"))
                val processing = async { runtime.drainOnePending() }
                try {
                    val started = withContext(Dispatchers.IO) { requests.poll(10, TimeUnit.SECONDS) }
                    assertEquals("model-a", requestModel(requireNotNull(started)))
                    now += 5_000
                    assertTrue(manager.saveEditedBinding(original.copy(assistantId = "bot-b")).ok)
                    assertFalse(manager.unlinkOwner(original).ok)
                } finally {
                    releases.offer(fixtureCompletion("stale answer"))
                    processing.await()
                }
                assertTrue(sender.deliveries.isEmpty())

                val transferred = manager.channels.value.single()
                now += 1_000
                upstreamB.enqueue(fixtureCompletion("fresh answer"))
                assertTrue(recordQq(transferred, "fresh", "peer"))
                assertTrue(runtime.drainOnePending())
                assertFixtureRequest(upstreamB, "model-b", "b")
                val delivery = sender.deliveries.single()
                assertEquals("bot-b", delivery.owner)
                assertEquals("fresh", delivery.messageId)
                assertEquals("fresh answer", delivery.text)
            }
        }
    }

    @Test
    fun `provider prompt includes only permitted channel knowledge and local summary`() = runBlocking {
        MockWebServer().use { upstreamA ->
            MockWebServer().use { upstreamB ->
                val manager = manager()
                val first = connect(manager, "provider-context", ChannelPlatform.QQ, "bot-a")
                assertTrue(
                    manager.saveEditedBinding(
                        first.copy(
                            policyMode = ChannelPolicy.MODE_ALLOWLIST,
                            policyTargets = listOf("peer", "other"),
                        ),
                    ).ok,
                )
                val assigned = manager.channels.value.single()
                val providerA = fixtureProvider(upstreamA, "a", "model-a")
                val providerB = fixtureProvider(upstreamB, "b", "model-b")
                val rag = mockk<RagService>()
                val binding = KnowledgeScope.Resolved(setOf("doc-a"))
                val ownerAccess = KnowledgeReadAccess(binding, wholeLibraryIds = setOf("kb-bot-a"))
                coEvery { rag.resolveBindingScope(listOf("kb-bot-a"), emptyList()) } returns binding
                coEvery { rag.assistantLookupIds(setOf("doc-a")) } returns setOf("doc-a")
                coEvery { rag.resolveSelectedKnowledge(ownerAccess, listOf("doc-a")) } returns ownerAccess.narrowTo(listOf("doc-a"))
                coEvery { rag.retrieve(any(), 3, 0.35f, any(), listOf("doc-a"), null, emptySet()) } returns listOf(
                    VectorSearchService.SearchResult("doc-a", "Visible", "ALLOWED_KNOWLEDGE_MARKER", 1f, 0),
                    VectorSearchService.SearchResult("doc-b", "Outside", "OUTSIDE_KNOWLEDGE_MARKER", 1f, 0),
                    VectorSearchService.SearchResult("doc-a", "Internal", "INTERNAL_KNOWLEDGE_MARKER", 1f, 0, isInternal = true),
                )
                var memoryEnabled = true
                val runtime = providerRuntime(manager, providerA, providerB, rag = rag, memoryEnabled = { memoryEnabled })
                ChannelContactMetaStore.setContextAccess(
                    assigned.replyScope,
                    "peer",
                    ChannelConversationAccess("bot-a", knowledge = true, memory = true),
                )
                seedChannelSummary(assigned, "peer", "ALLOWED_MEMORY_MARKER")
                seedChannelSummary(assigned, "other", "OTHER_PEER_MEMORY_MARKER")

                now = maxOf(now, System.currentTimeMillis()) + 1_000
                upstreamA.enqueue(fixtureCompletion("context used"))
                assertTrue(recordQq(assigned, "context-allowed", "peer"))
                runtime.drainOnePending()
                val permitted = assertFixtureRequest(upstreamA, "model-a", "a")
                assertTrue(permitted.contains("ALLOWED_KNOWLEDGE_MARKER"))
                assertTrue(permitted.contains("ALLOWED_MEMORY_MARKER"))
                assertFalse(permitted.contains("OUTSIDE_KNOWLEDGE_MARKER"))
                assertFalse(permitted.contains("INTERNAL_KNOWLEDGE_MARKER"))
                assertFalse(permitted.contains("OTHER_PEER_MEMORY_MARKER"))

                now += 5_000
                memoryEnabled = false
                ChannelContactMetaStore.setContextAccess(assigned.replyScope, "peer", ChannelConversationAccess("bot-a", memory = true))
                now = maxOf(now, System.currentTimeMillis()) + 1_000
                upstreamA.enqueue(fixtureCompletion("context removed"))
                assertTrue(recordQq(assigned, "context-revoked", "peer"))
                runtime.drainOnePending()
                val restricted = assertFixtureRequest(upstreamA, "model-a", "a")
                assertFalse(restricted.contains("ALLOWED_MEMORY_MARKER"))
                assertFalse(restricted.contains("ALLOWED_KNOWLEDGE_MARKER"))
                assertEquals(0, upstreamB.requestCount)
                coVerify(exactly = 1) { rag.retrieve(any(), 3, 0.35f, any(), listOf("doc-a"), null, emptySet()) }
                coVerify(atLeast = 1) { rag.resolveSelectedKnowledge(ownerAccess, listOf("doc-a")) }
                coVerify(exactly = 0) { rag.resolveBindingScope(listOf("kb-bot-b"), any()) }
            }
        }
    }

    private fun seedChannelSummary(config: ChannelConfig, peer: String, value: String) {
        ChannelConversationStore.append(config.replyScope, peer, "user", "summary seed")
        val conversation = requireNotNull(ChannelConversationStore.conversation(config.replyScope, peer))
        assertTrue(ChannelConversationStore.applyCompression(config.replyScope, peer, "", conversation.turns, value))
    }

    private fun CoroutineScope.providerRuntime(
        manager: ChannelManager,
        providerA: ProviderConfig,
        providerB: ProviderConfig,
        providers: () -> List<ProviderConfig> = { listOf(providerA, providerB) },
        rag: RagService? = null,
        memoryEnabled: () -> Boolean = { false },
    ): ChannelAutoReply {
        val assistantA = AssistantEntity(
            "bot-a", "Bot A", modelId = providerA.models.first().id, providerId = providerA.id,
            knowledgeBaseIdsJson = if (rag == null) "[]" else """["kb-bot-a"]""",
        )
        val assistantB = AssistantEntity(
            "bot-b", "Bot B", modelId = providerB.models.first().id, providerId = providerB.id,
            knowledgeBaseIdsJson = if (rag == null) "[]" else """["kb-bot-b"]""",
        )
        val assistants = mockk<AssistantRepository>()
        coEvery { assistants.getById("bot-a") } returns assistantA
        coEvery { assistants.getById("bot-b") } returns assistantB
        every { assistants.parseKnowledgeBaseIds(any()) } answers {
            AppJson.decodeFromString<List<String>>(firstArg<AssistantEntity>().knowledgeBaseIdsJson)
        }
        every { assistants.parseKnowledgeFolderScopes(any()) } returns emptyList()
        every { assistants.mergeRagConfigOverride(any(), any()) } answers { secondArg() }

        val settings = mockk<SettingsRepository>()
        coEvery { settings.getAllProviders() } answers { providers() }
        coEvery { settings.prepareProviderForRequest(any()) } answers { firstArg() }
        coEvery { settings.getOutputGuidance() } returns ""
        every { settings.activeProviderIdFlow } returns flowOf(providerB.id)
        every { settings.selectedModelIdFlow } returns flowOf(providerB.models.first().id)
        every { settings.defaultChatBindingFlow } returns flowOf(UtilityModelBinding(providerB.id, providerB.models.first().id))
        every { settings.isMemoryEnabled() } answers { memoryEnabled() }
        coEvery { settings.getRagConfig() } returns RagConfig(enabled = true)

        val tools = mockk<ToolRegistry>()
        every { tools.listToolsAsToolDefinitions() } returns emptyList()
        val workflows = mockk<ChannelWorkflowService>()
        coEvery { workflows.maySendPreparedResult(any(), any(), any()) } returns true
        return ChannelAutoReply(
            manager, ChatService(settings), assistants, context, this, settings, tools, mockk(), mockk(), workflows,
            knowledgeContext = rag?.let { ChannelKnowledgeContext(it, assistants, settings) },
            inboxJournal = journal,
            nowMillis = { now },
        )
    }

    private fun fixtureProvider(server: MockWebServer, label: String, modelId: String): ProviderConfig {
        val providerId = "channel-fixture-$label"
        return ProviderConfig(
            id = providerId,
            displayName = label,
            type = ProviderType.OPENAI,
            baseUrl = server.url("/v1").toString(),
            apiKey = "synth-$label",
            models = listOf(Model(id = modelId, providerId = providerId)),
        )
    }

    private fun fixtureCompletion(text: String): MockResponse = MockResponse()
        .setHeader("Content-Type", "application/json")
        .setBody(
            """{"id":"fixture","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"$text"},"finish_reason":"stop"}]}""",
        )

    private fun requestModel(request: RecordedRequest): String? =
        AppJson.parseToJsonElement(request.body.clone().readUtf8()).jsonObject["model"]?.jsonPrimitive?.content

    private fun assertFixtureRequest(server: MockWebServer, model: String, label: String): String {
        val request = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("POST", request.method)
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer synth-$label", request.getHeader("Authorization"))
        assertEquals(model, requestModel(request))
        return request.body.readUtf8()
    }

    @Test
    fun disconnectedAccountDoesNotReserveTheReplacementIdentity() = runBlocking {
        val manager = manager()
        val first = connect(manager, "first", ChannelPlatform.QQ, "bot-a")
        assertTrue(manager.disconnectAccount(first).ok)
        assertTrue(manager.connectNew(first.copy(id = "second")).ok)
        val second = manager.channels.value.single { it.id == "second" }
        assertTrue(manager.setEnabled(second, false).ok)
        assertTrue(manager.setEnabled(second, true).ok)
        assertFalse(manager.connectNew(first.copy(id = "third")).ok)
        assertTrue(manager.channels.value.single { it.id == "first" }.accountDisconnected)
    }

    @Test
    fun localSourceFailureDoesNotPauseAutomaticReplies() = runBlocking {
        val manager = manager()
        for (platform in listOf(ChannelPlatform.QQ, ChannelPlatform.DINGTALK, ChannelPlatform.WECLAW)) {
            val cfg = connect(manager, "missing-${platform.name}", platform, "bot-a")
            val result = manager.sendManualReply(cfg.id, "missing", "manual", expectedReplyRouteId = cfg.replyRouteId)
            assertFalse(result.ok)
            assertFalse(ChannelContactMetaStore.isAiPaused(cfg.replyScope, "missing"))
        }
        assertTrue(sender.deliveries.isEmpty())
    }

    @Test
    fun remotePauseCanBeResumedAfterRestartButLocalTakeoverCannot() = runBlocking {
        val manager = manager()
        val cfg = connect(manager, "pause", ChannelPlatform.WECLAW, "bot-a")
        val runtime = runtime(manager)
        suspend fun send(text: String) {
            now += 4_000L
            val source = ChannelInbox.Source(
                "WECLAW",
                "peer",
                cfg.id,
                "event-$now",
                encryptedReplyContextToken = protectWeClawReplyContextToken("context"),
                replyRouteId = cfg.replyRouteId,
                replyPolicyVersion = cfg.replyPolicyVersion,
            )
            assertTrue(ChannelInbox.recordWithJournal(journal, source, text, ""))
            now += 3_000L
            runtime.drainOnePending()
        }
        send("/pause")
        assertTrue(sender.deliveries.single().text.contains("/resume"))
        ChannelContactMetaStore.resetForTest()
        ChannelContactMetaStore.attach(context)
        assertTrue(ChannelContactMetaStore.isAiPaused(cfg.replyScope, "peer"))
        send("while paused")
        assertEquals(1, sender.deliveries.size)
        send("/resume")
        assertEquals(2, sender.deliveries.size)
        assertFalse(ChannelContactMetaStore.isAiPaused(cfg.replyScope, "peer"))
        assertTrue(ChannelContactMetaStore.setAiPaused(cfg.replyScope, "peer", true))
        send("/resume")
        assertTrue(ChannelContactMetaStore.isAiPaused(cfg.replyScope, "peer"))
        assertEquals(2, sender.deliveries.size)
    }

    @Test
    fun unreadableSettingsCannotBeOverwrittenAndRefreshCanRecover() = runBlocking {
        val manager = manager()
        val original = connect(manager, "protected", ChannelPlatform.QQ, "bot-a")
        val file = context.filesDir.resolve("channel_configs.json")
        val good = file.readText()
        for (damaged in listOf("{", """{"unrelated":true}""", good.replace("fixture:fixture-protected", "fixture:"))) {
            file.writeText(damaged)
            manager.refresh()
            assertTrue(manager.configReadFailed)
            assertFalse(manager.connectNew(original.copy(id = "another")).ok)
            assertEquals(damaged, file.readText())
        }
        file.writeText(good)
        manager.refresh()
        assertEquals(original, manager.channels.value.single())
        assertTrue(manager.setEnabled(original, false).ok)
    }

    @Test
    fun weClawUnbindDoesNotSaveAnEditedOwnerOrLeaveContactPermissions() = runBlocking {
        val manager = manager()
        val draft = ChannelConfig(
            id = "bound",
            platform = ChannelPlatform.WECLAW,
            appId = "bot",
            appSecret = "fixture",
            assistantId = "bot-a",
            targetId = "peer",
            policyMode = ChannelPolicy.MODE_ALLOWLIST,
            policyTargets = listOf("peer"),
        )
        assertTrue(manager.connectNew(draft).ok)
        val original = manager.channels.value.single()
        val edited = original.copy(assistantId = "bot-b")
        assertTrue(manager.saveEditedBinding(original.withoutWeClawAccount()).ok)
        val disconnected = manager.channels.value.single()
        assertNotEquals(edited.assistantId, disconnected.assistantId)
        assertTrue(disconnected.accountDisconnected)
        assertEquals("", disconnected.targetId)
        assertTrue(disconnected.policyTargets.isEmpty())
        assertFalse(manager.saveEditedBinding(edited).ok)
    }

    @Test
    fun laterGroupKeywordSurvivesTheGenerationAndSendChecks() = runBlocking {
        val manager = manager()
        val cfg = connect(manager, "burst", ChannelPlatform.TELEGRAM, "bot-a")
        assertTrue(
            manager.saveEditedBinding(
                cfg.copy(
                    groupTriggerMode = ChannelConfig.GROUP_TRIGGER_KEYWORD,
                    triggerKeywords = listOf("trigger"),
                ),
            ).ok,
        )
        val current = manager.channels.value.single()
        for ((index, text) in listOf("before", "trigger").withIndex()) {
            val source = ChannelInbox.Source(
                "TELEGRAM",
                "group:peer",
                current.id,
                "event-$index",
                isGroup = true,
                replyRouteId = current.replyRouteId,
                replyPolicyVersion = current.replyPolicyVersion,
            )
            assertTrue(ChannelInbox.recordWithJournal(journal, source, text, ""))
            now += 100L
        }
        now += 3_000L
        runtime(manager).drainOnePending()
        assertEquals(1, sender.deliveries.size)
        assertTrue(journal.snapshot().all { it.dispatchState == ChannelInbox.DispatchState.COMPLETED })
    }

    @Test
    fun rateLimitCannotScheduleBackoffPastReplyExpiry() = runBlocking {
        val manager = manager()
        val cfg = connect(manager, "throttled", ChannelPlatform.TELEGRAM, "bot-a")
        val source = ChannelInbox.Source(
            "TELEGRAM",
            "peer",
            cfg.id,
            "event",
            replyRouteId = cfg.replyRouteId,
            replyPolicyVersion = cfg.replyPolicyVersion,
            anchor = ChannelMessageAnchor("message", expiresAtMillis = now + 3_800L),
        )
        assertTrue(ChannelInbox.recordWithJournal(journal, source, "hello", ""))
        now += 3_000L
        sender.failure = ChannelHttpFailure(429, 0L)
        runtime(manager).drainOnePending()
        val blocked = journal.snapshot().single()
        assertEquals("rate_limit_deadline", blocked.dispatchErrorCode)
        assertFalse(journal.retryBlocked(blocked.dispatchId))
    }

    @Test
    fun cancelledPageCannotUndoAnUnlinkWhenTheNextAssistantWrites() = runBlocking {
        val manager = manager()
        val a = connect(manager, "qq-one", ChannelPlatform.QQ, "bot-a")
        val b = connect(manager, "qq-two", ChannelPlatform.QQ, "bot-b")
        val resumes = LinkedBlockingQueue<Runnable>()
        val page = java.util.concurrent.Executor { resumes.add(it) }.asCoroutineDispatcher()
        val restarts = mutableListOf<List<ChannelConfig>>()
        var consumed = false
        val first = launch(page, start = CoroutineStart.UNDISPATCHED) {
            manager.unlinkOwner(a).finishChannelCommit(a.platform) { restarts.add(manager.channels.value) }
            consumed = true
        }
        // The IO save completed, but delivery to the page dispatcher is still queued.
        val publish = checkNotNull(resumes.poll(10, TimeUnit.SECONDS))
        val written = manager().apply { refresh() }.channels.value
        val detached = written.single { it.id == a.id }
        assertEquals("", detached.assistantId)
        assertNotEquals(a.replyRouteId, detached.replyRouteId)
        assertTrue(ChannelRouteArchive(a.replyRouteId, a.assistantId) in detached.historicalReplyRoutes)
        assertEquals(a, manager.channels.value.first())
        first.cancel()
        val next = async(start = CoroutineStart.UNDISPATCHED) {
            manager.setEnabled(b, false).finishChannelCommit(b.platform) { restarts.add(manager.channels.value) }
        }
        assertFalse(next.isCompleted)
        publish.run()
        first.join()
        assertTrue(next.await().ok)
        val final = manager.channels.value
        assertEquals(detached, final.first())
        assertEquals(a.assistantId, final.first().conversationRouteOwner(a.replyRouteId))
        assertEquals("", final.first().conversationRouteOwner(detached.replyRouteId))
        assertFalse(final.first().acceptsReplyRoute(a.replyRouteId, automatic = true))
        assertFalse(final.first().acceptsReplyRoute(detached.replyRouteId, automatic = false))
        assertEquals(final, manager().apply { refresh() }.channels.value)
        assertEquals(listOf(written, final), restarts)
        assertFalse(consumed)
        assertFalse(final.last().enabled)
        assertEquals(b.replyRouteId, final.last().replyRouteId)
        assertFalse(manager.setEnabled(a, true).ok)
        assertFalse(manager.sendManualReply(a.id, "peer", "reply", expectedReplyRouteId = a.replyRouteId).ok)
    }

    @Test
    fun cancelledCredentialCheckDoesNotCommitOrRestart() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val manager = ChannelManager(context, emptyMap(), bindingValidator = {
            entered.complete(Unit)
            awaitCancellation()
        })
        val draft = ChannelConfig("draft", ChannelPlatform.QQ, appId = "fixture", appSecret = "synthetic", assistantId = "bot-a")
        var restarted = false
        val job = launch { manager.connectNew(draft).finishChannelCommit(draft.platform) { restarted = true } }
        withTimeout(5_000) { entered.await() }
        job.cancelAndJoin()
        assertFalse(restarted)
        assertTrue(manager.channels.value.isEmpty())
        assertTrue(manager().apply { refresh() }.channels.value.isEmpty())
    }

    @Test
    fun leavingContactSettingsDuringAllowOrMutePublishesWithoutOverwritingTheNextToast() = runBlocking {
        val manager = manager()
        val channel = connect(manager, "policy", ChannelPlatform.QQ, "bot-a")
        val queue = LinkedBlockingQueue<Runnable>()
        val page = java.util.concurrent.Executor { queue.add(it) }.asCoroutineDispatcher()
        try {
            for (allow in listOf(true, false)) {
                val before = manager.channels.value.single()
                var consumed = false
                val job = launch(page, start = CoroutineStart.UNDISPATCHED) {
                    saveContactPolicy(context, manager, before, "peer", allow)
                    consumed = true
                }
                val publish = checkNotNull(queue.poll(10, TimeUnit.SECONDS))
                val written = manager().apply { refresh() }.channels.value.single()
                assertEquals(before, manager.channels.value.single())
                assertNotEquals(before.replyPolicyVersion, written.replyPolicyVersion)
                assertEquals(allow, ChannelPolicy.allows(written, "peer"))
                assertEquals(channel.replyRouteId, written.replyRouteId)
                assertEquals(channel.assistantId, written.assistantId)
                job.cancel()
                MuseToast.show("next page")
                publish.run()
                job.join()
                assertEquals(written, manager.channels.value.single())
                assertEquals("next page", MuseToast.message.value?.text)
                assertFalse(consumed)
            }
            saveContactPolicy(context, manager, channel, "peer", true)
            assertEquals(context.getString(io.zer0.muse.R.string.channel_binding_save_failed), MuseToast.message.value?.text)
            saveContactPolicy(context, manager, manager.channels.value.single(), "peer", true)
            assertEquals(context.getString(io.zer0.muse.R.string.channel_chat_policy_updated), MuseToast.message.value?.text)
        } finally {
            MuseToast.clear()
        }
    }

    private fun manager(): ChannelManager = ChannelManager(
        context,
        mapOf(
            ChannelPlatform.QQ to sender,
            ChannelPlatform.WECLAW to sender,
            ChannelPlatform.DINGTALK to sender,
            ChannelPlatform.TELEGRAM to sender,
        ),
        bindingValidator = { ChannelValidationResult(ok = it.appSecret != "reject") },
        inboxJournal = journal,
        nowMillis = { now },
        botAvailable = { it in available },
    )

    private suspend fun connect(manager: ChannelManager, id: String, platform: ChannelPlatform, owner: String): ChannelConfig {
        assertTrue(
            manager.connectNew(
                ChannelConfig(id, platform, appId = id, appSecret = "fixture-$id", assistantId = owner),
            ).ok,
        )
        return manager.channels.value.single { it.id == id }
    }

    private fun CoroutineScope.runtime(
        manager: ChannelManager,
        generate: suspend (ChannelConfig, ChannelInbox.Inbound) -> ChannelAgentRunResult = { config, inbound ->
            ChannelAgentRunResult.Ready("${config.assistantId}:${inbound.summary}")
        },
    ): ChannelAutoReply {
        val workflows = mockk<ChannelWorkflowService>()
        coEvery { workflows.maySendPreparedResult(any(), any(), any()) } returns true
        return ChannelAutoReply(
            manager, mockk(), mockk(), context, this, mockk(), mockk(), mockk(), mockk(), workflows,
            inboxJournal = journal,
            generateForDispatch = generate,
            nowMillis = { now },
        )
    }

    private fun recordQq(
        config: ChannelConfig,
        id: String,
        peer: String,
        event: String = "gateway-envelope",
        group: Boolean = false,
        platformTime: Long = now,
    ): Boolean {
        val isoTime = java.time.Instant.ofEpochMilli(platformTime).toString()
        val fields = if (group) {
            """"group_openid":"$peer","author":{"member_openid":"member"}"""
        } else {
            """"author":{"user_openid":"$peer"}"""
        }
        val type = if (group) "GROUP_AT_MESSAGE_CREATE" else "C2C_MESSAGE_CREATE"
        val payload = """{"op":0,"t":"$type","id":"$event","d":{"id":"$id","timestamp":"$isoTime","content":"test message",$fields}}"""
        val inbound = requireNotNull(parseQqInbound(AppJson.parseToJsonElement(payload).jsonObject, config))
        return ChannelInbox.recordWithJournal(journal, inbound.source, inbound.text, "", inbound.media)
    }

    private class FixtureSender : ChannelSender {
        data class Delivery(
            val owner: String,
            val target: String?,
            val text: String,
            val messageId: String?,
            val sequence: Int?,
            val contextToken: String?,
        )

        val deliveries = mutableListOf<Delivery>()
        var failure: Throwable? = null
        var onDelivery: (Delivery) -> Unit = {}

        override suspend fun sendText(config: ChannelConfig, text: String, targetOverride: String?): Result<Unit> =
            error("A dispatch must supply its delivery context")

        override suspend fun sendText(
            config: ChannelConfig,
            text: String,
            targetOverride: String?,
            contextTokenOverride: String?,
            sourceEventIdOverride: String?,
            sourceEventSequenceOverride: Int?,
        ): Result<Unit> {
            val delivery =
                Delivery(config.assistantId, targetOverride, text, sourceEventIdOverride, sourceEventSequenceOverride, contextTokenOverride)
            deliveries += delivery
            onDelivery(delivery)
            failure?.let { return Result.failure(it) }
            return Result.success(Unit)
        }
    }
}
