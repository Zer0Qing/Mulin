package io.zer0.muse.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginPermissionTier
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.tools.BrowserManager
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgTransfersInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun signedGuestCanVisitAndDownloadALinkOnlyWithItsCurrentGrants() = runBlocking(Dispatchers.IO) {
        MuseRuntime.ensureData(context).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val id = "test.fixture." + UUID.randomUUID()
        val archive = File.createTempFile("transfer-fixture-", ".toolpkg", context.cacheDir)
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { listener ->
            listener.soTimeout = 9_000
            val manifest = """{"toolpkg_id":"$id","version":"1.0.0","api_version":"1.2.0","main":"main.js","subpackages":[{"id":"sub","entry":"sub.js","enabled_by_default":true}]}"""
            val script = """
                /* METADATA {"tools":[{"name":"transferFixture"}]} */
                exports.transferFixture=async()=>{
                  const page=await Tools.Net.visit({url:"http://127.0.0.1:${listener.localPort}/index"});
                  const downloaded=await toolCall({name:"download_file",params:{visit_key:page.visitKey,link_number:1,destination:"/downloads/data"}});
                  const bytes=await Tools.Files.readBinary("/downloads/data");
                  return {title:page.title, operation:downloaded.operation, content:bytes.contentBase64};
                };
            """.trimIndent()
            ZipOutputStream(archive.outputStream()).use { zip ->
                mapOf(
                    "manifest.json" to manifest,
                    "main.js" to "exports.registerToolPkg=()=>true;",
                    "sub.js" to script,
                ).forEach { (name, text) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.encodeToByteArray())
                    zip.closeEntry()
                }
            }
            var installedId: String? = null
            try {
                val review = manager.reviewFromFile(archive, allowToolPkg = true).getOrThrow()
                val draft = manager.installDraftFromFile(archive, review.preview, allowToolPkg = true).getOrThrow()
                installedId = draft.id
                val signed = manager.signAndEnableDraft(draft.id).getOrThrow()
                assertTrue(signed.installationConfirmed)
                for (grant in listOf("network", PluginCapabilityGateway.NETWORK_LOCAL, "resource.read", "resource.write")) {
                    host.ledger.grant(signed.id, grant, true, signed.capabilities, PluginPermissionTier.ALWAYS)
                }
                val verified = requireNotNull(manager.loadVerifiedPlugin(signed.id))
                val function = verified.tools.single().functionName
                val server = async {
                    val samples = listOf(
                        "/index" to "<title>Fixture</title><a href='/data'>Download</a>".encodeToByteArray(),
                        "/data" to byteArrayOf(0, -1, -128),
                    )
                    for ((target, bytes) in samples) listener.accept().use { socket ->
                        socket.soTimeout = 5_000
                        val input = socket.getInputStream().bufferedReader()
                        assertEquals("GET $target HTTP/1.1", input.readLine())
                        while (!input.readLine().isNullOrEmpty()) continue
                        val output = socket.getOutputStream()
                        output.write("HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".encodeToByteArray())
                        output.write(bytes)
                        output.flush()
                    }
                }
                val result = host.execute(verified.manifest, verified.entryCode, function, "[{}]", 10_000)
                val value = requireNotNull(result as? SkillEngineResult.Success) { result.toString() }
                val receipt = AppJson.decodeFromString<JsonObject>(value.valueJson)
                assertEquals("Fixture", receipt["title"]?.jsonPrimitive?.content)
                assertEquals("download", receipt["operation"]?.jsonPrimitive?.content)
                assertEquals("AP+A", receipt["content"]?.jsonPrimitive?.content)
                withTimeout(10_000) { server.await() }
                host.ledger.grant(signed.id, "network", false, signed.capabilities, PluginPermissionTier.ALWAYS)
                assertTrue(host.execute(verified.manifest, verified.entryCode, function, "[{}]", 5_000) is SkillEngineResult.Error)
            } finally {
                installedId?.let { manager.uninstall(it).getOrThrow() }
                assertTrue(archive.delete())
            }
        }
    }

    @Test fun packageBrowserRendererKeepsWebViewNetworkAndStorageOff() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val browser = BrowserManager.packagePreview(context)
            try {
                val view = browser.initialize()
                browser.displayPackagePage("<p>Local fixture</p>")
                assertFalse(view.settings.javaScriptEnabled)
                assertFalse(view.settings.domStorageEnabled)
                assertFalse(view.settings.allowFileAccess)
                assertFalse(view.settings.allowContentAccess)
                assertTrue(view.settings.blockNetworkLoads)
            } finally {
                browser.close()
            }
        }
    }
}
