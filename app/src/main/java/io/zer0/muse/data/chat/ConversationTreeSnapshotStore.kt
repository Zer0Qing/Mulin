package io.zer0.muse.data.chat

import android.content.Context
import io.zer0.ai.core.MessageRole
import io.zer0.ai.core.UIMessage
import io.zer0.common.AppJson
import io.zer0.common.Logger
import io.zer0.muse.data.AtomicFileStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import kotlin.uuid.Uuid

/**
 * P0 对话树选择快照。
 *
 * 只保存消息标识和变体选择；
 * 重启后由 [ConversationTree.build(messages, previous)] 恢复上次分支选择。
 */
class ConversationTreeSnapshotStore(private val context: Context) {

    @Serializable
    data class SnapshotAssistant(
        val groupId: String,
        val selectIndex: Int,
        val messageIds: List<String> = emptyList(),
    )

    @Serializable
    data class SnapshotVariant(
        val messageId: String,
        val variantIndex: Int,
        val assistants: List<SnapshotAssistant> = emptyList(),
    )

    @Serializable
    data class SnapshotUser(
        val groupId: String,
        val selectIndex: Int,
        val assistants: List<SnapshotAssistant> = emptyList(),
        val variants: List<SnapshotVariant> = emptyList(),
    )

    @Serializable
    data class TreeSnapshot(
        val selectedUserIndex: Int,
        val users: List<SnapshotUser> = emptyList(),
        val standaloneAssistants: List<SnapshotAssistant> = emptyList(),
        val visibleIds: List<String> = emptyList(),
    )

    private val dir: File
        get() = File(context.filesDir, "conversation_tree_snapshots")

    private val fileLock = Mutex()
    private val briefingRevision = MutableStateFlow(0L)
    internal val briefingSelectionChanges = briefingRevision.asStateFlow()

    internal suspend fun writeBranchDraft(sessionId: String, branchId: String, draft: String) = fileLock.withLock {
        withContext(Dispatchers.IO) {
            val file = branchDraftFile(sessionId, branchId)
            file.parentFile?.mkdirs()
            AtomicFileStore.writeText(file, draft)
        }
    }

    internal suspend fun readBranchDraft(sessionId: String, branchId: String): String = fileLock.withLock {
        withContext(Dispatchers.IO) {
            val file = branchDraftFile(sessionId, branchId)
            if (file.isFile) file.readText() else ""
        }
    }

    private fun branchDraftFile(sessionId: String, branchId: String): File =
        File(File(dir, fileName(sessionId) + ".drafts"), fileName(branchId.ifBlank { "root" }))

    suspend fun save(sessionId: String, tree: ConversationTree) = fileLock.withLock {
        withContext(Dispatchers.IO) {
            writeSnapshot(sessionId, tree).also { result ->
                if (result.isSuccess) briefingRevision.update { it + 1 }
            }
        }
    }

    private fun writeSnapshot(sessionId: String, tree: ConversationTree) = runCatching {
        dir.mkdirs()
        val snapshot = TreeSnapshot(
            selectedUserIndex = tree.selectedUserIndex,
            standaloneAssistants = tree.standaloneAssistantNodes.map { it.toSnapshot() },
            visibleIds = tree.displayMessages.map { it.id.toString() },
            users = tree.userNodes.map { user ->
                SnapshotUser(
                    groupId = user.groupId,
                    selectIndex = user.selectIndex,
                    assistants = user.currentVariant?.assistantNodes?.map { assistant ->
                        assistant.toSnapshot()
                    } ?: emptyList(),
                    variants = user.variants.map { variant ->
                        SnapshotVariant(
                            messageId = variant.message.id.toString(),
                            variantIndex = variant.message.variantIndex,
                            assistants = variant.assistantNodes.map { assistant ->
                                assistant.toSnapshot()
                            },
                        )
                    },
                )
            },
        )
        AtomicFileStore.writeText(
            File(dir, fileName(sessionId)),
            AppJson.encodeToString(TreeSnapshot.serializer(), snapshot),
        )
    }.onFailure { e ->
        Logger.w("TreeSnapshotStore", "保存对话树选择快照失败: ${e.message}", e)
    }

    private fun ConversationTree.AssistantNode.toSnapshot() = SnapshotAssistant(groupId, selectIndex, variants.map { it.id.toString() })

    suspend fun load(sessionId: String): ConversationTree? = loadForWindow(sessionId, Int.MAX_VALUE)

    internal suspend fun loadForWindow(sessionId: String, pageSize: Int): ConversationTree? = fileLock.withLock {
        withContext(Dispatchers.IO) { readSnapshot(sessionId, pageSize) }
    }

