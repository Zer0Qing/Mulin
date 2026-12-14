package io.zer0.muse.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatRequest
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgProviderAdapter
import io.zer0.muse.data.plugin.ToolPkgProviderService
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgProviderInstrumentedTest {
    @Test fun signedProviderRoutesAndRevokesActiveGeneration() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MuseRuntime.ensureData(context).getOrThrow()
        val koin = GlobalContext.get()
        val host = requireNotNull(ToolPkgHost.current())
        val provider = koin.get<ToolPkgProviderService>()
        val chats = koin.get<SessionRepository>()
        val session = chats.createSession()
        val archive = fixture(context)
        var installed: PluginManager.InstalledPlugin? = null
        var route: io.zer0.ai.core.ProviderConfig? = null
        try {
            val preview = host.manager.reviewFromFile(archive, allowToolPkg = true).getOrThrow().preview
            val draft = host.manager.installDraftFromFile(archive, preview, allowToolPkg = true).getOrThrow()
            installed = draft
            val signed = host.manager.signAndEnableDraft(draft.id).getOrThrow()
            installed = signed
            for (capability in listOf(ToolPkgFeatures.PROVIDER, "network")) {
                host.ledger.grant(signed.id, capability, true, signed.capabilities)
            }
            val entry = provider.discover().single { it.packageId == signed.id }
            val approved = provider.authorize(entry, null, "https://provider.invalid/v1", "fixture-key", false)
            route = approved
            provider.test(approved)
            val ready = provider.refreshModels(approved)
            route = ready
            val model = ready.models.single()
            val service = koin.get<ChatService>()
            val turns = listOf(UIMessage(role = MessageRole.USER, content = "fixture input"))
            val adapter = provider.provider(ready) as? ToolPkgProviderAdapter ?: error("Wrong adapter")
            assertEquals(4, adapter.calculateInputTokens(ChatRequest(turns, model, sessionId = session)))
            val first = service.streamChat(turns, model = model, sessionId = session).toList()
            assertEquals(listOf("first ", "second"), first.filterIsInstance<ChatStreamEvent.ContentDelta>().map { it.delta })
            assertEquals(4, first.filterIsInstance<ChatStreamEvent.UsageDelta>().last().usage.promptTokens)
            assertTrue(first.last() is ChatStreamEvent.Done)

            host.ledger.grant(signed.id, PluginCapabilityGateway.UI_INTERACTIVE, true, signed.capabilities)
            val trial = host.dispatch(
                signed.id,
                signed.contentSha256,
                buildJsonObject {
                    put("op", "provider")
                    put("id", "provider")
                    put("method", "testConnection")
                    put("event", buildJsonObject { put("config", buildJsonObject { put("apiKey", "") }) })
                },
            )
            assertEquals(JsonPrimitive(false), trial.jsonObject["success"])

            val moved = provider.authorize(entry, ready, "https://provider.invalid/v2", "", false)
            route = moved
            assertFalse(provider.isAuthorized(ready))
            assertTrue(runCatching { provider.test(moved) }.isFailure)
            val current = provider.authorize(entry, moved, "https://provider.invalid/v2", "fixture-key", false)
            route = current
            provider.test(current)

            val revoked = withTimeout(15_000L) {
                service.streamChat(turns, model = model, sessionId = session).onEach { event ->
                    if (event == ChatStreamEvent.ContentDelta("first ")) provider.revoke(current)
                }.toList()
            }
            assertTrue(revoked.last() is ChatStreamEvent.Error)
            assertFalse(revoked.any { it == ChatStreamEvent.ContentDelta("second") })
            assertFalse(provider.isAuthorized(current))
            host.manager.uninstall(signed.id).getOrThrow()
            installed = null
            assertTrue(service.streamChat(turns, model = model, sessionId = session).toList().single() is ChatStreamEvent.Error)
        } finally {
            route?.let {
                provider.revoke(it)
                host.settings.deleteProvider(it.id)
            }
            installed?.let { host.manager.uninstall(it.id).getOrThrow() }
            chats.deleteSession(session)
            archive.delete()
        }
    }

    private fun fixture(context: Context): File {
        val file = File.createTempFile("provider-fixture-", ".toolpkg", context.cacheDir)
        val id = "test.provider." + UUID.randomUUID()
        val manifest = """{"toolpkg_id":"$id","version":"1.0.0","api_version":"1.0.0","main":"main.js"}"""
        val script = """
            exports.models = () => ({models:[{id:"fixture-model",name:"Fixture"}]});
            exports.connection = async event => {
              const config = event.eventPayload.config;
              if (config.modelName === "allow-fixture-network") await fetch(config.apiEndpoint);
              return {success:config.apiKey === "fixture-key"};
            };
            exports.tokens = () => ({tokens:4});
            exports.reply = async event => {
              if (event.eventPayload.config.apiKey !== "fixture-key") return {success:false};
              sendIntermediateResult({chunk:"first ",usage:{input:4,attempt:1}});
              await new Promise(resolve => setTimeout(resolve,1500));
              sendIntermediateResult({chunk:"second"});
              return {text:"first second",usage:{output:2,attempt:1}};
            };
            exports.registerToolPkg = () => ToolPkg.registerAiProvider({
              id:"provider",displayName:"Fixture",listModels:{function:exports.models},
              testConnection:{function:exports.connection}, calculateInputTokens:{function:exports.tokens},
              sendMessage:{function:exports.reply}
            });
        """.trimIndent()
        ZipOutputStream(file.outputStream()).use { out ->
            for ((name, content) in mapOf("manifest.json" to manifest, "main.js" to script)) {
                out.putNextEntry(ZipEntry(name))
                out.write(content.encodeToByteArray())
                out.closeEntry()
            }
        }
        return file
    }
}
