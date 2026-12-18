package io.zer0.muse.runtime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.PluginManager
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.ToolPkgFeatures
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.string
import io.zer0.muse.tools.ToolExecutionContext
import io.zer0.muse.tools.script.SkillEngineResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class ToolPkgBinaryInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun signedResourcesAndImagesRespectTheInvocationAndLiveGrants() = runBlocking(Dispatchers.IO) {
        MuseRuntime.ensureData(context).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        check(host.enabled())
        val file = fixture()
        val manager = host.manager
        var pluginId: String? = null
        try {
            val review = manager.reviewFromFile(file, allowToolPkg = true).getOrThrow()
            assertTrue(review.allowed)
            assertFalse(review.isInstallable)
            val draft = manager.installDraftFromFile(file, review.preview, allowToolPkg = true).getOrThrow()
            pluginId = draft.id
            assertNull(manager.loadVerifiedPlugin(draft.id))
            val signed = manager.signAndEnableDraft(draft.id).getOrThrow()
            grant(host, signed, "resource.read", true)
            grant(host, signed, "resource.write", false)
            grant(host, signed, ToolPkgFeatures.SESSION, true)

            val info = successful(invoke(host, signed.id, "info"))
            assertEquals(JsonPrimitive(3L * 1024 * 1024), info["size"])
            assertFalse(File(manager.toolPkgPrivateDir(signed.id), "downloads/payload.bin").exists())
            assertTrue(invoke(host, signed.id, "process") is SkillEngineResult.Error)

            grant(host, signed, "resource.write", true)
            val result = successful(invoke(host, signed.id, "process"))
            assertEquals("fixture-origin", result.string("origin"))
            assertEquals("fixture-task", result.string("task"))
            assertEquals("压缩 🧪", result.string("text"))
            assertEquals("5d41402abc4b2a76b9719d911017c592", result.string("digest"))
            assertEquals(JsonPrimitive(2), result["width"])
            assertEquals(JsonPrimitive(1), result["height"])
            val imageBytes = Base64.getDecoder().decode(requireNotNull(result.string("png")))
            val bitmap = requireNotNull(BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size))
            try {
                assertEquals(Color.TRANSPARENT, bitmap.getPixel(0, 0))
                assertEquals(Color.RED, bitmap.getPixel(1, 0))
            } finally {
                bitmap.recycle()
            }
            val identifier = requireNotNull(result.string("id"))
            assertTrue(invoke(host, signed.id, "foreign", identifier) is SkillEngineResult.Error)
            assertTrue(invoke(host, signed.id, "escape") is SkillEngineResult.Error)
            assertTrue(invoke(host, signed.id, "oversize") is SkillEngineResult.Error)
            assertTrue(invoke(host, signed.id, "info", active = false) is SkillEngineResult.Error)

            grant(host, signed, "resource.read", false)
            assertTrue(invoke(host, signed.id, "info") is SkillEngineResult.Error)
            val receipts = host.ledger.recentFor(signed.id)
            assertTrue(receipts.any { it.action == "toolpkg_resource_info" && it.capability == "resource.read" && it.allowed })
            assertTrue(receipts.any { it.action == "toolpkg_resource_info" && it.capability == "resource.read" && !it.allowed })
            assertTrue(receipts.any { it.action == "toolpkg_files_read" && it.allowed })
            assertTrue(receipts.any { it.action == "toolpkg_image" && !it.allowed })
        } finally {
            pluginId?.let { manager.uninstall(it).getOrThrow() }
            file.delete()
        }
    }

    private fun grant(host: ToolPkgHost, plugin: PluginManager.InstalledPlugin, capability: String, allowed: Boolean) {
        host.ledger.grant(plugin.id, capability, allowed, plugin.capabilities)
    }

    private suspend fun invoke(
        host: ToolPkgHost,
        id: String,
        op: String,
        imageId: String? = null,
        active: Boolean = true,
    ): SkillEngineResult {
        val plugin = requireNotNull(host.manager.loadVerifiedPlugin(id))
        val args = buildJsonObject {
            put("op", op)
            if (imageId != null) put("id", imageId)
        }
        val session = ToolExecutionContext(
            scope = "fixture",
            spaceId = "fixture-space",
            sessionId = "fixture-origin",
            taskId = "fixture-task",
            mayExecute = { active },
        )
        return withContext(PluginSessionContext("fixture-origin", execution = session)) {
            host.execute(plugin.manifest, plugin.entryCode, plugin.tools.single().functionName, "[$args]", 15_000L)
        }
    }

    private fun successful(result: SkillEngineResult): JsonObject {
        check(result is SkillEngineResult.Success) { result.toString() }
        return requireNotNull(AppJson.parseToJsonElement(result.valueJson) as? JsonObject)
    }

    private fun fixture(): File {
        val id = "test.binary." + UUID.randomUUID()
        val manifest = """
            {"toolpkg_id":"$id","version":"1.0.0","api_version":"1.2.0",
             "subpackages":[{"id":"data","entry":"tool.js","enabled_by_default":true}],
             "resources":[{"key":"large","path":"assets/payload.bin"},{"key":"image","path":"assets/pixel.png"}]}
        """.trimIndent()
        val tool = """
            /* METADATA {"tools":[{"name":"binary_fixture","parameters":[{"name":"op","type":"string"},
                {"name":"id","type":"string","required":false}]}]} */
            exports.binary_fixture=async({op,id})=>{
              if (op === "info") return ToolPkg.resourceInfo("large");
              if (op === "foreign") return muse.bridge("toolpkg_image", {op:"size", id});
              if (op === "escape") return Tools.Files.readBinary("/config/../../outside.png");
              if (op === "oversize") return Jimp.create(2048,2048);
              const path=await ToolPkg.readResource("image", "pixel.png", true);
              const input=await Tools.Files.readBinary(path);
              const pixel=await Jimp.read(input.contentBase64);
              const target=await Jimp.create(3,1);
              await target.composite(pixel,1,0);
              const image=await target.crop(0,0,2,1);
              await pixel.release();
              await target.release();
              return {id:image.id,png:await image.getBase64(Jimp.MIME_PNG),width:await image.getWidth(),
                height:await image.getHeight(),origin:getChatId(),task:getToolSessionId(),
                text:pako.inflate(pako.deflate("压缩 🧪"),{to:"string"}),digest:CryptoJS.MD5("hello").toString()};
            };
        """.trimIndent()
        val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val pixel = ByteArrayOutputStream()
        try {
            bitmap.eraseColor(Color.RED)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, pixel))
        } finally {
            bitmap.recycle()
        }
        return File.createTempFile("binary-fixture-", ".toolpkg", context.cacheDir).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                val entries = mapOf(
                    "manifest.json" to manifest.encodeToByteArray(),
                    "tool.js" to tool.encodeToByteArray(),
                    "assets/pixel.png" to pixel.toByteArray(),
                    "assets/payload.bin" to ByteArray(3 * 1024 * 1024),
                )
                for ((name, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }
    }
}
