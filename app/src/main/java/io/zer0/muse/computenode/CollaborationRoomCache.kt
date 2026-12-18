package io.zer0.muse.computenode

import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import io.zer0.muse.data.computenode.RemoteComputeNodeEntity
import kotlinx.serialization.Serializable
import java.io.File

/**
 * 协作任务板在本机的轻量持久化。
 *
 * 权威状态始终在已配对电脑上；这里只保留最近一次快照（供重连时带上 after 版本号）
 * 和尚未被电脑确认的签名操作（重试时沿用同一个 opId，由电脑按 opId 去重）。
 */
@Serializable
internal data class CollaborationRoomPendingOp(val roomId: String, val request: CollaborationRoomOpRequest)

internal class CollaborationRoomCache(private val directory: File?) {

    private fun ensureDirectory(): File? {
        val dir = directory ?: return null
        if (!dir.isDirectory && !dir.mkdirs()) return null
        return dir
    }

    fun loadRoom(roomId: String): CollaborationRoom? {
        val dir = directory ?: return null
        val file = File(dir, "room-$roomId.json")
        if (!file.isFile) return null
        return try {
            AppJson.decodeFromString(CollaborationRoom.serializer(), file.readText())
        } catch (failure: Exception) {
            Logger.w(TAG, "collaboration room cache unreadable: " + failure.javaClass.simpleName)
            null
        }
    }

    fun saveRoom(room: CollaborationRoom) {
        if (!CollaborationRoomProtocol.isRoomId(room.roomId)) return
        val dir = ensureDirectory() ?: return
        val file = File(dir, "room-${room.roomId}.json")
        val temp = File(dir, "room-${room.roomId}.tmp")
        try {
            temp.writeText(AppJson.encodeToString(CollaborationRoom.serializer(), room))
            if (!temp.renameTo(file)) {
                Logger.w(TAG, "collaboration room cache rename failed")
                temp.delete()
            }
        } catch (failure: Exception) {
            Logger.w(TAG, "collaboration room cache write failed: " + failure.javaClass.simpleName)
        }
    }

    fun savePendingOp(pending: CollaborationRoomPendingOp) {
        val dir = checkNotNull(ensureDirectory())
        AtomicFileStore.writeText(
            File(dir, "op-${pending.request.opId}.json"),
            AppJson.encodeToString(CollaborationRoomPendingOp.serializer(), pending),
        )
    }

    fun pendingOps(): List<CollaborationRoomPendingOp> {
        val dir = directory ?: return emptyList()
        val files = dir.listFiles { file -> file.isFile && file.name.startsWith("op-") && file.name.endsWith(".json") }
            ?: return emptyList()
        val pending = mutableListOf<CollaborationRoomPendingOp>()
        files.sortedBy { it.lastModified() }.forEach { file ->
            try {
                pending += AppJson.decodeFromString(CollaborationRoomPendingOp.serializer(), file.readText())
            } catch (failure: Exception) {
                Logger.w(TAG, "collaboration room pending op unreadable: " + failure.javaClass.simpleName)
                file.delete()
            }
        }
        return pending
    }

    fun removeRoom(roomId: String) {
        val dir = directory ?: return
        if (!CollaborationRoomProtocol.isRoomId(roomId)) return
        val file = File(dir, "room-$roomId.json")
        if (file.exists() && !file.delete()) Logger.w(TAG, "collaboration room cache could not be removed")
    }

    fun removePendingOp(opId: String) {
        val dir = directory ?: return
        val file = File(dir, "op-$opId.json")
        if (file.exists() && !file.delete()) Logger.w(TAG, "collaboration room pending op could not be removed")
    }

    fun pendingCreate(): CollaborationRoomCreateRequest? {
        val dir = directory ?: return null
        val file = File(dir, "create-pending.json")
        if (!file.isFile) return null
        return try {
            AppJson.decodeFromString(CollaborationRoomCreateRequest.serializer(), file.readText())
        } catch (failure: Exception) {
            Logger.w(TAG, "collaboration room pending create unreadable: " + failure.javaClass.simpleName)
            null
        }
    }

    fun savePendingCreate(request: CollaborationRoomCreateRequest) {
        val dir = checkNotNull(ensureDirectory())
        AtomicFileStore.writeText(
            File(dir, "create-pending.json"),
            AppJson.encodeToString(CollaborationRoomCreateRequest.serializer(), request),
        )
    }

    fun clearPendingCreate() {
        val dir = directory ?: return
        val file = File(dir, "create-pending.json")
        if (file.exists() && !file.delete()) Logger.w(TAG, "collaboration room pending create could not be removed")
    }

    companion object {
        private const val TAG = "CollaborationRoomCache"

        // 待确认操作只能发回原配对，不能从其他电脑或重新配对后的同名节点重放。
        fun forNode(root: File, node: RemoteComputeNodeEntity) =
            CollaborationRoomCache(File(File(root, "collaboration_rooms"), node.pairingIdentity()))
    }
}
