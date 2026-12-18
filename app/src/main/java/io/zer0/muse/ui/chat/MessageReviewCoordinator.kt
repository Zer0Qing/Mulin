package io.zer0.muse.ui.chat

import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.ai.core.UtilityPurpose
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.data.SettingsRepository
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.review.MESSAGE_REVIEW_ERROR_CANCELLED
import io.zer0.muse.data.review.MESSAGE_REVIEW_ERROR_REQUEST_FAILED
import io.zer0.muse.data.review.MESSAGE_REVIEW_ERROR_SOURCE_CHANGED
import io.zer0.muse.data.review.MESSAGE_REVIEW_ERROR_SPACE_CHANGED
import io.zer0.muse.data.review.MessageReviewExtractor
import io.zer0.muse.data.review.MessageReviewHandoff
import io.zer0.muse.data.review.MessageReviewParser
import io.zer0.muse.data.review.MessageReviewPrompt
import io.zer0.muse.data.review.MessageReviewRecord
import io.zer0.muse.data.review.MessageReviewStatus
import io.zer0.muse.data.review.MessageReviewStore
import io.zer0.muse.data.review.ReviewProviderScope
import io.zer0.muse.data.review.resolveReviewAssistantModel
import io.zer0.muse.data.review.resolveReviewSourceProvider
import io.zer0.muse.data.review.reviewProviderScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

internal enum class MessageReviewProblem {
    IN_FLIGHT,
    SOURCE_CHANGED,
    SPACE_CHANGED,
    TARGET_UNAVAILABLE,
    HANDOFF_UNAVAILABLE,
    SELF_REVIEW,
    CROSS_PROVIDER_UNCONFIRMED,
    MODEL_FAILED,
    STORE_FAILED,
    CANCELLED,
}

/** 当前可见分支与已保存的工具结果快照，用于提取最小交接内容。 */
internal data class MessageReviewSubject(
    val source: ChatMessageHandoffSource,
    val branchMessages: List<UIMessage>,
    val persistedTools: List<UIMessage>,
)

internal data class MessageReviewDraft(
    val source: ChatMessageHandoffSource,
    val spaceId: String,
    val generation: Long,
    val targetAssistantId: String,
    val targetAssistantName: String,
    val scope: ReviewProviderScope,
    val handoff: MessageReviewHandoff,
)

internal sealed interface MessageReviewPrepare {
    data class Ready(val draft: MessageReviewDraft) : MessageReviewPrepare
    data class Unavailable(val problem: MessageReviewProblem) : MessageReviewPrepare
}

internal sealed interface MessageReviewSubmit {
    data class Completed(val record: MessageReviewRecord) : MessageReviewSubmit
    data class Failed(val problem: MessageReviewProblem, val record: MessageReviewRecord? = null) :
        MessageReviewSubmit
}

/**
 * “请另一位复核”的一次性协调器。
 *
 * - 准备阶段只做校验、提取和模型解析，不发任何网络请求；
 * - 提交前再次核对当前空间、来源消息版本、交接摘要与目标模型；
 * - 跨供应商必须由调用方传入显式确认；
 * - 复核调用不传任何工具定义（tools = null），请求只包含最小交接内容。
 */
