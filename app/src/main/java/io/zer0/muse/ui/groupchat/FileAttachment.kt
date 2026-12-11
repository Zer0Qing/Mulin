package io.zer0.muse.ui.groupchat

import kotlinx.serialization.Serializable

@Serializable
data class FileAttachment(
    val name: String,
    val mimeType: String,
    val base64: String = "",
    val storageId: String? = null,
    val sizeBytes: Long? = null,
    val excerpt: String? = null,
    val knowledgeDocumentId: String? = null,
)

internal const val GROUP_FILE_EXCERPT_LIMIT = 3

internal fun List<FileAttachment>.groupFileExcerptCount(): Int = count { it.knowledgeDocumentId == null }
