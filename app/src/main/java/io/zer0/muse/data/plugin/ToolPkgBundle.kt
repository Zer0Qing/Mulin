package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import io.zer0.common.Hashing
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.util.Base64

internal fun PluginManifest.isToolPkgHost(): Boolean =
    kind == "tool" && runtime == "node" && id.startsWith("toolpkg-") && ToolPkgBundle.MARKER in hooks

internal fun PluginManifest.hasToolPkgMain(): Boolean = isToolPkgHost() && ToolPkgBundle.MAIN in hooks

@Serializable
internal data class ToolPkgDependency(
    val id: String,
    @SerialName("min_version") val minimum: String? = null,
    @SerialName("max_version") val maximum: String? = null,
    val description: JsonElement? = null,
) {
    fun accepts(version: String): Boolean {
        val parsed = PluginVersion.parse(version) ?: return false
        return (minimum == null || parsed >= (PluginVersion.parse(minimum) ?: return false)) &&
            (maximum == null || parsed <= (PluginVersion.parse(maximum) ?: return false))
    }
}

/** Metadata and payloads are included in the same signature as the generated entry. */
@Serializable
internal data class ToolPkgBundle(
    val packageId: String,
    val api: String,
    val main: String? = null,
    val modules: List<String> = emptyList(),
    val dependencies: List<ToolPkgDependency> = emptyList(),
    val resources: List<Asset> = emptyList(),
    val wasm: List<Asset> = emptyList(),
    val workflows: List<JsonObject> = emptyList(),
    val workspaces: List<JsonObject> = emptyList(),
    val features: List<String> = emptyList(),
    val archiveSha256: String? = null,
    val subpackages: List<ToolPkgSubpackage>? = null,
) {
    @Serializable
    data class Asset(
        val key: String,
        val name: String,
        val part: String = "",
        val mime: String? = null,
        val exports: List<String> = emptyList(),
        val source: String? = null,
    )

    fun validate() {
        require(idPattern.matches(packageId) && api in ToolPkgApiCompatibility.versions)
        require(archiveSha256 == null || ToolPkgBinaryArchive.shaPattern.matches(archiveSha256))
        require(main == null || main in modules)
        require(modules.size <= 256 && modules.distinct().size == modules.size)
        require(dependencies.size <= 32 && dependencies.map { it.id.lowercase() }.distinct().size == dependencies.size)
        for (dependency in dependencies) {
            val target = dependency.id.split(':', limit = 2)
            require(target.all(idPattern::matches) && !target.first().equals(packageId, true)) { "Invalid requires" }
            val from = dependency.minimum?.let { requireNotNull(PluginVersion.parse(it)) }
            val to = dependency.maximum?.let { requireNotNull(PluginVersion.parse(it)) }
            require(from == null || to == null || from <= to) { "Invalid requires range" }
        }
        for (set in listOf(resources, wasm)) {
            require(set.size <= 128 && set.distinctBy { it.key.lowercase() }.size == set.size)
            set.forEach {
                require(it.key.isNotBlank() && it.key.length <= 128 && it.key == it.key.trim())
                require(it.name.isNotBlank() && it.name.length <= 240 && it.name !in listOf(".", ".."))
                require(it.name.none { ch -> ch == '/' || ch == '\\' || ch.isISOControl() })
                if (archiveSha256 == null) {
                    require(it.source == null && partPattern.matches(it.part))
                } else {
                    require(it.part.isEmpty() && ToolPkgBinaryArchive.isPath(requireNotNull(it.source)))
                }
            }
        }
        if (archiveSha256 == null) {
            require((resources + wasm).distinctBy { it.part }.size == resources.size + wasm.size)
        }
        for (list in listOf(workflows, workspaces)) {
            require(list.size <= 64 && list.map { it.string("id")?.lowercase() }.distinct().size == list.size)
            list.forEach { item ->
                require(!item.string("id").isNullOrBlank())
                require(resources.any { it.key.equals(item.string("resource_key"), true) })
            }
        }
    }

    companion object {
        const val MARKER = "toolpkg.host"
        const val MAIN = "toolpkg.main"
        const val METADATA = "toolpkg/catalog.json"
        const val HOST_FUNCTION = "toolpkg_host"
        const val VERSION_MARKER = "toolpkg.api."
        val idPattern = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,119}")
        private val partPattern = Regex("""toolpkg/data/[0-9]{1,3}\.json""")

        fun pluginId(id: String) = "toolpkg-" + Hashing.sha256Hex(id).take(16)

        fun decode(extraFiles: Map<String, String>): ToolPkgBundle = AppJson.decodeFromString(serializer(), extraFiles.getValue(METADATA))

        fun readBytes(extraFiles: Map<String, String>, asset: Asset): ByteArray =
            Base64.getDecoder().decode(extraFiles.getValue(asset.part))

        fun isBound(manifest: PluginManifest, files: Map<String, String>, archive: File? = null): Boolean = runCatching {
            val bundle = decode(files)
            bundle.validate()
            val versions = manifest.hooks.filter { it.startsWith(VERSION_MARKER) }
            val bound = if (archive == null) {
                bundle.archiveSha256 == null && (bundle.resources + bundle.wasm).all { it.part in files }
            } else {
                bundle.archiveSha256 != null && bundle.archiveSha256 == ToolPkgBinaryArchive.digest(archive)
            }
            manifest.id == pluginId(bundle.packageId) && versions == listOf(VERSION_MARKER + bundle.api) &&
                manifest.hasToolPkgMain() == (bundle.main != null) && bound
        }.getOrDefault(false)
    }
}

internal fun JsonObject.string(name: String): String? =
    (get(name) as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
