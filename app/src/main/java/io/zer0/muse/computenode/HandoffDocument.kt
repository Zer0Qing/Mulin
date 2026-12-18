package io.zer0.muse.computenode

internal enum class HandoffDocumentOperation(val wire: String, val mime: String, val fileName: String, val maxBytes: Int) {
    INDEX("index", "text/markdown", "source-index.md", 3 * 1024 * 1024),
    COMPRESS("compress", "application/pdf", "compressed.pdf", MaterialHandoff.MAX_BYTES),
    ;

    companion object {
        fun forTitle(title: String): HandoffDocumentOperation? = when (title.substringAfterLast('.').lowercase()) {
            "docx", "xlsx" -> INDEX
            "pdf" -> COMPRESS
            else -> null
        }
    }
}

internal enum class HandoffDocumentStage { IDLE, RUNNING, CANCELLING, READY, FAILED, CANCELLED }

internal data class HandoffDocumentResult(
    val name: String,
    val bytes: Int,
    val sha256: String,
)

internal data class HandoffDocumentStatus(
    val stage: HandoffDocumentStage,
    val result: HandoffDocumentResult? = null,
    val failureCode: String? = null,
) {
    val active: Boolean get() = stage == HandoffDocumentStage.RUNNING || stage == HandoffDocumentStage.CANCELLING
}
