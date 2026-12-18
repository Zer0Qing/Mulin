package io.zer0.muse.runtime

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.ai.ChatService
import io.zer0.ai.ProviderConfigStore
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ProviderSpecificConfig
import io.zer0.ai.core.ProviderType
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UsageTokens
import io.zer0.common.AppJson
import io.zer0.muse.MainActivity
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginFunctionInvoker
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.PluginSecurityGate
import io.zer0.muse.data.plugin.PluginPermissionTier
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.ToolPkgBundle
import io.zer0.muse.data.plugin.ToolPkgApiCompatibility
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgEvents
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgModelPurpose
import io.zer0.muse.data.plugin.ToolPkgPrompt
import io.zer0.muse.data.plugin.ToolPkgPrompts
import io.zer0.muse.data.plugin.ToolPkgStreamContext
import io.zer0.muse.data.plugin.ToolPkgUiGuard
import io.zer0.muse.data.plugin.bool
import io.zer0.muse.data.plugin.string
import io.zer0.muse.data.routing.UtilityModelBinding
import io.zer0.muse.data.session.MuseDb
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.script.SkillEngineResult
import io.zer0.muse.ui.chat.Feedback80LoopbackModel
import io.zer0.muse.ui.plugin.screenAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgHostInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val host by lazy { requireNotNull(ToolPkgHost.current()) }
    private val manager by lazy { host.manager }

    private suspend fun installed(file: File, test: suspend (PluginManager.InstalledPlugin) -> Unit) {
        MuseRuntime.ensureData(context).getOrThrow()
        check(host.enabled())
        val review = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow()
        check(review.allowed && !review.isInstallable && review.preview.toolPkgApiVersion != null)
        check(manager.findPlugin(review.preview.id) == null) { "Use a disposable device without the fixture plugin" }
        val draft = manager.installDraftFromFile(file, review.preview, allowToolPkg = true).getOrThrow()
        try {
            check(!draft.enabled && manager.loadVerifiedPlugin(draft.id) == null)
            val signed = manager.signAndEnableDraft(draft.id).getOrThrow()
            assertTrue(signed.enabled)
            assertTrue(signed.installationConfirmed)
            assertTrue(signed.signatureStatus != PluginSecurityGate.SignatureStatus.UNSIGNED)
            checkNotNull(manager.loadVerifiedPlugin(signed.id))
            test(signed)
        } finally {
            manager.uninstall(draft.id).getOrThrow()
        }
        assertTrue(manager.findPlugin(draft.id) == null)
    }

    private fun fixture(
        main: String, dependencies: Map<String, String> = emptyMap(), fields: String = "", api: String = "1.2.0",
    ): File {
        val id = "test.fixture." + UUID.randomUUID()
        val file = File.createTempFile("host-test-", ".toolpkg", context.cacheDir)
        ZipOutputStream(file.outputStream()).use { output ->
            val manifest = """{"toolpkg_id":"$id","version":"1.0.0","api_version":"$api","main":"main.js"$fields}"""
            for ((name, value) in mapOf("manifest.json" to manifest, "main.js" to main) + dependencies) {
                output.putNextEntry(ZipEntry(name))
                output.write(value.encodeToByteArray())
                output.closeEntry()
            }
        }
        return file
    }

    private fun grant(plugin: PluginManager.InstalledPlugin, cap: String, allow: Boolean = true) {
        check(cap in plugin.capabilities) { "Not declared: $cap" }
        host.ledger.grant(plugin.id, cap, allow, plugin.capabilities)
    }

    private suspend fun dispatch(p: PluginManager.InstalledPlugin, args: JsonObject) =
        host.dispatch(p.id, p.contentSha256, args).jsonObject

    private suspend fun page(p: PluginManager.InstalledPlugin, key: String) = dispatch(p, buildJsonObject {
        put("op","open")
        put("key",key)
    })

    @Test fun routedModelRecordsTrustedUsageOnceAndNeverRetries() = runBlocking(Dispatchers.IO) {
        val file = fixture(
            """
            exports.screen=ctx=>{
              const [,setReceipt]=ctx.useState("receipt",null);
              return ctx.UI.Column({},["count","skip","default","legacy","rate"].map(mode=>ctx.UI.Button({
                text:mode,onClick:async()=>{
                  const options=mode==="legacy"
                    ? {turns:[{role:"user",content:"legacy"}]}
                    : {functionType:"TRANSLATION",turns:[{kind:"USER",content:mode}]};
                  if(mode==="count")options.recordTokenUsage=true;
                  if(mode==="skip")options.recordTokenUsage=false;
                  const response=await Tools.Chat.call(options);
                  setReceipt({text:response.text,reason:response.finishReason,
                    providerReason:response.metadata.providerFinishReason});
                }
              })));
            };
            exports.registerToolPkg=()=>ToolPkg.registerToolboxUiModule({id:"model",screen:exports.screen});
            """.trimIndent(),
        )
        try {
            Feedback80LoopbackModel { index ->
                if (index == 4) Feedback80LoopbackModel.Response.rateLimited else Feedback80LoopbackModel.Response(
                    "200 OK",
                    """{"choices":[{"message":{"role":"assistant","content":"Fixture reply"},"finish_reason":"stop"}],
                       "usage":{"prompt_tokens":8,"completion_tokens":2,"total_tokens":10}}""",
                )
            }.use { server ->
                val settings = host.settings
                val previous = settings.toolPkgModelBindings()[ToolPkgModelPurpose.GREP]
                val model = Model("toolpkg-meter-fixture-${UUID.randomUUID()}", providerId = UUID.randomUUID().toString())
                val provider = ProviderConfig(
                    id = model.providerId, displayName = "Fixture model", type = ProviderType.OPENAI,
                    baseUrl = server.baseUrl, apiKey = "synthetic", models = listOf(model),
                    specific = ProviderSpecificConfig.OpenAI(),
                )
                val usage = GlobalContext.get().get<MuseDb>().usageRecordDao()
                val since = System.currentTimeMillis()
                settings.upsertProvider(provider)
                try {
                    settings.saveSelectedUtilityModel(UtilityModelBinding(provider.id, model.id), large = false)
                    installed(file) { plugin ->
                        grant(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
                        val initial = page(plugin, "module:model")
                        suspend fun call(mode: String): JsonObject {
                            val button = initial.getValue("tree").jsonObject.getValue("children").jsonArray
                                .map { it.jsonObject }.single { it.string("text") == mode }
                            return dispatch(plugin, screenAction(initial, requireNotNull(button.string("onClick")), JsonNull))
                        }
                        assertTrue(runCatching { call("count") }.isFailure)
                        assertEquals(0, server.requests.size)
                        grant(plugin, "host.model.call")
                        for (mode in listOf("count", "skip", "default", "legacy")) {
                            val receipt = call(mode).getValue("state").jsonObject.getValue("receipt").jsonObject
                            assertEquals("Fixture reply", receipt.string("text"))
                            assertEquals("stop", receipt.string("reason"))
                            assertEquals("stop", receipt.string("providerReason"))
                        }
                        assertTrue(runCatching { call("rate") }.isFailure)
                        assertEquals(5, server.requests.size)
                        val record = usage.topModelsSince(since, 50).single { it.modelId == model.id }
                        assertEquals(2, record.requests)
                        assertEquals(20L, record.totalTokens)
                    }
                } finally {
                    settings.saveSelectedUtilityModel(previous, large = false)
                    settings.deleteProvider(provider.id)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun legacyDialogNodesWorkButMessageMenuRegistrationRequiresItsOwnApi() = runBlocking(Dispatchers.IO) {
        val script = """
            exports.home=ctx=>ctx.UI.Dialog({title:"Legacy fixture"},[
              ctx.UI.AlertDialog({title:"Legacy confirmation",confirmText:"Continue"})
            ]);
            exports.open=()=>true;
            exports.registerToolPkg=()=>ToolPkg.registerToolboxUiModule({id:"legacy",screen:exports.home});
        """.trimIndent()
        val compatible = fixture(script, api = "1.0.0")
        val tooOld = fixture(
            script + "\nexports.registerToolPkg=()=>ToolPkg.registerChatMessageMenuItem({id:'legacy',title:'Test'," +
                "function:exports.open,dialog:{screen:exports.home}});",
            api = "1.0.0",
        )
        try {
            installed(compatible) { plugin ->
                grant(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
                val tree = page(plugin, "module:legacy").getValue("tree").jsonObject
                assertEquals("Dialog", tree.string("type"))
                val alert = tree.getValue("children").jsonArray.single().jsonObject
                assertEquals("AlertDialog", alert.string("type"))
                assertEquals("Continue", alert.string("confirmText"))
            }
            val refused = manager.reviewFromFile(tooOld, allowToolPkg = true).exceptionOrNull()
            assertTrue(refused?.message.orEmpty().contains("API 1.0.1"))
        } finally {
            compatible.delete()
            tooOld.delete()
        }
    }

    @Test fun providerProgressRetainsStructuredValuesWithAndWithoutLiveListener() = runBlocking(Dispatchers.IO) {
        val file = fixture(
            """
            exports.models=()=>({models:[]});
            exports.send=()=>{
              sendIntermediateResult({chunk:"first"});
              sendIntermediateResult("second");
              return {text:"final",intermediate:["returned"]};
            };
            exports.registerToolPkg=()=>ToolPkg.registerAiProvider({
              id:"fixture",listModels:{function:exports.models},sendMessage:{function:exports.send}
            });
            """.trimIndent(),
        )
        try {
            installed(file) { plugin ->
                grant(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
                grant(plugin, ToolPkgFeatures.PROVIDER)
                val args = buildJsonObject {
                    put("op", "provider")
                    put("id", "fixture")
                    put("method", "sendMessage")
                }
                val chunks = listOf(buildJsonObject { put("chunk", "first") }, JsonPrimitive("second"))
                val reported = mutableListOf<JsonElement>()
                val live = withContext(ToolPkgStreamContext { reported.add(it) }) { dispatch(plugin, args) }
                assertEquals(chunks, reported)
                assertEquals(listOf(JsonPrimitive("returned")), live.getValue("intermediate").jsonArray)
                val buffered = dispatch(plugin, args)
                assertEquals(chunks + JsonPrimitive("returned"), buffered.getValue("intermediate").jsonArray)
                assertEquals("final", buffered.string("text"))
            }
        } finally {
            file.delete()
        }
    }

    @Test fun deviceCallsFromSignedUiRequirePermissionAndForegroundChatOrigin() = runBlocking(Dispatchers.IO) {
        val file = fixture(
            """
            const {home}=require("./ui/home");
            exports.registerToolPkg=()=>ToolPkg.registerToolboxUiModule({id:"home",screen:home,title:"Device"});
            """.trimIndent(),
            mapOf("ui/home.js" to """
                exports.home=ctx=>{
                  const [status,setStatus]=ctx.useState("status","Check device API");
                  return ctx.UI.Button({text:status,onClick:async()=>{
                    try {
                      const info=await Tools.FFmpeg.info();
                      try {await Tools.System.music.status();}
                      catch (error) {setStatus(info.engine+" "+error.message);}
                    } catch (error) {setStatus(error.message);}
                  }});
                };
            """.trimIndent()),
        )
        try {
            installed(file) { plugin ->
                grant(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
                grant(plugin, "device.media")
                suspend fun click(): String {
                    val opened = page(plugin, "module:home")
                    val button = opened.getValue("tree").jsonObject
                    val response = dispatch(plugin, screenAction(opened, requireNotNull(button.string("onClick")), JsonNull))
                    return requireNotNull(response.getValue("tree").jsonObject.string("text"))
                }
                assertTrue(click().contains("android Run this device action from a foreground chat tool call"))
                grant(plugin, "device.media", false)
                assertTrue(click().contains("Missing permission: device.media"))
                manager.setEnabled(plugin.id, false).getOrThrow()
                assertTrue(runCatching { page(plugin, "module:home") }.isFailure)
            }
        } finally {
            file.delete()
        }
        Unit
    }

    @Test fun signedRouteStateAndStorageRespectRevocationAndDisable() = runBlocking(Dispatchers.IO) {
        val file = fixture(
            """
            const {home}=require("./ui/home");
            exports.registerToolPkg=()=>ToolPkg.registerToolboxUiModule({id:"home",screen:home,title:"Test"});
            """.trimIndent(),
            mapOf("ui/home.js" to """
                exports.home=ctx=>{
                  const [n,setN]=ctx.useState("n",0);
                  return ctx.UI.Button({text:"count "+n,onClick:async()=>{
                    const next=n+1;
                    localStorage.setItem("count",String(next));
                    setN(Number(localStorage.getItem("count")));
                  }});
                };
            """.trimIndent()),
        )
        try {
            installed(file) { p ->
                assertTrue(runCatching { page(p,"module:home") }.isFailure)
                grant(p, PluginCapabilityGateway.UI_INTERACTIVE)
                val first = page(p,"module:home")
                val button = first.getValue("tree").jsonObject
                assertEquals("count 0", button.string("text"))
                val click = screenAction(first, requireNotNull(button.string("onClick")), JsonNull)
                val second = dispatch(p, click)
                assertEquals("count 1", second.getValue("tree").jsonObject.string("text"))
                grant(p,"storage",false)
                assertTrue(runCatching { dispatch(p, click) }.isFailure)
                grant(p, PluginCapabilityGateway.UI_INTERACTIVE, false)
                assertTrue(runCatching { page(p,"module:home") }.isFailure)
                manager.setEnabled(p.id,false).getOrThrow()
                assertTrue(runCatching { page(p,"module:home") }.isFailure)
            }
        } finally { file.delete() }
    }

    @Test fun signedRuntimeStorageAndPureSnapshotsAcrossDeclaredVersions() = runBlocking(Dispatchers.IO) {
        fun storageFixture(api: String): File = fixture(
            "exports.registerToolPkg=()=>true;",
            mapOf("dist/sub.js" to """
                /* METADATA {"tools":[{"name":"storageProbe","parameters":[{"name":"op","type":"string"}]}]} */
                exports.storageProbe=async({op})=>{
                  if (op === "seed") localStorage.setItem("value","saved");
                  if (op === "forged") muse.bridge("toolpkg_storage",{op:"clear",packageId:"fixture.other"});
                  if (op === "clear") {
                    sessionStorage.setItem("value","live");
                    const cleared=localStorage.clear();
                    if (cleared !== undefined || sessionStorage.getItem("value") !== "live") throw Error("Bad clear scope");
                    sessionStorage.clear();
                    if (sessionStorage.length !== 0) throw Error("Session clear failed");
                  }
                  const first=performance.now();
                  Date.now=()=>{throw Error("Wall clock used");};
                  await new Promise(resolve=>setTimeout(resolve,5));
                  const second=performance.now();
                  const page=UINode.fromPageInfo({packageName:"fixture.app",activityName:"Page",
                    uiElements:{className:"Root",children:[{className:"Label",text:"receipt"}]}});
                  return {value:localStorage.getItem("value"),length:localStorage.length,
                    monotonic:Number.isFinite(first) && first>=0 && second>first,format:page.toFormattedString()};
                };
            """.trimIndent()),
            ""","subpackages":[{"id":"sub","entry":"dist/sub.js","enabled_by_default":true}]""",
            api,
        )

        suspend fun invoke(plugin: PluginManager.InstalledPlugin, op: String): SkillEngineResult {
            val verified = checkNotNull(manager.loadVerifiedPlugin(plugin.id))
            val args = buildJsonObject { put("op", op) }
            return host.execute(verified.manifest, verified.entryCode, verified.tools.single().functionName, "[$args]", 10_000)
        }

        fun result(value: SkillEngineResult): JsonObject {
            check(value is SkillEngineResult.Success) { value.toString() }
            return AppJson.parseToJsonElement(value.valueJson).jsonObject
        }

        val siblingFile = storageFixture("1.2.0")
        try {
            installed(siblingFile) { sibling ->
                grant(sibling, "storage")
                assertEquals("saved", result(invoke(sibling, "seed")).string("value"))
                for (api in ToolPkgApiCompatibility.versions) {
                    val file = storageFixture(api)
                    try {
                        installed(file) { plugin ->
                            assertEquals(api, plugin.toolPkgApi)
                            grant(plugin, "storage")
                            assertEquals("saved", result(invoke(plugin, "seed")).string("value"))
                            assertTrue(invoke(plugin, "forged") is SkillEngineResult.Error)
                            grant(plugin, "storage", false)
                            assertTrue(invoke(plugin, "clear") is SkillEngineResult.Error)
                            grant(plugin, "storage")
                            assertEquals("saved", result(invoke(plugin, "read")).string("value"))
                            val cleared = result(invoke(plugin, "clear"))
                            assertEquals(JsonNull, cleared["value"])
                            assertEquals(JsonPrimitive(0), cleared["length"])
                            assertTrue(cleared.bool("monotonic"))
                            assertEquals("fixture.app / Page\nRoot\n  Label text=\"receipt\"", cleared.string("format"))
                            assertEquals(JsonNull, result(invoke(plugin, "read"))["value"])
                            assertEquals("saved", result(invoke(sibling, "read")).string("value"))
                        }
                    } finally {
                        file.delete()
                    }
                }
            }
        } finally {
            siblingFile.delete()
        }
    }

    @Test fun scopedContextAssetsProgressAndIpc() = runBlocking(Dispatchers.IO) {
        val file = fixture(
            """exports.registerToolPkg=()=>{ToolPkg.ipc.on("add",p=>p.n+2);return true;};""",
            mapOf(
                "dist/data.txt" to "测试数据",
                "dist/sub.js" to """
                    /* METADATA {"tools":[{"name":"sample"}]} */
                    exports.sample=async()=>{
                      const ctx=getToolExecutionContext();
                      ctx.emitIntermediate("working");
                      const path=await ToolPkg.readResource("sample");
                      const data=await Tools.Files.read(path);
                      const n=await ToolPkg.ipc.call("add",{n:4});
                      const scoped=getToolSessionId();
                      return {n,content:data.content,chat:ctx.chatId,id:scoped===ctx.callId};
                    };
                """.trimIndent(),
            ),
            ""","resources":[{"key":"sample","path":"dist/data.txt"}],"subpackages":[{"id":"sub","entry":"dist/sub.js","enabled_by_default":true}]""",
        )
        try {
            installed(file) { p ->
                grant(p, ToolPkgFeatures.SESSION)
                assertTrue("resource.read" in host.ledger.grantedCapabilities(p.id,p.capabilities))
                assertTrue("resource.write" in host.ledger.grantedCapabilities(p.id,p.capabilities))
                val verified = requireNotNull(manager.loadVerifiedPlugin(p.id))
                val progress = mutableListOf<String>()
                val result = withContext(PluginSessionContext("fixture-chat", onProgress = { progress.add(it) })) {
                    PluginFunctionInvoker(context).call(
                        verified.manifest, verified.entryCode, verified.tools.single().functionName, "[{}]", null,
                    )
                }
                check(result is SkillEngineResult.Success) { result.toString() }
                val json = AppJson.parseToJsonElement(result.valueJson).jsonObject
                assertEquals(JsonPrimitive(6), json["n"])
                assertEquals("测试数据", json.string("content"))
                assertEquals("fixture-chat", json.string("chat"))
                assertTrue(json.bool("id"))
                assertEquals(listOf("working"), progress)
            }
        } finally { file.delete() }
    }

    @Test fun signedFileAliasesRespectPrivateRootsAndCurrentGrants() = runBlocking(Dispatchers.IO) {
        val script = """
            /* METADATA {"tools":[{"name":"files","parameters":[
              {"name":"mode","type":"string","required":true},{"name":"value","type":"string","required":true}
            ]}]} */
            exports.files=async({mode,value})=>{
              const path='/config/alias-fixture/notes.txt';
              const read=()=>toolCall('read_file_full',{path,start_line:2,end_line:2});
              const create=(target,newContent)=>toolCall({name:'create_file',params:{path:target,newContent}});
              const edit=(old_content,new_content)=>toolCall('tool','edit_file',{path,old_content,new_content});
              const denied=async action=>{try {await action();return false;} catch(error) {return true;}};
              if (mode==='seed') {
                const missing=await denied(()=>toolCall('make_directory',{path:'/config/alias-fixture/deep',create_parents:false}));
                const mkdir=await toolCall('make_directory',{path:'/config/alias-fixture',create_parents:true});
                const created=await create(path,'before\n'+value);
                const edited=await edit('before','after');
                return {missing,mkdir:mkdir.successful,create:created.operation.operation,
                  edit:edited.operation.operation,full:(await read()).toString(),
                  part:(await toolCall('read_file_part',{path,startLine:2,endLine:2})).content};
              }
              if (mode==='isolation') {
                return {own:(await read()).content,
                  foreign:await denied(()=>toolCall(value,'read_file_full',{path})),
                  traversal:await denied(()=>toolCall('read_file_full',{path:'/config/../../'+value+'/notes.txt'})),
                  external:await denied(()=>toolCall('file_exists',{path:'/device/fixture/notes.txt'}))};
              }
              if (mode==='writeDenied') {
                return {create:await denied(()=>create('/config/alias-fixture/denied.txt','denied')),
                  edit:await denied(()=>edit('after','denied')),
                  mkdir:await denied(()=>toolCall('make_directory',{path:'/config/alias-fixture/denied'})),
                  content:(await read()).content};
              }
              if (mode==='readDenied') {
                return {read:await denied(read), edit:await denied(()=>edit('after','denied')),
                  exists:await denied(()=>toolCall('file_exists',{path}))};
              }
              const info=await toolCall('file_info',{path});
              const listing=await toolCall('list_files',{path:'/config/alias-fixture'});
              return {content:(await read()).content,size:info.size,entry:listing.entries[0].toString(),
                count:listing.entries.length};
            };
        """.trimIndent()
        fun archive() = fixture(
            "exports.registerToolPkg=()=>true;",
            mapOf("dist/alias.js" to script),
            ""","subpackages":[{"id":"alias","entry":"dist/alias.js","enabled_by_default":true}]""",
        )
        suspend fun call(p: PluginManager.InstalledPlugin, mode: String, value: String = ""): JsonObject {
            val verified = requireNotNull(manager.loadVerifiedPlugin(p.id))
            val args = buildJsonObject { put("mode", mode); put("value", value) }
            val response = PluginFunctionInvoker(context).call(
                verified.manifest, verified.entryCode, verified.tools.single().functionName, "[$args]", null,
            )
            check(response is SkillEngineResult.Success) { response.toString() }
            return AppJson.parseToJsonElement(response.valueJson).jsonObject
        }

        val first = archive()
        val second = archive()
        try {
            installed(first) { p ->
                grant(p, "resource.read")
                grant(p, "resource.write")
                val seed = call(p, "seed", "first")
                assertTrue(seed.bool("missing"))
                assertTrue(seed.bool("mkdir"))
                assertEquals("create", seed.string("create"))
                assertEquals("replace", seed.string("edit"))
                assertEquals("after\nfirst", seed.string("full"))
                assertEquals("first", seed.string("part"))

                installed(second) { other ->
                    grant(other, "resource.read")
                    grant(other, "resource.write")
                    assertEquals("after\nsecond", call(other, "seed", "second").string("full"))
                    val isolated = call(p, "isolation", other.id)
                    assertEquals("after\nfirst", isolated.string("own"))
                    assertTrue(isolated.bool("foreign"))
                    assertTrue(isolated.bool("traversal"))
                    assertTrue(isolated.bool("external"))
                }

                grant(p, "resource.write", false)
                val writeDenied = call(p, "writeDenied")
                assertTrue(writeDenied.bool("create"))
                assertTrue(writeDenied.bool("edit"))
                assertTrue(writeDenied.bool("mkdir"))
                assertEquals("after\nfirst", writeDenied.string("content"))

                grant(p, "resource.write")
                grant(p, "resource.read", false)
                val readDenied = call(p, "readDenied")
                assertTrue(readDenied.bool("read"))
                assertTrue(readDenied.bool("edit"))
                assertTrue(readDenied.bool("exists"))

                grant(p, "resource.read")
                val final = call(p, "inspect")
                assertEquals("after\nfirst", final.string("content"))
                assertEquals("notes.txt", final.string("entry"))
                assertEquals(JsonPrimitive(11), final["size"])
                assertEquals(JsonPrimitive(1), final["count"])
            }
        } finally {
            first.delete()
            second.delete()
        }
    }

    @Test fun foregroundIpcPersistsStateUntilRevokedAndRestartsCleanly() = runBlocking(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= 33) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val file = fixture(
            """
            let count=0;
            exports.home=ctx=>ctx.UI.Button({text:"start",onClick:()=>ToolPkg.background.start()});
            exports.registerToolPkg=()=>{
              ToolPkg.registerToolboxUiModule({id:"home",screen:exports.home,title:"Fixture"});
              ToolPkg.ipc.on("count",(_,meta)=>({count:++count,caller:meta.callerContextKey}));
            };
            """.trimIndent(),
            mapOf("dist/sub.js" to """
                /* METADATA {"tools":[{"name":"counter"}]} */
                exports.counter=async()=>({
                  remote:(await ToolPkg.background.status()).state==="running",
                  value:await ToolPkg.ipc.call("count")
                });
            """.trimIndent()),
            ""","subpackages":[{"id":"sub","entry":"dist/sub.js","enabled_by_default":true}]""",
        )
        try {
            ActivityScenario.launch<Activity>(Intent(context, MainActivity::class.java)).use {
                installed(file) { plugin ->
                    grant(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
                    val route = page(plugin,"module:home")
                    val click = screenAction(route, requireNotNull(route.getValue("tree").jsonObject.string("onClick")), JsonNull)
                    assertTrue(runCatching { dispatch(plugin,click) }.isFailure)
                    grant(plugin, PluginCapabilityGateway.RUNTIME_SERVICE)
                    val verified = requireNotNull(manager.loadVerifiedPlugin(plugin.id))
                    val identity = io.zer0.muse.data.plugin.ToolPkgIdentity(plugin.id, verified.contentIdentity)
                    fun state() = io.zer0.muse.data.plugin.PluginServiceHostService.toolPkgStatus(identity)
                    suspend fun call() = host.execute(
                        verified.manifest, verified.entryCode, verified.tools.single().functionName, "[{}]", 10_000,
                    )
                    suspend fun count(expected: Int) {
                        val result = call()
                        check(result is SkillEngineResult.Success) { result.toString() }
                        val value = AppJson.parseToJsonElement(result.valueJson).jsonObject
                        assertTrue(value.bool("remote"))
                        val response = value.getValue("value").jsonObject
                        assertEquals(JsonPrimitive(expected), response["count"])
                        assertTrue(requireNotNull(response.string("caller")).startsWith("toolpkg_sandbox:"))
                    }
                    try {
                        dispatch(plugin,click)
                        withTimeout(10_000) { while (state() != "running") delay(50) }
                        count(1)
                        count(2)
                        grant(plugin, PluginCapabilityGateway.RUNTIME_SERVICE, false)
                        withTimeout(10_000) {
                            while (io.zer0.muse.data.plugin.PluginServiceHostService.toolPkgSession(identity) != null) delay(50)
                        }
                        assertTrue(call() is SkillEngineResult.Error)
                        grant(plugin, PluginCapabilityGateway.RUNTIME_SERVICE)
                        dispatch(plugin,click)
                        withTimeout(10_000) { while (state() != "running") delay(50) }
                        count(1)
                    } finally {
                        grant(plugin, PluginCapabilityGateway.RUNTIME_SERVICE, false)
                    }
                }
            }
        } finally { file.delete() }
    }

    @Test fun signedNetworkGrantRevocationClosesInFlightHttp() = checkHttpRevocation(regrant = false)

    @Test fun signedNetworkGrantRestorationCannotResumeInFlightHttp() = checkHttpRevocation(regrant = true)

    private fun checkHttpRevocation(regrant: Boolean) = runBlocking(Dispatchers.IO) {
        ServerSocket(0,1,InetAddress.getByName("127.0.0.1")).use { listener ->
            val file = fixture(
                "exports.registerToolPkg=()=>true;",
                mapOf("dist/sub.js" to """
                    /* METADATA {"tools":[{"name":"networkFixture"}]} */
                    exports.networkFixture=async()=>{
                      const response=await OkHttp.newBuilder().retryOnConnectionFailure(true).build()
                        .get("http://127.0.0.1:${listener.localPort}/fixture");
                      return {status:response.statusCode};
                    };
                """.trimIndent()),
                ""","subpackages":[{"id":"sub","entry":"dist/sub.js","enabled_by_default":true}]""",
            )
            try {
                installed(file) { plugin ->
                    grant(plugin,"network")
                    grant(plugin,PluginCapabilityGateway.NETWORK_LOCAL)
                    val verified = requireNotNull(manager.loadVerifiedPlugin(plugin.id))
                    coroutineScope {
                        val requestSent = CompletableDeferred<Unit>()
                        val peer = async {
                            listener.soTimeout = 7_000
                            listener.accept().use { socket ->
                                socket.soTimeout = 7_000
                                val input = socket.getInputStream().bufferedReader()
                                while (!input.readLine().isNullOrEmpty()) continue
                                requestSent.complete(Unit)
                                input.read()
                            }
                        }
                        val result = async {
                            host.execute(verified.manifest, verified.entryCode, verified.tools.single().functionName, "[{}]", 10_000)
                        }
                        withTimeout(7_000) { requestSent.await() }
                        grant(plugin,PluginCapabilityGateway.NETWORK_LOCAL,false)
                        if (regrant) grant(plugin, PluginCapabilityGateway.NETWORK_LOCAL)
                        assertTrue(withTimeout(5_000) { result.await() } is SkillEngineResult.Error)
                        assertEquals(-1, withTimeout(5_000) { peer.await() })
                    }
                }
            } finally {
                file.delete()
            }
        }
    }

    @Test fun workflowAndUiEntriesShareOnlyTheirOwnPrivateStore() = runBlocking(Dispatchers.IO) {
        val file = fixture(
            """
            exports.home=ctx=>{
              const [value,set]=ctx.useState("output","");
              return ctx.UI.Button({text:value || "run",onClick:async()=>{
                const wf=Tools.Workflow;
                const record=await wf.create("demo","",[{id:"start",type:"trigger",triggerType:"manual"},
                  {id:"test",type:"condition",operator:"EQ",left:4,right:4}],
                  [{sourceNodeId:"start",targetNodeId:"test"}],true);
                const ok=await wf.trigger(record.id);
                const current=await wf.get(record.id);
                await wf.disable(record.id);
                await wf.delete(record.id);
                const remaining=await wf.getAll();
                set([ok,current.totalExecutions,remaining.totalCount,"it’s 'quoted'"].join("|"));
              }});
            };
            exports.registerToolPkg=()=>ToolPkg.registerToolboxUiModule({id:"home",screen:exports.home,title:"Demo"});
            """.trimIndent(),
        )
        try {
            installed(file) { p ->
                grant(p, PluginCapabilityGateway.UI_INTERACTIVE)
                val first = page(p, "module:home")
                val button = first.getValue("tree").jsonObject
                val result = dispatch(p, screenAction(first, requireNotNull(button.string("onClick")), JsonNull))
                assertEquals("true|1|0|it’s 'quoted'",result.getValue("tree").jsonObject.string("text"))
            }
        } finally { file.delete() }
    }

    @Test fun signedPageRejectsUnavailableSourceAndCancelledPageBeforeDispatch() = runBlocking(Dispatchers.IO) {
        val file = fixture(
            """
            exports.open=ctx=>ctx.UI.Text({text:"fixture"});
            exports.registerToolPkg=()=>ToolPkg.registerUiRoute({id:"fixture",route:"fixture",screen:exports.open});
            """.trimIndent(),
        )
        try {
            installed(file) { p ->
                grant(p, PluginCapabilityGateway.UI_INTERACTIVE)
                val sessions = GlobalContext.get().get<io.zer0.muse.data.session.SessionRepository>()
                val source = sessions.createSession()
                try {
                    val request = buildJsonObject {
                        put("op", "open")
                        put("key", "route:fixture")
                    }
                    val valid = withContext(PluginSessionContext(source) + ToolPkgUiGuard { true }) {
                        dispatch(p, request)
                    }
                    assertEquals("fixture", valid.getValue("tree").jsonObject.string("text"))
                    val wrongSource = withContext(PluginSessionContext(UUID.randomUUID().toString())) {
                        runCatching { dispatch(p, request) }
                    }
                    assertEquals("The source chat is unavailable", wrongSource.exceptionOrNull()?.message)
                    val closedPage = withContext(PluginSessionContext(source) + ToolPkgUiGuard { false }) {
                        runCatching { dispatch(p, request) }
                    }
                    assertEquals("The plugin page changed", closedPage.exceptionOrNull()?.message)
                } finally {
                    sessions.deleteSession(source)
                }
            }
        } finally {
            file.delete()
        }
    }

    @Test fun estimateAndMessageTakeoverUseSeparateCapabilitiesAndStreamOnce() = runBlocking(Dispatchers.IO) {
        val file = fixture(
            """
            exports.estimate=async e=>{
              if(e.eventName!=="before_finalize_prompt") return;
              try {
                await Tools.SoftwareSettings.writeEnvironmentVariable("fixture", "unexpected");
              } catch (error) {
                return "estimated";
              }
              return "write unexpectedly succeeded";
            };
            exports.process=e=>{
              const p=e.eventPayload;
              if(p.probeOnly) return p.messageContent==="takeover" && !p.executionId;
              if(!p.executionId) throw Error("missing execution id");
              sendIntermediateResult({chunk:"first"});
              sendIntermediateResult({chunks:[" ","second"]});
              return {text:"duplicate"};
            };
            exports.registerToolPkg=()=>{
              ToolPkg.registerPromptEstimateFinalizeHook({id:"estimate",function:exports.estimate});
              ToolPkg.registerMessageProcessingPlugin({id:"process",function:exports.process});
            };
            """.trimIndent(),
        )
        try {
            installed(file) { p ->
                host.ledger.grant(p.id, ToolPkgFeatures.INPUT, true, p.capabilities, PluginPermissionTier.ONCE)
                grant(p, ToolPkgFeatures.PROMPT)
                grant(p, "config.write")
                val input = listOf(UIMessage(role = MessageRole.USER, content = "takeover"))
                val sessions = GlobalContext.get().get<io.zer0.muse.data.session.SessionRepository>()
                val sourceSession = sessions.createSession()
                try {
                    val estimate = ToolPkgPrompts.prepare(ToolPkgPrompt(input), sourceSession, "default", estimate = true)
                    assertEquals(listOf(input.single().copy(content = "estimated")), estimate.history)
                } finally {
                    sessions.deleteSession(sourceSession)
                }
                val output = requireNotNull(ToolPkgEvents.messageProcessing(input, "fixture-chat", "fixture-assistant", 100)).toList()
                assertEquals(
                    listOf("first", " ", "second"),
                    output.filterIsInstance<ChatStreamEvent.ContentDelta>().map { it.delta },
                )
                assertEquals(ChatStreamEvent.Done("stop"), output.last())
                assertEquals(null, ToolPkgEvents.messageProcessing(input, "fixture-chat", "fixture-assistant", 100))
                grant(p, ToolPkgFeatures.INPUT)
                val pending = requireNotNull(ToolPkgEvents.messageProcessing(input, "fixture-chat", "fixture-assistant", 100))
                grant(p, ToolPkgFeatures.INPUT, false)
                assertTrue(pending.toList().single() is ChatStreamEvent.Error)
                assertEquals(null, ToolPkgEvents.messageProcessing(input, "fixture-chat", "fixture-assistant", 100))
            }
        } finally { file.delete() }
    }


    private enum class OfficialSample(
        val fileName: String,
        val packageId: String,
        val version: String,
        val api: String,
        val sha256: String,
    ) {
        TRANSLATION(
            "message_translation", "com.operit.message_translation", "0.1.0", "1.0.1",
            "1568a2db40d1d4161e82c28aa7ab451e39d3c39dfb5fd1d1e60b2162361efe90",
        ),
        GUIDANCE(
            "thinking_guidance", "com.operit.thinking_guidance", "1.0.0", "1.0.0",
            "1b0b44313687f3dfc14a114e4b05e179ab512eabfc8b6cb027240606ec144327",
        ),
        WINDOW(
            "floating_window_demo", "com.operit.floating_window_demo", "0.1.0", "1.1.0",
            "75d7e8a1f359f1defc1a9853cb0712b6621c3b17cbb7e19dbd299d1cbca9b87b",
        ),
        WASM(
            "toolpkg_wasm_demo", "com.operit.examples.wasm_demo", "0.1.0", "1.0.0",
            "ba80c8db68c18cc28e9951173e8cf10e2d43533c6b176a7a640dd5caa4e4f06e",
        ),
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private suspend fun installedOfficial(
        sample: OfficialSample,
        test: suspend (PluginManager.InstalledPlugin, PluginManager.VerifiedPlugin) -> Unit,
    ) {
        val file = File(context.cacheDir, "sample-packages/${sample.fileName}.toolpkg")
        assertEquals(file.name, sample.sha256, sha256(file.readBytes()))
        val installationId = ToolPkgBundle.pluginId(sample.packageId)
        installed(file) { plugin ->
            val verified = requireNotNull(manager.loadVerifiedPlugin(plugin.id))
            val bundle = ToolPkgBundle.decode(verified.extraFiles)
            assertEquals(installationId, plugin.id)
            assertEquals(installationId, verified.manifest.id)
            assertEquals(sample.packageId, bundle.packageId)
            assertEquals(sample.version, plugin.version)
            assertEquals(sample.version, verified.manifest.version)
            assertEquals(sample.api, plugin.toolPkgApi)
            assertEquals(sample.api, bundle.api)
            assertEquals(plugin.contentSha256, verified.contentIdentity)
            assertTrue(plugin.publisherKeyFingerprint.isNotBlank())
            assertEquals(plugin.publisherKeyFingerprint, verified.publisherKeyFingerprint)
            assertTrue(plugin.signatureStatus in setOf(
                PluginSecurityGate.SignatureStatus.VALID_TRUSTED,
                PluginSecurityGate.SignatureStatus.VALID_UNTRUSTED,
            ))
            test(plugin, verified)
        }
        val permissions = host.ledger.permissionView(installationId)
        assertTrue(permissions.declaredCapabilities.isEmpty())
        assertTrue(permissions.grants.isEmpty())
    }

    @Test fun officialMenuToggleAndPromptHookAreBoundToTheCorrectPlugin() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        installedOfficial(OfficialSample.TRANSLATION) { plugin, _ ->
            assertSelectedMessageTranslation(plugin)
        }
        installedOfficial(OfficialSample.GUIDANCE) { plugin, verified ->
            assertComposedThinkingGuidance(plugin, verified)
        }
    }

    private suspend fun assertSelectedMessageTranslation(plugin: PluginManager.InstalledPlugin) {
        val koin = GlobalContext.get()
        val sessions = koin.get<SessionRepository>()
        val usage = koin.get<MuseDb>().usageRecordDao()
        val sessionId = sessions.createSession()
        val modelId = "toolpkg-translation-fixture-${UUID.randomUUID()}"
        val model = Model(modelId, providerId = UUID.randomUUID().toString())
        val selected = UIMessage(role = MessageRole.USER, content = "A 'quoted' message with\nand \"double quotes\"")
        val previousTurn = UIMessage(role = MessageRole.USER, content = "Private synthetic context ${UUID.randomUUID()}")
        val translated = "Texte traduit par le modèle de test."
        val modelGrant = "host.model.call"
        try {
            sessions.appendMessage(sessionId, previousTurn)
            sessions.appendMessage(sessionId, selected)
            val saved = sessions.getRecentMessages(sessionId, 10)
            assertEquals(listOf(previousTurn.content, selected.content), saved.map { it.content })
            val selectedMessage = saved.last()
            val beforeSession = requireNotNull(sessions.getSessionById(sessionId))
            val settings = host.settings
            val previous = settings.toolPkgModelBindings()[ToolPkgModelPurpose.GREP]
            Feedback80LoopbackModel { index ->
                if (index == 0) Feedback80LoopbackModel.Response.textCompletion("  $translated  ", UsageTokens(8, 2))
                else Feedback80LoopbackModel.Response.unexpected
            }.use { server ->
                val provider = loopbackProvider(model, server)
                settings.upsertProvider(provider)
                try {
                    settings.saveSelectedUtilityModel(UtilityModelBinding(provider.id, modelId), large = false)
                    grant(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
                    grant(plugin, ToolPkgFeatures.MESSAGE_MENU)
                    grant(plugin, modelGrant, false)
                    assertFalse(host.permitted(plugin, ToolPkgFeatures.SESSION))

                    suspend fun openTranslation(): JsonObject = withContext(PluginSessionContext(sessionId)) {
                        val dialog = dispatch(plugin, buildJsonObject {
                            put("op", "menu")
                            put("id", "translate_message")
                            put("event", buildJsonObject {
                                put("messageIndex", 1)
                                put("message", buildJsonObject {
                                    put("id", selectedMessage.id.toString())
                                    put("sender", "user")
                                    put("content", selectedMessage.content)
                                })
                            })
                        })
                        val state = dialog.getValue("state").jsonObject
                        assertEquals("AlertDialog", dialog.getValue("tree").jsonObject.string("type"))
                        assertEquals(JsonPrimitive(1), state["messageIndex"])
                        val message = state.getValue("message").jsonObject
                        assertEquals(selectedMessage.id.toString(), message.string("id"))
                        assertEquals(selected.content, message.string("content"))
                        dialog
                    }

                    suspend fun confirm(dialog: JsonObject): JsonObject = withContext(PluginSessionContext(sessionId)) {
                        val key = requireNotNull(dialog.getValue("tree").jsonObject.string("onConfirm"))
                        dispatch(plugin, screenAction(dialog, key, JsonNull))
                    }

                    suspend fun assertDenied(expectedRequests: Int) {
                        val state = confirm(openTranslation()).getValue("state").jsonObject
                        val failure = state.string("errorMessage").orEmpty()
                        assertTrue(failure, failure.contains(modelGrant))
                        assertEquals("", state.string("translatedText"))
                        assertEquals(JsonPrimitive(false), state["loading"])
                        assertEquals(expectedRequests, server.requests.size)
                    }

                    assertDenied(0)
                    grant(plugin, modelGrant)
                    assertTrue(host.permitted(plugin, modelGrant))
                    val receipt = confirm(openTranslation())
                    val state = receipt.getValue("state").jsonObject
                    assertEquals(translated, state.string("translatedText"))
                    assertEquals("", state.string("errorMessage"))
                    assertEquals(JsonPrimitive(false), state["loading"])
                    val body = receipt.getValue("tree").jsonObject.getValue("slots").jsonObject
                        .getValue("text").jsonArray.single().jsonObject
                    assertEquals("LazyColumn", body.string("type"))
                    assertEquals(
                        listOf(selected.content, translated),
                        body.getValue("children").jsonArray.map { it.jsonObject }
                            .filter { it.string("type") == "Markdown" }.map { it.string("text") },
                    )
                    val request = server.requests.single()
                    assertEquals(modelId, request.string("model"))
                    val messages = wireMessages(request)
                    assertEquals(listOf("system", "user"), messages.map { it.first })
                    val system = messages.first().second
                    val configuredGuidance = settings.getOutputGuidance()
                    val systemPrefix = if (configuredGuidance.isBlank()) "" else configuredGuidance + "\n\n"
                    assertTrue(system in listOf("Chinese", "English").map { language ->
                        systemPrefix + "Translate the user's message into $language. Return only the translated text. " +
                            "Preserve formatting and code blocks."
                    })
                    assertEquals(selected.content, messages.last().second)
                    val wire = request.toString()
                    for (privateValue in listOf(previousTurn.content, sessionId, selectedMessage.id.toString())) {
                        assertFalse(wire.contains(privateValue))
                    }
                    assertFalse("tools" in request || "tool_choice" in request)

                    grant(plugin, modelGrant, false)
                    assertFalse(host.permitted(plugin, modelGrant))
                    assertDenied(1)
                    // The fixed sample opts out of recording even when the provider returns tokens.
                    assertFalse(usage.topModelsSince(0, Int.MAX_VALUE).any { it.modelId == modelId })
                    assertEquals(beforeSession, sessions.getSessionById(sessionId))
                    assertEquals(saved, sessions.getRecentMessages(sessionId, 10))
                } finally {
                    try {
                        settings.saveSelectedUtilityModel(previous, large = false)
                    } finally {
                        settings.deleteProvider(provider.id)
                    }
                }
                assertEquals(previous, settings.toolPkgModelBindings()[ToolPkgModelPurpose.GREP])
            }
        } finally {
            sessions.deleteSession(sessionId)
        }
    }

    private suspend fun assertComposedThinkingGuidance(
        plugin: PluginManager.InstalledPlugin,
        verified: PluginManager.VerifiedPlugin,
    ) {
        val sessions = GlobalContext.get().get<SessionRepository>()
        val sessionId = sessions.createSession()
        val envKey = "OPERIT_THINKING_GUIDANCE_ENABLED"
        val systemGrant = PluginCapabilityGateway.HOOK_SYSTEM_PROMPT
        try {
            val user = UIMessage(role = MessageRole.USER, content = "Synthetic request ${UUID.randomUUID()}")
            sessions.appendMessage(sessionId, user)
            val saved = sessions.getRecentMessages(sessionId, 10)
            assertEquals(user.content, saved.single().content)
            val beforeSession = requireNotNull(sessions.getSessionById(sessionId))
            val system = UIMessage(role = MessageRole.SYSTEM, content = "Synthetic base prompt ${UUID.randomUUID()}")
            val input = ToolPkgPrompt(listOf(system) + saved)
            grant(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
            grant(plugin, ToolPkgFeatures.TOGGLE)
            grant(plugin, "config.write")
            grant(plugin, systemGrant)

            suspend fun toggle(action: String, item: JsonObject? = null) = dispatch(plugin, buildJsonObject {
                put("op", "toggle")
                if (item != null) put("id", item.string("hook"))
                put("event", buildJsonObject {
                    put("action", action)
                    if (item != null) put("toggleId", item.string("id"))
                })
            })
            suspend fun readToggle(): JsonObject = toggle("create").getValue("toggles").jsonArray.single().jsonObject.also {
                assertEquals("thinking_guidance", it.string("id"))
                assertEquals("thinking_guidance_menu", it.string("hook"))
            }
            suspend fun setEnabled(enabled: Boolean) {
                val item = readToggle()
                val checked = item.bool("checked")
                if (checked != enabled) {
                    toggle("toggle", item)
                    assertEquals(!checked, readToggle().bool("checked"))
                }
                assertEquals(enabled, readToggle().bool("checked"))
            }
            suspend fun prepare(estimate: Boolean = false) =
                ToolPkgPrompts.prepare(input, sessionId, "default", estimate)

            val model = Model("toolpkg-guidance-fixture", providerId = UUID.randomUUID().toString())
            val output = "Synthetic guidance response"
            Feedback80LoopbackModel { index ->
                if (index < 2) Feedback80LoopbackModel.Response.textCompletion(output)
                else Feedback80LoopbackModel.Response.unexpected
            }.use { server ->
                val provider = loopbackProvider(model, server)
                val service = ChatService(object : ProviderConfigStore {
                    override suspend fun get(): ProviderConfig = provider
                })
                suspend fun send(prompt: ToolPkgPrompt) {
                    val reply = service.completeText(
                        messages = prompt.modelHistory(), model = model, providerConfig = provider, singleAttempt = true,
                    )
                    assertEquals(output, reply.text)
                }

                setEnabled(false)
                val disabled = prepare()
                assertEquals(input, disabled)
                assertEquals(input, prepare(estimate = true))
                send(disabled)

                setEnabled(true)
                assertEquals("true", manager.toolPkgSettingsEnvironmentValue(verified, envKey))
                val enabled = prepare()
                val prefix = system.content + "\n\n"
                val enhanced = enabled.modelHistory().first().content
                assertTrue(enhanced.startsWith(prefix))
                val suffix = enhanced.removePrefix(prefix)
                assertTrue(sha256(suffix.encodeToByteArray()) in setOf(
                    "8c57989efe17a2eccb454c65217373e39ed7f749614a33f9e74a19c7b22b6644",
                    "32acc1c006b4dc33b96eb29ad37e33a8dd8cb7bda5fa7526f0cfc608a881b62a",
                ))
                assertEquals(listOf(system.copy(content = enhanced)) + saved, enabled.modelHistory())
                val permissionRevision = host.ledger.permissions.value
                val audit = host.ledger.recentAudit().filter { it.pluginId == plugin.id }
                assertEquals(enabled, prepare(estimate = true))
                assertEquals(permissionRevision, host.ledger.permissions.value)
                assertEquals(audit, host.ledger.recentAudit().filter { it.pluginId == plugin.id })
                assertEquals("true", manager.toolPkgSettingsEnvironmentValue(verified, envKey))
                assertEquals(1, server.requests.size)
                send(enabled)
                assertEquals(
                    listOf(
                        listOf("system" to system.content, "user" to user.content),
                        listOf("system" to enhanced, "user" to user.content),
                    ),
                    server.requests.map(::wireMessages),
                )

                grant(plugin, systemGrant, false)
                assertFalse(host.permitted(plugin, systemGrant))
                assertTrue(readToggle().bool("checked"))
                assertEquals(input, prepare())
                assertEquals(input, prepare(estimate = true))
                setEnabled(false)
                assertEquals("false", manager.toolPkgSettingsEnvironmentValue(verified, envKey))
                assertEquals(2, server.requests.size)
                assertEquals(beforeSession, sessions.getSessionById(sessionId))
                assertEquals(saved, sessions.getRecentMessages(sessionId, 10))
            }
        } finally {
            sessions.deleteSession(sessionId)
        }
    }

    private fun loopbackProvider(model: Model, server: Feedback80LoopbackModel) = ProviderConfig(
        id = model.providerId, displayName = "Fixture model", type = ProviderType.OPENAI,
        baseUrl = server.baseUrl, apiKey = "synthetic", models = listOf(model),
        specific = ProviderSpecificConfig.OpenAI(),
    )

    private fun wireMessages(request: JsonObject): List<Pair<String, String>> =
        request.getValue("messages").jsonArray.map { element ->
            val message = element.jsonObject
            requireNotNull(message.string("role")) to requireNotNull(message.string("content"))
        }

    @Test fun suppliedOfficialWindowAndWasmSamples() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        installedOfficial(OfficialSample.WINDOW) { plugin, _ ->
            grant(plugin, ToolPkgFeatures.OVERLAY)
            grant(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
            host.windows.attach(true)
            try {
                var screen = page(plugin, "module:floating_window_demo")
                suspend fun tap(name: String) {
                    val button = screen.getValue("tree").jsonObject.getValue("children").jsonArray.map { it.jsonObject }
                        .first { it.string("text")?.startsWith(name) == true }
                    screen = dispatch(plugin, screenAction(screen, requireNotNull(button.string("onClick")), JsonNull))
                }
                fun status() = requireNotNull(screen.getValue("state").jsonObject.string("status"))
                fun window() = host.windows.windows.value.single { it.owner == plugin.id }
                tap("capabilities()")
                assertTrue(status().startsWith("capabilities: "))
                val capabilities = AppJson.parseToJsonElement(status().removePrefix("capabilities: ")).jsonObject
                assertEquals("application", capabilities.string("scope"))
                assertTrue(capabilities.bool("applicationOverlay"))
                assertFalse(capabilities.bool("systemOverlay"))
                tap("open()")
                val opened = window()
                assertTrue(opened.visible)
                assertFalse(opened.system)
                assertEquals(plugin.contentSha256, opened.identity)
                val tree = opened.screen.getValue("tree").jsonObject
                val click = tree.getValue("children").jsonArray.last().jsonObject.string("onClick")
                val changed = dispatch(plugin, screenAction(opened.screen, requireNotNull(click), JsonNull))
                assertEquals(JsonPrimitive(1), changed.getValue("state").jsonObject["count"])
                assertTrue(host.windows.update(opened, changed))
                tap("update()")
                assertEquals(JsonPrimitive(80), window().options["x"])
                tap("hide()")
                assertFalse(window().visible)
                tap("show()")
                assertTrue(window().visible)
                assertEquals(opened.instance, window().instance)
                tap("list()")
                assertTrue(status().startsWith("list: "))
                val listed = AppJson.parseToJsonElement(status().removePrefix("list: ")).jsonArray.single().jsonObject
                assertEquals(opened.id, listed.string("id"))
                tap("close()")
                assertTrue(host.windows.windows.value.isEmpty())
                grant(plugin, ToolPkgFeatures.OVERLAY, false)
                tap("open()")
                assertTrue(status().contains(ToolPkgFeatures.OVERLAY))
                assertTrue(host.windows.windows.value.isEmpty())
            } finally {
                host.windows.attach(false)
                host.windows.retain { it.owner != plugin.id }
            }
        }
        installedOfficial(OfficialSample.WASM) { plugin, verified ->
            val source = requireNotNull(verified.toolPkgArchive)
            assertEquals(OfficialSample.WASM.sha256, sha256(source.readBytes()))
            ZipFile(source).use { zip ->
                assertEquals(200L, requireNotNull(zip.getEntry("modules/core.wasm")).size)
            }
            grant(plugin, PluginCapabilityGateway.UI_INTERACTIVE)
            val page = page(plugin, "function:nth_prime")
            val controls = page.getValue("tree").jsonObject.getValue("children").jsonArray
            val edit = requireNotNull(controls.first().jsonObject.string("onChange"))
            val next = dispatch(plugin, screenAction(page, edit, JsonPrimitive("""{"index":10}""")))
            val click = requireNotNull(controls.last { it.jsonObject["onClick"] != null }.jsonObject.string("onClick"))
            val result = dispatch(plugin, screenAction(next, click, JsonNull))
            val out = result.getValue("state").jsonObject.string("output")
            assertEquals(JsonPrimitive(29), AppJson.parseToJsonElement(requireNotNull(out)).jsonObject["prime"])
        }
    }
}
