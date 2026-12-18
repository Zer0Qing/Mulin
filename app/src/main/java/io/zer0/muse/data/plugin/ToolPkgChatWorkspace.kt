package io.zer0.muse.data.plugin

import io.zer0.common.Hashing
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/** An opaque chat workspace maps only to files owned by the invoking installation. */
internal object ToolPkgChatWorkspace {
    const val STORAGE = ".toolpkg-chat-workspaces"
    private const val PREFIX = "/chat-workspace/"
    private val operations = setOf("info", "read", "readBinary", "list", "write", "writeBinary", "mkdir", "delete")

    fun path(pluginId: String, sessionId: String): String = PREFIX + key(pluginId, sessionId)

    fun requested(args: JsonObject): Boolean = args.string("path")?.startsWith(PREFIX) == true

    fun operate(
        root: File,
        pluginId: String,
        sessionId: String,
        args: JsonObject,
        grants: Set<String>,
        initializeRoots: Boolean,
        checkActive: () -> Unit,
    ): JsonObject {
        val requested = requireNotNull(args.string("path"))
        val prefix = "${path(pluginId, sessionId)}/"
        require(requested.startsWith(prefix) && args.string("op") in operations) { "Workspace is unavailable for this chat" }
        val relative = requested.removePrefix(prefix)
        require(relative.isNotBlank() && !relative.startsWith('/') && relative.split('/').any { it != "." && it.isNotBlank() }) {
            "Choose a file or directory within the workspace"
        }
        val storage = File(root, STORAGE)
        require(!java.nio.file.Files.isSymbolicLink(root.toPath()) && !java.nio.file.Files.isSymbolicLink(storage.toPath()))
        val scoped = JsonObject(args + ("path" to JsonPrimitive(relative)))
        val result = ToolPkgFiles(File(storage, key(pluginId, sessionId)), quotaRoot = root)
            .operate(scoped, grants, initializeRoots, checkActive)
        return JsonObject(result + ("path" to JsonPrimitive(requested)))
    }

    private fun key(pluginId: String, sessionId: String): String = Hashing.sha256Hex("$pluginId\u0000$sessionId".toByteArray())
}
