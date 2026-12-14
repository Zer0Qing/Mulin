package io.zer0.muse.runtime

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.muse.R
import io.zer0.muse.data.plugin.PluginCapabilityGateway
import io.zer0.muse.data.plugin.PluginSecurityGate
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.ToolPkgBluetoothAdapter
import io.zer0.muse.data.plugin.ToolPkgBluetoothBridge
import io.zer0.muse.data.plugin.ToolPkgBluetoothDevice
import io.zer0.muse.data.plugin.ToolPkgBluetoothDeviceType
import io.zer0.muse.data.plugin.ToolPkgBluetoothMode
import io.zer0.muse.data.plugin.ToolPkgBluetoothSource
import io.zer0.muse.data.plugin.ToolPkgBluetoothState
import io.zer0.muse.data.plugin.ToolPkgClassicLink
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.ToolPkgIdentity
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.plugin.ToolPkgBluetoothPrompts
import io.zer0.muse.ui.plugin.screenAction
import io.zer0.muse.ui.theme.MuseTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.GlobalContext
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgBluetoothInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun signedBridgeRequiresTheExplicitGrantAndMatchingSource() = runBlocking(Dispatchers.IO) {
        val context = compose.activity.applicationContext
        assumeTrue(MuseRuntime.isReady(context))
        val host = requireNotNull(ToolPkgHost.current())
        assumeTrue(host.enabled())
        val manager = host.manager
        val sessions = GlobalContext.get().get<SessionRepository>()
        val unrelated = sessions.createSession()
        val file = fixtureInput(context.cacheDir)
        try {
            val review = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow()
            val draft = manager.installDraftFromFile(file, review.preview, allowToolPkg = true).getOrThrow()
            try {
                assertEquals(null, manager.loadVerifiedPlugin(draft.id))
                val plugin = manager.signAndEnableDraft(draft.id).getOrThrow()
                assertEquals(PluginSecurityGate.SignatureStatus.VALID_TRUSTED, plugin.signatureStatus)
                host.ledger.grant(plugin.id, PluginCapabilityGateway.UI_INTERACTIVE, true, plugin.capabilities)
                val page = host.dispatch(
                    plugin.id,
                    plugin.contentSha256,
                    buildJsonObject {
                        put("op", "open")
                        put("key", "module:bluetooth")
                    },
                ).jsonObject
                val action = screenAction(page, page.getValue("tree").jsonObject.getValue("onClick").jsonPrimitive.content, JsonNull)
                suspend fun response() = host.dispatch(plugin.id, plugin.contentSha256, action).jsonObject
                    .getValue("tree").jsonObject.getValue("text").jsonPrimitive.content
                assertEquals("foreground_required", response())
                val adapter = SyntheticAdapter()
                host.bluetoothSource(plugin, adapter).use { unapproved ->
                    unapproved.setForeground(true)
                    assertEquals("revoked", withContext(ToolPkgBluetoothSource.Action(unapproved)) { response() })
                }
                val cap = ToolPkgBluetoothBridge.CAPABILITY
                host.ledger.grant(plugin.id, cap, true, plugin.capabilities)
                host.bluetoothSource(plugin, adapter).use { source ->
                    source.setForeground(true)
                    withContext(ToolPkgBluetoothSource.Action(source)) {
                        assertEquals("on", response())
                        assertEquals("foreground_required", withContext(PluginSessionContext(unrelated)) { response() })
                        assertTrue(
                            runCatching {
                                withContext(PluginSessionContext("missing-synthetic-chat")) { response() }
                            }.isFailure,
                        )
                        host.ledger.grant(plugin.id, cap, false, plugin.capabilities)
                        assertEquals("revoked", response())
                    }
                }
                ToolPkgBluetoothSource(ToolPkgIdentity(plugin.id, "stale-signature"), plugin.name, adapter) { true }.use { stale ->
                    stale.setForeground(true)
                    assertEquals("foreground_required", withContext(ToolPkgBluetoothSource.Action(stale)) { response() })
                }
            } finally {
                manager.uninstall(draft.id).getOrThrow()
            }
        } finally {
            file.delete()
            sessions.deleteSession(unrelated)
        }
    }

    @Test
    fun nativeChooserGrantsOneDeviceAndLeavingForegroundClosesTheLink() = runBlocking {
        val adapter = SyntheticAdapter()
        val source = ToolPkgBluetoothSource(ToolPkgIdentity("fixture", "signed"), "Synthetic plugin", adapter) { true }
        source.use {
            val activity = compose.activity
            compose.setContent { MuseTheme { ToolPkgBluetoothPrompts(activity, source) } }
            compose.waitForIdle()
            val choose = async(Dispatchers.IO) {
                ToolPkgBluetoothBridge.dispatch(source, buildJsonObject { put("op", "listBondedDevices") }).jsonObject
            }
            withTimeout(5000) { source.prompts.filterNotNull().first() }
            compose.onNodeWithText(activity.getString(R.string.toolpkg_bluetooth_choose)).assertIsDisplayed()
            assertFalse(adapter.link.opened.isCompleted)
            compose.onNodeWithText("Second synthetic device").performScrollTo().performClick()
            val chosen = withTimeout(5000) { choose.await() }.getValue("devices").jsonArray.single().jsonObject
            assertEquals("Second synthetic device", chosen.getValue("name").jsonPrimitive.content)
            val token = chosen.getValue("address").jsonPrimitive.content
            val result = ToolPkgBluetoothBridge.dispatch(
                source,
                buildJsonObject {
                    put("op", "connect")
                    put("address", token)
                },
            ).jsonObject
            val id = result.getValue("sessionId").jsonPrimitive.content
            assertTrue(adapter.link.opened.isCompleted)
            assertEquals("test-device-2", adapter.openedDevice?.key)
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            assertTrue(adapter.link.disconnected.isCompleted)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            val read = ToolPkgBluetoothBridge.dispatch(
                source,
                buildJsonObject {
                    put("op", "read")
                    put("sessionId", id)
                },
            ).jsonObject
            assertEquals("invalid_session", read.getValue("code").jsonPrimitive.content)
        }
    }

    private fun fixtureInput(directory: File): File {
        val file = File.createTempFile("toolpkg-bluetooth-test-", ".toolpkg", directory)
        val id = "test.bluetooth." + UUID.randomUUID()
        val sources = mapOf(
            "manifest.json" to """{"toolpkg_id":"$id","version":"1.0.0","api_version":"1.2.0","main":"main.js"}""",
            "main.js" to """
                exports.screen=ctx=>{
                  const [status,setStatus]=ctx.useState("status","idle");
                  return ctx.UI.Button({text:status,onClick:async()=>{
                    try { setStatus((await Tools.System.bluetooth.getState()).state); }
                    catch (error) { setStatus(error.code); }
                  }});
                };
                exports.registerToolPkg=()=>ToolPkg.registerToolboxUiModule({id:"bluetooth",screen:exports.screen,title:"Synthetic"});
            """.trimIndent(),
        )
        ZipOutputStream(file.outputStream()).use { output ->
            for ((path, text) in sources) {
                output.putNextEntry(ZipEntry(path))
                output.write(text.encodeToByteArray())
                output.closeEntry()
            }
        }
        return file
    }

    private class SyntheticAdapter : ToolPkgBluetoothAdapter {
        private val devices = listOf(
            ToolPkgBluetoothDevice("test-device-1", "First synthetic device", ToolPkgBluetoothDeviceType.CLASSIC),
            ToolPkgBluetoothDevice("test-device-2", "Second synthetic device", ToolPkgBluetoothDeviceType.CLASSIC),
        )
        val link = SyntheticLink()
        var openedDevice: ToolPkgBluetoothDevice? = null

        override fun supported() = true
        override fun permitted() = true
        override fun state() = ToolPkgBluetoothState.ON
        override fun bonded() = devices
        override fun stillBonded(device: ToolPkgBluetoothDevice) = device in devices
        override fun link(device: ToolPkgBluetoothDevice, mode: ToolPkgBluetoothMode, uuid: UUID?): ToolPkgClassicLink {
            openedDevice = device
            return link
        }
    }

    private class SyntheticLink : ToolPkgClassicLink {
        val opened = CompletableDeferred<Unit>()
        override val disconnected = CompletableDeferred<Unit>()
        override suspend fun connect() {
            opened.complete(Unit)
        }
        override suspend fun send(bytes: ByteArray) = Unit
        override suspend fun read(maxBytes: Int) = ByteArray(0)
        override fun close() {
            disconnected.complete(Unit)
        }
    }
}
