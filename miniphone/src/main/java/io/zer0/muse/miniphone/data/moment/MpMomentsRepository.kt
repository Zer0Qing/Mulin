package io.zer0.muse.miniphone.data.moment

import android.net.Uri
import androidx.room.withTransaction
import io.zer0.muse.miniphone.api.MpCharacter
import io.zer0.muse.miniphone.data.db.MiniPhoneDb
import io.zer0.muse.miniphone.data.db.MpActorType
import io.zer0.muse.miniphone.data.db.MpMomentSource
import io.zer0.muse.miniphone.data.db.dao.MpMomentCommentDao
import io.zer0.muse.miniphone.data.db.dao.MpMomentDao
import io.zer0.muse.miniphone.data.db.dao.MpMomentLikeDao
import io.zer0.muse.miniphone.data.db.entity.MpMomentCommentEntity
import io.zer0.muse.miniphone.data.db.entity.MpMomentDispatchEntity
import io.zer0.muse.miniphone.data.db.entity.MpMomentEntity
import io.zer0.muse.miniphone.data.db.entity.MpMomentLikeEntity
import io.zer0.muse.miniphone.data.media.MpImageStore
import java.util.UUID

/** 一条动态最多九张图:再多一屏也看不过来,九宫格是上限。 */
internal const val MOMENT_MAX_IMAGES: Int = 9

/** 触发事件账本保留时长:只用于排查和跨进程去重,过期记录没有保留价值。 */
private const val DISPATCH_RETENTION_MS: Long = 7L * 24L * 60L * 60L * 1000L

/** 本机用户在各处的统一 id:动态作者、点赞人、评论人共用它。 */
const val MP_LOCAL_ACTOR_ID: String = "local"

/**
 * 朋友圈的读写口。
 *
 * 发布、点赞、评论、删除四件事的落库细节都在这里,上层只描述「谁对哪条动态做了什么」。
 * 三张表之间没有外键约束(Room 未开 foreignKeys),所以删动态时由本类负责把
 * 它的点赞与评论一起清掉 —— 留孤儿行会让点赞数在新动态复用 id 时凭空多出来。
 *
 * @param now 时间源,默认系统时钟;测试用它钉死 `createdAt`
 * @param newId 主键生成器,默认 UUID;测试用它让动态/评论 id 可预期
 */
