package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ToolPkgBinaryArchiveTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun largeResourcesAreSignedAndExportedWithoutEmbedding() {
        val data = ByteArray(3 * 1024 * 1024).also { Random(79).nextBytes(it) }
        val file = archive(resource = "assets/framework.jar", entries = mapOf("assets/framework.jar" to data))
        val loaded = load(file)
        val bundle = ToolPkgBundle.decode(loaded.extraFiles)
        assertEquals(setOf(ToolPkgBundle.METADATA), loaded.extraFiles.keys)
        assertEquals("assets/framework.jar", bundle.resources.single().source)
        // Compare two identical declarations with different payload sizes. Growth of the host
        // runtime must not mask a regression that embeds file bytes or encoded data in the entry.
        val small = load(archive(resource = "assets/framework.jar", entries = mapOf("assets/framework.jar" to data.copyOf(64))))
        assertTrue(kotlin.math.abs(loaded.entryCode.length - small.entryCode.length) <= 32)
        assertFalse(loaded.entryCode.contains(Base64.getEncoder().encodeToString(data.copyOf(96))))
        assertTrue(loaded.entryCode.toByteArray().size <= PluginPackageLoader.MAX_ENTRY_SIZE)
        assertFalse(PluginSecurityGate.review(loaded).isInstallable)

        val (signed, keys) = sign(loaded)
        assertTrue(PluginSecurityGate.review(signed, keys).isInstallable)
        val root = temp.newFolder()
        val fs = ToolPkgFiles(root)
        val args = buildJsonObject { put("key", "payload") }
        val info = ToolPkgResourceInfo.read(bundle, loaded.extraFiles, file, "payload") {}
        assertEquals(JsonPrimitive(data.size.toLong()), info["size"])
        assertEquals(JsonPrimitive(false), info["isDirectory"])
        assertEquals(JsonPrimitive(1), info["fileCount"])
        assertTrue(root.listFiles().orEmpty().isEmpty())
        assertThrows(IllegalArgumentException::class.java) {
            ToolPkgResourceInfo.read(bundle, loaded.extraFiles, file, "assets/framework.jar") {}
        }
        val output = fs.resource(bundle, loaded.extraFiles, args, file)
        assertEquals("/downloads/framework.jar", output.string("path"))
        val exported = File(root, "downloads/framework.jar")
        assertEquals(digest(data), digest(exported.readBytes()))

        val changed = archive(resource = "assets/framework.jar", entries = mapOf("assets/framework.jar" to data.reversedArray()))
        assertNotEquals(PluginSecurityGate.contentSha256(loaded), PluginSecurityGate.contentSha256(load(changed)))
        assertFalse(PluginSecurityGate.review(signed.copy(toolPkgArchive = changed), keys).allowed)
        assertFalse(PluginSecurityGate.review(signed.copy(toolPkgArchive = null), keys).allowed)
        assertThrows(IllegalArgumentException::class.java) {
            ToolPkgResourceInfo.read(bundle, loaded.extraFiles, changed, "payload") {}
        }
        assertThrows(IllegalArgumentException::class.java) { fs.resource(bundle, loaded.extraFiles, args, changed) }
        assertEquals(digest(data), digest(exported.readBytes()))
        fs.clear()
        assertFalse(root.exists())
    }

    @Test fun revokedOrFullExportLeavesPreviousOutputIntact() {
        val name = "assets/framework.jar"
        val file = archive(resource = name, entries = mapOf(name to ByteArray(3 * 1024 * 1024)))
        val loaded = load(file)
        val bundle = ToolPkgBundle.decode(loaded.extraFiles)
        val root = temp.newFolder()
        val args = buildJsonObject { put("key", "payload") }
        val downloads = File(root, "downloads").apply { mkdir() }
        val output = File(downloads, "framework.jar").apply { writeText("previous") }
        val fs = ToolPkgFiles(root) { 4096L }
        assertThrows(IllegalArgumentException::class.java) { fs.resource(bundle, loaded.extraFiles, args, file) }
        assertEquals("previous", output.readText())
        val active = ToolPkgFiles(root)
        assertThrows(IllegalStateException::class.java) {
            active.resource(bundle, loaded.extraFiles, args, file) {
                check(downloads.listFiles().orEmpty().none { it.name.startsWith(".pending-") }) { "Revoked" }
            }
        }
        assertEquals(listOf("framework.jar"), downloads.listFiles().orEmpty().map { it.name })
        assertEquals("previous", output.readText())
    }

    @Test fun privateBinaryWriteValidatesDataAndRevocationBeforeReplacingTheFile() {
        val root = temp.newFolder()
        val config = File(root, "config").apply { mkdir() }
        val target = File(config, "pixel.bin").apply { writeBytes(byteArrayOf(9)) }
        val fs = ToolPkgFiles(root)
        fun args(content: String, path: String = "/config/pixel.bin") = buildJsonObject {
            put("op", "writeBinary")
            put("path", path)
            put("content", content)
        }
        val grants = setOf("resource.write")
        assertThrows(IllegalArgumentException::class.java) { fs.operate(args("AA=="), emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { fs.operate(args("AA==", "/config/../pixel.bin"), grants) }
        assertThrows(IllegalArgumentException::class.java) { fs.operate(args("AB=="), grants) }
        assertThrows(IllegalStateException::class.java) {
            fs.operate(args("AA=="), grants) {
                check(config.listFiles().orEmpty().none { it.name.startsWith(".pending-") }) { "Revoked" }
            }
        }
        assertEquals(listOf(9.toByte()), target.readBytes().toList())
        assertEquals(listOf("pixel.bin"), config.listFiles().orEmpty().map(File::getName))
        fs.operate(args("AP8="), grants)
        val result = fs.operate(
            buildJsonObject {
                put("op", "readBinary")
                put("path", "/config/pixel.bin")
            },
            setOf("resource.read"),
        )
        assertEquals(JsonPrimitive("AP8="), result["contentBase64"])
        assertEquals(JsonPrimitive(2), result["size"])
    }

    @Test fun directoryResourcesAndWasmResolveOnlyDeclaredData() {
        val resource = "templates/example"
        val module = byteArrayOf(0, 97, 115, 109, 1, 0, 0, 0)
        val file = archive(
            resource = resource,
            fields = ""","wasm_modules":[{"id":"core","path":"bin/core.wasm"}]""",
            entries = mapOf(
                "$resource/.operit/config.json" to "{}".encodeToByteArray(),
                "$resource/empty/" to byteArrayOf(),
                "bin/core.wasm" to module,
                "templates/private.txt" to "absent".encodeToByteArray(),
            ),
        )
        val loaded = load(file)
        val desc = ToolPkgBundle.decode(loaded.extraFiles)
        assertEquals(setOf(ToolPkgBundle.METADATA), loaded.extraFiles.keys)
        assertFalse(loaded.entryCode.contains(Base64.getEncoder().encodeToString(module)))
        val root = temp.newFolder()
        val fs = ToolPkgFiles(root)
        val info = ToolPkgResourceInfo.read(desc, loaded.extraFiles, file, "payload") {}
        assertEquals(JsonPrimitive(true), info["isDirectory"])
        assertEquals(JsonPrimitive(2L), info["size"])
        assertEquals(JsonPrimitive(1), info["fileCount"])
        fs.resource(
            desc,
            loaded.extraFiles,
            buildJsonObject {
                put("key", "payload")
                put("internal", true)
            },
            file,
        )
        ZipFile(File(root, "config/example.zip")).use { zip ->
            assertEquals(listOf(".operit/config.json", "empty/"), zip.entries().toList().map { it.name })
            assertEquals("{}", zip.getInputStream(zip.getEntry(".operit/config.json")).bufferedReader().use { it.readText() })
        }
        assertEquals(JsonPrimitive(Base64.getEncoder().encodeToString(module)), fs.wasmBytes(desc, file, "core") {}["contentBase64"])
        assertThrows(IllegalArgumentException::class.java) { fs.wasmBytes(desc, file, "other") {} }
    }

    @Test fun limitsAreSpecificToFilesystemToolPkgImport() {
        val name = "assets/content.bin"
        val large = ByteArray(3 * 1024 * 1024)
        val file = archive(resource = name, entries = mapOf(name to large))
        assertTrue(PluginPackageLoader.loadFromZip(file.readBytes(), allowToolPkg = true) is PluginPackageLoader.Result.Err)
        assertTrue(PluginPackageLoader.loadToolPkgFile(file) is PluginPackageLoader.Result.Ok)
        val native = temp.newFile("native.zip")
        ZipOutputStream(native.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("manifest.json"))
            zip.write("""{"id":"native","name":"Native"}""".encodeToByteArray())
        }
        assertNull(PluginPackageLoader.loadToolPkgFile(native))
        for (nameInZip in listOf("../outside", "bad/../child", "a\\b", "a:b", "a//b", "lib/libcustom.so")) {
            assertTrue(
                PluginPackageLoader.loadToolPkgFile(
                    archive(resource = name, entries = mapOf(name to byteArrayOf(0), nameInZip to byteArrayOf(0))),
                ) is PluginPackageLoader.Result.Err,
            )
        }
        val tooLarge = ByteArray((ToolPkgBinaryArchive.MAX_ASSET_BYTES + 1).toInt())
        assertTrue(
            PluginPackageLoader.loadToolPkgFile(
                archive(resource = name, entries = mapOf(name to tooLarge)),
            ) is PluginPackageLoader.Result.Err,
        )
    }

    @Test fun largeExportCanBeCopiedAndRepackedInsidePrivateStorage() {
        val root = temp.newFolder()
        val src = File(root, "source").apply { mkdir() }
        val bytes = ByteArray(3 * 1024 * 1024).also { Random(111).nextBytes(it) }
        File(src, "data.bin").writeBytes(bytes)
        val fs = ToolPkgFiles(root)
        val grants = setOf("resource.read", "resource.write")
        fun operate(op: String, path: String, destination: String) = fs.operate(
            buildJsonObject {
                put("op", op)
                put("path", path)
                put("destination", destination)
                put("recursive", true)
            },
            grants,
        )
        operate("copy", "source", "copied")
        operate("zip", "copied", "copied.zip")
        operate("unzip", "copied.zip", "extracted")
        assertEquals(digest(bytes), digest(File(root, "extracted/data.bin").readBytes()))
        assertThrows(IllegalArgumentException::class.java) {
            fs.operate(
                buildJsonObject {
                    put("op", "info")
                    put("path", "source")
                    put("environment", "linux")
                },
                grants,
            )
        }
    }

    @Test fun rejectsEntryCountExpansionAndCompressedSizeBeforeConversion() {
        val name = "resource.bin"
        val data = ByteArray(23 * 1024 * 1024)
        assertTrue(
            PluginPackageLoader.loadToolPkgFile(
                archive(name, mapOf(name to data, "second.bin" to data, "third.bin" to data)),
            ) is PluginPackageLoader.Result.Err,
        )
        val many = (0..ToolPkgBinaryArchive.MAX_ENTRIES).associate { "data/$it" to byteArrayOf() }
        assertTrue(
            PluginPackageLoader.loadToolPkgFile(
                archive(name, many + (name to byteArrayOf())),
            ) is PluginPackageLoader.Result.Err,
        )
        val oversized = archive(name, mapOf(name to byteArrayOf()))
        RandomAccessFile(oversized, "rw").use { it.setLength(ToolPkgBinaryArchive.MAX_ARCHIVE_BYTES + 1) }
        assertNull(PluginPackageLoader.loadToolPkgFile(oversized))
    }

    @Test fun filesystemImportUsesHjsonAndKeepsDefaultsInTheSchema() {
        val file = temp.newFile("manifest-hjson.toolpkg")
        val manifest = """
            # File-based packages allow an unwrapped document.
            toolpkg_id: test.hjson
            subpackages: [
                {
                    id: hjson
                    entry: tools/index.cjs
                }
            ]
        """.trimIndent()
        val source = """
            /* METADATA
            tools: [
                {
                    name: echo
                    parameters: [{name: "count", type: "integer", required: false, default: 7}]
                }
            ]
            */
            exports.echo = args => args;
        """.trimIndent()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, contents) in mapOf("manifest.hjson" to manifest, "tools/index.cjs" to source)) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(contents.encodeToByteArray())
                zip.closeEntry()
            }
        }
        val loaded = load(file)
        assertEquals("1.0.0", loaded.toolPkgApi?.normalizedVersion)
        val tool = loaded.manifest.tools.single()
        assertEquals("[]", tool.requiredJson)
        assertTrue(tool.parametersJson.contains("\"default\":7"))
        assertTrue(loaded.entryCode.contains("\\\"typed\\\":true"))
    }

    private fun archive(resource: String, entries: Map<String, ByteArray>, fields: String = ""): File =
        File.createTempFile("bound-", ".toolpkg", temp.root).also { file ->
            ZipOutputStream(file.outputStream()).use { zip ->
                val manifest = """{"toolpkg_id":"test.bound","main":"main.js","resources":[{"key":"payload","path":"$resource"}]$fields}"""
                val script = "exports.registerToolPkg = () => { throw Error('preview executed source'); };"
                val parts = mapOf("manifest.json" to manifest.encodeToByteArray(), "main.js" to script.encodeToByteArray()) + entries
                for ((name, data) in parts) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }

    private fun load(file: File): PluginPackageLoader.LoadedPluginPackage {
        val result = PluginPackageLoader.loadToolPkgFile(file)
        check(result is PluginPackageLoader.Result.Ok) { result.toString() }
        return result.package_
    }

    private fun sign(loaded: PluginPackageLoader.LoadedPluginPackage): Pair<PluginPackageLoader.LoadedPluginPackage, Map<String, String>> {
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        val publicKey = Base64.getEncoder().encodeToString(key.public.encoded)
        val envelope = PluginSignature("toolpkg-fixture", publicKey, "")
        val input = loaded.copy(manifest = loaded.manifest.copy(signature = envelope))
        val signature = Signature.getInstance(PluginSecurityGate.SIGNATURE_ALGORITHM).run {
            initSign(key.private)
            update(PluginSecurityGate.signaturePayload(input))
            Base64.getEncoder().encodeToString(sign())
        }
        return input.copy(manifest = input.manifest.copy(signature = envelope.copy(signature = signature))) to
            mapOf(envelope.publisherId to publicKey)
    }

    private fun digest(bytes: ByteArray) = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))
}
