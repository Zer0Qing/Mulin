package io.zer0.muse.computenode

import io.zer0.common.Logger
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/** 一次任务操作的表单内容；未填写的字段保持 null，由电脑按操作类型校验。 */
internal data class CollaborationRoomDraft(
    val title: String? = null,
    val note: String? = null,
    val dependsOn: List<String>? = null,
    val progress: String? = null,
    val reason: String? = null,
    val result: String? = null,
)

/**
 * 协作任务板界面状态。
 *
 * 房间数据始终来自已配对电脑的回复；[room] 为空表示当前在房间列表。
 * [issue] 是稳定的问题标记，由界面映射到本地化文案，不直接展示英文错误码。
 */
internal data class CollaborationRoomUiState(
    val loading: Boolean = false,
    val busy: Boolean = false,
    val rooms: List<CollaborationRoomSummary> = emptyList(),
    val room: CollaborationRoom? = null,
    val issue: String? = null,
    val issueDetail: String = "",
    val notice: String? = null,
    val pendingCount: Int = 0,
)

/**
 * 协作任务板控制器。
 *
 * 每个操作先带唯一 opId 落盘为待确认操作，再发给电脑；网络中断时保留 opId，
 * 重连后原样重放到电脑（由电脑按 opId 去重），避免重复创建任务或重复完成。
 * 打开房间时带上本机缓存的 revision，电脑返回该版本以来的变更记录。
 */
