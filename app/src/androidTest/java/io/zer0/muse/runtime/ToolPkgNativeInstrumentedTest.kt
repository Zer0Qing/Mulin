package io.zer0.muse.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.PluginFunctionInvoker
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgNativeInstrumentedTest {
    @Test fun signedFixtureFindsNodesAndCannotUseRawDeviceBridge() = runBlocking(Dispatchers.IO) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        val context = ApplicationProvider.getApplicationContext<Context>()
        MuseRuntime.ensureData(context).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val id = "test.native." + UUID.randomUUID()
        val file = File.createTempFile("native-fixture-", ".toolpkg", context.cacheDir)
        val rejected = File.createTempFile("native-rejected-", ".toolpkg", context.cacheDir)
        val manifest = """
            {"toolpkg_id":"$id","version":"1.0.0","api_version":"1.2.0","main":"main.js",
             "subpackages":[{"id":"fixture","entry":"fixture.js","enabled_by_default":true}]}
        """.trimIndent()
        val fixture = """
            /* METADATA {"tools":[{"name":"probe"}]} */
            exports.probe=async()=>{
              // NativeInterface.callTool("","screen_read","{}");
              const mention='NativeInterface.callTool("","screen_read","{}")';
              const page=await Tools.UI.getPageInfo({
                packageName:"fixture.synthetic",activityName:"Fixture",
                uiElements:{className:"Panel",children:[{text:"Open",resourceId:"fixture:id/open",bounds:"[4,6][12,14]"}]}
              });
              const node=UINode.fromPageInfo(page).findById("id/open");
              const app=await new Android().packageManager.getList();
              const calc=await Tools.calc("6*7").then(receipt=>receipt.result,()=>false);
              const native=JSON.parse(NativeInterface.callTool("","calculate",'{"expression":"6*7"}'));
              const asyncNative=await new Promise(resolve=>{
                window.nativeCalcDone=(payload,failed)=>resolve({receipt:JSON.parse(payload),failed});
                NativeInterface.callToolAsync("nativeCalcDone","","calculate",'{"expression":"6*7"}');
              });
              let swipe;
              try { await Tools.UI.swipe(1,2,3,4); } catch (e) { swipe=e.message.includes("approved"); }
              return {parent:node.parent.className, center:node.centerPoint.x, calc,
                pkg:app[0],swipe,mention,native,asyncNative};
            };
        """.trimIndent()
        try {
            fun archive(target: File, script: String) {
                ZipOutputStream(target.outputStream()).use { output ->
                    for ((name, contents) in mapOf(
                        "manifest.json" to manifest,
                        "main.js" to "exports.registerToolPkg=()=>{};",
                        "fixture.js" to script,
                    )) {
                        output.putNextEntry(ZipEntry(name))
                        output.write(contents.encodeToByteArray())
                        output.closeEntry()
                    }
                }
            }
            archive(rejected, fixture + "\nNativeInterface.callTool(\"\",\"screen_read\",\"{}\");")
            val denial = manager.reviewFromFile(rejected, allowToolPkg = true).exceptionOrNull()
            assertTrue(denial?.message.orEmpty().contains("native bridge"))
            archive(file, fixture)
            val review = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow()
            val draft = manager.installDraftFromFile(file, review.preview, allowToolPkg = true).getOrThrow()
            try {
                val plugin = manager.signAndEnableDraft(draft.id).getOrThrow()
                val capability = "host.tool.invoke"
                host.ledger.grant(plugin.id, capability, true, plugin.capabilities)
                suspend fun probe() = requireNotNull(manager.loadVerifiedPlugin(plugin.id)).let { verified ->
                    val response = PluginFunctionInvoker(context).call(
                        verified.manifest,
                        verified.entryCode,
                        verified.tools.single().functionName,
                        "[{}]",
                        null,
                    )
                    check(response is SkillEngineResult.Success) { response.toString() }
                    AppJson.parseToJsonElement(response.valueJson).jsonObject
                }
                val initial = probe()
                assertEquals(JsonPrimitive("Panel"), initial["parent"])
                assertEquals(JsonPrimitive(8), initial["center"])
                assertEquals(JsonPrimitive(42), initial["calc"])
                assertEquals(JsonPrimitive(context.packageName), initial["pkg"])
                assertEquals(JsonPrimitive(true), initial["swipe"])
                assertEquals(JsonPrimitive("NativeInterface.callTool(\"\",\"screen_read\",\"{}\")"), initial["mention"])
                val native = initial.getValue("native").jsonObject
                assertEquals(JsonPrimitive(true), native["success"])
                assertEquals(JsonPrimitive(42), native.getValue("data").jsonObject["result"])
                val asyncNative = initial.getValue("asyncNative").jsonObject
                assertEquals(JsonPrimitive(false), asyncNative["failed"])
                val asyncReceipt = asyncNative.getValue("receipt").jsonObject
                assertEquals(JsonPrimitive(true), asyncReceipt["success"])
                assertEquals(JsonPrimitive(42), asyncReceipt.getValue("data").jsonObject["result"])
                host.ledger.grant(plugin.id, capability, false, plugin.capabilities)
                val revoked = probe()
                assertEquals(JsonPrimitive(false), revoked["calc"])
                val revokedNative = revoked.getValue("native").jsonObject
                assertEquals(JsonPrimitive(false), revokedNative["success"])
                assertTrue("data" !in revokedNative)
                val revokedAsync = revoked.getValue("asyncNative").jsonObject
                assertEquals(JsonPrimitive(true), revokedAsync["failed"])
                val revokedAsyncReceipt = revokedAsync.getValue("receipt").jsonObject
                assertEquals(JsonPrimitive(false), revokedAsyncReceipt["success"])
                assertTrue("data" !in revokedAsyncReceipt)
            } finally {
                manager.uninstall(draft.id).getOrThrow()
            }
        } finally {
            file.delete()
            rejected.delete()
        }
    }
}
