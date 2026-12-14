package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Only file names already admitted by the ZIP reader are used as module or resource identities. */
internal class ToolPkgArchive(
    private val files: Map<String, String>,
    private val bytes: Map<String, ByteArray>,
    private val binary: ToolPkgBinaryArchive? = null,
) {
    val extras = linkedMapOf<String, String>()
    private var size = 0L
    private val paths = files.keys + bytes.keys + binary?.paths.orEmpty()

    private fun text(path: String): String = if (binary != null) {
        binary.read(path, PluginPackageLoader.MAX_ENTRY_SIZE).decodeToString(throwOnInvalidSequence = true)
    } else {
        bytes[path]?.decodeToString(throwOnInvalidSequence = true) ?: files.getValue(path)
    }

    fun modules(assets: List<String>): Map<String, String> = buildMap {
        var total = 0
        for (key in paths.sorted()) {
            if (assets.any { key == it || key.startsWith("$it/") }) continue
            if (key in MANIFESTS || !(key.endsWith(".js") || key.endsWith(".cjs") || key.endsWith(".json", true))) continue
            val source = text(key)
            total += source.encodeToByteArray().size
            require(total <= PluginPackageLoader.MAX_ENTRY_SIZE && size < 256) { "ToolPkg module budget exceeded" }
            put(key, source)
        }
    }

    private fun payload(path: String): ByteArray? = bytes[path] ?: files[path]?.encodeToByteArray()

    private fun folder(path: String): ByteArray {
        val prefix = path.trimEnd('/') + "/"
        val children = (files.keys + bytes.keys).filter { it.startsWith(prefix) }.sorted()
        require(children.isNotEmpty()) { "Resource missing: $path" }
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for (child in children) {
                val relative = child.removePrefix(prefix)
                val data = requireNotNull(payload(child))
                zip.putNextEntry(ZipEntry(relative).apply { time = 0L })
                zip.write(data)
                zip.closeEntry()
                require(output.size() <= PluginPackageLoader.MAX_ENTRY_SIZE)
            }
        }
        return output.toByteArray()
    }

    fun assets(entries: List<JsonObject>, wasm: Boolean): List<ToolPkgBundle.Asset> {
        require(entries.size <= 128)
        return entries.map { item ->
            val key = requireNotNull(item.string(if (wasm) "id" else "key")).trim()
            val path = requireNotNull(item.string("path")).trim().removeSuffix("/")
            require(ToolPkgBinaryArchive.isPath(path) && path !in MANIFESTS)
            val regular = path in paths
            val basename = path.substringAfterLast('/')
            val name = if (regular || basename.endsWith(".zip", true)) basename else "$basename.zip"
            val exported = item["exports"]?.let { value ->
                require(value is JsonArray && value.size <= 128)
                value.map { element ->
                    require(element is JsonPrimitive && element.isString && element.content.isNotBlank())
                    element.content.trim()
                }
            }.orEmpty()
            if (binary != null) {
                require(regular || (!wasm && binary.hasDirectory(path))) { "Missing resource: $path" }
                if (wasm) validateWasm(binary.read(path, ToolPkgBinaryArchive.MAX_WASM_BYTES))
                return@map ToolPkgBundle.Asset(key, name, mime = item.string("mime"), exports = exported, source = path)
            }
            val data = if (wasm) requireNotNull(payload(path)).also(::validateWasm) else payload(path) ?: folder(path)
            val part = "toolpkg/data/${extras.size}.json"
            val encoded = Base64.getEncoder().encodeToString(data)
            size += encoded.length
            require(encoded.length <= PluginPackageLoader.MAX_ENTRY_SIZE && size <= MAX_EXTRA_BYTES) {
                "ToolPkg asset size limit exceeded"
            }
            extras[part] = encoded
            ToolPkgBundle.Asset(key, name, part, item.string("mime"), exported)
        }
    }

    private fun validateWasm(data: ByteArray) {
        require(data.size >= 8 && data.take(8) == listOf<Byte>(0, 97, 115, 109, 1, 0, 0, 0)) {
            "Invalid wasm_modules payload"
        }
    }

    fun attach(bundle: ToolPkgBundle) {
        bundle.validate()
        if (binary != null) {
            for (template in bundle.workflows) {
                val source = templateSource(bundle, template)
                require(source in binary.paths) { "Workflow template must reference a file" }
                val record = AppJson.parseToJsonElement(
                    binary.read(source, MAX_TEMPLATE_BYTES).decodeToString(throwOnInvalidSequence = true),
                ).jsonObject
                require(!record.string("name").isNullOrBlank() && record["nodes"] is JsonArray && record["connections"] is JsonArray) {
                    "Invalid workflow template"
                }
            }
            for (template in bundle.workspaces) {
                val source = templateSource(bundle, template)
                val config = "$source/.operit/config.json"
                require(binary.hasDirectory(source) && config in binary.paths) { "Workspace template must provide .operit/config.json" }
                require(
                    AppJson.parseToJsonElement(
                        binary.read(config, MAX_TEMPLATE_BYTES).decodeToString(throwOnInvalidSequence = true),
                    ) is JsonObject,
                ) {
                    "Invalid workspace template config"
                }
            }
        }
        val descriptor = AppJson.encodeToString(ToolPkgBundle.serializer(), bundle)
        require(descriptor.encodeToByteArray().size <= 256 * 1024)
        extras[ToolPkgBundle.METADATA] = descriptor
    }

    private fun templateSource(bundle: ToolPkgBundle, item: JsonObject): String =
        requireNotNull(bundle.resources.single { it.key.equals(item.string("resource_key"), true) }.source)

    private companion object {
        const val MAX_EXTRA_BYTES = 7L * 1024 * 1024
        const val MAX_TEMPLATE_BYTES = 128L * 1024
        val MANIFESTS = setOf("manifest.json", "manifest.hjson")
    }
}

internal fun toolPkgText(value: JsonElement?): String = when (value) {
    is JsonObject -> listOf("zh", "zh-CN", "zh_CN", "default", "en").firstNotNullOfOrNull { value.string(it) }
        ?: value.values.filterIsInstance<JsonPrimitive>().firstOrNull { it.isString }?.content.orEmpty()
    is JsonPrimitive -> if (value.isString) value.content else ""
    is JsonArray -> value.joinToString(", ") { toolPkgText(it) }
    null -> ""
}