    // 只有所有节点都在同一可见路径内才可省略选择。隐藏分支、旧格式与缺项都要保留。
    private fun TreeSnapshot.isStraightPath(): Boolean {
        if (users.isEmpty()) return false
        val remaining = visibleIds.toMutableSet()
        if (remaining.size != visibleIds.size) return false
        fun consume(assistant: SnapshotAssistant): Boolean {
            val id = assistant.messageIds.singleOrNull() ?: return false
            return assistant.selectIndex == 0 && remaining.remove(id)
        }
        for (user in users) {
            val variant = user.variants.singleOrNull() ?: return false
            if (user.selectIndex != 0 || variant.variantIndex != 0 || !remaining.remove(variant.messageId)) return false
            if (user.assistants != variant.assistants || !variant.assistants.all(::consume)) return false
        }
        return standaloneAssistants.all(::consume) && remaining.isEmpty()
    }

    private fun readSnapshot(sessionId: String, pageSize: Int): ConversationTree? {
        val file = File(dir, fileName(sessionId))
        if (!file.exists()) return null
        return runCatching {
            val snapshot = AppJson.decodeFromString(TreeSnapshot.serializer(), file.readText())
            if (snapshot.visibleIds.size > pageSize && snapshot.isStraightPath()) return null
            snapshot.toTree()
        }.onFailure { e ->
            Logger.w("TreeSnapshotStore", "读取对话树选择快照失败: ${e.message}", e)
            AtomicFileStore.quarantine(file, "snapshot_parse")
        }.getOrNull()
    }

    /**
     * 删除某个会话的对话树快照。
     *
     * 这条以前是 `File(...).delete()` 一句话：返回值没人接、失败也没痕迹。
     * 而它是**状态转换**（会话删了，快照就该跟着没）—— 删不掉的后果是
     * 同名会话重建时 `load` 会读回**上一个会话**的分支选择：用户看到的
     * "新会话怎么自带了一堆选中状态"完全无从解释。
     *
     * @return 快照现在确实不存在了（本来就没有也算，幂等）
     */
    suspend fun delete(sessionId: String): Boolean = fileLock.withLock {
        withContext(Dispatchers.IO) {
            deleteSnapshot(sessionId).also { gone ->
                if (gone) briefingRevision.update { it + 1 }
            }
        }
    }

    private fun deleteSnapshot(sessionId: String): Boolean {
        val draftDir = File(dir, fileName(sessionId) + ".drafts")
        if (draftDir.exists() && !draftDir.deleteRecursively()) return false
        val file = File(dir, fileName(sessionId))
        if (!file.exists()) return true
        runCatching { file.delete() }
            .onFailure { e ->
                Logger.w("TreeSnapshotStore", "删除对话树快照异常 sessionId=$sessionId: ${e.message}", e)
            }
        val gone = !file.exists()
        if (!gone) {
            Logger.w(
                "TreeSnapshotStore",
                "对话树快照没被删掉 sessionId=$sessionId path=${file.absolutePath}（同名会话重建会读回旧选择）",
            )
        }
        return gone
    }

    private fun SnapshotAssistant.toNode() = ConversationTree.AssistantNode(
        groupId = groupId,
        variants = messageIds.mapNotNull { id ->
            Uuid.parseOrNull(id)?.let { UIMessage(id = it, role = MessageRole.ASSISTANT, content = "", createdAt = 0) }
        },
        selectIndex = selectIndex,
    )

    private fun TreeSnapshot.toTree(): ConversationTree {
        val userNodes = users.mapIndexed { index, user ->
            val savedVariants = user.variants
            val variants =
                if (savedVariants.isNotEmpty()) {
                    savedVariants.map { variant ->
                        ConversationTree.UserVariant(
                            message = UIMessage(
                                id = Uuid.parseOrNull(variant.messageId) ?: Uuid.random(),
                                role = MessageRole.USER,
                                content = "",
                                createdAt = 0,
                                variantGroupId = user.groupId,
                                variantIndex = variant.variantIndex,
                                variantCount = savedVariants.size,
                            ),
                            assistantNodes = variant.assistants.map { it.toNode() },
                        )
                    }
                } else {
                    listOf(
                        ConversationTree.UserVariant(
                            message = UIMessage(
                                id = Uuid.random(),
                                role = MessageRole.USER,
                                content = "",
                                createdAt = 0,
                                variantGroupId = user.groupId,
                                variantIndex = 0,
                                variantCount = 1,
                            ),
                            assistantNodes = user.assistants.map { it.toNode() },
                        ),
                    )
                }
            ConversationTree.UserNode(
                userId = "snapshot-$index",
                groupId = user.groupId,
                variants = variants,
                selectIndex = user.selectIndex.coerceIn(0, (variants.size - 1).coerceAtLeast(0)),
            )
        }
        return ConversationTree(
            userNodes = userNodes,
            selectedUserIndex = selectedUserIndex.coerceIn(0, (userNodes.size - 1).coerceAtLeast(0)),
            snapshotVisibleIds = visibleIds,
            standaloneAssistantNodes = standaloneAssistants.map { it.toNode() },
        )
    }

    private fun fileName(sessionId: String): String = sessionId.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".json"
}
