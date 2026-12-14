package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.util.zip.ZipFile

internal object ToolPkgResourceInfo {
    fun read(bundle: ToolPkgBundle, extras: Map<String, String>, archive: File?, key: String, checkActive: () -> Unit): JsonObject {
        checkActive()
        val item = requireNotNull(bundle.resources.singleOrNull { it.key.equals(key, true) }) { "Unknown resource" }
        val source = item.source
        val size = if (source == null) {
            ToolPkgBinaryArchive.ResourceSize(ToolPkgBundle.readBytes(extras, item).size.toLong(), false, 1)
        } else {
            val file = requireNotNull(archive)
            require(ToolPkgBinaryArchive.digest(file, checkActive = checkActive) == bundle.archiveSha256) {
                "ToolPkg archive integrity check failed"
            }
            ZipFile(file).use { ToolPkgBinaryArchive(it).resourceSize(source) }
        }
        checkActive()
        return buildJsonObject {
            put("key", item.key)
            put("name", item.name)
            put("mime", item.mime)
            put("size", size.bytes)
            put("isDirectory", size.directory)
            put("fileCount", size.fileCount)
        }
    }
}
