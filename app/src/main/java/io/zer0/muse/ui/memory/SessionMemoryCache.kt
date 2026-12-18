package io.zer0.muse.ui.memory

import io.zer0.ai.core.CallReceipt
import io.zer0.ai.core.DelegationCallReceipt
import io.zer0.ai.core.RagCitation
import io.zer0.ai.core.ToolCallInfo
import io.zer0.ai.core.ToolProcessEvidence
import io.zer0.ai.core.UIMessage
import io.zer0.common.Logger
import io.zer0.muse.data.session.MessageHistoryPage
import io.zer0.muse.ui.chat.ChatViewModel
import java.util.LinkedHashMap

/**
 * 会话消息内存 LRU 缓存。
 *
 * 背景:v1.93 把 [ChatViewModel] 改为 Koin single 单例后,会话消息列表永不释放,
 * 长时间使用会累积较高内存占用。本缓存以 LRU(最近最少使用)策略保留最近 N 个会话
 * 的消息内存副本,超出上限后自动驱逐最久未访问的会话,被驱逐的会话再次切换进入时
 * 从 DB 重新加载。
 *
 * 设计要点:
 * - 基于 [LinkedHashMap](accessOrder = true) 实现访问序 LRU:
 *   每次 [get]/[put] 命中的条目会被移到链表尾部,链表头部即为最久未访问的条目(eldest)。
 * - 通过 [Synchronized] 保证线程安全:消息列表在流式输出、切页、加载更多等多线程
 *   并发场景下会被读写,必须加锁。
 * - 条数上限([maxSizeProvider],支持设置热更新)之外叠加一层保守的估算字节预算
 *   ([maxBytesProvider]):长正文、工具结果与图片 base64 会放大单条会话的占用,
 *   只按条数限制仍可能让热点缓存过大。估算只做低成本遍历(见 [estimateBytes]),
 *   不复制、不解码、不读取磁盘;预算只决定哪些内存副本留在缓存里。
 * - 单条自身就超出字节预算时不入缓存,也不驱逐其他条目(超大单条不挤掉其余缓存);
 *   若该键原本有缓存条目,旧条目会被移除并触发一次回调,避免继续命中过期快照。
 * - [evictListener]:条目被驱逐时回调,默认记录 [Logger.d] 便于调试与性能追踪。
 *
 * 淘汰回调语义:
 * - 回调只在条目**真正从缓存移除**时同步触发一次,参数为该条目的 sessionId 与消息列表。
 * - 触发来源:条数超限、字节预算超限、调低上限后 [trimToSize]、覆盖已有键时新值超预算。
 * - 不触发:命中读取 [get]、覆盖已有键且新值可入缓存、显式 [remove]/[pruneAbsent]/[clear]、
 *   全新键因单条超预算被跳过(该条目从未进入缓存)。
 * - 回调在缓存锁内执行,实现内不要做耗时操作;JVM synchronized 可重入,但应避免再调本类的同步方法。
 *
 * 数据安全性:缓存的是会话消息列表的内存快照(引用),流式输出已同步落库
 * (见 [ChatViewModel] 内 sessionRepository.appendMessage/upsertMessage 调用),
 * 因此即便缓存条目被驱逐或失效,数据也不会丢失,只是下次进入时多一次 DB 查询。
 * 淘汰只丢弃内存副本,不触碰数据库或任何磁盘资料。
 *
 * 注:存储的是 [List] 引用而非拷贝,依赖 [ChatViewModel] 内对 messages 的
 * "复制即更新"模式(每次修改都通过 _state.update { it.copy(messages = ...) } 产生新列表),
 * 不会就地修改已缓存的列表,因此引用共享是安全的。
 */
