package io.zer0.muse.data.plugin

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

internal class ToolPkgStreamContext(val emit: suspend (JsonElement) -> Unit) :
    AbstractCoroutineContextElement(ToolPkgStreamContext) {
    companion object Key : CoroutineContext.Key<ToolPkgStreamContext>
}

/** A single grant covers the paired probe and reply in one generation. */
internal class ToolPkgInputLease(
    private val id: String,
    private val identity: String,
    private val permissions: Int,
    val includeHistory: Boolean,
    val includeSession: Boolean = false,
) : AbstractCoroutineContextElement(ToolPkgInputLease) {
    companion object Key : CoroutineContext.Key<ToolPkgInputLease>

    fun matches(id: String, identity: String, permissions: Int): Boolean =
        this.id == id && this.identity == identity && this.permissions == permissions
}

internal fun toolPkgChunks(value: JsonElement): List<String> {
    val data = value as? JsonObject
    if (data == null) return listOfNotNull(value.chunkText())
    return buildList {
        data["chunk"]?.chunkText()?.let(::add)
        (data["chunks"] as? JsonArray)?.mapNotNullTo(this) { it.chunkText() }
        (data["text"] ?: data["content"])?.chunkText()?.let(::add)
    }
}

private fun JsonElement.chunkText(): String? = (this as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotEmpty() }?.content
