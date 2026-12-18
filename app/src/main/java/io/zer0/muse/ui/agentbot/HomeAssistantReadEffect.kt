package io.zer0.muse.ui.agentbot

import android.view.ViewTreeObserver
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.zer0.common.resultOf
import io.zer0.muse.data.agentbot.AgentBotUiState
import io.zer0.muse.data.session.SessionRepository
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import java.util.concurrent.atomic.AtomicReference
import org.koin.compose.koinInject

@Composable
internal fun HomeAssistantReadEffect(
    enabled: Boolean,
    assistantId: String,
    assistantCreatedAt: Long?,
    sessionId: String,
    restartSequence: Long,
    generation: Long,
    transcript: List<AgentBotUiState.PublishedMessage>,
    list: LazyListState,
    scopeIsCurrent: () -> Boolean,
) {
    val currentOwner by rememberUpdatedState(HomeAssistantReadOwner(assistantId, assistantCreatedAt, sessionId, restartSequence, generation))
    val currentVisibility by rememberUpdatedState(enabled)
    val owner = HomeAssistantReadOwner(assistantId, assistantCreatedAt, sessionId, restartSequence, generation)
    if (!enabled || assistantCreatedAt == null || sessionId.isBlank()) return
    val view = LocalView.current
    val focused = remember(view) { mutableStateOf(view.hasWindowFocus()) }
    val visible = remember(view, owner) { AtomicReference<VisibleHomeAssistantMessage?>(null) }
    DisposableEffect(view, visible) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (!hasFocus) visible.set(null)
            focused.value = hasFocus
        }
        observer.addOnWindowFocusChangeListener(listener)
        focused.value = view.hasWindowFocus()
        onDispose {
            visible.set(null)
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
            else view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
        }
    }
    val messages = remember(transcript) { transcript.associateBy { it.messageId } }
    val repository: SessionRepository = koinInject()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentScope by rememberUpdatedState(scopeIsCurrent)
    LaunchedEffect(repository, owner, messages, list, lifecycle, view) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // 只有主线程读取窗口和列表。事务线程只查本次操作及已发布的可见记录。
            snapshotFlow {
                if (!currentVisibility || currentOwner != owner || !focused.value || !currentScope()) return@snapshotFlow null
                list.visibleAgentMessageKeys().mapNotNull(messages::get).maxByOrNull { it.seq }
                    ?.let { VisibleHomeAssistantMessage(it.messageId, it.seq) }
            }.collectLatest { displayed ->
                visible.set(displayed)
                if (displayed == null || !view.hasWindowFocus() || !currentScope()) return@collectLatest
                val operation = currentCoroutineContext()
                val stillVisible = { operation.isActive && visible.get() === displayed }
                resultOf {
                    repository.markHomeAssistantRead(
                        assistantId, sessionId, displayed.id, displayed.sequence, restartSequence, generation, assistantCreatedAt, stillVisible,
                    )
                }.onError { _, error ->
                    io.zer0.common.Logger.w("HomeAssistantRead", "无法保存助手会话的已读位置", error)
                }
            }
        }
    }
}

private data class VisibleHomeAssistantMessage(val id: String, val sequence: Long)
private data class HomeAssistantReadOwner(
    val assistantId: String, val createdAt: Long?, val sessionId: String, val restartSequence: Long, val generation: Long,
)
