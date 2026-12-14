package io.zer0.muse.runtime

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.zer0.common.AppJson
import io.zer0.muse.MainActivity
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.SETTINGS_READ
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.SETTINGS_WRITE
import io.zer0.muse.data.plugin.string
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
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
class ToolPkgSoftwareSettingsInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun approvedSignedCallPersistsAndRevokedApprovalDoesNot() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        val activity = compose.activity
        val allow = activity.getString(R.string.toolpkg_settings_approve_once)
        val cancel = activity.getString(R.string.common_cancel)
        fun waitForApproval() = compose.waitUntil(15_000) {
            compose.onAllNodes(hasText(allow)).fetchSemanticsNodes().isNotEmpty()
        }

        runBlocking {
            MuseRuntime.ensureData(activity.applicationContext).getOrThrow()
            val host = requireNotNull(ToolPkgHost.current())
            val manager = host.manager
            val sessions = GlobalContext.get().get<SessionRepository>()
            val assistants = GlobalContext.get().get<AssistantRepository>()
            val source = sessions.createSession()
            val space = host.settings.currentSpaceIdFlow.first()
            val origin = PluginSessionContext(
                source,
                ToolExecutionContext(
                    scope = "fixture",
                    spaceId = space,
                    assistantId = "default",
                    sessionId = source,
                    allowsNativeNavigation = true,
                    mayExecute = { true },
                ),
            )
            val file = fixture(activity.cacheDir)
            var installedId: String? = null
            var cardId: String? = null
            try {
                val preview = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow().preview
                val draft = manager.installDraftFromFile(file, preview, allowToolPkg = true).getOrThrow()
                installedId = draft.id
                val signed = manager.signAndEnableDraft(draft.id).getOrThrow()
                val verified = requireNotNull(manager.loadVerifiedPlugin(signed.id))
                val function = verified.tools.single().functionName
                suspend fun call(input: String, withSource: Boolean = true): SkillEngineResult = if (withSource) {
                    withContext(origin) { host.execute(verified.manifest, verified.entryCode, function, "[$input]", 45_000) }
                } else {
                    host.execute(verified.manifest, verified.entryCode, function, "[$input]", 45_000)
                }
                fun grant(capability: String, allowed: Boolean) = host.ledger.grant(signed.id, capability, allowed, signed.capabilities)

                grant(SETTINGS_WRITE, true)
                assertTrue(call("""{"name":"No source"}""", withSource = false) is SkillEngineResult.Error)
                grant(SETTINGS_WRITE, false)
                assertTrue(call("""{"name":"No grant"}""") is SkillEngineResult.Error)
                grant(SETTINGS_WRITE, true)

                val declined = async(Dispatchers.IO) { call("""{"name":"Declined card fixture"}""") }
                waitForApproval()
                compose.onNodeWithText(cancel).performClick()
                assertTrue(withTimeout(8_000) { declined.await() } is SkillEngineResult.Error)
                val revoked = async(Dispatchers.IO) { call("""{"name":"Revoked card fixture"}""") }
                waitForApproval()
                grant(SETTINGS_WRITE, false)
                assertTrue(withTimeout(8_000) { revoked.await() } is SkillEngineResult.Error)
                assertTrue(assistants.getAll().none { it.name in setOf("Declined card fixture", "Revoked card fixture") })

                grant(SETTINGS_WRITE, true)
                val accepted = async(Dispatchers.IO) { call("""{"name":"Approved card fixture"}""") }
                waitForApproval()
                compose.onNodeWithText(allow).performClick()
                val success = withTimeout(10_000) { accepted.await() }
                check(success is SkillEngineResult.Success) { success.toString() }
                val card = AppJson.parseToJsonElement(success.valueJson).jsonObject.getValue("card").jsonObject
                val id = requireNotNull(card.string("id"))
                cardId = id
                assertEquals("Approved card fixture", assistants.getById(id)?.name)
                grant(SETTINGS_READ, true)
                assertTrue(call("""{"read":"$id"}""") is SkillEngineResult.Success)
                assistants.update(id) { it.copy(systemPrompt = "Unshared native edit") }
                assertTrue(call("""{"read":"$id"}""") is SkillEngineResult.Error)
                assertEquals("Unshared native edit", assistants.getById(id)?.systemPrompt)
            } finally {
                cardId?.let { assistants.delete(it) }
                installedId?.let { manager.uninstall(it).getOrThrow() }
                sessions.deleteSession(source)
                file.delete()
            }
        }
    }

    @Test fun nativeApprovalChangesOnlyTheDeclaredChildAndReadsBackItsState() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("toolPkgFixtures") == "yes")
        val activity = compose.activity
        MuseRuntime.ensureData(activity.applicationContext).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        val manager = host.manager
        val sessions = GlobalContext.get().get<SessionRepository>()
        val source = sessions.createSession()
        val origin = PluginSessionContext(
            source,
            ToolExecutionContext(
                scope = "settings-fixture",
                spaceId = host.settings.currentSpaceIdFlow.first(),
                assistantId = "default",
                sessionId = source,
                allowsNativeNavigation = true,
                mayExecute = { true },
            ),
        )
        val file = fixture(activity.cacheDir, includeChild = true)
        var id: String? = null
        try {
            val preview = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow().preview
            val draft = manager.installDraftFromFile(file, preview, allowToolPkg = true).getOrThrow()
            id = draft.id
            val plugin = manager.signAndEnableDraft(draft.id).getOrThrow()
            host.ledger.grant(plugin.id, SETTINGS_WRITE, true, plugin.capabilities)
            val verified = requireNotNull(manager.loadVerifiedPlugin(plugin.id))
            val controller = verified.tools.single().functionName
            fun state() = manager.toolPkgSubpackages(plugin.id).associate { (part, enabled) -> part.id to enabled }
            suspend fun change(name: String, enabled: Boolean) = withContext(origin) {
                host.execute(verified.manifest, verified.entryCode, controller, """[{"toggle":"$name","enabled":$enabled}]""", 45_000)
            }
            assertEquals(mapOf("sub" to true, "child" to false), state())
            assertTrue(change("foreign:child", true) is SkillEngineResult.Error)
            val pending = async(Dispatchers.IO) { change("child", true) }
            val label = activity.getString(R.string.toolpkg_settings_subpackage_enable_action)
            compose.waitUntil(15_000) { compose.onAllNodes(hasText(label)).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(label).performClick()
            val result = withTimeout(10_000) { pending.await() }
            check(result is SkillEngineResult.Success) { result.toString() }
            val receipt = AppJson.parseToJsonElement(result.valueJson).jsonObject
            assertEquals(JsonPrimitive(true), receipt["currentEnabled"])
            assertEquals(mapOf("sub" to true, "child" to true), state())
            assertEquals(2, manager.loadVerifiedPlugin(plugin.id)?.tools?.size)
        } finally {
            id?.let { manager.uninstall(it).getOrThrow() }
            sessions.deleteSession(source)
            file.delete()
        }
    }

    private fun fixture(parent: File, includeChild: Boolean = false): File {
        val id = "test.settings." + UUID.randomUUID()
        val child = if (includeChild) """,{"id":"child","entry":"child.js","enabled_by_default":false}""" else ""
        val metadata = """{"toolpkg_id":"$id","version":"1.0.0","api_version":"1.2.0","main":"main.js","subpackages":[{"id":"sub","entry":"sub.js","enabled_by_default":true}$child]}"""
        val script = """
            /* METADATA {"tools":[{"name":"settingsFixture"}]} */
            exports.settingsFixture = args => args.toggle
                ? Tools.SoftwareSettings.setSandboxPackageEnabled(args.toggle,args.enabled)
                : args.read ? Tools.SoftwareSettings.getCharacterCard(args.read)
                            : Tools.SoftwareSettings.createCharacterCard({name:args.name});
        """.trimIndent()
        return File.createTempFile("toolpkg-settings-fixture-", ".toolpkg", parent).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                val entries =
                    mutableMapOf("manifest.json" to metadata, "main.js" to "exports.registerToolPkg=()=>true;", "sub.js" to script)
                if (includeChild) entries["child.js"] = """/* METADATA {"tools":[{"name":"childFixture"}]} */ exports.childFixture=()=>true;"""
                for ((path, text) in entries) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(text.encodeToByteArray())
                    zip.closeEntry()
                }
            }
        }
    }
}
