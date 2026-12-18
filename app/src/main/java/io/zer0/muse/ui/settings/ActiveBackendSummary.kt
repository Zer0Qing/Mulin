package io.zer0.muse.ui.settings

import io.zer0.muse.rag.EmbeddingService

data class ActiveBackendSummary(val primary: String, val warning: String?)

fun resolveActiveBackendSummary(
    state: EmbeddingService.BackendState?,
    localName: String,
    onnxName: String,
    cloudName: String,
    degradedFallback: String,
): ActiveBackendSummary? {
    if (state == null) return null
    val primary = when (state.backendId) {
        "local-keyword" -> localName
        "local-onnx" -> onnxName
        else -> cloudName
    }
    return ActiveBackendSummary(primary = primary, warning = degradedFallback.takeIf { state.degraded })
}