class MpMomentsRepository(
    private val momentDao: MpMomentDao,
    private val likeDao: MpMomentLikeDao,
    private val commentDao: MpMomentCommentDao,
    private val imageStore: MpImageStore,
    private val database: MiniPhoneDb,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {

    /**
     * 倒序取一页(新 → 旧)。
     *
     * 本机用户自己的完整时间线不过滤:自己发的「仅自己可见」和被指定给某个角色的动态
     * 在自己这里都要看得见。按角色裁剪走 [pageFor]。
     */
    suspend fun page(limit: Int, offset: Int): List<MpMomentEntity> = momentDao.pageTimeline(limit, offset)

    /**
     * 按读者取一页:公开动态 + 明确指定给该读者的动态。
     *
     * 本机用户走 [page] 的完整时间线(作者视角),角色走过滤查询。
     * viewerId 为空时返回空页,不把空读者当成「所有人」。
     */
    suspend fun pageFor(viewerId: String, limit: Int, offset: Int): List<MpMomentEntity> {
        val viewer = viewerId.trim()
        if (viewer.isEmpty() || ',' in viewer) return emptyList()
        if (viewer == MP_LOCAL_ACTOR_ID) return page(limit, offset)
        return momentDao.pageTimelineForViewer(viewer, limit, offset)
    }

    /**
     * 「我的朋友圈」的一页:只要本机用户发的动态,新 → 旧。
     *
     * 作者条件是查询的一部分,不是拿整页回来再筛 —— 筛掉之后每页的有效条数会缩水,
     * 翻页游标(已加载条数)也跟着错位。
     */
    suspend fun pageMine(limit: Int, offset: Int): List<MpMomentEntity> = momentDao.pageTimelineByAuthor(MP_LOCAL_ACTOR_ID, limit, offset)

    /** 某条动态的点赞人,按点赞时间先后排。 */
    suspend fun likesOf(momentId: String): List<MpMomentLikeEntity> = likeDao.likesOf(momentId)

    /** 某条动态的评论,按时间正序;层级由上层按 `parentId` 组装。 */
    suspend fun commentsOf(momentId: String): List<MpMomentCommentEntity> = commentDao.commentsOf(momentId)

    /** 一页动态的点赞:一次查询后按 `momentId` 归组,没被赞的动态不出现在结果里。 */
    suspend fun likesByMomentIds(momentIds: List<String>): Map<String, List<MpMomentLikeEntity>> {
        if (momentIds.isEmpty()) return emptyMap()
        return likeDao.likesOfMomentIds(momentIds).groupBy { like -> like.momentId }
    }

    /** 一页动态的评论:一次查询后按 `momentId` 归组。 */
    suspend fun commentsByMomentIds(momentIds: List<String>): Map<String, List<MpMomentCommentEntity>> {
        if (momentIds.isEmpty()) return emptyMap()
        return commentDao.commentsOfMomentIds(momentIds).groupBy { comment -> comment.momentId }
    }

    /**
     * 发一条自己的动态。
     *
     * 选中的图先复制进模块私有目录,库里只存本地路径;任一图片读取失败则不发布，保留完整草稿供重试。文字与图片都空时不落库,返回 null。
     *
     * [audience] 默认公开;「仅自己」写本机用户 id,「指定角色」写角色 id 列表。
     * 发布时间线与作者自己的完整时间线仍会显示这条,角色侧由 [pageFor] 按范围过滤。
     */
    suspend fun publish(
        content: String,
        imageUris: List<Uri>,
        authorName: String,
        audience: MpMomentAudience = MpMomentAudience.Public,
    ): MpMomentEntity? {
        val text = content.trim()
        if (imageUris.size > MOMENT_MAX_IMAGES) return null
        if (audience is MpMomentAudience.Selected && audience.characterIds.any { ',' in it }) return null
        val images = imageUris.map { uri -> imageStore.import(uri) ?: return null }
        if (text.isEmpty() && images.isEmpty()) return null
        return insert(
            MpMomentEntity(
                id = newId(),
                authorId = MP_LOCAL_ACTOR_ID,
                authorName = authorName.trim(),
                content = text,
                imagesJson = encodeMomentImages(images),
                visibleToJson = audience.encode(),
                createdAt = now(),
                source = MpMomentSource.USER,
            ),
        )
    }

    /**
     * 落一条角色发的动态(宿主生成成功后调用)。
     *
     * 正文为空的生成结果不落库:一条什么也没说的动态不值得占时间线的一格。
     *
     * [dedupeKey] 是触发事件身份;同一事件重放时返回 null,不会再写一条。
     * [windowKey] 是跨事件的短窗口:手动刷新与后台任务在同一窗口里同时醒来时,
     * 只有先到的那次能落库,避免同一个 90 分钟窗口出现两条角色动态。
     */
    suspend fun insertFromCharacter(
        character: MpCharacter,
        content: String,
        trigger: MpMomentTrigger = MpMomentTrigger.SCHEDULED,
        dedupeKey: String? = null,
        windowKey: String? = null,
    ): MpMomentEntity? {
        val text = content.trim()
        if (text.isEmpty()) return null
        val moment = MpMomentEntity(
            id = newId(),
            authorId = character.id,
            authorName = character.name.trim(),
            content = text,
            imagesJson = encodeMomentImages(emptyList()),
            visibleToJson = "",
            createdAt = now(),
            source = MpMomentSource.AI,
        )
        if (dedupeKey == null) return insert(moment)
        val eventKey = dedupeKey.trim()
        if (eventKey.isEmpty()) return null
        val db = database
        val dispatch = db.momentDispatchDao()
        return db.withTransaction {
            val claimed = dispatch.insertIgnore(
                MpMomentDispatchEntity(
                    dedupeKey = eventKey,
                    triggerType = trigger.wire,
                    characterId = character.id,
                    windowKey = windowKey?.trim()?.takeIf(String::isNotEmpty) ?: eventKey,
                    createdAt = moment.createdAt,
                ),
            )
            if (claimed < 0L) return@withTransaction null
            val published = insert(moment)
            dispatch.pruneBefore(moment.createdAt - DISPATCH_RETENTION_MS)
            published
        }
    }

    /**
     * 点赞/取消点赞,返回操作之后「这个人是否赞了」。
     *
     * 复合主键 `(momentId, likerType, likerId)` 保证同一个人对同一条动态只有一行,
     * 所以状态只看存在与否:在就删、不在就插,连点两次必然回到未赞。
     */
    suspend fun toggleLike(momentId: String, likerType: MpActorType, likerId: String, likerName: String): Boolean =
        database.withTransaction {
            if (momentDao.getMoment(momentId) == null) return@withTransaction false
            if (likeDao.isLiked(momentId, likerType, likerId)) {
                likeDao.delete(momentId, likerType, likerId)
                return@withTransaction false
            }
            likeDao.insert(
                MpMomentLikeEntity(
                    momentId = momentId,
                    likerType = likerType,
                    likerId = likerId,
                    likerName = likerName.trim(),
                    createdAt = now(),
                ),
            )
            return@withTransaction true
        }

    /**
     * 评论一条动态,或回复其中一条评论。
     *
     * [parentId] 为空表示直接评论动态;不为空表示回复那条评论。空白内容不落库。
     */
    suspend fun addComment(
        momentId: String,
        parentId: String?,
        senderType: MpActorType,
        senderId: String,
        senderName: String,
        content: String,
    ): MpMomentCommentEntity? = database.withTransaction {
        val text = content.trim()
        if (text.isEmpty()) return@withTransaction null
        if (momentDao.getMoment(momentId) == null) return@withTransaction null
        if (!parentId.isNullOrBlank() && commentDao.commentsOf(momentId).none { it.id == parentId }) return@withTransaction null
        val comment = MpMomentCommentEntity(
            id = newId(),
            momentId = momentId,
            parentId = parentId?.takeIf(String::isNotBlank),
            senderType = senderType,
            senderId = senderId,
            senderName = senderName.trim(),
            content = text,
            createdAt = now(),
        )
        commentDao.insert(comment)
        return@withTransaction comment
    }

    /** 删一条动态,连它的点赞与评论一起清掉。 */
    suspend fun deleteMoment(momentId: String) = database.withTransaction {
        likeDao.deleteAllOf(momentId)
        commentDao.deleteAllOf(momentId)
        momentDao.delete(momentId)
    }

    /**
     * 删一条自己写的评论,它下面的回复一起删。
     *
     * 别人的评论在这里也会被拦下:界面不给入口,写入层再守一次 —— 调用方传错一个 id,
     * 不该能把别人说的话抹掉。
     */
    suspend fun deleteComment(momentId: String, commentId: String) = database.withTransaction {
        val comments = commentDao.commentsOf(momentId)
        val target = comments.firstOrNull { comment -> comment.id == commentId } ?: return@withTransaction
        if (target.senderType != MpActorType.USER || target.senderId != MP_LOCAL_ACTOR_ID) return@withTransaction
        commentDao.deleteByIds(commentSubtreeIds(commentId, comments))
    }

    private suspend fun insert(moment: MpMomentEntity): MpMomentEntity {
        momentDao.insert(moment)
        return moment
    }
}

/**
 * 一条评论及它下面所有回复的 id(含自己),按从父到子的顺序。
 *
 * 评论层数不固定([parentId] 可以一直指向上一层),所以用队列一层层往下收;
 * 数据里真出现环(父亲指向孩子)时靠 [visited] 收手,不会在这里转圈。
 */
internal fun commentSubtreeIds(commentId: String, comments: List<MpMomentCommentEntity>): List<String> {
    val childrenByParent = comments.filter { it.parentId != null }.groupBy { it.parentId.orEmpty() }
    val visited = mutableSetOf<String>()
    val ordered = mutableListOf<String>()
    val pending = ArrayDeque(listOf(commentId))
    while (pending.isNotEmpty()) {
        val id = pending.removeFirst()
        if (!visited.add(id)) continue
        ordered += id
        childrenByParent[id].orEmpty().forEach { child -> pending.addLast(child.id) }
    }
    return ordered
}
