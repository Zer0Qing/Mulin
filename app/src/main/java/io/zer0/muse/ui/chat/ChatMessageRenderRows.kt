package io.zer0.muse.ui.chat

import io.zer0.ai.core.UIMessage
import io.zer0.muse.data.ChatPreferences
import io.zer0.muse.ui.chat.render.ChatRenderChunk
import io.zer0.muse.ui.chat.render.ChatRenderChunks
import io.zer0.muse.ui.chat.render.ChatRenderRole

enum class ChatMessageRenderRowKind {
    Complete,
    Header,
    Body,
    Footer,
}

data class ChatMessageRenderRow(
    val key: String,
    val message: UIMessage?,
    val chunk: ChatRenderChunk?,
    val kind: ChatMessageRenderRowKind = ChatMessageRenderRowKind.Complete,
    val isFirstChunk: Boolean = false,
    val ownsInteraction: Boolean = true,
    val rendersMessageBody: Boolean = true,
    val continuationSourceStart: Int = 0,
    val messageIndex: Int = 0,
    val messageRowCount: Int = 1,
) {
    init {
        require(message != null || chunk != null) { "a render row must contain a message or chunk" }
    }
}

object ChatMessageRenderRows {
    fun needsFooterDecision(message: UIMessage, isStreaming: Boolean, hasRichContent: Boolean, displayBody: String? = null): Boolean = !isStreaming &&
        !hasRichContent &&
        message.role == io.zer0.ai.core.MessageRole.ASSISTANT &&
        (displayBody ?: message.content).length > ChatRenderChunks.maxChunkCharacters

    /**
     * 决定「这条消息要不要留页脚」所需的全部事实。
     *
     * 以前这 9 个参数是一个个传的：调用方看不出哪些属于这条消息、哪些属于全局设置，
     * 而判定逻辑也因为参数太多没法单独测。收成一处之后，「页脚由什么决定」第一次
     * 成为一个能单独说清、单独构造的对象。
     */
    data class FooterFacts(
        val message: UIMessage,
        val isStreaming: Boolean,
        val isTranslating: Boolean,
        val isLastAssistant: Boolean,
        val chatPreferences: ChatPreferences,
        val showsModelName: Boolean,
        val showsTokenStats: Boolean,
        val branchCount: Int,
        val canContinue: Boolean,
    )

    fun hasRenderableFooter(facts: FooterFacts): Boolean {
        if (facts.isStreaming || facts.isTranslating) return false
        if (facts.message.role != io.zer0.ai.core.MessageRole.ASSISTANT) return false
        // 只要有一块别的信息要显示（模型名 / token 统计 / 多个分支 / 可继续），页脚就得存在
        if (facts.showsModelName || facts.showsTokenStats || facts.branchCount > 1 || facts.canContinue) {
            return true
        }
        return facts.chatPreferences.quickActionsForMessage(
            role = facts.message.role,
            hasText = facts.message.content.isNotEmpty(),
            hasReasoning = !facts.message.reasoning.isNullOrBlank(),
            canRegenerate = facts.isLastAssistant,
            canSelect = true,
            canSaveChecklist = facts.message.content.isNotBlank(),
        ).isNotEmpty()
    }

