package io.zer0.muse.data.plugin

import io.zer0.common.AppJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.UUID
import java.util.zip.ZipFile

internal object ToolPkgTemplateAssets {
    private const val CONFIG = ".operit/config.json"
    private const val MAX_DOCUMENT = 128L * 1024

    data class FileItem(val path: String, val directory: Boolean)
    data class Project(val files: List<FileItem>, val config: JsonObject)
    data class Workflow(val name: String, val description: String, val nodes: JsonArray, val connections: JsonArray) {
        fun imported(templateId: String, now: Long): JsonObject = buildJsonObject {
            put("id", UUID.randomUUID().toString())
            put("templateId", templateId)
            put("name", name)
            put("description", description)
            put("enabled", false)
            put("nodes", nodes)
            put("connections", connections)
            put("nodeCount", nodes.size)
            put("connectionCount", connections.size)
            put("createdAt", now)
            put("updatedAt", now)
            put("totalExecutions", 0)
            put("successfulExecutions", 0)
            put("failedExecutions", 0)
        }
    }

    fun workflow(bytes: ByteArray): Workflow {
        val obj = document(bytes)
        val name = requireNotNull(obj.string("name")).trim()
        val description = obj.string("description").orEmpty()
        require(name.length in 1..200 && description.length <= 8192) { "Invalid workflow text" }
        val nodes = requireNotNull(obj["nodes"] as? JsonArray)
        val connections = requireNotNull(obj["connections"] as? JsonArray)
        require(nodes.size in 1..48 && connections.size <= 96) { "Workflow exceeds its graph limit" }
        val ids = linkedSetOf<String>()
        for (node in nodes) {
            require(node is JsonObject && ids.add(identifier(node, "id"))) { "Duplicate workflow node" }
            require(node.string("type") in setOf("trigger", "execute", "condition", "logic", "extract"))
            require(node["jsCode"] == null || node["jsCode"] == JsonNull || node.string("jsCode") == "") {
                "Workflow scripts are unsupported"
            }
            if (node.string("type") == "trigger") {
                require(node.string("triggerType") == "manual") { "Only manual workflow triggers are supported" }
            }
        }
        val edgeIds = mutableSetOf<String>()
        val edges = connections.map { edge ->
            require(edge is JsonObject && edgeIds.add(identifier(edge, "id"))) { "Duplicate workflow connection" }
            val source = identifier(edge, "sourceNodeId")
            val target = identifier(edge, "targetNodeId")
            require(source in ids && target in ids) { "Workflow connection points to a missing node" }
            source to target
        }
        while (ids.isNotEmpty()) {
            val next = ids.firstOrNull { node -> edges.none { (source, target) -> target == node && source in ids } }
            check(next != null) { "Workflow contains a cycle" }
            ids.remove(next)
        }
        return Workflow(name, description, nodes, connections)
    }

    fun readWorkflow(plugin: PluginManager.VerifiedPlugin, asset: ToolPkgBundle.Asset): Workflow {
        val source = asset.source
        val bytes = if (source == null) {
            ToolPkgBundle.readBytes(plugin.extraFiles, asset)
        } else {
            ZipFile(requireNotNull(plugin.toolPkgArchive)).use { ToolPkgBinaryArchive(it).read(source, MAX_DOCUMENT) }
        }
        return workflow(bytes)
    }

    fun readProject(plugin: PluginManager.VerifiedPlugin, asset: ToolPkgBundle.Asset, scratch: File): Project =
        useProject(plugin, asset, scratch) { archive, root ->
            val files = archive.children(root).map { (path, dir) -> FileItem(path, dir) }
            require(files.any { it.path == CONFIG && !it.directory })
            Project(files, document(archive.read("$root/$CONFIG", MAX_DOCUMENT)))
        }

    fun writeProject(
        plugin: PluginManager.VerifiedPlugin,
        asset: ToolPkgBundle.Asset,
        scratch: File,
        stage: File,
        checkActive: () -> Unit,
    ): Int = useProject(plugin, asset, scratch) { archive, root ->
        val files = archive.children(root)
        for ((relative, directory) in files) {
            checkActive()
            val path = File(stage, relative)
            check(path.canonicalFile.toPath().startsWith(stage.toPath()))
            if (directory) {
                check(path.isDirectory || path.mkdirs())
            } else {
                val parent = requireNotNull(path.parentFile)
                check(parent.isDirectory || parent.mkdirs())
                java.nio.file.Files.newOutputStream(
                    path.toPath(),
                    java.nio.file.StandardOpenOption.CREATE_NEW,
                    java.nio.file.StandardOpenOption.WRITE,
                ).use { output -> archive.write("$root/$relative", output, checkActive) }
            }
        }
        files.count { !it.second }
    }

    private fun <T> useProject(
        plugin: PluginManager.VerifiedPlugin,
        asset: ToolPkgBundle.Asset,
        scratch: File,
        read: (ToolPkgBinaryArchive, String) -> T,
    ): T {
        asset.source?.let { path ->
            return ZipFile(requireNotNull(plugin.toolPkgArchive)).use { read(ToolPkgBinaryArchive(it), path) }
        }
        val staged = File.createTempFile("toolpkg-project-", ".zip", scratch)
        try {
            // The inline format is already bounded by the signed plugin loader.
            val bytes = ToolPkgBundle.readBytes(plugin.extraFiles, asset)
            java.util.zip.ZipOutputStream(staged.outputStream()).use { target ->
                java.util.zip.ZipInputStream(bytes.inputStream()).use { source ->
                    var count = 0
                    var total = 0L
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val entry = source.nextEntry ?: break
                        require(++count <= ToolPkgBinaryArchive.MAX_ENTRIES && ToolPkgBinaryArchive.isPath(entry.name.removeSuffix("/")))
                        target.putNextEntry(java.util.zip.ZipEntry("project/${entry.name}"))
                        while (true) {
                            val n = source.read(buffer)
                            if (n < 0) break
                            total += n
                            require(total <= ToolPkgBinaryArchive.MAX_UNPACKED_BYTES)
                            target.write(buffer, 0, n)
                        }
                        target.closeEntry()
                    }
                }
            }
            return ZipFile(staged).use { read(ToolPkgBinaryArchive(it), "project") }
        } finally {
            staged.delete()
        }
    }

    private fun document(bytes: ByteArray): JsonObject {
        require(bytes.size in 1..MAX_DOCUMENT.toInt()) { "Template document exceeds its size limit" }
        return requireNotNull(AppJson.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)) as? JsonObject)
    }

    private fun identifier(obj: JsonObject, field: String): String =
        requireNotNull(obj.string(field)).also { require(it.length in 1..128 && it.all { char -> !char.isISOControl() }) }
}
