package io.zer0.muse.runtime

import android.Manifest
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.printToString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgTextMeasure
import io.zer0.muse.ui.plugin.ToolPkgApplicationLayer
import io.zer0.muse.ui.plugin.ToolPkgDesktopWidgetProvider
import io.zer0.muse.ui.plugin.ToolPkgDesktopWidgets
import io.zer0.muse.ui.plugin.ToolPkgEntry
import io.zer0.muse.ui.plugin.ToolPkgPanels
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.float
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgWidgetsInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun androidTextMeasuresGlyphsAndWrapsWithinTheRequestedBounds() {
        fun measure(text: String, width: Int, lines: Int, font: Int = 16) = ToolPkgTextMeasure.measure(
            compose.activity,
            buildJsonObject {
                put("text", text)
                put("fontSize", font)
                put("maxWidth", width)
                put("maxHeight", 500)
                put("minWidth", 2)
                put("minHeight", 3)
                put("maxLines", lines)
                put("overflow", "ellipsis")
            },
        )
        fun metric(value: JsonObject, key: String) = (value[key] as? JsonPrimitive)?.float ?: 0f
        val sentence = "Wide glyphs wrap into more than one visual line"
        val wide = measure(sentence, 1000, 10)
        val narrow = measure(sentence, 45, 10)
        assertTrue(metric(measure("W", 100, 1), "width") > metric(measure("i", 100, 1), "width"))
        assertTrue(metric(measure("W", 100, 1, 24), "width") > metric(measure("W", 100, 1), "width"))
        assertTrue(metric(narrow, "width") in 2f..45f)
        assertTrue(metric(narrow, "height") > metric(wide, "height"))
        assertTrue(metric(measure(sentence, 45, 1), "height") < metric(narrow, "height"))
    }

    @Test fun signedArcadeUpdatesScoreAndReceivesAReplyFromAFreshGuest() {
        withFixture { host, plugin ->
            val context = compose.activity
            try {
                compose.setContent {
                    MuseTheme {
                        ToolPkgEntry(plugin)
                        ToolPkgApplicationLayer(host.manager, context)
                    }
                }
                clickWhenEnabled(context.getString(R.string.toolpkg_open))
                clickWhenEnabled("Arcade board")
                for ((button, expected) in listOf("Send score" to "Score 12 / mounts 1", "Read receipt" to "Ack 12")) {
                    try {
                        clickWhenEnabled(button)
                        compose.waitUntil(20_000) { compose.onAllNodesWithText(expected).fetchSemanticsNodes().isNotEmpty() }
                    } catch (failure: ComposeTimeoutException) {
                        throw AssertionError(
                            "Waiting for $button and $expected:\n${compose.onAllNodes(isRoot()).printToString(maxDepth = 12)}",
                            failure,
                        )
                    }
                }
                captureWebReceipt(context)
                host.ledger.grant(plugin.id, PluginCapabilityGateway.UI_INTERACTIVE, false, plugin.capabilities)
                compose.waitUntil(5_000) { ToolPkgPanels.launch == null }
            } finally {
                compose.runOnIdle { ToolPkgPanels.launch = null }
            }
        }
    }

    private fun clickWhenEnabled(text: String) {
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasText(text) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(text).performClick()
    }

    private fun captureWebReceipt(context: ComponentActivity) {
        if (InstrumentationRegistry.getArguments().getString("toolPkgEvidence") != "yes") return
        val screenshot = requireNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(context.cacheDir, "mulin79b-widget-web.png").outputStream().use { stream ->
                check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, stream))
            }
        } finally {
            screenshot.recycle()
        }
    }

    @Test fun launcherBindingRefreshesAndRejectsReplacedOrRevokedClicks() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgLauncher") == "yes")
        withFixture { host, plugin ->
            val context = compose.activity
            val launcher = AppWidgetHost(context, 79_271)
            val id = launcher.allocateAppWidgetId()
            try {
                val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
                automation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
                try {
                    check(
                        AppWidgetManager.getInstance(context).bindAppWidgetIdIfAllowed(
                            id,
                            ComponentName(context, ToolPkgDesktopWidgetProvider::class.java),
                        ),
                    )
                } finally {
                    automation.dropShellPermissionIdentity()
                }
                val original = ToolPkgDesktopWidgets.Binding(plugin.id, plugin.contentSha256, "sample")
                val replacement = original.copy(token = UUID.randomUUID().toString())
                val completed = CountDownLatch(1)
                compose.runOnIdle {
                    assertTrue(ToolPkgDesktopWidgets.configure(context, id, original))
                    ToolPkgDesktopWidgets.update(context, id) { completed.countDown() }
                }
                assertTrue(completed.await(15, TimeUnit.SECONDS))
                val firstUri = ToolPkgDesktopWidgets.clickUri(id, original)
                assertEquals(
                    "widget:sample",
                    runBlocking {
                        ToolPkgDesktopWidgets.clickTarget(context, host, id, firstUri)?.openKey
                    },
                )
                compose.runOnIdle { assertTrue(ToolPkgDesktopWidgets.configure(context, id, replacement)) }
                assertNull(runBlocking { ToolPkgDesktopWidgets.clickTarget(context, host, id, firstUri) })
                host.ledger.grant(plugin.id, PluginCapabilityGateway.UI_INTERACTIVE, false, plugin.capabilities)
                val currentUri = ToolPkgDesktopWidgets.clickUri(id, replacement)
                assertNull(runBlocking { ToolPkgDesktopWidgets.clickTarget(context, host, id, currentUri) })
            } finally {
                launcher.deleteAppWidgetId(id)
            }
        }
    }

    private fun withFixture(block: (ToolPkgHost, PluginManager.InstalledPlugin) -> Unit) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        val context = compose.activity
        val file = File.createTempFile("widget-web-test-", ".toolpkg", context.cacheDir)
        try {
            ZipOutputStream(file.outputStream()).use { zip ->
                val id = UUID.randomUUID().toString()
                val manifest = """{"toolpkg_id":"test.widgets.$id","version":"1.0.0","api_version":"1.2.0","main":"main.js"}"""
                mapOf("manifest.json" to manifest, "main.js" to fixture).forEach { (name, value) ->
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(value.encodeToByteArray())
                    zip.closeEntry()
                }
            }
            runBlocking { MuseRuntime.ensureData(context).getOrThrow() }
            val host = requireNotNull(ToolPkgHost.current())
            val manager = host.manager
            val preview = runBlocking { manager.reviewFromFile(file, true).getOrThrow().preview }
            val draft = runBlocking { manager.installDraftFromFile(file, preview, true).getOrThrow() }
            try {
                val plugin = runBlocking { manager.signAndEnableDraft(draft.id).getOrThrow() }
                host.ledger.grant(plugin.id, PluginCapabilityGateway.UI_INTERACTIVE, true, plugin.capabilities)
                block(host, plugin)
            } finally {
                runBlocking { manager.uninstall(draft.id).getOrThrow() }
            }
        } finally {
            file.delete()
        }
    }

    private val fixture = """
        exports.game=ctx=>{
          const [ready,setReady]=ctx.useState("ready",false);
          const [score,setScore]=ctx.useState("score",0);
          const [loads,setLoads]=ctx.useState("loads",0);
          const [receipt,setReceipt]=ctx.useState("receipt","");
          const browser=ctx.createWebViewController("board");
          return ctx.UI.Column({onLoad:()=>{
            setLoads(loads+1);
            browser.addJavascriptInterface("ArcadeHost",{
              record:({points})=>{setScore(previous=>previous+points);return {ack:points};}
            });
            browser.loadHtml("<title>Board</title><script>function score(tries){if(!window.ArcadeHost){if(tries>0)setTimeout(()=>score(tries-1),50);return;}ArcadeHost.record({points:12}).then(reply=>{document.title=reply?'Ack '+reply.ack:'Missing reply';});}</script>",
              {baseUrl:"https://board.test/start"});
          }},[
            ctx.UI.Text({text:"Score "+score+" / mounts "+loads}),
            ctx.UI.Text({text:receipt}),
            ctx.UI.Button({text:"Send score",enabled:ready,onClick:()=>browser.evaluateJavascript("score(40);true")}),
            ctx.UI.Button({text:"Read receipt",enabled:ready,onClick:async()=>{
              // The new native score can render before Chromium handles the port reply.
              let title;
              for(let attempt=0;attempt<20;attempt++){
                title=await browser.evaluateJavascript("document.title");
                if(title!=="Board")break;
                await new Promise(resolve=>setTimeout(resolve,50));
              }
              setReceipt(title);
            }}),
            ctx.UI.WebView({controller:browser,onPageFinished:()=>setReady(true)})
          ]);
        };
        exports.preview=ctx=>ctx.UI.Column({},[ctx.UI.Text("Widget text"),ctx.UI.LinearProgressIndicator({progress:0.5})]);
        exports.details=ctx=>ctx.UI.Text("Widget details");
        exports.registerToolPkg=()=>{
          ToolPkg.registerToolboxUiModule({id:"game",route:"game",title:"Arcade board",screen:exports.game});
          ToolPkg.registerUiRoute({id:"preview",route:"preview",screen:exports.preview});
          ToolPkg.registerUiRoute({id:"details",route:"details",screen:exports.details});
          ToolPkg.registerDesktopWidget({id:"sample",title:"Sample widget",route:"details",render:"preview"});
        };
    """.trimIndent()
}
