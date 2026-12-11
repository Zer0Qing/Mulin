package io.zer0.muse.data.session

import android.content.Context
import androidx.room.withTransaction
import io.zer0.common.Logger
import io.zer0.muse.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlin.uuid.Uuid

/**
 * Phase 9.1 (M13): 文件夹仓库。
 *
 * 提供文件夹 CRUD + 展开状态切换 + 会话移动到文件夹的领域 API。
 * 侧栏 Drawer 通过 observeAll() 获取文件夹列表,配合 SessionRepository.observeSessions()
 * 按 folderId 分组渲染。
 *
 * M-SESS8: 跨表操作(sessions + folders)用 [database.withTransaction] 包裹;
 * [database] 由 Koin 注入(见 AppKoinModule)。
 */
class FolderRepository(
    private val folderDao: FolderDao,
    private val sessionDao: SessionDao,
    private val database: MuseDb,
    private val context: Context,
) {

    private val TAG = "FolderRepo"

    /** 观察全部文件夹(按 sortIndex 升序)。 */
    fun observeAll(): Flow<List<FolderEntity>> = folderDao.observeAll()

    /** 按 id 取文件夹(一次性)。 */
    suspend fun getById(id: String): FolderEntity? = folderDao.getById(id)

    /** 新建文件夹,返回 id；[parentId] 非空时必须指向已存在的文件夹。 */
    suspend fun createFolder(name: String, sortIndex: Int = 0, parentId: String? = null): String =
        database.withTransaction {
            require(parentId == null || folderDao.getById(parentId) != null) { "Parent folder no longer exists" }
            val id = Uuid.random().toString()
            val now = System.currentTimeMillis()
            val inserted = folderDao.insert(
                FolderEntity(
                    id = id,
                    name = name.ifBlank { context.getString(R.string.folder_repo_default_name) },
                    sortIndex = sortIndex,
                    createdAt = now,
                    updatedAt = now,
                    expanded = true,
                    parentId = parentId,
                ),
            )
            check(inserted != -1L) { "Folder was not created" }
            id
        }

    /** 重命名文件夹。 */
    suspend fun renameFolder(id: String, name: String) {
        // M-SESS8: 原子 UPDATE,避免读-改-写并发丢失更新;同步维护 updatedAt
        check(folderDao.updateName(id, name, System.currentTimeMillis()) == 1) { "Folder was not renamed" }
    }

    /** 切换文件夹展开状态(侧栏折叠/展开)。 */
    suspend fun setExpanded(id: String, expanded: Boolean) {
        folderDao.setExpanded(id, expanded)
    }

    /**
     * 校准 `folders.sessionCount`（幂等，只在发现漂移时写库）。
     *
     * 为什么需要：这个计数是冗余字段，靠「移动会话」时双写维护。
     * 删除会话的路径长期没有递减，于是「往文件夹加一个会话再删掉」会留下 -1。
     * 只修删除逻辑不能自愈存量脏数据，所以启动时按真实行数校正一次。
     *
     * 统计口径必须与列表查询一致：排除已软删除（`deletedAt IS NOT NULL`）的会话，
     * 否则会把「最近删除」里的会话又算回去。
     *
     * @return 被修正的文件夹数量（0 表示本来就一致，不写库）
     */
    suspend fun reconcileSessionCounts(): Int = withContext(Dispatchers.IO) {
        var fixed = 0
        database.withTransaction {
            val actual = sessionDao.countActiveSessionsByFolder().associate { it.folderId to it.count }
            folderDao.getAll().forEach { folder ->
                val expected = actual[folder.id] ?: 0
                if (folder.sessionCount != expected) {
                    folderDao.setSessionCount(folder.id, expected)
                    fixed++
                }
            }
        }
        if (fixed > 0) Logger.i(TAG, "文件夹会话计数校准：修正 $fixed 个文件夹")
        fixed
    }

    /**
     * 移动文件夹到新的父级（null = 根）。
     *
     * 拒绝移入自身或自己的后代，避免形成环；移动后仍按 sortIndex 在同级排序。
     */
    suspend fun moveFolder(id: String, parentId: String?): Unit = withContext(Dispatchers.IO) {
        database.withTransaction {
            val target = requireNotNull(folderDao.getById(id)) { "文件夹不存在" }
            if (parentId != null) {
                val all = folderDao.getAll()
                require(all.any { it.id == parentId }) { "目标文件夹不存在" }
                if (parentId == id || isDescendant(all, candidateParent = parentId, folderId = id)) {
                    throw IllegalArgumentException("不能把文件夹移动到自身或其后代")
                }
            }
            check(folderDao.update(target.copy(parentId = parentId, updatedAt = System.currentTimeMillis())) == 1) {
                "Folder was not moved"
            }
        }
    }

    /** 删除文件夹：会话移到未分组；子文件夹移到被删文件夹的父级，不连带删除。 */
    suspend fun deleteFolder(id: String) {
        // M-SESS8: 先清空该文件夹下所有会话的 folderId,再删除文件夹,避免悬空引用;
        // 两步跨表(sessions + folders),用事务包裹保证原子性(崩溃不残留悬空 folderId)
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val target = requireNotNull(folderDao.getById(id)) { "Folder no longer exists" }
                val now = System.currentTimeMillis()
                folderDao.getAll().filter { it.parentId == id }.forEach { child ->
                    check(folderDao.update(child.copy(parentId = target.parentId, updatedAt = now)) == 1) {
                        "Child folder was not moved"
                    }
                }
                sessionDao.clearFolderId(id)
                check(!sessionDao.hasSessionsInFolder(id)) { "Folder still contains conversations" }
                check(folderDao.deleteById(id) == 1) { "Folder was not deleted" }
            }
        }
    }

    private fun isDescendant(all: List<FolderEntity>, candidateParent: String, folderId: String): Boolean {
        var cursor: String? = candidateParent
        val visited = mutableSetOf<String>()
        while (cursor != null && visited.add(cursor)) {
            if (cursor == folderId) return true
            cursor = all.firstOrNull { it.id == cursor }?.parentId
        }
        return false
    }

    /** [expectedFolderId] 为空字符串时，只移动仍处于未分组的会话。 */
    suspend fun moveSessionToFolder(sessionId: String, folderId: String?, expectedFolderId: String? = null) {
        withContext(Dispatchers.IO) {
            database.withTransaction {
                val session = requireNotNull(sessionDao.getById(sessionId)) { "会话不存在" }
                require(session.deletedAt == null) { "会话已删除" }
                val oldFolderId = session.folderId
                if (folderId != null) {
                    requireNotNull(folderDao.getById(folderId)) { "目标文件夹不存在" }
                }
                if (oldFolderId == folderId) return@withTransaction
                require(expectedFolderId == null || oldFolderId.orEmpty() == expectedFolderId) { "会话所在文件夹已变化" }
                check(sessionDao.setFolderId(sessionId, folderId) == 1) { "Conversation was not moved" }
                if (oldFolderId != null) folderDao.refreshSessionCount(oldFolderId)
                if (folderId != null) folderDao.refreshSessionCount(folderId)
            }
        }
    }
}

