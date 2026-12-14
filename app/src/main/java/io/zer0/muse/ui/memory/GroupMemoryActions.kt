package io.zer0.muse.ui.memory

import io.zer0.common.Result
import io.zer0.common.resultOf
import io.zer0.muse.data.groupchat.GroupChatMemoryEntity
import io.zer0.muse.data.groupchat.GroupChatMemoryRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 读取和删除串行提交，避免慢查询把刚删掉的摘要重新放回列表。 */
internal class GroupMemoryActions(
    private val repository: GroupChatMemoryRepository,
    private val state: MutableStateFlow<MemoryUiState>,
) {
    private val mutex = Mutex()

    suspend fun load(toItems: suspend (List<GroupChatMemoryEntity>) -> List<GroupChatMemoryUiItem>) = mutex.withLock {
        state.update { it.copy(groupChatMemoriesLoading = true, groupChatMemoriesFailed = false) }
        try {
            resultOf { toItems(repository.getAll()) }
                .onSuccess { items -> state.update { it.copy(groupChatMemories = items) } }
                .onError { _, _ -> state.update { it.copy(groupChatMemoriesFailed = true) } }
        } finally {
            state.update { it.copy(groupChatMemoriesLoading = false) }
        }
    }

    suspend fun delete(id: String): Result<Unit> = mutex.withLock {
        repository.deleteById(id).onSuccess {
            state.update { current ->
                current.copy(groupChatMemories = current.groupChatMemories.filterNot { it.id == id })
            }
        }
    }

    suspend fun clear(): Result<Unit> = mutex.withLock {
        repository.deleteAll().onSuccess {
            state.update { it.copy(groupChatMemories = emptyList(), groupChatMemoriesFailed = false) }
        }
    }
}
