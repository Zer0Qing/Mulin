package io.zer0.muse.knowledge.storage

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.common.markdown.FrontmatterParser
import io.zer0.muse.data.cover.isCoverImageName
import io.zer0.muse.data.knowledge.KnowledgeDocEntity
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

internal data class KnowledgeCoverTarget(
    val documentId: String,
    val libraryId: String,
    val previousFileName: String?,
    val generation: Long = ProcessWriteGate.generation,
) {
    constructor(document: KnowledgeDocEntity) :
        this(document.id, document.kbId, KnowledgeDocumentCover.fileName(document))
}

internal object KnowledgeDocumentCover {
    private const val KEY = "documentCoverFile"
    private const val LEGACY_DIRECTORY = "covers/"

    fun fileName(doc: KnowledgeDocEntity): String? {
        val metadata = runCatching { parseMetadata(doc.metadataJson) }
            .onFailure { Logger.w("KnowledgeCover", "Could not read document cover metadata", it) }
            .getOrNull()
        if (metadata != null && KEY in metadata) {
            return (metadata[KEY] as? JsonPrimitive)?.contentOrNull?.takeIf(::isCoverImageName)
        }
        return FrontmatterParser.parse(doc.content)?.cover
            ?.takeIf { it.startsWith(LEGACY_DIRECTORY) }
            ?.removePrefix(LEGACY_DIRECTORY)
            ?.takeIf(::isCoverImageName)
    }

    fun update(metadataJson: String, fileName: String?): String {
        require(fileName == null || isCoverImageName(fileName))
        val metadata = parseMetadata(metadataJson)
        val updated = JsonObject(metadata + (KEY to (fileName?.let(::JsonPrimitive) ?: JsonNull)))
        return AppJson.encodeToString(JsonObject.serializer(), updated)
    }

    private fun parseMetadata(json: String): JsonObject =
        if (json.isBlank()) JsonObject(emptyMap()) else AppJson.parseToJsonElement(json).jsonObject
}
