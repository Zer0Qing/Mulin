package io.zer0.muse.ui.chat

import io.zer0.ai.core.AttachmentRef
import io.zer0.ai.core.Model
import io.zer0.ai.core.ProviderConfig
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UserBubblePart
import io.zer0.common.ProcessWriteGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlin.uuid.Uuid

/**
 * v5: 消息发送队列请求 — 串行化处理,防止快速连续发送导致竞态。
 *
 * 乐观更新回滚用:enqueueSend 创建的 user/assistant 消息 id;P0 修复携带完整 userMessage
 * (含原始 id + createdAt),消费端直接复用落盘,避免 consumer 重新 new UIMessage 导致
 * createdAt 取到消费时刻(晚于 assistantMsg.createdAt),切页重载后排序错乱。
 */
/** 发送失败时用于恢复输入框的草稿快照；不进入消息内容。 */
internal data class ComposerDraftSnapshot(
    val input: String,
    val images: List<String>,
    val documents: List<PendingDocument>,
    val replyingTo: UIMessage?,
    val replyQuoteOverride: String?,
    val branchId: String? = null,
) {
    fun toDraft(): ChatInputDraft = ChatInputDraft.capture(input, documents, replyingTo, replyQuoteOverride)
        .copy(documents = documents.map { it.copy(uri = null) }, branchId = branchId)
        .withRevision()
}

@Serializable
internal data class ChatOutboxPayload(
    val attachments: List<AttachmentRef> = emptyList(),
    val composer: ChatInputDraft? = null,
    val route: SubmittedChatRoute? = null,
    val delegation: io.zer0.muse.tools.ExplicitDelegation? = null,
    val parentMessageId: String? = null,
    val userBubbles: List<UserBubblePart> = emptyList(),
)

@Serializable
internal data class SubmittedChatRoute(
    val providerId: String,
    val modelId: String,
    val taskRouted: Boolean,
    val version: Int = 1,
    val parameters: SubmittedChatParameters? = null,
) {
    fun resolve(providers: List<ProviderConfig>): Pair<Model, ProviderConfig>? {
        if (version != 1) return null
        val provider = providers.firstOrNull { it.id == providerId && it.canSubmitChat() } ?: return null
        val model = resolveRequestedModelBinding(listOf(provider), providerId, modelId).model
            ?.takeIf { it.providerId == providerId && it.supportsTextChat() } ?: return null
        return model to provider
    }
}

@Serializable
internal data class SubmittedChatParameters(
    val temperature: Float,
    val topP: Float?,
    val maxTokens: Int?,
    val reasoningLevel: ReasoningLevel,
    val reasoningSource: io.zer0.muse.data.ReasoningSource = io.zer0.muse.data.ReasoningSource.DEFAULT,
)

internal data class SendRequest(
    val sessionId: String,
    val userMessage: UIMessage,
    val assistantMessageId: Uuid,
    // v1.0.15: outbox 记录 id(持久化发送队列,进程被杀后恢复用)
    val outboxId: String,
    /** 入队前的持久化结果；新发送请求必须先落 outbox 再允许消费端启动生成。 */
    val outboxReady: kotlinx.coroutines.Deferred<Boolean>? = null,
    /** 当前请求的自动任务路由;不写入会话永久模型覆盖,避免路由结果粘住后续消息。 */
    val taskRouteSelection: io.zer0.muse.data.SettingsRepository.TaskRouteSelection? = null,
    val submittedRoute: SubmittedChatRoute? = null,
    /** 入队前输入框内容，发送失败且用户未开始新输入时恢复。 */
    val composerDraft: ComposerDraftSnapshot? = null,
    val queuedMessages: List<PendingMessage> = emptyList(),
    val delegation: io.zer0.muse.tools.ExplicitDelegation? = null,
    val storageGeneration: Long = ProcessWriteGate.generation,
    val control: SendControl = SendControl(),
)

