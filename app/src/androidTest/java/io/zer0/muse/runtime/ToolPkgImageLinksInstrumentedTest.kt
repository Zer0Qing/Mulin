package io.zer0.muse.runtime

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.zer0.common.AppJson
import io.zer0.muse.data.plugin.PluginSessionContext
import io.zer0.muse.data.plugin.ToolPkgHost
import io.zer0.muse.data.plugin.string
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
import org.junit.Assert.assertNotNull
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
class ToolPkgImageLinksInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun signedToolConsumesImageContentAndRejectsInvalidOrExpiredLinks() = runBlocking(Dispatchers.IO) {
        MuseRuntime.ensureData(context).getOrThrow()
        val host = requireNotNull(ToolPkgHost.current())
        check(host.enabled())
        val installed = mutableListOf<String>()
        suspend fun install(): String {
            val archive = fixture()
            try {
                val review = host.manager.reviewFromFile(archive, allowToolPkg = true).getOrThrow()
                val draft = host.manager.installDraftFromFile(archive, review.preview, allowToolPkg = true).getOrThrow()
                installed.add(draft.id)
                return host.manager.signAndEnableDraft(draft.id).getOrThrow().id
            } finally {
                archive.delete()
            }
        }
        try {
            val first = install()
            val second = install()
            val owner = requireNotNull(host.manager.loadVerifiedPlugin(first))
            assertTrue("resource.read" in owner.capabilities)
            assertFalse("resource.write" in owner.capabilities)
            val pixelBytes = png(2)
            val encoded = Base64.getEncoder().encodeToString(pixelBytes)
            val config = File(host.manager.toolPkgPrivateDir(first), "config")
            check(config.isDirectory || config.mkdirs())
            File(config, "pixel.png").writeBytes(pixelBytes)
            val path = "/config/pixel.png"

            host.ledger.grant(first, "resource.read", false, owner.capabilities)
            assertEquals("", invoke(host, first, "path", path = path).string("link"))
            val fromBase64 = invoke(host, first, "base64", data = encoded)
            assertRedPixel(fromBase64)
            val stale = requireNotNull(fromBase64.string("link"))
            assertTrue(stale.matches(Regex("""<link type="image" id="[0-9a-f-]{36}">""")))
            assertEquals(JsonPrimitive(true), invoke(host, first, "open", link = stale)["denied"])
            assertEquals(JsonPrimitive(true), invoke(host, second, "open", link = stale)["denied"])

            host.ledger.grant(first, "resource.read", true, owner.capabilities)
            assertRedPixel(invoke(host, first, "path", path = path))
            // The Android file system permits this link even when the host JVM cannot create one.
            val link = File(config, "linked.png")
            android.system.Os.symlink(File(config, "pixel.png").absolutePath, link.absolutePath)
            try {
                assertTrue(java.nio.file.Files.isSymbolicLink(link.toPath()))
                assertEquals("", invoke(host, first, "path", path = "/config/linked.png").string("link"))
            } finally {
                java.nio.file.Files.deleteIfExists(link.toPath())
            }
            assertEquals("", invoke(host, first, "path", path = "/data/local/tmp/pixel.png").string("link"))
            assertEquals("", invoke(host, first, "path", path = "/config/../config/pixel.png").string("link"))
            assertEquals("", invoke(host, first, "mismatch", data = encoded).string("link"))
            val truncated = Base64.getEncoder().encodeToString(pixelBytes.copyOf(pixelBytes.size - 12))
            assertEquals("", invoke(host, first, "base64", data = truncated).string("link"))
            val oversized = Base64.getEncoder().encodeToString(png(2049))
            assertEquals("", invoke(host, first, "base64", data = oversized).string("link"))
            assertEquals(JsonPrimitive(true), invoke(host, first, "release", path = path)["denied"])
            assertEquals(JsonPrimitive(true), invoke(host, first, "forged")["denied"])

            var revoked = false
            val afterRevocation = invoke(host, first, "revoke", path = path, onProgress = {
                host.ledger.grant(first, "resource.read", false, owner.capabilities)
                revoked = true
            })
            assertTrue(revoked)
            assertEquals(JsonPrimitive(true), afterRevocation["linkDenied"])
            assertEquals(JsonPrimitive(true), afterRevocation["imageDenied"])
            assertEquals(JsonPrimitive(true), afterRevocation["derivedDenied"])
        } finally {
            installed.asReversed().forEach { host.manager.uninstall(it).getOrThrow() }
        }
    }

    private suspend fun invoke(
        host: ToolPkgHost,
        id: String,
        op: String,
        path: String = "",
        data: String = "",
        link: String = "",
        onProgress: (String) -> Unit = {},
    ): JsonObject {
        val plugin = requireNotNull(host.manager.loadVerifiedPlugin(id))
        val args = buildJsonObject {
            put("op", op)
            put("path", path)
            put("data", data)
            put("link", link)
        }
        return withContext(PluginSessionContext("image-fixture", onProgress = onProgress)) {
            val result = host.execute(plugin.manifest, plugin.entryCode, plugin.tools.single().functionName, "[$args]", 15_000L)
            check(result is SkillEngineResult.Success) { "Image fixture failed for operation $op" }
            assertFalse(result.consoleLogs.any { it.contains("iVBORw0KGgo") })
            requireNotNull(AppJson.parseToJsonElement(result.valueJson) as? JsonObject)
        }
    }

    private fun assertRedPixel(result: JsonObject) {
        assertNotNull(result.string("link"))
        val bytes = Base64.getDecoder().decode(requireNotNull(result.string("png")))
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        try {
            assertEquals(1, bitmap.width)
            assertEquals(1, bitmap.height)
            assertEquals(Color.RED, bitmap.getPixel(0, 0))
        } finally {
            bitmap.recycle()
        }
    }

    private fun png(width: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(width, 1, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(Color.RED)
            val bytes = ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            bytes.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }

    private fun fixture(): File {
        val id = "test.image-links." + UUID.randomUUID()
        val manifest = """
            {"toolpkg_id":"$id","version":"1.0.0","api_version":"1.2.0",
             "subpackages":[{"id":"images","entry":"tool.js","enabled_by_default":true}]}
        """.trimIndent()
        val tool = """
            /* METADATA {"tools":[{"name":"image_fixture","parameters":[{"name":"op","type":"string"},
                {"name":"path","type":"string","required":false},{"name":"data","type":"string","required":false},
                {"name":"link","type":"string","required":false}]}]} */
            const denied = promise => promise.then(() => false, () => true);
            exports.image_fixture = async ({op,path,data,link}) => {
              if (op === "open") return {denied:await denied(Jimp.read(link))};
              if (op === "forged") {
                const image = await Jimp.create(1,1);
                return {denied:await denied(Jimp.read('<link type="image" id="' + image.id + '">'))};
              }
              if (op === "mismatch") return {link:NativeInterface.registerImageFromBase64(data,"image/jpeg")};
              const registered = op === "base64"
                ? NativeInterface.registerImageFromBase64(data,"image/png")
                : NativeInterface.registerImageFromPath(path);
              if (!registered) return {link:registered};
              const image = await Jimp.read(registered);
              if (op === "release") {
                await image.release();
                return {denied:await denied(Jimp.read(registered))};
              }
              const derived = await Jimp.create(1,1);
              const crop = await image.crop(0,0,1,1);
              await derived.composite(crop,0,0);
              if (op === "revoke") {
                sendIntermediateResult("ready");
                return {linkDenied:await denied(Jimp.read(registered)), imageDenied:await denied(image.getWidth()),
                  derivedDenied:await denied(derived.getBase64(Jimp.MIME_PNG))};
              }
              return {link:registered,png:await derived.getBase64(Jimp.MIME_PNG)};
            };
        """.trimIndent()
        return File.createTempFile("image-links-", ".toolpkg", context.cacheDir).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                for ((name, text) in mapOf("manifest.json" to manifest, "tool.js" to tool)) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(text.encodeToByteArray())
                    zip.closeEntry()
                }
            }
        }
    }
}
