package io.zer0.ai.core

import kotlinx.serialization.Serializable

/**
 * A knowledge excerpt and its source locator. Only response-bound tool evidence is a reply citation.
 */
@Serializable
data class RagCitation(
    /** 引用编号(从 1 开始,对应 system prompt 中的 [1] [2] ...)。 */
    val index: Int,
    val docId: String,
    val docTitle: String,
    val chunkId: String,
    val chunkIndex: Int,
    /** 命中片段(前 200 字,用于 chip 展开预览)。 */
    val snippet: String,
    /** 检索分数(向量相似度 / RRF 分数 / Rerank 分数,取决于路径)。 */
    val score: Float,
    /** v1.133: 命中类型(vector / hybrid / rerank / keyword_fallback)。 */
    val matchType: String,
    /**
     * v1.133: 是否为内部文档(预置开发文档 devdoc 等)。
     *
     * 由 [io.zer0.muse.rag.RagService] 在构造 RagCitation 时从 [io.zer0.muse.data.knowledge.KnowledgeDocEntity]
     * 传入,统一替代原 `docId.startsWith("devdoc-")` 硬编码判断。
     * 默认 false 保持向后兼容(旧序列化数据反序列化时取默认值)。
     */
    val isInternal: Boolean = false,
    /**
     * 来源类型：knowledge（知识库）/ message（历史消息）/ web（联网结果）。
     *
     * 旧 JSON 没有该字段，默认按知识库处理；新增类型只在对应链路显式填写。
     */
    val sourceType: String = SOURCE_KNOWLEDGE,
    /** sourceType=message 时指向的原消息 id；知识库引用为 null。 */
    val messageId: String? = null,
    /** 知识库引用对应的文档版本 id；旧引用/无法确认时为 null。 */
    val revisionId: String? = null,
    /** 可定位标签（页码/段落/分块），用于“回到原文”；旧引用为 null。 */
    val locator: String? = null,
    /** 知识库索引代 id；旧链路为 null，V2 证据装配会填写。 */
    val generationId: String? = null,
    val replyProof: KnowledgeCitationReplyProof? = null,
) {
    companion object {
        const val SOURCE_KNOWLEDGE = "knowledge"
        const val SOURCE_MESSAGE = "message"
        const val SOURCE_WEB = "web"
    }
}

@Serializable
data class KnowledgeCitationReplyProof(
    val sessionId: String,
    val messageId: String,
    val answerHash: String,
    val toolCallId: String,
)
