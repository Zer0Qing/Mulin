package io.zer0.muse.ui.chat

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.annotation.MainThread
import io.zer0.ai.ChatService
import io.zer0.ai.core.ChatRequestMode
import io.zer0.ai.core.ChatStreamEvent
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.ProviderException
import io.zer0.ai.core.ReasoningLevel
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppDispatchers
import io.zer0.common.Logger
import io.zer0.common.ProcessWriteGate
import io.zer0.muse.R
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.transformer.stripThinkTags
import io.zer0.muse.util.ErrorMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import kotlin.uuid.Uuid

/**
 * 消息翻译：把一条消息翻成目标语言，译文挂到源消息的 `translations` 上。
 *
 * 从 [ChatViewModel] 切出——这块逻辑自成闭环：读写 `isTranslating` 状态、
 * 驱动一次独立的流式请求、把结果写回源消息并落库。它与聊天主流程只共享
 * "当前会话 id" 和 "消息列表"两个读取点。
 */
internal class ChatTranslationCoordinator(
    private val host: Host,
) {
    /** 宿主提供的最小接口——只暴露翻译真正需要的东西。 */
    interface Host {
        val state: MutableStateFlow<ChatUiState>
        val messages: StateFlow<List<UIMessage>>
        val scope: CoroutineScope
        val appContext: Context
        val chatService: ChatService
        val sessionRepository: SessionRepository

        fun displayedSessionId(): String?
        fun updateMessages(transform: (List<UIMessage>) -> List<UIMessage>)
        fun classifyErrorType(message: String, throwable: Throwable?): ChatErrorType

        /** 译文落盘后失效会话快照缓存，否则切走再切回会命中旧快照。 */
        fun invalidateSessionCache(sessionId: String)
    }

    // Keep ownership and UI updates on Main with stop and session changes.
    private var job: Job? = null

    @MainThread
    fun cancel() {
        val active = job ?: return
        job = null
        active.cancel()
        clearTranslating()
    }

    @MainThread
    fun translate(messageId: Uuid, targetLanguage: String, style: String) {
        val state = host.state.value
        if (state.isStreaming || state.isTranslating || state.isSwitchingSession) return
        val sessionId = host.displayedSessionId() ?: return
        val target = host.messages.value.firstOrNull { it.id == messageId } ?: return
        val sourceText = buildTranslationSourceText(target)
        if (sourceText.isBlank()) return
        val generation = ProcessWriteGate.generation

        val translation = host.scope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext[Job]
            try {
                runTranslation(sessionId, generation, target, sourceText, targetLanguage, style)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: ProviderException) {
                ensureCurrentSession(sessionId, generation)
                reportTranslationFailure(error)
            } catch (error: IllegalStateException) {
                ensureCurrentSession(sessionId, generation)
                reportStorageFailure(error)
            } catch (error: SQLiteException) {
                ensureCurrentSession(sessionId, generation)
                reportStorageFailure(error)
            } catch (error: SerializationException) {
                ensureCurrentSession(sessionId, generation)
                reportStorageFailure(error)
            } finally {
                if (job === owner) {
                    job = null
                    clearTranslating()
                }
            }
        }
        job = translation
        host.state.update {
            it.copy(isTranslating = true, translatingMessageId = messageId, errors = emptyList())
        }
        translation.start()
    }

    private fun clearTranslating() {
        host.state.update { it.copy(isTranslating = false, translatingMessageId = null) }
    }

    private suspend fun ensureCurrentSession(sessionId: String, generation: Long) {
        currentCoroutineContext().ensureActive()
        if (host.displayedSessionId() != sessionId || ProcessWriteGate.restoring ||
            ProcessWriteGate.generation != generation
        ) {
            throw CancellationException("The translation's conversation is no longer displayed")
        }
    }

    private fun reportTranslationFailure(error: Throwable) {
        Logger.e("ChatVM", "translate failed", error)
        host.state.update {
            it.copy(
                errors = listOf(
                    ChatError(
                        type = ChatErrorType.UNKNOWN,
                        message = host.appContext.getString(
                            R.string.err_chat_translate_failed,
                            error.message ?: "",
                        ),
                    ),
                ),
            )
        }
    }

    private fun reportStorageFailure(error: Throwable) {
        Logger.e("ChatVM", "translate could not save or read the source", error)
        reportStatus(R.string.common_save_failed)
    }

    private fun reportStatus(message: Int) {
        host.state.update {
            it.copy(
                errors = listOf(ChatError(type = ChatErrorType.UNKNOWN, message = host.appContext.getString(message))),
            )
        }
    }

    private class TranslationPreview(
        private val target: UIMessage,
        private val language: String,
    ) {
        private val previous = target.translations[language]
        private var shown = previous

        fun matches(message: UIMessage): Boolean =
            message.id == target.id && message.storedKey == target.storedKey &&
                message.createdAt == target.createdAt && message.seq == target.seq && message.commitSeq == target.commitSeq &&
                message.role == target.role && message.content == target.content && message.reasoning == target.reasoning &&
                message.variantGroupId == target.variantGroupId && message.variantIndex == target.variantIndex &&
                message.parentGroupId == target.parentGroupId && message.parentMessageId == target.parentMessageId

        fun show(host: Host, text: String?) {
            val expected = shown
            host.updateMessages { messages ->
                messages.map { message ->
                    val current = message.translations[language]
                    if (text == current || !matches(message) || (current != expected && current != previous)) {
                        return@map message
                    }
                    val translations = if (text == null) message.translations - language
                    else message.translations + (language to text)
                    message.copy(translations = translations)
                }
            }
            shown = text
        }

        fun restore(host: Host) = show(host, previous)
    }

    private fun visibleTranslationDelta(text: String): String {
        val clean = stripThinkTags(text).trim()
        val tagStart = clean.lastIndexOf('<')
        // A tag may span deltas. Wait for the next delta before showing a possible tag prefix.
        return if (tagStart >= 0 && "<think".startsWith(clean.substring(tagStart), ignoreCase = true)) {
            clean.substring(0, tagStart).trimEnd()
        } else {
            clean
        }
    }

    private suspend fun runTranslation(
        sessionId: String,
        generation: Long,
        target: UIMessage,
        sourceText: String,
        targetLanguage: String,
        style: String,
    ) {
        ensureCurrentSession(sessionId, generation)
        val source = host.sessionRepository.resolveTranslationSource(sessionId, target, generation)
        ensureCurrentSession(sessionId, generation)
        val preview = TranslationPreview(target, targetLanguage)
        if (source == null || host.messages.value.none(preview::matches)) {
            reportStatus(R.string.user_inbox_original_missing)
            return
        }

        val systemPrompt = io.zer0.muse.ui.translate.TranslateViewModel.buildTranslationSystemPrompt(
            targetLanguage = targetLanguage,
            sourceLanguage = io.zer0.muse.ui.translate.TranslateViewModel.SOURCE_AUTO,
            style = style,
        )
        val userContent = io.zer0.muse.ui.translate.TranslateViewModel.buildTranslationUserContent(sourceText)
        val request = listOf(
            UIMessage(role = MessageRole.SYSTEM, content = systemPrompt),
            UIMessage(role = MessageRole.USER, content = userContent),
        )
        val sb = StringBuilder()
        var failure: Pair<String, ChatErrorType>? = null
        var completed = false
        flow {
            emitAll(
                host.chatService.streamChat(
                    messages = request,
                    reasoningLevel = ReasoningLevel.OFF,
                    mode = ChatRequestMode.UTILITY,
                    utilityPurpose = io.zer0.ai.core.UtilityPurpose.TRANSLATE,
                ),
            )
        }.flowOn(AppDispatchers.io).collect { ev ->
            ensureCurrentSession(sessionId, generation)
            when (ev) {
                is ChatStreamEvent.ContentDelta -> {
                    if (failure == null) {
                        sb.append(ev.delta)
                        val partial = visibleTranslationDelta(sb.toString())
                        if (partial.isNotEmpty()) preview.show(host, partial)
                    }
                }
                is ChatStreamEvent.Error -> failure = ev.message to host.classifyErrorType(ev.message, ev.throwable)
                is ChatStreamEvent.StreamInterrupted -> failure = ev.message to ChatErrorType.NETWORK
                is ChatStreamEvent.Done -> completed = true
                else -> Unit
            }
        }

        ensureCurrentSession(sessionId, generation)
        val resolved = failure ?: if (!completed) {
            host.appContext.getString(R.string.err_chat_stream_broken) to ChatErrorType.NETWORK
        } else {
            null
        }
        if (resolved != null) {
            host.state.update {
                it.copy(
                    errors = listOf(
                        ChatError(
                            type = resolved.second,
                            message = ErrorMessages.resolve(host.appContext, resolved.first),
                        ),
                    ),
                )
            }
            return
        }

        val translated = stripThinkTags(sb.toString()).trim()
        if (translated.isEmpty()) {
            preview.restore(host)
            host.state.update {
                it.copy(
                    errors = listOf(
                        ChatError(
                            type = ChatErrorType.UNKNOWN,
                            message = host.appContext.getString(R.string.err_chat_translate_empty),
                        ),
                    ),
                )
            }
            return
        }

        if (host.messages.value.none(preview::matches)) return
        ensureCurrentSession(sessionId, generation)
        if (!host.sessionRepository.saveMessageTranslation(source, targetLanguage, translated)) {
            ensureCurrentSession(sessionId, generation)
            preview.restore(host)
            reportStatus(R.string.user_inbox_original_missing)
            return
        }
        host.invalidateSessionCache(sessionId)
        ensureCurrentSession(sessionId, generation)
        preview.show(host, translated)
    }
}
