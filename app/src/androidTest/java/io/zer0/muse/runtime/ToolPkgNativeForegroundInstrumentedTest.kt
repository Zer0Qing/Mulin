package io.zer0.muse.runtime

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.ui.plugin.ToolPkgApplicationLayer
import io.zer0.muse.ui.plugin.ToolPkgLaunch
import io.zer0.muse.ui.plugin.ToolPkgPanels
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgNativeForegroundInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun signedPageRequiresSeparateApprovalsAndLosesAccessOnPause() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        val context = compose.activity
        runBlocking { MuseRuntime.ensureData(context).getOrThrow() }
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val fixture = File.createTempFile("native-visible-", ".toolpkg", context.cacheDir)
        val id = "test.native." + UUID.randomUUID()
        try {
            ZipOutputStream(fixture.outputStream()).use { archive ->
                val manifest = """{"toolpkg_id":"$id","version":"1.0.0","api_version":"1.2.0","main":"main.js"}"""
                val script = """
                    exports.screen=ctx=>{
                      const [feedback,setFeedback]=ctx.useState("feedback","ready");
                      return ctx.UI.Column({},[
                        ctx.UI.Text({text:feedback}),
                        ctx.UI.Button({text:"Run UI fixture",onClick:async()=>{
                          const current=await UINode.getCurrentPage();
                          const first=current.children[0];
                          const click=await first.click();
                          const refreshed=await Tools.UI.getPageInfo();
                          const scroll=await Tools.UI.scroll("down");
                          setFeedback(click.observationValid===false && refreshed.uiElements.children.length>0 &&
                            scroll.actionType==="scroll" ? "Approved fixture complete" : "Missing receipt");
                        }})
                      ]);
                    };
                    exports.registerToolPkg=()=>ToolPkg.registerToolboxUiModule({id:"visible",screen:exports.screen,title:"Fixture"});
                """.trimIndent()
                for ((entry, text) in mapOf("manifest.json" to manifest, "main.js" to script)) {
                    archive.putNextEntry(ZipEntry(entry))
                    archive.write(text.encodeToByteArray())
                    archive.closeEntry()
                }
            }
            val draft = runBlocking {
                val preview = manager.reviewFromFile(fixture, allowToolPkg = true).getOrThrow().preview
                manager.installDraftFromFile(fixture, preview, allowToolPkg = true).getOrThrow()
            }
            try {
                val plugin = runBlocking { manager.signAndEnableDraft(draft.id).getOrThrow() }
                host.ledger.grant(plugin.id, PluginCapabilityGateway.UI_INTERACTIVE, true, plugin.capabilities)
                host.ledger.grant(plugin.id, "host.tool.invoke", true, plugin.capabilities)
                assumeTrue(runBlocking { host.settings.automationEnabled() })
                compose.setContent { MuseTheme { ToolPkgApplicationLayer(manager, context) } }
                compose.runOnIdle { ToolPkgPanels.launch = ToolPkgLaunch(plugin, openKey = "module:visible") }
                fun appears(text: String) = compose.waitUntil(12_000) {
                    compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
                }
                fun click(text: String) {
                    appears(text)
                    compose.onNodeWithText(text).performClick()
                }
                fun approval(action: String) = context.getString(R.string.toolpkg_native_test_approval, plugin.name, action)
                val read = approval(context.getString(R.string.toolpkg_native_test_read))
                val confirm = context.getString(R.string.common_confirm)
                click(context.getString(R.string.toolpkg_native_test_open))
                appears("Run UI fixture")
                compose.onNodeWithText("Run UI fixture").performScrollTo().performClick()
                appears(read)
                click(confirm)
                val firstControl = context.getString(R.string.toolpkg_native_test_control, 1)
                appears(approval(context.getString(R.string.toolpkg_native_test_click, firstControl)))
                click(confirm)
                appears(context.getString(R.string.toolpkg_native_test_activated, 1, 1))
                appears(read)
                click(confirm)
                appears(approval(context.getString(R.string.toolpkg_native_test_down)))
                click(confirm)
                appears("Approved fixture complete")
                compose.onNodeWithText("Run UI fixture").performScrollTo().performClick()
                appears(read)
                val scenario = compose.activityRule.scenario
                scenario.moveToState(Lifecycle.State.STARTED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                appears(context.getString(R.string.toolpkg_native_test_revoked))
            } finally {
                compose.runOnIdle { ToolPkgPanels.launch = null }
                runBlocking { manager.uninstall(draft.id).getOrThrow() }
            }
        } finally {
            fixture.delete()
        }
    }
}
