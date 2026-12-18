package io.zer0.muse.data.plugin

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.coroutines.coroutineContext

/** Only the system picker can supply a URI. The guest receives a copy inside its own directory. */
internal class ToolPkgPick(private val context: Context) {
    class Request(
        val owner: String,
        val identity: String,
        val source: String,
        val types: List<String>,
        val multiple: Boolean,
        val validate: suspend () -> Unit,
        val result: CompletableDeferred<List<Uri>> = CompletableDeferred(),
    ) {
        val key = UUID.randomUUID().toString()
    }

    private val pending = MutableStateFlow<Request?>(null)
    val requests = pending.asStateFlow()

    suspend fun choose(
        plugin: PluginManager.VerifiedPlugin,
        source: String,
        options: JsonObject,
        valid: suspend () -> Unit,
        commit: suspend (String, java.io.InputStream) -> Long,
        discard: suspend (String) -> Unit,
    ): JsonObject {
        suspend fun validate() {
            valid()
            check(toolPkgUnlocked(context)) { "Unlock the device to choose a file" }
        }
        validate()
        val types = when (options.string("picker") ?: "document") {
            "image" -> listOf("image/*")
            "video" -> listOf("video/*")
            "media" -> listOf("image/*", "video/*")
            "document" -> (options["mimeTypes"] as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.content }
                ?.filter { it.matches(Regex("""[A-Za-z0-9*+.-]+/[A-Za-z0-9*+.-]+""")) }
                ?.take(16).orEmpty().ifEmpty { listOf("*/*") }
            else -> error("Use the document or media picker")
        }
        val task = Request(plugin.id, plugin.contentIdentity, source, types, options.bool("allowMultiple"), ::validate)
        check(pending.compareAndSet(null, task)) { "A picker is already open" }
        val folder = "/temp/${task.key}"
        var committed = false
        return try {
            val candidates = task.result.await().distinct()
            require(candidates.size <= if (task.multiple) 12 else 1)
            val entries = mutableListOf<JsonObject>()
            for ((index, uri) in candidates.withIndex()) {
                require(uri.scheme == "content")
                val item = withContext(Dispatchers.IO) {
                    val resolver = context.contentResolver
                    val label = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                        if (it.moveToFirst()) it.getString(0) else null
                    }.orEmpty().take(90).replace(Regex("""[^\p{L}\p{N}._ -]"""), "_").trim('.').ifBlank { "file" }
                    val type = resolver.getType(uri) ?: "application/octet-stream"
                    val path = "$folder/$index-$label"
                    coroutineContext.ensureActive()
                    validate()
                    val size = requireNotNull(resolver.openInputStream(uri)).use { commit(path, it) }
                    buildJsonObject {
                        put("name", label)
                        put("size", size)
                        put("mimeType", type)
                        put("path", path)
                        put("uri", path)
                    }
                }
                entries += item
            }
            validate()
            buildJsonObject {
                put("cancelled", entries.isEmpty())
                put("files", buildJsonArray { entries.forEach { add(it) } })
            }.also { committed = true }
        } finally {
            pending.compareAndSet(task, null)
            task.result.cancel()
            if (!committed) withContext(NonCancellable + Dispatchers.IO) { discard(folder) }
        }
    }
}
