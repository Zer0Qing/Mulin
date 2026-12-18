package io.zer0.muse.ui.chat

import io.zer0.ai.core.RagCitation
import io.zer0.muse.knowledge.integration.EvidenceSourceResolution

/**
 * 引用来源预览：保留原 citation（复制片段用）与解析后的可定位/失效状态。
 */
data class CitationPreview(
    val citation: RagCitation,
    val resolution: EvidenceSourceResolution,
    val sessionId: String,
)
