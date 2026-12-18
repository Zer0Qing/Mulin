package io.zer0.muse.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ModelAbility
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.ToolDefinition
import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginPermissionTier
import io.zer0.muse.data.plugin.ToolPkgEvents
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgPrompt
import io.zer0.muse.data.plugin.ToolPkgPrompts
import io.zer0.muse.data.plugin.string
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.chat.Feedback80LoopbackModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgPromptInstrumentedTest {
    @Test fun signedPromptHooksUseLiveSourceAndConsent() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        MuseRuntime.ensureData(context).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        val sessions = GlobalContext.get().get<SessionRepository>()
        val sessionId = sessions.createSession()
        val archive = fixture(context)
        try {
            val review = host.manager.reviewFromFile(archive, allowToolPkg = true).getOrThrow()
            val draft = host.manager.installDraftFromFile(archive, review.preview, allowToolPkg = true).getOrThrow()
            try {
                val system = UIMessage(role = MessageRole.SYSTEM, content = "base")
                val user = UIMessage(role = MessageRole.USER, content = "fixture")
                val read = ToolDefinition("test_read", "original", """{"type":"object"}""")
                val write = ToolDefinition("test_write", "original", """{"type":"object"}""")
                val input = ToolPkgPrompt(listOf(system, user), listOf(read, write))
                suspend fun prepare(estimate: Boolean = false) = ToolPkgPrompts.prepare(input, sessionId, "default", estimate)
                assertEquals(input, prepare())
                val signed = host.manager.signAndEnableDraft(draft.id).getOrThrow()
                val grants = host.ledger
                fun change(capability: String, allowed: Boolean = true, tier: PluginPermissionTier = PluginPermissionTier.ALWAYS) {
                    check(capability in signed.capabilities)
                    grants.grant(signed.id, capability, allowed, signed.capabilities, tier)
                }
                assertEquals(input, prepare())
                change(ToolPkgFeatures.SESSION)
                change(PluginCapabilityGateway.HOOK_SYSTEM_PROMPT)
                assertEquals(listOf("base\n\nworldbook", "fixture"), prepare().modelHistory().map { it.content })
                change(ToolPkgFeatures.PROMPT, tier = PluginPermissionTier.ONCE)
                val estimateWithOnce = prepare(estimate = true)
                assertEquals(listOf("base\n\nworldbook", "fixture"), estimateWithOnce.modelHistory().map { it.content })
                assertEquals(listOf(read, write), estimateWithOnce.modelTools())
                val prepared = prepare()
                assertEquals(
                    listOf("base\n\nworldbook\n\ncomposed tool prompt", "fixture + finalized"),
                    prepared.modelHistory().map { it.content },
                )
                assertEquals(listOf(read.copy(description = "revised")), prepared.modelTools())
                assertModelReceivesPreparedPrompt(prepared)
                assertEquals(listOf(read, write), prepare().modelTools())
                change(ToolPkgFeatures.PROMPT)
                change("chat.read")
                change("resource.write", tier = PluginPermissionTier.ONCE)
                val priorAudit = grants.recentFor(signed.id)
                val estimated = prepare(estimate = true)
                assertEquals(priorAudit, grants.recentFor(signed.id))
                assertTrue("resource.write" in grants.grantedCapabilities(signed.id, signed.capabilities))
                assertEquals(
                    listOf("base\n\nworldbook\n\ncomposed tool prompt", "fixture + estimated"),
                    estimated.modelHistory().map { it.content },
                )
                assertEquals(prepared.modelTools(), estimated.modelTools())
                assertEquals(input, ToolPkgPrompts.prepare(input, "missing-source", "default"))
                assertEquals(input, ToolPkgPrompts.prepare(input, sessionId, "different-assistant"))

                change(ToolPkgFeatures.CHAT_EVENTS)
                change("resource.read", false)
                assertFalse(
                    ToolPkgEvents.deliver("ChatViewHook", ToolPkgFeatures.CHAT_EVENTS, "view_opened", sessionId = sessionId)
                        .single().jsonObject.containsKey("workspacePath"),
                )
                change("resource.read")
                val view = ToolPkgEvents.deliver("ChatViewHook", ToolPkgFeatures.CHAT_EVENTS, "view_opened", sessionId = sessionId)
                    .single().jsonObject
                assertTrue(view.string("workspacePath").orEmpty().startsWith("/chat-workspace/"))
                assertEquals("android", view.string("workspaceEnv"))
                assertEquals(sessionId, view.string("chatId"))

                val waiting = input.copy(history = listOf(system, user.copy(content = "wait")))
                val cancelled = try {
                    withTimeout(600) { ToolPkgPrompts.prepare(waiting, sessionId, "default") }
                    false
                } catch (_: TimeoutCancellationException) {
                    true
                }
                assertTrue(cancelled)
                change(ToolPkgFeatures.PROMPT, false)
                change(PluginCapabilityGateway.HOOK_SYSTEM_PROMPT, false)
                assertEquals(input, prepare())
            } finally {
                host.manager.uninstall(draft.id).getOrThrow()
            }
        } finally {
            archive.delete()
            sessions.deleteSession(sessionId)
        }
    }

    private suspend fun assertModelReceivesPreparedPrompt(prepared: ToolPkgPrompt) {
        Feedback80LoopbackModel {
            Feedback80LoopbackModel.Response.completion("""{"role":"assistant","content":"Fixture reply"}""", "stop")
        }.use { server ->
            val model = Model(id = "fixture-model", providerId = "fixture-signed-prompt", abilities = setOf(ModelAbility.TOOL))
            val config = ProviderConfig(
                id = model.providerId,
                displayName = "Fixture model",
                type = ProviderType.OPENAI,
                baseUrl = server.baseUrl,
                apiKey = "synthetic",
                models = listOf(model),
                specific = ProviderSpecificConfig.OpenAI(),
            )
            val service = ChatService(object : ProviderConfigStore {
                override suspend fun get(): ProviderConfig = config
            })
            service.completeText(messages = prepared.modelHistory(), model = model, tools = prepared.modelTools())
            val request = server.requests.single()
            assertEquals(
                prepared.modelHistory().map { it.content },
                request.getValue("messages").jsonArray.map { it.jsonObject.string("content") },
            )
            val function = request.getValue("tools").jsonArray.single().jsonObject.getValue("function").jsonObject
            assertEquals("test_read", function.string("name"))
            assertEquals("revised", function.string("description"))
            assertEquals("object", function.getValue("parameters").jsonObject.string("type"))
        }
    }

    private fun fixture(context: Context): File {
        val file = File.createTempFile("toolpkg-prompt-", ".toolpkg", context.cacheDir)
        val id = "test.prompt.${UUID.randomUUID()}"
        val manifest = """{"toolpkg_id":"$id","version":"1.0.0","api_version":"1.0.0","main":"main.js"}"""
        val script = """
            exports.view=e=>e.eventPayload;
            exports.system=e=>({systemPrompt:e.eventPayload.systemPrompt+'\n\nworldbook'});
            exports.tools=e=>{
              if(!e.eventPayload.chatId || e.eventPayload.functionType!=='CHAT' || e.eventPayload.modelParameters) throw Error('bad payload');
              if(e.eventName==='before_compose_tool_prompt') return 'composed';
              if(e.eventName==='filter_tool_prompt_items') return {availableTools:[{name:'test_read',description:'revised'}]};
              if(e.eventName==='filter_tool_call_tools') return {availableTools:[{name:'test_read'},{name:'not_authorized'}]};
              if(e.eventPayload.processedInput==='wait') return new Promise(resolve=>setTimeout(resolve,3000));
              return e.eventPayload.toolPrompt+' tool prompt';
            };
            exports.final=e=>e.eventPayload.processedInput+' + finalized';
            exports.estimate=async e=>{
              localStorage.getItem('missing-fixture-key');
              const listDenied=await Tools.Chat.listAll().then(()=>false,()=>true);
              const writeDenied=await Tools.Files.mkdir('/config/estimate-write').then(()=>false,()=>true);
              if(!listDenied || !writeDenied) throw Error('estimate access exceeded read scope');
              return e.eventPayload.processedInput+' + estimated';
            };
            exports.registerToolPkg=()=>{
              ToolPkg.registerChatViewHook({id:'view',function:exports.view});
              ToolPkg.registerSystemPromptComposeHook({id:'system',event:'after_compose_system_prompt',function:exports.system});
              ToolPkg.registerToolPromptComposeHook({id:'tools',function:exports.tools});
              ToolPkg.registerPromptFinalizeHook({id:'send',event:'before_send_to_model',function:exports.final});
              ToolPkg.registerPromptEstimateFinalizeHook({id:'estimate',event:'before_send_to_model',function:exports.estimate});
            };
            // A package may ask to use its own files after the host binds a chat view.
            exports.workspace=path=>Tools.Files.exists(path,'android');
        """.trimIndent()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, body) in mapOf("manifest.json" to manifest, "main.js" to script)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(body.encodeToByteArray())
                zip.closeEntry()
            }
        }
        return file
    }
}