/** 侧栏树形渲染的一项：文件夹 + 缩进深度。 */
data class FolderTreeItem(val folder: FolderEntity, val depth: Int)

internal fun folderDisplayPath(folderId: String?, folders: Map<String, FolderEntity>): String? {
    val visited = mutableSetOf<String>()
    val names = generateSequence(folderId?.let(folders::get)) { folder -> folder.parentId?.let(folders::get) }
        .takeWhile { visited.add(it.id) }
        .map { it.name }
        .filter(String::isNotBlank)
        .toList()
    return names.asReversed().joinToString(" / ").takeIf(String::isNotBlank)
}

/**
 * 把平面文件夹列表展开成先序树；孤儿（父级缺失）与旧平面数据按根节点处理。
 *
 * 纯函数，便于在列表页和测试里复用；遇到环时只输出一次，避免死循环。
 */
fun flattenFolderTree(folders: List<FolderEntity>): List<FolderTreeItem> {
    val unique = folders.distinctBy { it.id }.sortedWith(
        compareBy({ it.sortIndex }, { it.createdAt }, { it.name }),
    )
    val byId = unique.associateBy { it.id }
    val children = unique.groupBy { folder -> folder.parentId?.takeIf { it in byId } }
    val result = mutableListOf<FolderTreeItem>()
    val visited = mutableSetOf<String>()

    fun append(folder: FolderEntity, depth: Int) {
        if (!visited.add(folder.id)) return
        result += FolderTreeItem(folder, depth)
        children[folder.id].orEmpty().forEach { child -> append(child, depth + 1) }
    }

    unique.filter { it.parentId == null || it.parentId !in byId }.forEach { append(it, 0) }
    // 环里的节点没有可达根：按原顺序补一次，保证不会被静默吞掉。
    unique.forEach { if (it.id !in visited) append(it, 0) }
    return result
}
