package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ToolPkgHostTest {
    @get:Rule val temp = TemporaryFolder()
    private val grants = setOf("resource.read", "resource.write")

    private fun source(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { zip ->
            files.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.encodeToByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    private fun load(data: ByteArray): PluginPackageLoader.LoadedPluginPackage {
        val result = PluginPackageLoader.loadFromZip(data, allowToolPkg = true)
        check(result is PluginPackageLoader.Result.Ok) { result.toString() }
        return result.package_
    }

    private fun json(value: String) = AppJson.parseToJsonElement(value) as JsonObject

    @Test fun routeOnlyPackageDoesNotNeedFakeToolsAndIsInertUntilSigned() {
        val plugin = load(
            source(
                "manifest.hjson" to """{
              toolpkg_id: example.ui
              main: main.js
              version: 1.0.0
              api_version: 1.1.0
            }""",
                "main.js" to "exports.registerToolPkg = () => { throw Error('not called on import'); };",
            ),
        )
        assertTrue(plugin.manifest.tools.isEmpty())
        assertTrue(plugin.manifest.hasToolPkgMain())
        val decision = PluginSecurityGate.review(plugin)
        assertTrue(decision.allowed)
        assertFalse(decision.isInstallable)
        assertFalse(PluginSecurityGate.review(plugin.copy(extraFiles = emptyMap())).allowed)
        assertFalse(PluginSecurityGate.review(plugin.copy(manifest = plugin.manifest.copy(id = "toolpkg-fake"))).allowed)
    }

    @Test fun assetsAreBoundAndExtractedAsScopedBytes() {
        val plugin = load(
            toolPkgTestZip(
                extraManifest = ""","resources":[{"key":"guide","path":"assets/guide.txt"}]""",
                body = "exports.count_words=()=>ToolPkg.readResource('guide');",
                extras = mapOf("assets/guide.txt" to "你好 👋", "dist/util.js" to "module.exports=42;"),
            ),
        )
        val desc = ToolPkgBundle.decode(plugin.extraFiles)
        assertEquals("guide", desc.resources.single().key)
        assertTrue("dist/util.js" in desc.modules)
        val root = temp.newFolder()
        val files = ToolPkgFiles(root)
        assertEquals("/downloads/guide.txt", files.resource(desc, plugin.extraFiles, json("""{"key":"guide"}""")).string("path"))
        assertEquals("你好 👋", File(root, "downloads/guide.txt").readText())
        assertTrue(runCatching { files.resource(desc, plugin.extraFiles, json("""{"key":"guide","outputFileName":"../x"}""")) }.isFailure)
        val changed = plugin.copy(extraFiles = plugin.extraFiles + (desc.resources.single().part to "QUJD"))
        assertFalse(PluginSecurityGate.contentSha256(changed) == PluginSecurityGate.contentSha256(plugin))
    }

    @Test fun acceptsBoundedDependenciesAndRejectsCyclesAndAmbiguousMetadata() {
        val dep = ToolPkgDependency("library", "1.0.0", "1.9.0")
        assertTrue(dep.accepts("1.0.0"))
        assertTrue(dep.accepts("1.9.0"))
        assertFalse(dep.accepts("2.0.0"))
        val malformed = listOf(
            ""","requires":[{"id":"org.example.words"}]""",
            ""","requires":[{"id":"lib","min_version":"1.1.0","max_version":"1.0.0"}]""",
            ""","requires":[{"id":"lib"},{"id":"LIB"}]""",
            ""","version":"99.0.0"""",
        )
        for (m in malformed) assertTrue(
            PluginPackageLoader.loadFromZip(toolPkgTestZip(extraManifest = m), true) is PluginPackageLoader.Result.Err,
        )
    }

    @Test fun fileAccessChecksBothSidesAndNeverExposesOtherPackages() {
        val fs = ToolPkgFiles(temp.newFolder())
        val write = json("""{"op":"write","path":"/config/greeting","content":"Hi\n您好"}""")
        val read = json("""{"op":"read","path":"/config/greeting","startLine":2}""")
        assertTrue(runCatching { fs.operate(write, setOf("resource.read")) }.isFailure)
        fs.operate(write, setOf("resource.write"))
        assertEquals("您好", fs.operate(read, grants).string("content"))
        assertTrue(runCatching { fs.operate(read, setOf("resource.write")) }.isFailure)
        for (bad in listOf("./../x", "a/../../x", "/data/data/secret", "E:/data", "/config/../temp", "..\\x", "/")) {
            assertTrue(bad, runCatching { fs.operate(JsonObject(write + ("path" to JsonPrimitive(bad))), grants) }.isFailure)
        }
        val zip = json("""{"op":"zip","path":"/config","destination":"backup.zip"}""")
        assertTrue(runCatching { fs.operate(zip, setOf("resource.write")) }.isFailure)
        fs.operate(zip, grants)
        fs.operate(json("""{"op":"unzip","path":"backup.zip","destination":"copy"}"""), grants)
        assertEquals("Hi\n您好", fs.operate(json("""{"op":"read","path":"copy/greeting"}"""), grants).string("content"))
    }

    @Test fun extractionRejectsInvalidEntriesBeforeCreatingAnyFile() {
        val root = temp.newFolder()
        File(root, "bad.zip").writeBytes(source("first" to "X", "../bad" to "X"))
        val fs = ToolPkgFiles(root)
        assertTrue(runCatching { fs.operate(json("""{"op":"unzip","path":"bad.zip","destination":"copy"}"""), grants) }.isFailure)
        assertFalse(File(root, "copy").exists())
        assertFalse(File(root, "bad").exists())
    }

    @Test fun windowsAreRevisionBoundAndRejectStaleUpdates() {
        val pkg = load(toolPkgTestZip())
        val p = PluginManager.VerifiedPlugin("a", pkg.manifest, emptyList(), emptyList(), "", contentIdentity = "1")
        val store = ToolPkgWindows()
        val screen = json("""{"state":{},"route":"r","tree":{"type":"Text","text":"ok"}}""")
        fun call(action: String, who: PluginManager.VerifiedPlugin = p) = store.handle(
            ToolPkgWindows.Permission(who.id, who.contentIdentity, who.manifest.name),
            buildJsonObject {
                put("action", action)
                put("id", "x")
                put("screen", screen)
            },
            uiEvent = false,
        )
        assertTrue(runCatching { call("open") }.isFailure)
        store.attach(true)
        call("open")
        val first = store.windows.value.single()
        assertTrue(store.update(first, screen))
        assertFalse(store.update(first, screen))
        assertTrue(call("list", p.copy(id = "b")).jsonArray.isEmpty())
        assertTrue(runCatching { call("close", p.copy(contentIdentity = "2")) }.isFailure)
        assertTrue(runCatching { call("update") }.isFailure)
        call("hide")
        assertFalse(store.windows.value.single().visible)
        call("show")
        assertTrue(store.windows.value.single().visible)
        call("close")
        assertTrue(store.windows.value.isEmpty())
    }

    @Test fun importingDoesNotGrantNetworkChatOrOverlay() {
        val gateway = PluginCapabilityGateway(File(temp.newFolder(), "permissions.json"))
        val id = "toolpkg-123"
        val caps = listOf("network", "chat.read", "ui.overlay", "toolpkg.context", "host.model.call", "storage")
        gateway.seedFromDeclaration(id, caps)
        assertEquals(setOf("storage"), gateway.grantedCapabilities(id, caps))
        assertFalse(gateway.isApproved(id, "ui.overlay"))
        gateway.grant(id, "ui.overlay", true, caps, PluginPermissionTier.ONCE)
        assertFalse(gateway.claimToolPkg(id, caps, setOf("network", "ui.overlay")))
        assertTrue(gateway.claimToolPkg(id, caps, setOf("ui.overlay")))
        assertFalse(gateway.claimToolPkg(id, caps, setOf("ui.overlay")))
    }

    @Test fun officialSamplesWhenProvidedAreOnlyParsedAndNeverRunAtImport() {
        val samplesPath = System.getenv("MULIN_TOOLPKG_SAMPLES")
        assumeTrue("Set MULIN_TOOLPKG_SAMPLES to the official fixture directory", !samplesPath.isNullOrBlank())
        val samples = requireNotNull(File(requireNotNull(samplesPath)).listFiles()).filter { it.extension == "toolpkg" }
        val names = samples.map { it.nameWithoutExtension }.toSet()
        assertTrue(names.containsAll(setOf("floating_window_demo", "message_translation", "apktool")))
        for (file in samples.sortedBy { it.name }) {
            val result = PluginPackageLoader.loadToolPkgFile(file)
            check(result is PluginPackageLoader.Result.Ok) { "${file.name}: $result" }
            val decision = PluginSecurityGate.review(result.package_)
            check(!decision.isInstallable && decision.allowed) { "${file.name}: ${decision.reason}" }
            assertEquals(file, result.package_.toolPkgArchive)
        }
    }
}
