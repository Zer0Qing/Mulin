package io.zer0.muse.ui.chat

import io.zer0.muse.data.session.SessionEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update

internal class ConversationListObserver {
    private val attempts = MutableStateFlow(0L)

    fun retry() {
        attempts.update { it + 1 }
    }

    suspend fun collect(
        sessions: () -> Flow<List<SessionEntity>>,
        onLoading: () -> Unit,
        onNext: suspend (List<SessionEntity>) -> Unit,
        onError: (Throwable) -> Unit,
    ) {
        attempts.collectLatest {
            onLoading()
            try {
                sessions().collect { rows -> onNext(rows) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onError(failure)
            }
        }
    }
}
