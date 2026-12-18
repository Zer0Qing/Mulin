package io.zer0.muse.computenode

import kotlinx.serialization.Serializable

/**
 * 多设备协作任务板协议（与 compute-node/collaboration-room.mjs 对应）。
 *
 * 所有写操作都由设备私钥签名成 envelope 发给已配对电脑；电脑是房间状态的唯一权威，
 * 通过单调递增的 revision 让重连设备从上次版本继续。房间只保存显式任务，
 * 不承载聊天、文件或成果包。
 */
internal const val COLLABORATION_ROOM_PROTOCOL = 1
internal const val COLLABORATION_ROOM_SIGNATURE_PREFIX = "muse-collaboration-room-v1\n"
internal val COLLABORATION_ROOM_UUID = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")

internal object CollaborationRoomProtocol {
    fun isRoomId(value: String): Boolean = COLLABORATION_ROOM_UUID.matches(value)
    fun isTaskId(value: String): Boolean = COLLABORATION_ROOM_UUID.matches(value)
}

@Serializable
internal data class CollaborationRoomEnvelope(val payload: String, val key: String, val signature: String)

@Serializable
internal data class CollaborationRoomCreateRequest(
    val protocol: Int = COLLABORATION_ROOM_PROTOCOL,
    val opId: String,
    val issuedAt: Long,
    val type: String = "create_room",
    val title: String,
    val deviceName: String = "",
)

@Serializable
internal data class CollaborationRoomOpRequest(
    val protocol: Int = COLLABORATION_ROOM_PROTOCOL,
    val opId: String,
    val issuedAt: Long,
    val type: String,
    val taskId: String? = null,
    val title: String? = null,
    val note: String? = null,
    val dependsOn: List<String>? = null,
    val progress: String? = null,
    val reason: String? = null,
    val result: String? = null,
    val baseRevision: Int? = null,
    val deviceName: String? = null,
)

@Serializable
internal data class CollaborationRoomTaskResult(
    val resultId: String = "",
    val by: String = "",
    val result: String = "",
    val at: Long = 0L,
)

@Serializable
internal data class CollaborationRoomTask(
    val taskId: String,
    val title: String = "",
    val note: String = "",
    val status: String = "open",
    val owner: String? = null,
    val ownerName: String = "",
    val progress: String = "",
    val waitReason: String? = null,
    val dependsOn: List<String> = emptyList(),
    val result: String? = null,
    val resultBy: String? = null,
    val resultAt: Long? = null,
    val alternateResults: List<CollaborationRoomTaskResult> = emptyList(),
    val conflict: Boolean = false,
    val createdBy: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
    val revision: Int = 0,
)

@Serializable
internal data class CollaborationRoomMember(
    val fingerprint: String = "",
    val name: String = "",
    val joinedAt: Long = 0L,
    val lastSeenAt: Long = 0L,
)

@Serializable
internal data class CollaborationRoom(
    val protocol: Int = COLLABORATION_ROOM_PROTOCOL,
    val roomId: String,
    val title: String = "",
    val createdAt: Long = 0L,
    val createdBy: String = "",
    val revision: Int = 0,
    val paused: Boolean = false,
    val pausedBy: String? = null,
    val members: List<CollaborationRoomMember> = emptyList(),
    val tasks: List<CollaborationRoomTask> = emptyList(),
    val openCount: Int = 0,
    val doneCount: Int = 0,
)

@Serializable
internal data class CollaborationRoomSummary(
    val roomId: String,
    val title: String = "",
    val revision: Int = 0,
    val paused: Boolean = false,
    val taskCount: Int = 0,
    val openCount: Int = 0,
    val doneCount: Int = 0,
    val memberCount: Int = 0,
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

@Serializable
internal data class CollaborationRoomList(val ok: Boolean = false, val rooms: List<CollaborationRoomSummary> = emptyList())

@Serializable
internal data class CollaborationRoomChange(
    val seq: Int = 0,
    val at: Long = 0L,
    val actor: String = "",
    val type: String = "",
    val taskId: String? = null,
)

@Serializable
internal data class CollaborationRoomReply(
    val ok: Boolean = false,
    val room: CollaborationRoom? = null,
    val revision: Int = 0,
    val reset: Boolean = false,
    val duplicate: Boolean = false,
    val taskId: String? = null,
    val conflict: Boolean = false,
    val changes: List<CollaborationRoomChange> = emptyList(),
)

/** 用 Bot Live 已授权的设备密钥签房间 envelope，复用同一信任链与白名单。 */
internal fun collaborationRoomEnvelope(payload: String): CollaborationRoomEnvelope =
    BotLiveNodeIdentity.signCollaborationRoom(payload)