    /**
     * 「这条消息除正文之外还带着什么」的判定项：任一项成立，就不能把它拆成
     * header / body / footer 三段 —— 拆了之后交互外壳与页脚的归属会错位
     * （表现为按钮跑到中间、引用块丢失、工具卡片位置不对）。
     *
     * 为什么写成清单而不是原来那一串 19 个字段判定（外加 `hasRichContent`）的 `&&`：
     * 以后给 [UIMessage] 新增一种部件（投票、表单…）时，在这里补一行，
     * 比在一条长链里找位置插入更不容易漏；而**漏掉的表现是那条消息渲染错位，
     * 不会编译失败** —— 正是最难发现的那类。
     */
    private val partsBeyondBody: List<(UIMessage) -> Boolean> = listOf(
        { it.callReceipt != null },
        { !it.quotedContent.isNullOrBlank() },
        { it.imageUrls.isNotEmpty() },
        { it.imageBase64List.isNotEmpty() },
        { !it.videoFileUri.isNullOrBlank() },
        { !it.voiceUri.isNullOrBlank() },
        { it.attachments.isNotEmpty() },
        { it.artifactIds.isNotEmpty() },
        { it.toolCallInfo != null },
        { !it.toolCalls.isNullOrEmpty() },
        { it.translations.isNotEmpty() },
        { !it.reasoning.isNullOrBlank() },
        { !it.mood.isNullOrBlank() },
        { !it.reflection.isNullOrBlank() },
        { it.citationUrls.isNotEmpty() },
        { !it.moodSkin.isNullOrBlank() },
        { it.ragCitations.isNotEmpty() },
        { it.variantGroupId != null },
        { it.parentGroupId != null },
        { it.reaction != null },
    )

    fun project(
        message: UIMessage,
        isStreaming: Boolean,
        hasRichContent: Boolean,
        messageIndex: Int = 0,
        isLastMessage: Boolean = false,
        allowSplitting: Boolean = true,
        hasRenderableFooter: Boolean = true,
        displayBody: String? = null,
    ): List<ChatMessageRenderRow> {
        val messageId = message.id.toString()
        val ownsInteractionShell =
            !hasRichContent && partsBeyondBody.none { carriesExtra -> carriesExtra(message) }
        val chunks =
            ChatRenderChunks.project(
                messageId = messageId,
                content = displayBody ?: message.content,
                role = if (message.role == io.zer0.ai.core.MessageRole.USER) {
                    ChatRenderRole.User
                } else {
                    ChatRenderRole.Assistant
                },
                isStreaming = isStreaming,
                hasRichContent = !ownsInteractionShell,
            )
        if (
            !allowSplitting ||
            !hasRenderableFooter ||
            chunks.size == 1 ||
            message.role != io.zer0.ai.core.MessageRole.ASSISTANT
        ) {
            return listOf(
                ChatMessageRenderRow(
                    key = "$messageId:message",
                    message = message,
                    chunk = null,
                    kind = ChatMessageRenderRowKind.Complete,
                    rendersMessageBody = true,
                    messageIndex = messageIndex,
                    messageRowCount = 1,
                ),
            )
        }
        if (isStreaming && isLastMessage) {
            return listOf(ChatMessageRenderRow("$messageId:message", message, null))
        }
        return buildList {
            val messageRowCount = chunks.size + 2
            add(
                ChatMessageRenderRow(
                    key = "$messageId:header",
                    message = message,
                    chunk = null,
                    kind = ChatMessageRenderRowKind.Header,
                    isFirstChunk = true,
                    ownsInteraction = false,
                    rendersMessageBody = false,
                    messageIndex = messageIndex,
                    messageRowCount = messageRowCount,
                ),
            )
            chunks.forEachIndexed { index, chunk ->
                add(
                    ChatMessageRenderRow(
                        key = chunk.key,
                        message = message,
                        chunk = chunk,
                        kind = ChatMessageRenderRowKind.Body,
                        isFirstChunk = index == 0,
                        ownsInteraction = false,
                        rendersMessageBody = true,
                        continuationSourceStart = chunk.sourceStart,
                        messageIndex = messageIndex,
                        messageRowCount = messageRowCount,
                    ),
                )
            }
            add(
                ChatMessageRenderRow(
                    key = "$messageId:footer",
                    message = message,
                    chunk = null,
                    kind = ChatMessageRenderRowKind.Footer,
                    isFirstChunk = false,
                    ownsInteraction = true,
                    rendersMessageBody = false,
                    messageIndex = messageIndex,
                    messageRowCount = messageRowCount,
                ),
            )
        }
    }
}
