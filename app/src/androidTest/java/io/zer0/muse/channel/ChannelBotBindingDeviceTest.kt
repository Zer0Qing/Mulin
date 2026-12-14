package io.zer0.muse.channel

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderType
import io.zer0.common.AppJson
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantEntity
import io.zer0.muse.data.assistant.AssistantRepository
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ChannelBotBindingDeviceTest {
    private data class Receipt(val bot: String, val target: String?, val message: String?, val sequence: Int?, val text: String)

    @Test
    fun registeredChannelRepliesOnItsFirstInboundAndRejectsAnOldOwner() = runBlocking {
        exerciseBinding(useProviders = false)
    }

    @Test
    fun connectedBotsSendToTheirOwnLoopbackModels() = runBlocking {
        exerciseBinding(useProviders = true)
    }

    private suspend fun kotlinx.coroutines.CoroutineScope.exerciseBinding(useProviders: Boolean) {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val storage = File(target.cacheDir, "channel-device-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(target) {
            override fun getFilesDir(): File = storage
            override fun getApplicationContext(): Context = this
        }
        val journal = ChannelInboxJournal()
        journal.attach(storage.resolve("inbox.json"), storage.resolve("event_ids.json"))
        ChannelConversationStore.attach(context)
        ChannelContactMetaStore.attach(context)
        val deliveries = mutableListOf<Receipt>()
        val sender = object : ChannelSender {
            override suspend fun sendText(config: ChannelConfig, text: String, targetOverride: String?): Result<Unit> =
                error("The test only permits anchored replies")

            override suspend fun sendText(
                config: ChannelConfig,
                text: String,
                targetOverride: String?,
                contextTokenOverride: String?,
                sourceEventIdOverride: String?,
                sourceEventSequenceOverride: Int?,
            ): Result<Unit> {
                deliveries += Receipt(config.assistantId, targetOverride, sourceEventIdOverride, sourceEventSequenceOverride, text)
                return Result.success(Unit)
            }
        }
        val manager = ChannelManager(
            context,
            mapOf(ChannelPlatform.QQ to sender),
            bindingValidator = { ChannelValidationResult(ok = true, botName = "Test bot") },
            inboxJournal = journal,
            botAvailable = { it in setOf("device-a", "device-b") },
        )
        val koin = GlobalContext.get()
        val settings = koin.get<SettingsRepository>()
        val assistants = koin.get<AssistantRepository>()
        val arguments = InstrumentationRegistry.getArguments()
        if (useProviders) {
            listOf("a", "b").forEach { label ->
                val port = requireNotNull(arguments.getString("fixturePort" + label.uppercase())).toInt()
                val providerId = "fixture-device-provider-$label"
                val modelId = "device-model-$label"
                settings.upsertProvider(
                    ProviderConfig(
                        id = providerId,
                        displayName = providerId,
                        type = ProviderType.OPENAI,
                        baseUrl = "http://127.0.0.1:$port/v1",
                        apiKey = "synthetic-device-$label",
                        models = listOf(Model(id = modelId, providerId = providerId)),
                    ),
                )
                assistants.upsert(AssistantEntity("device-$label", "Device BOT $label", modelId = modelId, providerId = providerId))
            }
        }
        val runtime = ChannelAutoReply(
            manager, koin.get(), koin.get(), context, this, koin.get(), koin.get(), koin.get(),
            koin.get(), koin.get(), inboxJournal = journal,
            generateForDispatch = if (useProviders) {
                null
            } else {
                { config, _ -> ChannelAgentRunResult.Ready("reply by ${config.assistantId}") }
            },
        )
        try {
            exerciseRouting(manager, journal, runtime, deliveries)
        } finally {
            if (useProviders) {
                for (label in listOf("a", "b")) {
                    assistants.delete("device-$label")
                    settings.deleteProvider("fixture-device-provider-$label")
                }
            }
        }
    }

    private suspend fun exerciseRouting(
        manager: ChannelManager,
        journal: ChannelInboxJournal,
        runtime: ChannelAutoReply,
        deliveries: List<Receipt>,
    ) {
        val draft =
            ChannelConfig(
                "device-channel",
                ChannelPlatform.QQ,
                appId = "synthetic-account",
                appSecret = "fixture",
                assistantId = "device-a",
            )
        assertTrue(manager.connectNew(draft).ok)
        val first = manager.channels.value.single()
        assertTrue(record(journal, first, "first"))
        assertFalse(record(journal, first, "first"))
        assertTrue(runtime.drainOnePending())
        assertEquals(listOf(Receipt("device-a", "peer", "first", 1, "reply by device-a")), deliveries)
        assertTrue(record(journal, first, "stale"))
        assertTrue(manager.saveEditedBinding(first.copy(assistantId = "device-b")).ok)
        assertFalse(manager.unlinkOwner(first).ok)
        assertTrue(runtime.drainOnePending())
        val second = manager.channels.value.single()
        assertTrue(record(journal, second, "next"))
        assertTrue(runtime.drainOnePending())
        assertEquals(
            listOf(
                Receipt("device-a", "peer", "first", 1, "reply by device-a"),
                Receipt("device-b", "peer", "next", 1, "reply by device-b"),
            ),
            deliveries,
        )
        assertTrue(record(journal, second, "manual"))
        val sent = manager.sendManualReply(second.id, "peer", "manual answer", expectedReplyRouteId = second.replyRouteId)
        assertTrue(sent.ok)
        assertTrue(ChannelContactMetaStore.isAiPaused(second.replyScope, "peer"))
        assertFalse(manager.sendManualReply(second.id, "peer", "duplicate", expectedReplyRouteId = second.replyRouteId).ok)
        assertTrue(runtime.drainOnePending())
        assertEquals(Receipt("device-b", "peer", "manual", 1, "manual answer"), deliveries.last())
        assertEquals(3, deliveries.size)
    }

    private fun record(journal: ChannelInboxJournal, config: ChannelConfig, id: String): Boolean {
        val timestamp = Instant.now().toString()
        val packet = """{"op":0,"t":"C2C_MESSAGE_CREATE","d":{"id":"$id","timestamp":"$timestamp","content":"fixture","author":{"user_openid":"peer"}}}"""
        val event = requireNotNull(parseQqInbound(AppJson.parseToJsonElement(packet).jsonObject, config))
        return ChannelInbox.recordWithJournal(journal, event.source, event.text, "", event.media)
    }
}
