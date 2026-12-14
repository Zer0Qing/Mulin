package io.zer0.muse.runtime

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.ToolPkgBluetoothBridge
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgTerminal
import io.zer0.muse.ui.plugin.ToolPkgApplicationLayer
import io.zer0.muse.ui.plugin.ToolPkgEntry
import io.zer0.muse.ui.plugin.ToolPkgPanels
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgTerminalInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun nativeConsentControlsSignedWorkspaceAndRevocation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        val activity = compose.activity
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val file = fixture(activity.cacheDir)
        var draft: PluginManager.InstalledPlugin? = null
        try {
            val review = runBlocking { manager.reviewFromFile(file, allowToolPkg = true).getOrThrow() }
            val installed = runBlocking {
                val local = manager.installDraftFromFile(file, review.preview, allowToolPkg = true).getOrThrow()
                draft = local
                manager.signAndEnableDraft(local.id).getOrThrow()
            }
            assertTrue(ToolPkgTerminal.CAPABILITY in installed.capabilities)
            assertTrue(manager.loadVerifiedPlugin(installed.id) != null)
            host.ledger.grant(installed.id, PluginCapabilityGateway.UI_INTERACTIVE, true, installed.capabilities)
            val cap = ToolPkgTerminal.CAPABILITY
            compose.setContent {
                MuseTheme {
                    ToolPkgEntry(installed)
                    ToolPkgApplicationLayer(manager, activity)
                }
            }
            tap(activity.getString(R.string.toolpkg_open))
            tap("Diagnostic fixture")
            waitFor("Mount:foreground")
            tap("Request session", scroll = true)
            waitFor("Denied:permission")
            host.ledger.grant(installed.id, cap, true, installed.capabilities)
            val open = activity.getString(R.string.toolpkg_terminal_open)
            val run = activity.getString(R.string.toolpkg_terminal_run)
            val cancel = activity.getString(R.string.common_cancel)
            tap("Request session", scroll = true)
            tap(cancel)
            waitFor("Denied:cancelled")
            tap("Request session", scroll = true)
            tap(open)
            waitFor("Created")
            tap("Write fixture", scroll = true)
            tap(run)
            waitFor("Wrote")
            val bluetooth = ToolPkgBluetoothBridge.CAPABILITY
            assertTrue(bluetooth in installed.capabilities)
            host.ledger.grant(installed.id, bluetooth, true, installed.capabilities)
            host.ledger.grant(installed.id, bluetooth, false, installed.capabilities)
            tap("Read fixture", scroll = true)
            tap(run)
            waitFor("Screen:fixture line")
            tap("Write fixture", scroll = true)
            waitFor(run)
            host.ledger.grant(installed.id, cap, false, installed.capabilities)
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText(run).fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodesWithText(activity.getString(R.string.toolpkg_terminal_close, "fixture"))
                        .fetchSemanticsNodes().isEmpty()
            }
            tap("Write fixture", scroll = true)
            waitFor("Denied:permission")
            host.ledger.grant(installed.id, cap, true, installed.capabilities)
            tap("Request session", scroll = true)
            tap(open)
            waitFor("Created")
            val close = activity.getString(R.string.toolpkg_terminal_close, "fixture")
            waitFor(close)
            compose.onNodeWithContentDescription(activity.getString(R.string.action_back)).performClick()
            tap("Second fixture")
            waitFor("Second page")
            compose.onNodeWithText(close).assertDoesNotExist()
            runBlocking { manager.uninstall(installed.id).getOrThrow() }
            draft = null
            val afterUninstall = runBlocking {
                runCatching {
                    host.dispatch(
                        installed.id,
                        installed.contentSha256,
                        buildJsonObject {
                            put("op", "open")
                            put("key", "route:diagnostic")
                        },
                    )
                }
            }
            assertTrue(afterUninstall.isFailure)
        } finally {
            compose.runOnIdle { ToolPkgPanels.launch = null }
            draft?.let { runBlocking { manager.uninstall(it.id).getOrThrow() } }
            file.delete()
        }
    }

    private fun waitFor(text: String) {
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun tap(text: String, scroll: Boolean = false) {
        waitFor(text)
        val node = compose.onNodeWithText(text)
        if (scroll) node.performScrollTo()
        node.performClick()
    }

    private fun fixture(cache: File): File {
        val pkg = File.createTempFile("terminal-fixture-", ".toolpkg", cache)
        val manifest = """{"toolpkg_id":"test.fixture.${UUID.randomUUID()}","version":"1.0.0","api_version":"1.0.0","main":"main.js"}"""
        val script = """
            exports.screen = ctx => {
              const [id,setId] = ctx.useState("id","");
              const [receipt,setReceipt] = ctx.useState("receipt","");
              return ctx.UI.Column({onLoad:async()=>{
                try { await Tools.System.terminal.create("mount"); }
                catch (error) { setReceipt("Mount:"+error.code); }
              }},[
                ctx.UI.Button({text:"Request session",onClick:async()=>{
                  try {
                    const opened = await Tools.System.terminal.create("fixture");
                    setId(opened.sessionId);
                    setReceipt("Created");
                  } catch (error) { setReceipt("Denied:"+error.code); }
                }}),
                ctx.UI.Button({text:"Write fixture",onClick:async()=>{
                  try {
                    await Tools.System.terminal.exec(id,"write notes fixture line",1000);
                    setReceipt("Wrote");
                  } catch (error) { setReceipt("Denied:"+error.code); }
                }}),
                ctx.UI.Button({text:"Read fixture",onClick:async()=>{
                  try {
                    const chunks = [];
                    const read = await Tools.System.terminal.execStreaming(id,"cat notes",{
                      timeoutMs:1000,onIntermediateResult:event=>{if(event.type==="chunk") chunks.push(event.chunk);}
                    });
                    if (chunks.join("") !== read.output) throw Error("Stream mismatch");
                    const screen = await Tools.System.terminal.screen(id);
                    setReceipt("Screen:"+screen.content.trim());
                  } catch (error) { setReceipt("Denied:"+error.code); }
                }}),
                ctx.UI.Text({text:receipt})
              ]);
            };
            exports.second=ctx=>ctx.UI.Text({text:"Second page"});
            exports.registerToolPkg = () => {
              if (typeof Tools.System.bluetooth.getState !== "function") throw Error("Missing Bluetooth facade");
              ToolPkg.registerUiRoute({
                id:"diagnostic",route:"diagnostic",title:"Diagnostic fixture",screen:exports.screen
              });
              ToolPkg.registerUiRoute({
                id:"second",route:"second",title:"Second fixture",screen:exports.second
              });
            };
        """.trimIndent()
        ZipOutputStream(pkg.outputStream()).use { zip ->
            for ((path, content) in mapOf("manifest.json" to manifest, "main.js" to script)) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(content.encodeToByteArray())
                zip.closeEntry()
            }
        }
        return pkg
    }
}
