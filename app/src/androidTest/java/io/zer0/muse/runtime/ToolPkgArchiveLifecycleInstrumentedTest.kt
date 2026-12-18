package io.zer0.muse.runtime

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.PluginFunctionInvoker
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.ToolPkgBinaryArchive
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.Random
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgArchiveLifecycleInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun signedLargeResourceBeforeAndAfterUpgradeRollbackAndRevocation() = runBlocking(Dispatchers.IO) {
        MuseRuntime.ensureData(context).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        check(host.enabled())
        val manager = host.manager
        val name = "test.large." + UUID.randomUUID()
        val oldBytes = assetBytes(88)
        val newBytes = assetBytes(89)
        val old = fixture(name, "1.0.0", oldBytes)
        val next = fixture(name, "1.1.0", newBytes)
        var pluginId: String? = null
        try {
            val reviewed = manager.reviewFromFile(old, allowToolPkg = true).getOrThrow()
            assertTrue(reviewed.allowed)
            assertFalse(reviewed.isInstallable)
            assertTrue(manager.installDraftFromFile(next, reviewed.preview, allowToolPkg = true).isFailure)
            val initial = install(manager, old)
            pluginId = initial.id
            val active = manager.pluginDirFor(initial.id)
            val privateRoot = manager.toolPkgPrivateDir(initial.id)
            val resource = File(privateRoot, "downloads/payload.bin")
            assertEquals(ToolPkgBinaryArchive.digest(old), ToolPkgBinaryArchive.digest(File(active, ToolPkgBinaryArchive.FILE_NAME)))
            export(manager, initial.id)
            assertEquals(digest(oldBytes), digest(resource.readBytes()))

            host.ledger.grant(initial.id, "resource.write", false, initial.capabilities)
            assertTrue(invoke(manager, initial.id) is SkillEngineResult.Error)
            assertEquals(digest(oldBytes), digest(resource.readBytes()))
            host.ledger.grant(initial.id, "resource.write", true, initial.capabilities)

            val updated = install(manager, next)
            assertEquals("1.1.0", updated.version)
            export(manager, initial.id)
            assertEquals(digest(newBytes), digest(resource.readBytes()))
            val retained = manager.listRetainedVersions(initial.id).single { it.version == "1.0.0" }
            val retainedArchive = File(retained.directory, ToolPkgBinaryArchive.FILE_NAME)
            assertEquals(ToolPkgBinaryArchive.digest(old), ToolPkgBinaryArchive.digest(retainedArchive))
            retainedArchive.appendBytes(byteArrayOf(0x7f))
            assertTrue(manager.rollbackTo(initial.id, "1.0.0").isFailure)
            old.copyTo(retainedArchive, overwrite = true)
            assertEquals("1.0.0", manager.rollbackTo(initial.id, "1.0.0").getOrThrow().version)
            export(manager, initial.id)
            assertEquals(digest(oldBytes), digest(resource.readBytes()))

            manager.setEnabled(initial.id, false).getOrThrow()
            assertNull(manager.loadVerifiedPlugin(initial.id))
            manager.setEnabled(initial.id, true).getOrThrow()
            export(manager, initial.id)
            manager.uninstall(initial.id).getOrThrow()
            assertFalse(active.exists())
            assertFalse(privateRoot.exists())
            assertTrue(manager.listRetainedVersions(initial.id).isEmpty())
            assertNull(manager.findPlugin(initial.id))
        } finally {
            pluginId?.let { id -> if (manager.findPlugin(id) != null) manager.uninstall(id).getOrThrow() }
            old.delete()
            next.delete()
        }
    }

    private suspend fun install(manager: PluginManager, file: File): PluginManager.InstalledPlugin {
        val review = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow()
        val draft = manager.installDraftFromFile(file, review.preview, allowToolPkg = true).getOrThrow()
        assertFalse(draft.enabled)
        assertNull(manager.loadVerifiedPlugin(draft.id))
        return manager.signAndEnableDraft(draft.id).getOrThrow()
    }

    private suspend fun export(manager: PluginManager, id: String) {
        val result = invoke(manager, id)
        check(result is SkillEngineResult.Success) { result.toString() }
        assertEquals(JsonPrimitive("/downloads/payload.bin"), AppJson.parseToJsonElement(result.valueJson))
    }

    private suspend fun invoke(manager: PluginManager, id: String): SkillEngineResult {
        val verified = requireNotNull(manager.loadVerifiedPlugin(id))
        return PluginFunctionInvoker(context).call(
            verified.manifest,
            verified.entryCode,
            verified.tools.single().functionName,
            "[{}]",
            null,
        )
    }

    private fun fixture(name: String, version: String, data: ByteArray): File =
        File.createTempFile("large-toolpkg-", ".toolpkg", context.cacheDir).also { file ->
            val manifest = """
                {"toolpkg_id":"$name","version":"$version","api_version":"1.0.0",
                 "subpackages":[{"id":"samples","entry":"tool.js","enabled_by_default":true}],
                 "resources":[{"key":"payload","path":"assets/payload.bin"}]}
            """.trimIndent()
            val source = """
                /* METADATA {"tools":[{"name":"export_payload"}]} */
                exports.export_payload=async()=>ToolPkg.readResource("payload");
            """.trimIndent()
            ZipOutputStream(file.outputStream()).use { zip ->
                val entries =
                    mapOf(
                        "manifest.json" to manifest.encodeToByteArray(),
                        "tool.js" to source.encodeToByteArray(),
                        "assets/payload.bin" to data,
                    )
                for ((entry, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(entry))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }

    private fun assetBytes(seed: Long) = ByteArray(3 * 1024 * 1024).also { Random(seed).nextBytes(it) }
    private fun digest(bytes: ByteArray): List<Byte> = MessageDigest.getInstance("SHA-256").digest(bytes).toList()
}
