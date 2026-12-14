package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

internal object ToolPkgPromptDump {
    private const val packageId = "com.operit.debug_msg_dump"
    private const val archive = "243e1b053ee4faf34ef255e22502f303b4add77d4a1e7b0b65966af002883a69"
    private const val folder = "/config/dumps/"
    private val output = Regex("""/config/dumps/(history|finalize)_\d{4}-\d{2}-\d{2}T\d{2}-\d{2}-\d{2}-\d{3}Z\.txt""")

    fun matchesEntry(file: File?, signedEntry: String): Boolean {
        if (file == null) return false
        val original = PluginPackageLoader.loadToolPkgFile(file) as? PluginPackageLoader.Result.Ok ?: return false
        return ToolPkgBundle.decode(original.package_.extraFiles).archiveSha256 == archive &&
            original.package_.entryCode == signedEntry
    }

    fun permits(bundle: ToolPkgBundle, version: String, params: JsonObject): Boolean {
        if (bundle.packageId != packageId || bundle.api != "1.0.0" || version != "1.0.0" || bundle.archiveSha256 != archive) {
            return false
        }
        val path = params.string("path") ?: return false
        return when (params.string("op")) {
            "mkdir" -> path == folder
            "write" -> (params["append"] == null || params["append"] == JsonPrimitive(false)) && output.matches(path)
            else -> false
        }
    }
}