/** Owned by the chat dispatcher from acceptance through generation cleanup. */
internal class SendControl {
    var stopped: Boolean = false
        private set
    var routing: Job? = null
    // A focus change waits for an accepted ordinary send to hand off to its application job.
    val handoff = CompletableDeferred<Unit>()
    var generationStarted = false
    val settled = CompletableDeferred<Boolean>()

    fun stop() {
        stopped = true
        routing?.cancel()
    }
}

/**
 * v1.x: 生成/发送管线的共享可变状态容器。
 *
 * 承载 sendChannel(发送队列)、outbox 恢复去重集、代际序号/令牌、工具媒体登记、
 * Agent 建会话重入标志。ChatViewModel 通过 getter/setter 委托到本容器,保持既有
 * 引用不变,为把 send/launchStream/消费循环整块迁入 ChatGenerationController 铺路。
 */
internal class ChatGenerationState {
    // 限制容量为 8,防止含 base64 图片的请求无界堆积导致 OOM
    val sendChannel = Channel<SendRequest>(capacity = 8)

    // 流式状态可能先于请求收尾结束，队列按钮和发送闸门必须读同一份会话占用状态。
    private val outboxOwners = MutableStateFlow<Map<String, SendRequest>>(emptyMap())
    val activeOutboxRequests get() = outboxOwners.value
    val busyOutboxSessions = outboxOwners.map { it.keys }.distinctUntilChanged()

    fun claimOutbox(request: SendRequest): Boolean {
        val previous = outboxOwners.getAndUpdate { owners ->
            if (request.sessionId in owners) owners else owners + (request.sessionId to request)
        }
        return request.sessionId !in previous
    }

    fun releaseOutbox(request: SendRequest) {
        outboxOwners.update { owners ->
            if (owners[request.sessionId] === request) owners - request.sessionId else owners
        }
    }

    val unsettledStoppedOutboxIds: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    // exec* 工具执行(图片生成可达数十秒)期间若用户发送新消息/切会话,旧工具结果会写进
    // 错误消息(跨会话媒体污染);exec* 入口捕获当前令牌,写媒体前校验令牌未变。
    // L-3: 递增+读取需要原子性。此前是非原子 var(仅 @Volatile 保证可见性),未来重构一旦
    // 引入并发递增就会丢更新;改用 AtomicLong 让 compareAndIncrement 语义明确。
    private val toolGenerationTokenCounter = java.util.concurrent.atomic.AtomicLong(0L)

    var toolGenerationToken: Long
        get() = toolGenerationTokenCounter.get()
        set(value) {
            toolGenerationTokenCounter.set(value)
        }

    /** 原子递增并返回新令牌,供 exec* 代际切换使用。 */
    fun nextToolGenerationToken(): Long = toolGenerationTokenCounter.incrementAndGet()

    // B-24: 流式生成序号 — 每次 launchStream 自增并写入 StreamRunState.generationSerial,
    // 收尾/错误路径清零 isStreaming 前校验"自己仍是最新生成"。
    @Volatile
    var streamGenerationSerial: Long = 0L

    // 全局默认与会话覆盖分开保存；聊天页切换只改当前 session 的覆盖，不反写全局设置。
    @Volatile
    var globalSelectedModelId: String? = null

    @Volatile
    var globalActiveProviderId: String? = null

    @Volatile
    var sessionModelOverrides: Map<String, String> = emptyMap()

    @Volatile
    var sessionProviderOverrides: Map<String, String> = emptyMap()

    // 本代生成中已附加媒体的工具轮消息 id(并发安全),runToolLoop 收尾兜底落盘。
    val toolMediaMessages: MutableSet<Uuid> =
        java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())

    // v1.135: 当前工具调用轮次对应的助手消息 id,供 exec* 媒体工具更新消息媒体字段。
    @Volatile
    var toolAssistantId: Uuid? = null

    // 审计修复 (S-01): toolAssistantId 对应的生成会话 id,与 toolAssistantId 同生命周期。
    @Volatile
    var activeToolSessionId: String? = null

    // v1.79 (M-CV8): 防止 Agent 模式创建会话重入
    @Volatile
    var isCreatingAgentSession: Boolean = false
}