internal class CollaborationRoomController(
    private val node: RemoteComputeNodeEntity,
    private val client: MuseNodeClient,
    private val deviceName: String,
    private val cache: CollaborationRoomCache,
    private val sign: (String) -> CollaborationRoomEnvelope = BotLiveNodeIdentity::signCollaborationRoom,
    private val fingerprint: () -> String = BotLiveNodeIdentity::fingerprint,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
    // 锁屏或房间被撤销时拦住待发操作：不发、不丢，解锁后仍可按原 opId 重放。
    private val canSend: () -> Boolean = { true },
) {
    private val _state = MutableStateFlow(CollaborationRoomUiState())
    val state: StateFlow<CollaborationRoomUiState> = _state.asStateFlow()
    private val gate = Mutex()

    suspend fun myFingerprint(): String = withContext(Dispatchers.IO) { fingerprint() }

    suspend fun refreshRooms() = gate.withLock {
        _state.update { it.copy(loading = true, issue = null) }
        try {
            if (!canSend()) {
                _state.update { it.copy(issue = "locked") }
                return@withLock
            }
            replayPendingLocked()
            val rooms = client.collaborationRooms(node)
            _state.update { it.copy(rooms = rooms) }
            val open = _state.value.room
            if (open != null && rooms.none { it.roomId == open.roomId }) revokeRoomLocked(open.roomId)
            refreshOpenRoomLocked()
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            report(failure)
        } finally {
            _state.update { it.copy(loading = false, pendingCount = cache.pendingOps().size) }
        }
    }

    suspend fun openRoom(roomId: String) = gate.withLock {
        if (!CollaborationRoomProtocol.isRoomId(roomId)) return@withLock
        val cached = cache.loadRoom(roomId)
        _state.update { it.copy(room = cached, issue = null, notice = null, busy = true) }
        try {
            if (!canSend()) {
                _state.update { it.copy(issue = "locked") }
                return@withLock
            }
            replayPendingLocked()
            val reply = client.collaborationRoom(node, roomId, cached?.revision)
            val room = reply.room ?: error("collaboration room reply is incomplete")
            applyRoomLocked(room, if (cached != null && reply.reset) "reset" else null)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            if (failure is MuseNodeException && isRoomRevoked(failure)) revokeRoomLocked(roomId) else report(failure)
        } finally {
            _state.update { it.copy(busy = false, pendingCount = cache.pendingOps().size) }
        }
    }

    /** 重连后从上次版本继续：先送出未确认操作，再按 revision 拉取增量。 */
    suspend fun reconnect() = gate.withLock {
        val current = _state.value.room ?: return@withLock
        if (!canSend()) {
            _state.update { it.copy(issue = "locked") }
            return@withLock
        }
        _state.update { it.copy(issue = null) }
        try {
            replayPendingLocked()
            val reply = client.collaborationRoom(node, current.roomId, current.revision)
            val room = reply.room ?: error("collaboration room reply is incomplete")
            applyRoomLocked(room, if (reply.reset) "reset" else null)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            if (failure is MuseNodeException && isRoomRevoked(failure)) revokeRoomLocked(current.roomId) else report(failure)
        } finally {
            _state.update { it.copy(pendingCount = cache.pendingOps().size) }
        }
    }

    fun closeRoom() {
        _state.update { it.copy(room = null, notice = null, issue = null, issueDetail = "") }
    }

    suspend fun createRoom(title: String) = gate.withLock {
        if (_state.value.busy) return@withLock
        val request = cache.pendingCreate() ?: CollaborationRoomCreateRequest(
            opId = newId(),
            issuedAt = now(),
            title = title.trim().take(160),
            deviceName = deviceName.take(40),
        )
        _state.update { it.copy(busy = true, issue = null, notice = null) }
        try {
            withContext(Dispatchers.IO) { cache.savePendingCreate(request) }
            val reply = client.collaborationCreateRoom(node, request, sign)
            cache.clearPendingCreate()
            val room = reply.room ?: error("collaboration room create reply is incomplete")
            cache.saveRoom(room)
            _state.update { it.copy(room = room, notice = if (reply.duplicate) "duplicate" else null) }
            _state.update { it.copy(rooms = client.collaborationRooms(node)) }
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            if (!report(failure)) cache.clearPendingCreate()
        } finally {
            _state.update { it.copy(busy = false, pendingCount = cache.pendingOps().size) }
        }
    }

    suspend fun submit(type: String, task: CollaborationRoomTask? = null, draft: CollaborationRoomDraft = CollaborationRoomDraft()) =
        gate.withLock {
            val room = _state.value.room ?: return@withLock
            val request = CollaborationRoomOpRequest(
                opId = newId(),
                issuedAt = now(),
                type = type,
                taskId = task?.taskId,
                title = draft.title,
                note = draft.note,
                dependsOn = draft.dependsOn,
                progress = draft.progress,
                reason = draft.reason,
                result = draft.result,
                // Completion is allowed on a stale revision so the other device's result is kept.
                baseRevision = if (type == "complete") null else task?.revision,
                deviceName = deviceName.take(40),
            )
            if (!canSend()) {
                _state.update { it.copy(issue = "locked") }
                return@withLock
            }
            sendLocked(room, request)
        }

    private suspend fun sendLocked(room: CollaborationRoom, request: CollaborationRoomOpRequest) {
        _state.update { it.copy(busy = true, issue = null, notice = null) }
        try {
            withContext(Dispatchers.IO) { cache.savePendingOp(CollaborationRoomPendingOp(room.roomId, request)) }
            val reply = client.collaborationRoomOp(node, room.roomId, request, sign)
            cache.removePendingOp(request.opId)
            applyRoomLocked(reply.room ?: room, noticeFor(reply))
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            if (failure is MuseNodeException && isRoomRevoked(failure)) {
                revokeRoomLocked(room.roomId)
            } else if (!report(failure)) {
                cache.removePendingOp(request.opId)
                refreshAfterRejectionLocked(room.roomId)
            }
        } finally {
            _state.update { it.copy(busy = false, pendingCount = cache.pendingOps().size) }
        }
    }

    private suspend fun replayPendingLocked() {
        cache.pendingCreate()?.let { request ->
            try {
                val reply = client.collaborationCreateRoom(node, request, sign)
                cache.clearPendingCreate()
                reply.room?.let { room ->
                    cache.saveRoom(room)
                    if (_state.value.room?.roomId == room.roomId) applyRoomLocked(room)
                }
            } catch (failure: MuseNodeException) {
                if (isRetryable(failure)) throw failure
                cache.clearPendingCreate()
                report(failure)
            }
        }
        for (pending in cache.pendingOps()) {
            try {
                val reply = client.collaborationRoomOp(node, pending.roomId, pending.request, sign)
                cache.removePendingOp(pending.request.opId)
                reply.room?.let { room ->
                    cache.saveRoom(room)
                    if (_state.value.room?.roomId == room.roomId) applyRoomLocked(room, noticeFor(reply))
                }
            } catch (failure: MuseNodeException) {
                if (isRoomRevoked(failure)) {
                    revokeRoomLocked(pending.roomId)
                    return@replayPendingLocked
                }
                if (isRetryable(failure)) throw failure
                cache.removePendingOp(pending.request.opId)
                _state.update { it.copy(issue = issueToken(failure), issueDetail = failure.message.orEmpty()) }
            }
        }
    }

    private suspend fun refreshOpenRoomLocked() {
        val current = _state.value.room ?: return
        try {
            val reply = client.collaborationRoom(node, current.roomId, current.revision)
            val room = reply.room ?: return
            applyRoomLocked(room, notice = _state.value.notice)
        } catch (failure: MuseNodeException) {
            if (!isRetryable(failure)) _state.update { it.copy(issue = issueToken(failure), issueDetail = failure.message.orEmpty()) }
        }
    }

    private suspend fun refreshAfterRejectionLocked(roomId: String) {
        val current = _state.value.room ?: return
        if (current.roomId != roomId) return
        try {
            val reply = client.collaborationRoom(node, roomId, current.revision)
            reply.room?.let { applyRoomLocked(it, notice = _state.value.notice) }
        } catch (failure: MuseNodeException) {
            if (isRetryable(failure)) _state.update { it.copy(issue = issueToken(failure), issueDetail = failure.message.orEmpty()) }
        }
    }

    /** 房间已被电脑撤销/移除：清掉该房间的待发操作并关掉房间，避免重连时继续重放。 */
    private fun revokeRoomLocked(roomId: String) {
        cache.pendingOps().filter { it.roomId == roomId }.forEach { cache.removePendingOp(it.request.opId) }
        cache.loadRoom(roomId)?.let { cache.removeRoom(roomId) }
        _state.update {
            it.copy(
                room = it.room?.takeUnless { open -> open.roomId == roomId },
                rooms = it.rooms.filterNot { summary -> summary.roomId == roomId },
                issue = "revoked",
                issueDetail = "",
                notice = null,
            )
        }
    }

    private fun isRoomRevoked(failure: MuseNodeException): Boolean =
        failure.httpStatus == 404 || failure.error == MuseNodeError.NOT_FOUND

    private fun applyRoomLocked(room: CollaborationRoom, notice: String? = null) {
        cache.saveRoom(room)
        _state.update { it.copy(room = room, notice = notice) }
    }

    private fun noticeFor(reply: CollaborationRoomReply): String? = when {
        reply.conflict -> "conflict"
        reply.duplicate -> "duplicate"
        else -> null
    }

    private fun isRetryable(failure: MuseNodeException): Boolean =
        failure.error == MuseNodeError.NETWORK ||
            failure.error == MuseNodeError.TUNNEL_UNAVAILABLE ||
            failure.httpStatus >= 500

    private fun report(failure: Exception): Boolean {
        if (failure is MuseNodeException) {
            _state.update { it.copy(issue = issueToken(failure), issueDetail = failure.message.orEmpty()) }
            return isRetryable(failure)
        }
        Logger.w(TAG, "collaboration room request failed: " + failure.javaClass.simpleName)
        _state.update { it.copy(issue = "generic", issueDetail = failure.message.orEmpty()) }
        return false
    }

    private fun issueToken(failure: MuseNodeException): String {
        if (isRetryable(failure)) return "network"
        val serverCode = failure.serverCode
        if (failure.httpStatus == 404 || failure.error == MuseNodeError.NOT_FOUND) return "protocol"
        return SERVER_CODE_ISSUES[serverCode] ?: "generic"
    }

    private companion object {
        const val TAG = "CollaborationRoom"
        val SERVER_CODE_ISSUES = mapOf(
            "COLLAB_ROOM_IDENTITY" to "identity",
            "AUTH_REQUIRED" to "identity",
            "BROWSER_ONLY_NODE" to "identity",
            "COLLAB_STALE" to "stale",
            "COLLAB_NOT_OWNER" to "owner",
            "COLLAB_DEPENDENCY" to "dependency",
            "COLLAB_UNKNOWN_TASK" to "dependency",
            "COLLAB_PAUSED" to "paused",
            "COLLAB_TASK_DONE" to "done",
            "COLLAB_TASK_CLAIMED" to "claimed",
            "COLLAB_WAITING_USER" to "waiting",
            "COLLAB_PROTOCOL" to "protocol",
            "COLLAB_INVALID" to "protocol",
            "COLLAB_METHOD" to "protocol",
        )
    }
}