class SessionMemoryCache(
    /**
     * 估算字节预算提供者 — 每次驱逐判断时实时读取,默认 [MAX_CACHE_BYTES]。
     *
     * 放在构造参数末位之前的 [maxSizeProvider] 仍是尾随 lambda 绑定的目标:
     * `SessionMemoryCache { limit }` 仍表示条数上限。
     */
    private val maxBytesProvider: () -> Long = { MAX_CACHE_BYTES },
    /**
     * v2.x: 缓存上限提供者 — 每次驱逐判断时实时读取(支持设置热更新,
     * 入口见聊天设置→高级"会话缓存上限"),默认 [MAX_CACHE_SIZE]。
     */
    private val maxSizeProvider: () -> Int = { MAX_CACHE_SIZE },
) {
    companion object {
        /**
         * 默认 LRU 缓存上限(保留最近 5 个会话的消息内存副本)。
         *
         * v2.x: 已接入设置热更新 — 用户可在 聊天设置→高级 调整(3/5/8/12),
         * 上限经 [io.zer0.muse.data.SettingsRepository.sessionCacheSizeFlow] 实时读取;
         * 本常量仅作为默认值/兜底。
         */
        const val MAX_CACHE_SIZE = 5

        /**
         * 默认估算字节预算:16 MiB。
         *
         * 取保守值:纯文本会话(几十到几百 KB/会话)远低于该预算,条数上限先起作用;
         * 携带多张图片 base64 或超长工具结果的会话会先触达预算被淘汰,下一次进入时回退 DB 加载。
         */
        const val MAX_CACHE_BYTES = 16L * 1024 * 1024

        private const val TAG = "SessionCache"

        // 估算用的固定开销,取保守偏大值:对象头、字段槽与集合/数组头的粗略上界。
        private const val ENTRY_OVERHEAD = 64L
        private const val MESSAGE_OVERHEAD = 320L
        private const val NESTED_OVERHEAD = 48L
        private const val STRING_OVERHEAD = 40L

        /**
         * 保守估算一页会话快照在堆上的占用(字节)。
         *
         * 口径:字符串按 UTF-16 每字符 2 字节 + 固定对象头;图片 base64 与图片 URL
         * 同样按字符串长度估算,不做 base64 解码,也不读取任何文件;
         * 嵌套结构(工具调用、引用、附件、通话回执、译文)按主要字符串累加。
         * 结果单调不减:内容越多估算越大,只用于淘汰决策,不代表精确堆占用。
         */
        internal fun estimateBytes(page: MessageHistoryPage): Long {
            var total = ENTRY_OVERHEAD + page.older?.messageId.estimatedBytes()
            page.messages.forEach { total += estimateMessageBytes(it) }
            return total
        }

        private fun String?.estimatedBytes(): Long =
            if (this == null) 0L else STRING_OVERHEAD + 2L * length

        private fun Map<String, String>.estimatedBytes(): Long =
            entries.sumOf { it.key.estimatedBytes() + it.value.estimatedBytes() }

        private fun estimateMessageBytes(message: UIMessage): Long {
            var total = MESSAGE_OVERHEAD
            total += message.content.estimatedBytes()
            total += message.reasoning.estimatedBytes()
            total += message.thinkingSignature.estimatedBytes()
            total += message.thinkingEncryptedContent.estimatedBytes()
            total += message.modelId.estimatedBytes()
            total += message.voiceUri.estimatedBytes()
            total += message.videoFileUri.estimatedBytes()
            total += message.videoMimeType.estimatedBytes()
            total += message.toolCallId.estimatedBytes()
            total += message.favoriteTag.estimatedBytes()
            total += message.moodSkin.estimatedBytes()
            total += message.mood.estimatedBytes()
            total += message.reflection.estimatedBytes()
            total += message.quotedContent.estimatedBytes()
            total += message.reaction.estimatedBytes()
            total += message.variantGroupId.estimatedBytes()
            total += message.parentGroupId.estimatedBytes()
            total += message.parentMessageId.estimatedBytes()
            total += message.reasoningReceiptJson.estimatedBytes()
            total += message.translationSourceId.estimatedBytes()
            total += message.replyToMessageId.estimatedBytes()
            total += message.imageUrls.sumOf { it.estimatedBytes() }
            total += message.citationUrls.sumOf { it.estimatedBytes() }
            total += message.imageBase64List.sumOf { it.estimatedBytes() }
            total += message.artifactIds.sumOf { it.estimatedBytes() }
            total += message.translations.estimatedBytes()
            message.toolCalls?.forEach { call ->
                total += NESTED_OVERHEAD + call.id.estimatedBytes() +
                    call.name.estimatedBytes() + call.arguments.estimatedBytes()
            }
            message.ragCitations.forEach { total += estimateCitationBytes(it) }
            message.attachments.forEach { attachment ->
                total += NESTED_OVERHEAD + attachment.id.estimatedBytes() +
                    attachment.name.estimatedBytes() + attachment.mimeType.estimatedBytes() +
                    attachment.extractedText.estimatedBytes() + attachment.workspacePath.estimatedBytes()
            }
            message.userBubbles.forEach { bubble ->
                total += NESTED_OVERHEAD + bubble.content.estimatedBytes() +
                    bubble.replyToMessageId.estimatedBytes()
            }
            message.toolCallInfo?.let { total += estimateToolCallInfoBytes(it) }
            message.callReceipt?.let { total += estimateCallReceiptBytes(it) }
            message.reasoningOrigin?.let { origin ->
                total += NESTED_OVERHEAD + origin.providerId.estimatedBytes() +
                    origin.wireModelId.estimatedBytes()
            }
            return total
        }

        private fun estimateCitationBytes(citation: RagCitation): Long {
            var total = NESTED_OVERHEAD + citation.docId.estimatedBytes() +
                citation.docTitle.estimatedBytes() + citation.chunkId.estimatedBytes() +
                citation.snippet.estimatedBytes() + citation.matchType.estimatedBytes() +
                citation.sourceType.estimatedBytes() + citation.messageId.estimatedBytes() +
                citation.revisionId.estimatedBytes() + citation.locator.estimatedBytes() +
                citation.generationId.estimatedBytes()
            citation.replyProof?.let { proof ->
                total += NESTED_OVERHEAD + proof.sessionId.estimatedBytes() +
                    proof.messageId.estimatedBytes() + proof.answerHash.estimatedBytes() +
                    proof.toolCallId.estimatedBytes()
            }
            return total
        }

        private fun estimateToolCallInfoBytes(info: ToolCallInfo): Long {
            var total = NESTED_OVERHEAD + info.toolName.estimatedBytes() +
                info.arguments.estimatedBytes() + info.result.estimatedBytes()
            info.delegationReceipt?.let { total += estimateDelegationBytes(it) }
            info.delegationMembers.forEach { total += estimateDelegationBytes(it) }
            info.processEvidence?.let { total += estimateProcessEvidenceBytes(it) }
            return total
        }

        private fun estimateDelegationBytes(receipt: DelegationCallReceipt): Long {
            var total = NESTED_OVERHEAD + receipt.assistantId.estimatedBytes() +
                receipt.assistantName.estimatedBytes() + receipt.task.estimatedBytes() +
                receipt.expectedModel.estimatedBytes() + receipt.result.estimatedBytes() +
                receipt.error.estimatedBytes() + receipt.expectedProviderId.estimatedBytes() +
                receipt.retryNodeId.estimatedBytes()
            receipt.actualRequest?.let { request ->
                total += NESTED_OVERHEAD + request.providerId.estimatedBytes() +
                    request.modelId.estimatedBytes() + request.reasoningParameters.estimatedBytes()
            }
            return total
        }

        private fun estimateProcessEvidenceBytes(evidence: ToolProcessEvidence): Long =
            NESTED_OVERHEAD + evidence.callId.estimatedBytes() + evidence.status.estimatedBytes() +
                evidence.reasoning.estimatedBytes()

        private fun estimateCallReceiptBytes(receipt: CallReceipt): Long {
            var total = NESTED_OVERHEAD + receipt.summary.estimatedBytes()
            receipt.turns.forEach { total += NESTED_OVERHEAD + it.text.estimatedBytes() }
            receipt.outputs.forEach { output ->
                total += NESTED_OVERHEAD + output.id.estimatedBytes() + output.title.estimatedBytes() +
                    output.items.sumOf { it.estimatedBytes() }
            }
            return total
        }
    }

    private data class Entry(val page: MessageHistoryPage, val bytes: Long)

    private val cache = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var cachedBytes = 0L

    private fun evictEntry(id: String, entry: Entry) {
        cache.remove(id)
        cachedBytes -= entry.bytes
        evictListener?.invoke(id, entry.page.messages)
    }

    // 调低上限或覆盖旧键时，单次插入驱逐不足以释放所有超额条目。
    @Synchronized
    internal fun trimToSize() {
        val limit = maxSizeProvider().coerceAtLeast(1)
        val budget = maxBytesProvider().coerceAtLeast(0L)
        while (cache.isNotEmpty() && (cache.size > limit || cachedBytes > budget)) {
            val (id, entry) = cache.entries.first()
            evictEntry(id, entry)
        }
    }

    var evictListener: ((sessionId: String, messages: List<UIMessage>) -> Unit)? = null

    init {
        // 默认驱逐监听器:记录被驱逐会话的 id 与消息数,便于调试内存治理效果。
        evictListener = { sessionId, messages ->
            Logger.d(TAG, "LRU 驱逐会话: id=$sessionId, 消息数=${messages.size}, 驱逐后缓存大小=${cache.size}")
        }
    }

    /**
     * 写入或更新会话消息快照。
     *
     * 已存在则刷新值并提升为最近访问;新条目若导致超出条数上限或字节预算则驱逐最久未访问的条目。
     * 单条估算字节本身超过预算时不入缓存:新键直接跳过(不影响其余条目),已有键则移除旧条目并回调一次。
     */
    @Synchronized
    internal fun put(sessionId: String, page: MessageHistoryPage) {
        val bytes = estimateBytes(page)
        val budget = maxBytesProvider().coerceAtLeast(0L)
        val previous = cache.remove(sessionId)
        if (previous != null) cachedBytes -= previous.bytes
        if (bytes > budget) {
            // 超大单条不挤掉其余缓存;旧快照被替换成不可缓存的新值时按淘汰回调一次。
            if (previous != null) evictListener?.invoke(sessionId, previous.page.messages)
            return
        }
        cache[sessionId] = Entry(page, bytes)
        cachedBytes += bytes
        trimToSize()
    }

    /**
     * 读取会话消息快照。命中则提升为最近访问(LRU 语义),未命中返回 null。
     */
    @Synchronized
    internal fun get(sessionId: String): MessageHistoryPage? = cache[sessionId]?.page

    /**
     * 判断是否缓存了指定会话。
     *
     * 注意:[containsKey] 不会改变访问序(不提升为最近访问),仅作存在性判断。
     */
    @Synchronized
    fun contains(sessionId: String): Boolean = cache.containsKey(sessionId)

    /**
     * 移除指定会话的缓存条目(会话被删除/归档时调用)。显式移除不触发淘汰回调。
     */
    @Synchronized
    fun remove(sessionId: String) {
        cache.remove(sessionId)?.let { cachedBytes -= it.bytes }
    }

    /**
     * 丢弃"已经不存在的会话"的缓存条目，返回丢掉了几个。显式清理不触发淘汰回调。
     *
     * 这是给会话列表订阅处用的**自我纠正**：删除会话的路径不止一条
     * （单条删除、「清除全部聊天」、恢复备份覆盖、外部导入清理…），
     * 只靠每条调用方都记得 `remove(id)` 就一定会有人漏 ——
     * 漏掉的那份消息副本会一直赖在 LRU 里，而本类存在的目的正是
     * 防"持有已删除会话的消息副本（内存泄漏与脏读）"。
     */
    @Synchronized
    fun pruneAbsent(existingSessionIds: Collection<String>): Int {
        val live = existingSessionIds.toSet()
        // 先把要删的挑出来再删：cache 是 accessOrder 的 LinkedHashMap，
        // 边遍历 keys 边 remove 会 ConcurrentModificationException
        val stale = cache.keys.filterNot { it in live }
        stale.forEach { id -> cache.remove(id)?.let { cachedBytes -= it.bytes } }
        return stale.size
    }

    /**
     * 清空全部缓存条目。不触发淘汰回调。
     */
    @Synchronized
    fun clear() {
        cache.clear()
        cachedBytes = 0L
    }

    /**
     * 当前缓存条目数(调试/监控用)。
     */
    @Synchronized
    fun size(): Int = cache.size

    /**
     * 当前缓存条目的估算字节合计(调试/监控/测试用)。
     */
    @Synchronized
    fun byteSize(): Long = cachedBytes
}
