package io.zer0.muse.ui.chat

import android.content.Context
import io.zer0.common.Logger
import io.zer0.common.resultOf
import io.zer0.muse.R
import io.zer0.muse.data.assistant.AssistantRepository
import io.zer0.muse.data.session.FolderRepository
import io.zer0.muse.data.session.SearchResult
import io.zer0.muse.data.session.SessionRepository
import io.zer0.muse.ui.common.feedback.MuseToast
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * v1.105 阶段 2: 从 ChatViewModel 抽离的杂项 Coordinator。
 *
 * 管理以下聊天相关操作:
 *  - 文件夹分组 CRUD(createFolder / renameFolder / deleteFolder / toggleFolderExpanded / moveSessionToFolder / togglePinned)
 *  - 搜索(updateSearchQuery / search / clearSearch)
 *
 * 这些方法不调用 ChatViewModel 的核心流式方法(detachStreaming / launchStream / refreshContextInfo),
 * 只读写 state + 调 repository,适合统一委托。
 */
class ChatMiscCoordinator(
    private val accessor: ChatStateAccessor,
    private val sessionRepository: SessionRepository,
    private val folderRepository: FolderRepository,
    private val assistantRepository: AssistantRepository,
    private val appContext: Context,
) {

    private val tag = "ChatVM"

    /**
     * 当前在跑的搜索任务。
     *
     * 搜索由输入框每次变化触发，而 FTS 查询在超大消息表上可能跑很久。
     * 不取消上一次就会堆积：新查询排在旧查询后面，界面一直停在「正在搜索」，
     * 而且旧结果晚到还会覆盖新关键词的结果。这里始终只保留最后一次。
     */
    private var searchJob: kotlinx.coroutines.Job? = null
    private var messageSearchJob: kotlinx.coroutines.Job? = null
    private var locationHighlightJob: kotlinx.coroutines.Job? = null

    /**
     * 搜索看门狗时长。
     *
     * `withTimeoutOrNull` 只在挂起点生效：Room/SQLite 的阻塞查询（典型场景是首次启动的
     * 全量 FTS 重建）跑在 IO 线程上时根本不看取消信号，超时形同虚设。
     * 到点后强制收掉加载态并给出提示，用户至少知道发生了什么，而不是盯着“正在搜索…”不动。
     */
    private val searchWatchdogMs = 8000L

    // ── 文件夹分组 CRUD ──────────────────────────────────────────────────

    /** 新建文件夹。 */
    suspend fun createFolder(name: String): Boolean = writeFolder("Could not create conversation folder") {
        folderRepository.createFolder(name)
    }

    /** 重命名文件夹。 */
    suspend fun renameFolder(id: String, name: String): Boolean = writeFolder("Could not rename conversation folder") {
        folderRepository.renameFolder(id, name)
    }

    suspend fun moveFolder(id: String, parentId: String?): Boolean = writeFolder("Could not move conversation folder") {
        folderRepository.moveFolder(id, parentId)
        MuseToast.show(appContext.getString(R.string.chat_list_move_completed))
    }

    /** 删除文件夹后，会话移到未分组，子文件夹上移一级。 */
    suspend fun deleteFolder(id: String): Boolean = writeFolder("Could not delete conversation folder") {
        folderRepository.deleteFolder(id)
    }

    /** 切换文件夹展开/折叠状态。 */
    fun toggleFolderExpanded(id: String, expanded: Boolean) {
        accessor.coroutineScope.launch {
            resultOf { folderRepository.setExpanded(id, expanded) }
        }
    }

    /** 移动会话到文件夹(folderId=null = 移到未分组)。 */
    suspend fun moveSessionToFolder(sessionId: String, sourceFolderId: String, destinationFolderId: String?): Boolean =
        writeFolder("Could not move conversation") {
            folderRepository.moveSessionToFolder(sessionId, destinationFolderId, expectedFolderId = sourceFolderId)
            MuseToast.show(appContext.getString(R.string.chat_list_move_completed))
        }

    private suspend fun writeFolder(failure: String, write: suspend () -> Unit): Boolean {
        return resultOf { write() }
            .onError { _, cause -> Logger.w(tag, failure, cause) }
            .isSuccess
    }

    // ── 搜索 ─────────────────────────────────────────────────────────────

    /** 关键词变化后，旧结果不能继续作为新查询的入口。 */
    fun updateSearchQuery(query: String) {
        if (accessor.snapshot.searchQuery != query) resetSearch(query)
    }

    /** 执行搜索。空查询忽略。 */
    fun search(): kotlinx.coroutines.Job? {
        val query = accessor.snapshot.searchQuery.trim()
        if (query.isEmpty()) return null
        searchJob?.cancel()
        accessor.update { it.copy(isSearching = true, searchError = null) }
        searchJob = accessor.coroutineScope.launch {
            val watchdog = launch {
                delay(searchWatchdogMs)
                accessor.update { st ->
                    // 结果已经回来就不再插手，避免把成功结果刷成超时。
                    if (!st.isSearching) {
                        st
                    } else {
                        st.copy(
                            isSearching = false,
                            searchError = appContext.getString(
                                R.string.err_chat_request_failed,
                                appContext.getString(R.string.search_timeout_hint),
                            ),
                        )
                    }
                }
            }
            var failed = false
            var detail: String? = null
            val results = try {
                kotlinx.coroutines.withTimeoutOrNull(5000L) {
                    sessionRepository.searchMessages(query)
                } ?: emptyList<SearchResult>().also {
                    failed = true
                    detail = appContext.getString(R.string.search_timeout_hint)
                }
            } catch (t: Throwable) {
                // 被更新的搜索取代是正常流程，不能当成失败展示。
                if (t is kotlinx.coroutines.CancellationException) throw t
                Logger.w(tag, "Search failed: ${t.message}")
                failed = true
                detail = t.message ?: appContext.getString(R.string.err_chat_unknown)
                emptyList()
            }
            watchdog.cancel()
            coroutineContext.ensureActive()
            accessor.update {
                it.copy(
                    searchResults = results,
                    isSearching = false,
                    searchError = if (failed) {
                        appContext.getString(R.string.err_chat_request_failed, detail ?: appContext.getString(R.string.err_chat_unknown))
                    } else {
                        null
                    },
                )
            }
        }
        return searchJob
    }

    /** 清空搜索状态。 */
    fun clearSearch() = resetSearch("")

    private fun resetSearch(query: String) {
        // 清空时同时取消在跑的查询：否则它晚到的结果会把已经清空的搜索框又填满结果。
        searchJob?.cancel()
        messageSearchJob?.cancel()
        accessor.update {
            it.copy(
                searchQuery = query,
                searchResults = emptyList(),
                isSearching = false,
                // v2.x: 同步清空消息内容搜索结果(切回会话 Tab 时也清空,避免残留)
                messageResults = emptyList(),
                isSearchingMessages = false,
                messageSearchError = null,
                searchError = null,
            )
        }
    }

    // ── v2.x: 消息内容搜索(Tab=1) ──────────────────────────────────────

    /** v2.x: 切换搜索页 Tab(0=会话, 1=消息内容)。 */
    fun switchSearchTab(tab: Int) {
        accessor.update { it.copy(searchTab = tab) }
    }

    /**
     * v2.x: 执行消息内容搜索(FTS4 + snippet,失败回退 LIKE)。
     *
     * 与 [search] 区别:走 [SessionRepository.searchMessageContentFlow](直接返回 snippet 片段),
     * 结果存入 [ChatUiState.messageResults],供 SearchScreen Tab=1 展示。
     * 空查询清空结果。
     */
    fun searchMessageContent(): kotlinx.coroutines.Job? {
        val query = accessor.snapshot.searchQuery.trim()
        if (query.isEmpty()) {
            accessor.update { it.copy(messageResults = emptyList(), isSearchingMessages = false, messageSearchError = null) }
            return null
        }
        accessor.update { it.copy(isSearchingMessages = true, messageSearchError = null) }
        messageSearchJob?.cancel()
        messageSearchJob = accessor.coroutineScope.launch {
            val watchdog = launch {
                delay(searchWatchdogMs)
                accessor.update { st ->
                    if (!st.isSearchingMessages) {
                        st
                    } else {
                        st.copy(
                            isSearchingMessages = false,
                            messageSearchError = appContext.getString(
                                R.string.err_chat_request_failed,
                                appContext.getString(R.string.search_timeout_hint),
                            ),
                        )
                    }
                }
            }
            var failed = false
            var detail: String? = null
            val results = try {
                kotlinx.coroutines.withTimeoutOrNull(5000L) {
                    sessionRepository.searchMessageContentFlow(query).first()
                } ?: emptyList<SearchResult>().also {
                    failed = true
                    detail = appContext.getString(R.string.search_timeout_hint)
                }
            } catch (t: Throwable) {
                // v1.x: 协程取消(跳转/退出搜索页)必须重抛,不显示为搜索失败
                if (t is kotlinx.coroutines.CancellationException) throw t
                Logger.w(tag, "Message content search failed: ${t.message}")
                failed = true
                detail = t.message ?: appContext.getString(R.string.err_chat_unknown)
                emptyList()
            }
            watchdog.cancel()
            coroutineContext.ensureActive()
            accessor.update {
                it.copy(
                    messageResults = results,
                    isSearchingMessages = false,
                    messageSearchError = if (failed) {
                        appContext.getString(R.string.err_chat_request_failed, detail ?: appContext.getString(R.string.err_chat_unknown))
                    } else {
                        null
                    },
                )
            }
        }
        return messageSearchJob
    }

    fun setTargetMessage(messageId: String?, query: String?) {
        locationHighlightJob?.cancel()
        accessor.update {
            it.copy(
                targetMessageId = messageId,
                searchHighlightQuery = query,
                highlightedMessageId = null,
            )
        }
    }

    fun consumeTargetMessage() {
        if (accessor.snapshot.targetMessageId == null) return
        accessor.update { it.copy(targetMessageId = null, highlightedMessageId = it.targetMessageId) }
        // The expiry survives navigation so returning cannot scroll to the consumed target again.
        locationHighlightJob = accessor.coroutineScope.launch {
            delay(2500L)
            clearHighlightedMessage()
        }
    }

    fun clearHighlightedMessage() {
        accessor.update {
            it.copy(
                highlightedMessageId = null,
                searchHighlightQuery = null,
            )
        }
    }
}