internal class MessageReviewCoordinator(
    private val settings: SettingsRepository,
    private val assistants: AssistantRepository,
    private val chatService: io.zer0.ai.ChatService,
    private val store: MessageReviewStore,
    private val loadSubject: suspend (ChatMessageHandoffSource) -> MessageReviewSubject?,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
) {
    private val inFlight = Mutex()

    suspend fun prepare(source: ChatMessageHandoffSource, targetAssistantId: String): MessageReviewPrepare {
        if (targetAssistantId.isBlank() || targetAssistantId == source.sourceAssistantId) {
            return MessageReviewPrepare.Unavailable(MessageReviewProblem.SELF_REVIEW)
        }
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != source.generation) {
            return MessageReviewPrepare.Unavailable(MessageReviewProblem.SOURCE_CHANGED)
        }
        val spaceBefore = settings.currentSpaceIdFlow.first()
        val subject = loadSubject(source)
            ?: return MessageReviewPrepare.Unavailable(MessageReviewProblem.SOURCE_CHANGED)
        val handoff = MessageReviewExtractor.extract(
            messages = subject.branchMessages,
            sourceMessageId = source.sourceMessage.id.toString(),
            persistedToolResults = subject.persistedTools,
        ) ?: return MessageReviewPrepare.Unavailable(MessageReviewProblem.HANDOFF_UNAVAILABLE)
        val target = assistants.getById(targetAssistantId)?.takeIf { it.enabled }
            ?: return MessageReviewPrepare.Unavailable(MessageReviewProblem.TARGET_UNAVAILABLE)
        if (target.id == source.sourceAssistantId) {
            return MessageReviewPrepare.Unavailable(MessageReviewProblem.SELF_REVIEW)
        }
        val resolved = resolveReviewAssistantModel(settings, target)
            ?: return MessageReviewPrepare.Unavailable(MessageReviewProblem.TARGET_UNAVAILABLE)
        val sourceProvider = resolveReviewSourceProvider(settings, assistants.getById(source.sourceAssistantId))
        if (settings.currentSpaceIdFlow.first() != spaceBefore) {
            return MessageReviewPrepare.Unavailable(MessageReviewProblem.SPACE_CHANGED)
        }
        if (ProcessWriteGate.restoring || ProcessWriteGate.generation != source.generation) {
            return MessageReviewPrepare.Unavailable(MessageReviewProblem.SOURCE_CHANGED)
        }
        val scope = reviewProviderScope(sourceProvider, resolved.provider, resolved.model)
        return MessageReviewPrepare.Ready(
            MessageReviewDraft(
                source = source,
                spaceId = spaceBefore,
                generation = source.generation,
                targetAssistantId = target.id,
                targetAssistantName = target.name.ifBlank { target.id },
                scope = scope,
                handoff = handoff,
            ),
        )
    }

    suspend fun submit(draft: MessageReviewDraft, crossProviderAcknowledged: Boolean): MessageReviewSubmit {
        if (!inFlight.tryLock()) return MessageReviewSubmit.Failed(MessageReviewProblem.IN_FLIGHT)
        try {
            if (draft.scope.crossProvider && !crossProviderAcknowledged) {
                return MessageReviewSubmit.Failed(MessageReviewProblem.CROSS_PROVIDER_UNCONFIRMED)
            }
            if (ProcessWriteGate.restoring || ProcessWriteGate.generation != draft.generation) {
                return MessageReviewSubmit.Failed(MessageReviewProblem.SOURCE_CHANGED)
            }
            if (settings.currentSpaceIdFlow.first() != draft.spaceId) {
                return MessageReviewSubmit.Failed(MessageReviewProblem.SPACE_CHANGED)
            }
            val fresh = loadSubject(draft.source)
                ?: return MessageReviewSubmit.Failed(MessageReviewProblem.SOURCE_CHANGED)
            if (fresh.source.sourceSessionId != draft.source.sourceSessionId ||
                fresh.source.sourceMessageId != draft.source.sourceMessageId ||
                fresh.source.sourceVersion != draft.source.sourceVersion ||
                fresh.source.sourceAssistantId != draft.source.sourceAssistantId ||
                fresh.source.generation != draft.source.generation ||
                fresh.source.generation != draft.generation
            ) {
                return MessageReviewSubmit.Failed(MessageReviewProblem.SOURCE_CHANGED)
            }
            val freshHandoff = MessageReviewExtractor.extract(
                messages = fresh.branchMessages,
                sourceMessageId = draft.source.sourceMessage.id.toString(),
                persistedToolResults = fresh.persistedTools,
            ) ?: return MessageReviewSubmit.Failed(MessageReviewProblem.HANDOFF_UNAVAILABLE)
            if (freshHandoff.digest != draft.handoff.digest) {
                return MessageReviewSubmit.Failed(MessageReviewProblem.SOURCE_CHANGED)
            }
            if (settings.currentSpaceIdFlow.first() != draft.spaceId) {
                return MessageReviewSubmit.Failed(MessageReviewProblem.SPACE_CHANGED)
            }
            val target = assistants.getById(draft.targetAssistantId)
                ?.takeIf { it.enabled && it.id != fresh.source.sourceAssistantId }
                ?: return MessageReviewSubmit.Failed(MessageReviewProblem.TARGET_UNAVAILABLE)
            val resolved = resolveReviewAssistantModel(settings, target)
                ?: return MessageReviewSubmit.Failed(MessageReviewProblem.TARGET_UNAVAILABLE)
            val sourceProvider = resolveReviewSourceProvider(settings, assistants.getById(fresh.source.sourceAssistantId))
            val currentScope = reviewProviderScope(sourceProvider, resolved.provider, resolved.model)
            if (currentScope.targetProviderId != draft.scope.targetProviderId ||
                currentScope.targetProviderHost != draft.scope.targetProviderHost ||
                currentScope.targetDestinationDigest != draft.scope.targetDestinationDigest ||
                currentScope.targetModelId != draft.scope.targetModelId ||
                currentScope.crossProvider != draft.scope.crossProvider
            ) {
                return MessageReviewSubmit.Failed(MessageReviewProblem.TARGET_UNAVAILABLE)
            }
            val running = MessageReviewRecord(
                id = newId(),
                spaceId = draft.spaceId,
                sessionId = fresh.source.sourceSessionId,
                sourceMessageId = fresh.source.sourceMessageId,
                sourceDisplayId = fresh.source.sourceMessage.id.toString(),
                sourceSeq = fresh.source.sourceSeq,
                sourceVersion = fresh.source.sourceVersion,
                sourceAssistantId = fresh.source.sourceAssistantId,
                targetAssistantId = target.id,
                targetAssistantName = target.name.ifBlank { target.id },
                sourceProviderName = currentScope.sourceProviderName,
                targetProviderName = currentScope.targetProviderName,
                targetProviderHost = currentScope.targetProviderHost,
                targetModelId = currentScope.targetModelId,
                targetModelName = currentScope.targetModelName,
                crossProvider = currentScope.crossProvider,
                handoff = freshHandoff,
                status = MessageReviewStatus.RUNNING,
                createdAt = now(),
                generation = draft.generation,
            )
            if (!store.save(running)) return MessageReviewSubmit.Failed(MessageReviewProblem.STORE_FAILED)

            val requestMessages = listOf(
                UIMessage(role = MessageRole.SYSTEM, content = MessageReviewPrompt.SYSTEM_PROMPT),
                UIMessage(role = MessageRole.USER, content = MessageReviewPrompt.userPrompt(freshHandoff)),
            )
            val raw = try {
                chatService.completeText(
                    messages = requestMessages,
                    model = resolved.model,
                    providerConfig = resolved.provider,
                    temperature = 0.2f,
                    maxTokens = 1200,
                    tools = null,
                    toolChoice = null,
                    nativeWebSearch = false,
                    reasoningLevel = ReasoningLevel.OFF,
                    mode = ChatRequestMode.UTILITY,
                    utilityPurpose = UtilityPurpose.UNCLASSIFIED,
                    singleAttempt = true,
                ).text
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    store.save(
                        running.copy(
                            status = MessageReviewStatus.FAILED,
                            error = MESSAGE_REVIEW_ERROR_CANCELLED,
                            completedAt = now(),
                        ),
                    )
                }
                throw cancelled
            } catch (error: Exception) {
                Logger.w("MessageReview", "Review request failed: ${error.javaClass.simpleName}")
                val failed = running.copy(
                    status = MessageReviewStatus.FAILED,
                    error = MESSAGE_REVIEW_ERROR_REQUEST_FAILED,
                    completedAt = now(),
                )
                store.save(failed)
                return MessageReviewSubmit.Failed(MessageReviewProblem.MODEL_FAILED, failed)
            }

            if (settings.currentSpaceIdFlow.first() != draft.spaceId) {
                val stale = running.copy(
                    status = MessageReviewStatus.FAILED,
                    error = MESSAGE_REVIEW_ERROR_SPACE_CHANGED,
                    completedAt = now(),
                )
                store.save(stale)
                return MessageReviewSubmit.Failed(MessageReviewProblem.SPACE_CHANGED, stale)
            }
            val after = if (!ProcessWriteGate.restoring && ProcessWriteGate.generation == draft.generation) {
                loadSubject(draft.source)
            } else {
                null
            }
            val afterHandoff = after?.let { subject ->
                MessageReviewExtractor.extract(
                    messages = subject.branchMessages,
                    sourceMessageId = draft.source.sourceMessage.id.toString(),
                    persistedToolResults = subject.persistedTools,
                )
            }
            if (after == null ||
                after.source.sourceMessageId != draft.source.sourceMessageId ||
                after.source.sourceVersion != draft.source.sourceVersion ||
                after.source.sourceAssistantId != draft.source.sourceAssistantId ||
                after.source.generation != draft.generation ||
                afterHandoff?.digest != freshHandoff.digest
            ) {
                val stale = running.copy(
                    status = MessageReviewStatus.FAILED,
                    error = MESSAGE_REVIEW_ERROR_SOURCE_CHANGED,
                    completedAt = now(),
                )
                store.save(stale)
                return MessageReviewSubmit.Failed(MessageReviewProblem.SOURCE_CHANGED, stale)
            }
            val done = running.copy(
                status = MessageReviewStatus.DONE,
                result = MessageReviewParser.parse(raw, freshHandoff),
                completedAt = now(),
            )
            if (!store.save(done)) {
                store.save(
                    running.copy(
                        status = MessageReviewStatus.FAILED,
                        error = MESSAGE_REVIEW_ERROR_REQUEST_FAILED,
                        completedAt = now(),
                    ),
                )
                return MessageReviewSubmit.Failed(MessageReviewProblem.STORE_FAILED)
            }
            return MessageReviewSubmit.Completed(done)
        } finally {
            inFlight.unlock()
        }
    }
}
